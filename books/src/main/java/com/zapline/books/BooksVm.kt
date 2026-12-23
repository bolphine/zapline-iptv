package com.zapline.books

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

data class Row(val title: String, val books: List<Book>, val numbered: Boolean = false, val more: ListOf? = null)

/** A full page of books: a genre, a series, an author's work. */
data class ListOf(val title: String, val kind: String, val id: String)
data class ListPage(val of: ListOf, val books: List<Book> = emptyList(), val loading: Boolean = true, val end: Boolean = false, val sort: String = "BestSellers", val failed: Boolean = false, val next: Int = 1)

data class SearchState(val q: String = "", val loading: Boolean = false, val books: List<Book>? = null, val free: List<Book> = emptyList(), val failed: Boolean = false)

data class PageState(val book: Book, val series: List<Book> = emptyList(), val similar: List<Book> = emptyList(), val found: Found? = null, val finding: Boolean = false, val status: String? = null)

/** A magnet link or something in the TorBox account, waiting to be matched to a book. */
data class Incoming(val copy: Copy, val name: String, val guesses: List<Book>? = null, val status: String? = null)

class BooksVm(app: Application) : AndroidViewModel(app) {
    val g = Graph
    val home = MutableStateFlow<List<Row>>(emptyList())
    val homeState = MutableStateFlow("loading")
    val search = MutableStateFlow(SearchState())
    val page = MutableStateFlow<PageState?>(null)
    val list = MutableStateFlow<ListPage?>(null)
    val incoming = MutableStateFlow<Incoming?>(null)
    val toast = MutableStateFlow<String?>(null)
    val account = MutableStateFlow<String?>(null)
    private var searching: Job? = null
    private var paging: Job? = null
    private var finding: Job? = null

    init { load(); if (g.settings.torboxKey.isNotBlank()) checkKey() }

    // ------------------------------------------------------------------------------------------ home

    fun load() = viewModelScope.launch {
        homeState.value = "loading"
        val a = g.audible
        val genres = Audible.genres[g.settings.region] ?: Audible.genres.getValue("co.uk")
        fun genre(n: String) = genres.first { it.first == n }.let { ListOf(it.first, "genre", it.second) }
        val mine = (g.shelf.listening() + g.shelf.finished()).map { it.book }.filter { !it.id.contains(':') }
        // The shop's own best-seller list is full of books that aren't out yet: a few pages of each big genre, sieved, is better.
        val pool = async { listOf("Fiction", "Crime & Thrillers", "Sci-Fi & Fantasy", "Biography", "History").flatMap { n -> (1..2).map { p -> n to p } }
            .map { (n, p) -> async { runCatching { a.browse(genre(n).id, page = p, n = 50) }.getOrDefault(emptyList()) } }.awaitAll().let { l -> (0 until 50).flatMap { i -> l.mapNotNull { it.getOrNull(i) } } } }
        val rows = listOf(
            async { nextInSeries(mine)?.let { Row("Next in your series", it) } },
            async { row("Popular now", numbered = true, more = ListOf("Popular now", "genre", "")) { pool.await().filter { it.ratings >= 250 }.take(20) } },
            async { mine.firstOrNull()?.let { b -> row("Because you listened to ${Matcher.shortTitle(b.title)}") { a.similar(b.id) } } },
            async { row("Free classics", more = ListOf("Free classics", "free", "")) { g.librivox.popular() } },
            async { row("New and notable", more = ListOf("New releases", "new", "")) { pool.await().filter { recent(it) && it.ratings >= 25 }.sortedByDescending { it.released }.take(24) } },
            async { row("Loved by listeners") { pool.await().filter { it.ratings >= 4_000 && (it.rating ?: 0.0) >= 4.5 }.sortedByDescending { it.ratings }.drop(3).take(24) } },
            async { row("Sci-Fi & Fantasy", more = genre("Sci-Fi & Fantasy")) { shelfOf(genre("Sci-Fi & Fantasy").id) } },
            async { row("Crime & Thrillers", more = genre("Crime & Thrillers")) { shelfOf(genre("Crime & Thrillers").id) } },
            async { row("Biography", more = genre("Biography")) { shelfOf(genre("Biography").id) } },
            async { row("History", more = genre("History")) { shelfOf(genre("History").id) } },
        ).awaitAll().filterNotNull()
        home.value = rows
        homeState.value = if (rows.isEmpty()) "failed" else "ready"
    }
    private suspend fun row(t: String, numbered: Boolean = false, more: ListOf? = null, f: suspend () -> List<Book>) = runCatching { f() }.getOrNull()?.let(::clean)?.takeIf { it.size > 2 }?.let { Row(t, it, numbered, more) }
    /** One of each book, in the listener's language, and already out. */
    private fun clean(l: List<Book>) = l.filter { (it.language == null || it.language == "english") && it.minutes > 20 && !it.upcoming() }.distinctBy { Matcher.shortTitle(it.title).lowercase() + it.authors.firstOrNull() }
    private suspend fun shelfOf(id: String) = g.audible.browse(id, n = 50).filter { it.ratings >= 100 }.take(24)
    private fun recent(b: Book) = b.released != null && b.released!! > java.time.LocalDate.now().minusDays(150).toString()
    private suspend fun nextInSeries(l: List<Book>): List<Book>? = l.distinctBy { it.mainSeries?.id }.take(8).map { b -> viewModelScope.async { g.deck.nextInSeries(b) } }.awaitAll().filterNotNull().filter { n -> g.shelf.get(n.id)?.let { it.finished || it.started } != true }.takeIf { it.isNotEmpty() }

    // ------------------------------------------------------------------------------------------ search

    fun find(q: String, now: Boolean = false) {
        searching?.cancel()
        if (q.isBlank()) { search.value = SearchState(); return }
        search.value = search.value.copy(q = q, loading = true, failed = false)
        searching = viewModelScope.launch {
            delay(if (now) 0 else 350)
            val main = async { runCatching { g.audible.search(q.trim(), 50) } }
            val free = async { runCatching { g.librivox.search(q.trim(), 12) } }
            val m = main.await(); val f = free.await()
            val out = clean(m.getOrDefault(emptyList())).let { l -> val w = q.trim().lowercase(); l.sortedBy { if (Matcher.shortTitle(it.title).lowercase() == w) 0 else 1 } }
            search.value = SearchState(q, false, out, f.getOrDefault(emptyList()), failed = m.isFailure && f.isFailure)
            if (out.isNotEmpty() && (now || q.length > 5)) { delay(1500); g.settings.recent = listOf(q.trim()) + g.settings.recent.filter { !q.startsWith(it, true) && !it.equals(q.trim(), true) } }
        }
    }

    // ------------------------------------------------------------------------------------------ lists

    fun open(l: ListOf, sort: String = "BestSellers") { paging?.cancel(); list.value = ListPage(l, sort = sort); more(true) }
    fun more(first: Boolean = false) {
        val p = list.value ?: return
        if (!first && (p.loading || p.end)) return
        list.value = p.copy(loading = true)
        paging = viewModelScope.launch {
            var n = p.next
            val fresh = p.of.kind == "new" || p.sort == "new"
            val r = runCatching { when (if (fresh) "fresh" else p.of.kind) {
                // Newest that's actually out: from the best sellers, because the shop's date order starts years ahead.
                "fresh" -> { val out = ArrayList<Book>(); var tries = 0; while (out.size < 12 && tries++ < 5) { val l = g.audible.browse(p.of.id.ifEmpty { null }, page = n, n = 50); if (l.isEmpty()) break; out += l.filter { recent(it) }; if (out.size < 12) n++ }; out }
                "series" -> g.audible.series(p.of.id)
                "author" -> g.audible.byAuthor(p.of.id, n)
                "narrator" -> g.audible.byNarrator(p.of.id, n)
                "free" -> g.librivox.popular(n, 40)
                else -> g.audible.browse(p.of.id.ifEmpty { null }, p.sort, n, 40)
            } }
            val got = r.getOrDefault(emptyList()).let { if (p.of.kind == "series") it else clean(it) }
            val cur = list.value?.takeIf { it.of == p.of } ?: return@launch
            val all = (cur.books + got).distinctBy { it.id }
            list.value = cur.copy(books = all, loading = false, failed = r.isFailure, end = r.isSuccess && (p.of.kind == "series" || r.getOrDefault(emptyList()).isEmpty() || n > 25), next = n + 1)
        }
    }

    // ------------------------------------------------------------------------------------------ a book's page

    fun open(b: Book) {
        page.value = PageState(Graph.shelf.get(b.id)?.book ?: b)
        viewModelScope.launch {
            val s = async { b.mainSeries?.let { runCatching { g.audible.series(it.id) }.getOrNull() }.orEmpty() }
            val m = async { if (b.id.contains(':')) emptyList() else runCatching { clean(g.audible.similar(b.id)) }.getOrDefault(emptyList()) }
            val x = s.await(); if (page.value?.book?.id == b.id) page.value = page.value?.copy(series = x)
            val y = m.await(); if (page.value?.book?.id == b.id) page.value = page.value?.copy(similar = y)
        }
        findCopies(b)
    }

    fun findCopies(b: Book, again: Boolean = false) {
        if (!again && Graph.shelf.get(b.id)?.tracks?.isNotEmpty() == true) return
        finding?.cancel()
        page.value = page.value?.copy(finding = true)
        finding = viewModelScope.launch {
            val f = runCatching { g.finder.find(b) }.getOrElse { Found(emptyList(), listOf(it.message ?: "Couldn't look.")) }
            if (page.value?.book?.id == b.id) page.value = page.value?.copy(finding = false, found = f)
        }
    }

    /** Plays the copy already found, so pressing play doesn't search twice. */
    fun play(b: Book, copy: Copy? = null) {
        val best = copy ?: page.value?.takeIf { it.book.id == b.id }?.found?.best?.takeIf { g.shelf.get(b.id)?.tracks.isNullOrEmpty() }
        g.deck.play(b, copy = best)
    }

    fun want(b: Book) { val s = g.shelf.orNew(b); g.shelf.save(s.copy(wanted = !s.wanted)) }

    fun download(b: Book) = viewModelScope.launch {
        if (g.shelf.get(b.id) == null) g.shelf.save(g.shelf.orNew(b))
        g.downloads.start(b.id)
    }

    // ------------------------------------------------------------------------------------------ links from outside

    fun arrived(text: String) {
        val magnet = Regex("magnet:\\?[^\\s\"<>]+").find(text)?.value
        if (magnet == null) {
            val link = Regex("(?:stremio|https?)://\\S+manifest\\.json").find(text)?.value
            if (link != null) viewModelScope.launch { toast.value = addAddon(link) ?: "Addon added" } else if (text.isNotBlank()) find(text.lines().first().take(80), true)
            return
        }
        val name = Torznab.nameOf(magnet) ?: "Unnamed"
        match(Copy(name, Copy.Kind.TORRENT, "Your link", hash = Torznab.hashOf(magnet), magnet = magnet))
    }

    /** What's in the TorBox account that could be an audiobook: not a film or an episode, and a sensible size. */
    val own = MutableStateFlow<List<Copy>?>(null)
    val ownProblem = MutableStateFlow<String?>(null)
    fun loadOwn() = viewModelScope.launch {
        ownProblem.value = null
        runCatching { g.torbox.library() }.fold({ l -> own.value = l.filter { i ->
            val r = com.zapline.iptv.stream.Release.parse(i.name); val says = Regex("(?i)audio ?book|m4b|unabridged|\\bread by|narrat").containsMatchIn(i.name)
            says || r.height == 0 && r.season == null && r.codec == null && i.size in (15L shl 20)..(6L shl 30)
        }.map { Copy(it.name, Copy.Kind.LIBRARY, "Your TorBox", it.size, ready = it.ready, hash = it.hash, ref = "${it.type}:${it.id}") }.sortedBy { it.title.lowercase() } }, { ownProblem.value = it.message })
    }

    /** Which book is this? Guesses from its name, for the listener to confirm. */
    fun match(copy: Copy) {
        val name = copy.title
        incoming.value = Incoming(copy, name)
        viewModelScope.launch {
            val q = name.replace(Regex("(?i)\\b(m4b|mp3|m4a|flac|unabridged|audiobook|\\d{2,3} ?kbps|\\d{4})\\b|[\\[\\](){}_+.-]"), " ").replace(Regex("\\s+"), " ").trim().split(' ').take(9).joinToString(" ")
            val l = runCatching { g.audible.search(q, 20) }.getOrDefault(emptyList())
            // The likeliest first: the ones whose title and author are both in the name.
            incoming.value = incoming.value?.copy(guesses = l.sortedBy { if (Matcher.reject(Copy(name, Copy.Kind.TORRENT, ""), it) == null) 0 else 1 }.take(8))
        }
    }

    fun attach(b: Book) {
        val i = incoming.value ?: return
        if (i.copy.kind == Copy.Kind.TORRENT && g.settings.torboxKey.isBlank()) { incoming.value = i.copy(status = "Magnet links need your TorBox key. Add it in Settings first."); return }
        incoming.value = null; open(b)
        g.deck.play(b, copy = i.copy)
    }

    /** A magnet link pasted on a book's own page. Returns what's wrong, or null. */
    fun useLink(b: Book, text: String): String? {
        val m = Regex("magnet:\\?[^\\s\"<>]+").find(text)?.value ?: return "That isn't a magnet link."
        if (g.settings.torboxKey.isBlank()) return "Magnet links need your TorBox key. Add it in Settings first."
        g.deck.play(b, copy = Copy(Torznab.nameOf(m) ?: b.title, Copy.Kind.TORRENT, "Your link", hash = Torznab.hashOf(m), magnet = m)); return null
    }

    // ------------------------------------------------------------------------------------------ setting up

    fun checkKey() = viewModelScope.launch { account.value = runCatching { g.torbox.account().let { "${it.email} · ${it.planName}" } }.getOrElse { it.message ?: "Couldn't reach TorBox." } }
    fun saveKey(k: String) { g.settings.torboxKey = k; account.value = null; if (k.isNotBlank()) checkKey() }
    /** Adds it if it answers and offers audiobooks. Returns what's wrong, or null. */
    suspend fun addAddon(link: String): String? { val u = BookAddon.address(link); return runCatching { BookAddon(u).load() }.fold({ g.settings.addons = (g.settings.addons + u).distinct(); testAddon(u); null }, { it.message ?: "That addon didn't answer." }) }

    /** Address → how its last test went. An addon can be running and still not find anything, so a real search is tried. */
    val tests = MutableStateFlow<Map<String, Test>>(emptyMap())
    data class Test(val busy: Boolean, val ok: Boolean = false, val says: String = "Trying a search…")
    fun testAddon(link: String) = viewModelScope.launch {
        tests.value += link to Test(true)
        val r = kotlinx.coroutines.withTimeoutOrNull(60_000) { runCatching { BookAddon(link).search("dune") } }
        tests.value += link to when {
            r == null -> Test(false, says = "The addon took too long to answer.")
            r.isFailure -> Test(false, says = r.exceptionOrNull()?.message ?: "The search didn't work.")
            r.getOrThrow().isEmpty() -> Test(false, says = "It answers, but found nothing for “Dune”. Check its search source on its set-up page.")
            else -> Test(false, true, "Working: ${r.getOrThrow().size} results for “Dune”")
        }
    }
    fun dropAddon(link: String) { g.settings.addons = g.settings.addons - link }
    suspend fun addIndexer(link: String): String? = runCatching { Torznab(link.trim()).search("test") }.fold({ g.settings.indexers = (g.settings.indexers + link.trim()).distinct(); null }, { it.message ?: "That address didn't answer." })
}
