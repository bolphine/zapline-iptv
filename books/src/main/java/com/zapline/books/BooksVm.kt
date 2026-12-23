package com.zapline.books

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class Row(val title: String, val books: List<Book>, val numbered: Boolean = false, val more: ListOf? = null)

/** A full page of books: a genre, a series, an author's work. */
data class ListOf(val title: String, val kind: String, val id: String)
data class ListPage(val of: ListOf, val books: List<Book> = emptyList(), val loading: Boolean = true, val end: Boolean = false, val sort: String = "BestSellers", val failed: Boolean = false, val next: Int = 1)

/** [drama]: dramatised versions, asked for by its own tab. [mine]: what the listener's own places have, whatever the shops say. */
data class SearchState(val q: String = "", val loading: Boolean = false, val books: List<Book>? = null, val free: List<Book> = emptyList(), val failed: Boolean = false, val tab: String = "All", val drama: List<Book>? = null, val mine: Look? = null, val minePages: Int = 1)

data class PageState(val book: Book, val series: List<Book> = emptyList(), val similar: List<Book> = emptyList(), val found: Found? = null, val finding: Boolean = false, val status: String? = null, val editions: List<Book> = emptyList(), val chosen: Copy? = null)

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


    // ------------------------------------------------------------------------------------------ home

    fun load() = viewModelScope.launch {
        homeState.value = "loading"; refreshPicks()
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
    private suspend fun row(t: String, numbered: Boolean = false, more: ListOf? = null, f: suspend () -> List<Book>) = runCatching { f() }.getOrNull()?.let { clean(it, true) }?.takeIf { it.size > 2 }?.let { Row(t, it, numbered, more) }
    /** One of each book, in the listener's language, and already out. */
    private fun clean(l: List<Book>, oneEach: Boolean = false) = l.filter { (it.language == null || it.language == "english") && it.minutes > 20 && !it.upcoming() }.distinctBy { if (oneEach) it.workKey else it.editionKey }
    private suspend fun shelfOf(id: String) = g.audible.browse(id, n = 50).filter { it.ratings >= 100 }.take(24)
    private fun recent(b: Book) = b.released != null && b.released!! > java.time.LocalDate.now().minusDays(150).toString()
    private suspend fun nextInSeries(l: List<Book>): List<Book>? = l.distinctBy { it.mainSeries?.id }.take(8).map { b -> viewModelScope.async { g.deck.nextInSeries(b) } }.awaitAll().filterNotNull().filter { n -> g.shelf.get(n.id)?.let { it.finished || it.started } != true }.takeIf { it.isNotEmpty() }

    // ------------------------------------------------------------------------------------------ search

    /** Words put into the box by something other than typing: a voice search, a recent one. */
    val put = MutableStateFlow(0 to "")

    /**
     * Each shop's answer goes on screen as it arrives. Books met before are there before anyone has answered. All the
     * comparing happens away from the screen's own thread, so typing never waits for it.
     */
    fun find(q: String, now: Boolean = false) {
        searching?.cancel(); dramas?.cancel()
        if (q.isBlank()) { search.value = SearchState(); return }
        val t = q.trim(); val was = search.value
        search.value = was.copy(q = q, loading = true, failed = false, mine = null, drama = null, free = emptyList())
        searching = viewModelScope.launch(Dispatchers.Default) {
            val box = Mutex()
            suspend fun set(f: (SearchState) -> SearchState) = box.withLock { ensureActive(); search.value = f(search.value) }
            if (!now) delay(120)
            val known = Shop.merge(t, g.audible.recall(t))
            if (known.isNotEmpty() || was.books != null) { val old = was.books.orEmpty().let { l -> val w = Shop.wanted(t); l.filter { Shop.fits(it, w) } }; set { it.copy(books = known.ifEmpty { old }.ifEmpty { null }) } }
            if (!now) delay(180)
            var main: List<Book>? = null; var apple = emptyList<Book>(); var failed = false
            suspend fun show() { val m = main; if (m != null || apple.isNotEmpty()) { val l = Shop.merge(t, m ?: known, apple); set { it.copy(books = l, loading = m == null) } } else if (failed) set { it.copy(loading = false, failed = true) } }
            launch { val r = runCatching { g.audible.search(t, 40) }; if (r.isFailure) failed = true else main = r.getOrThrow().filter { (it.language == null || it.language == "english") && it.minutes > 20 && !it.upcoming() }; show()
                if (main?.isNotEmpty() == true && (now || q.length > 5)) { delay(1500); g.settings.recent = listOf(t) + g.settings.recent.filter { !q.startsWith(it, true) && !it.equals(t, true) } } }
            launch { runCatching { g.librivox.search(t, 12) }.getOrNull()?.let { f -> set { it.copy(free = f) } } }
            // These ask outside services that don't want a question per keystroke: once the typing stops.
            launch { if (!now) delay(500); apple = runCatching { g.apple.search(t, g.settings.region) }.getOrDefault(emptyList()); show() }
            // An addon opens a dozen pages for every search, often on this very phone, so it waits until the words are surely finished.
            if (g.finder.canLook && t.length > 3) launch { if (!now) delay(if (was.tab == "All") 1_800 else 900); g.finder.look(t).collect { m -> set { it.copy(mine = m) } } }
        }
        if (was.tab == "Dramatised") dramas(if (now) 0 else 600)
    }
    /** The next page of what the listener's own places have. */
    fun moreMine() { val t = search.value.q.trim(); val m = search.value.mine ?: return; if (m.waiting.isNotEmpty()) return
        search.value = search.value.copy(mine = m.copy(waiting = listOf("for more")), minePages = search.value.minePages + 1)
        val n = search.value.minePages; viewModelScope.launch(Dispatchers.Default) { g.finder.look(t, n).collect { l -> if (l.waiting.isEmpty() && search.value.q.trim() == t) search.value = search.value.copy(mine = l) } } }

    private var dramas: Job? = null
    fun tab(t: String) { search.value = search.value.copy(tab = t); if (t == "Dramatised" && search.value.drama == null) dramas(0) }
    /** Dramatised versions of what was typed, from every shop, in the words each of them uses. */
    private fun dramas(wait: Long) {
        val t = Shop.wanted(search.value.q).joinToString(" "); if (t.isEmpty()) return
        dramas?.cancel(); dramas = viewModelScope.launch(Dispatchers.Default) {
            delay(wait); val got = ArrayList<Book>()
            @Synchronized fun add(l: List<Book>) { got += l; search.value = search.value.copy(drama = Shop.merge("$t dramatized", got.filter { it.edition.dramatised && Shop.fits(it, t) && !it.upcoming() }).distinctBy { it.editionKey }) }
            val a = listOf("$t dramatized", "$t full cast", "$t dramatisation").map { x -> launch { add(runCatching { g.audible.search(x, 30) }.getOrDefault(emptyList())) } }
            a.forEach { it.join() }
            add(runCatching { g.apple.search("$t dramatized", g.settings.region) }.getOrDefault(emptyList()))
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

    /** [with]: a copy already picked for it, so there's nothing to look for. */
    fun open(b: Book, with: Copy? = null) {
        page.value = PageState(Graph.shelf.get(b.id)?.book ?: b, chosen = with)
        viewModelScope.launch {
            val s = async { b.mainSeries?.let { runCatching { g.audible.series(it.id, b.edition.dramatised) }.getOrNull() }.orEmpty() }
            val e = async { runCatching { editions(b) }.getOrDefault(emptyList()) }
            // Lists carry only the outline of a book.
            if (':' !in b.id && b.summary == null) launch { runCatching { g.audible.book(b.id) }.getOrNull()?.let { x -> if (page.value?.book?.id == b.id) page.value = page.value?.copy(book = x); g.shelf.get(b.id)?.let { s -> g.shelf.save(s.copy(book = x)) } } }
            val m = async { if (b.id.contains(':')) emptyList() else runCatching { clean(g.audible.similar(b.id)) }.getOrDefault(emptyList()) }
            val x = s.await(); if (page.value?.book?.id == b.id) page.value = page.value?.copy(series = x)
            val z = e.await(); if (page.value?.book?.id == b.id) page.value = page.value?.copy(editions = z)
            val y = m.await(); if (page.value?.book?.id == b.id) page.value = page.value?.copy(similar = y)
        }
        if (with == null) findCopies(b) else { finding?.cancel(); page.value = page.value?.copy(found = Found(listOf(Found.Ranked(with, 0.0, null)), emptyList())) }
    }

    /** The same book in other recordings: other readers, and the dramatised version with all its parts. */
    private suspend fun editions(b: Book): List<Book> {
        if (b.archive != null) return emptyList()
        val q = Matcher.tidy(Matcher.short(b)); val by = b.authors.firstOrNull()?.let(Matcher::surname).orEmpty()
        val shop = viewModelScope.async { runCatching { g.audible.search("$q $by".trim(), 40) }.getOrDefault(emptyList()) }
        val apple = viewModelScope.async { runCatching { g.apple.search("$q $by dramatized".trim(), g.settings.region) }.getOrDefault(emptyList()) }
        return Shop.merge("$q $by", clean(shop.await()), apple.await().filter { it.edition.dramatised }).filter { it.id != b.id && it.sameWork(b) && it.editionKey + it.narrators.firstOrNull() != b.editionKey + b.narrators.firstOrNull() }.take(12)
    }

    /** Something from the listener's own places was picked by hand: open it as the book it is, or as a book of its own. */
    fun take(c: Copy) {
        val near = search.value.let { it.books.orEmpty() + it.drama.orEmpty() }
        viewModelScope.launch {
            var b = Listing.book(c, near)
            if (b.id.startsWith("own:") && b.summary == null) {
                val more = kotlinx.coroutines.withTimeoutOrNull(3_000) { runCatching { g.audible.search(Matcher.tidy(b.name + " " + b.author), 20) }.getOrNull() }.orEmpty()
                b = Listing.book(c, near + more)
            }
            open(b, c)
        }
    }

    /** Words of the listener's own, for this book: whatever turns up can be picked. */
    val typed = MutableStateFlow<Look?>(null)
    private var typing: Job? = null
    fun lookFor(text: String) { typing?.cancel(); if (text.isBlank()) { typed.value = null; return }; typed.value = Look(waiting = listOf("your sources")); typing = viewModelScope.launch { g.finder.look(text).collect { typed.value = it } } }

    fun findCopies(b: Book, again: Boolean = false) {
        if (!again && Graph.shelf.get(b.id)?.tracks?.isNotEmpty() == true) return
        finding?.cancel()
        page.value = page.value?.copy(finding = true)
        if (again) g.finder.forget()
        finding = viewModelScope.launch {
            // Each answer shows as it comes in; the slowest place holds nothing up.
            try { g.finder.watch(b).collect { f -> if (page.value?.book?.id == b.id) page.value = page.value?.copy(found = f) } }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { if (page.value?.book?.id == b.id) page.value = page.value?.copy(found = Found(emptyList(), listOf(e.message ?: "Couldn't look."))) }
            if (page.value?.book?.id == b.id) page.value = page.value?.copy(finding = false)
        }
    }

    /** Plays the copy already found, so pressing play doesn't search twice. */
    fun play(b: Book, copy: Copy? = null) {
        val p = page.value?.takeIf { it.book.id == b.id }; val s = g.shelf.get(b.id)
        val best = copy ?: p?.chosen?.takeIf { it.key != s?.copyKey } ?: p?.found?.best?.takeIf { s?.tracks.isNullOrEmpty() && (it.ready == true || !p.finding) }
        g.deck.play(b, copy = best)
    }

    fun want(b: Book) { val s = g.shelf.orNew(b); g.shelf.save(s.copy(wanted = !s.wanted)) }

    fun download(b: Book) = viewModelScope.launch {
        if (g.shelf.get(b.id) == null) g.shelf.save(g.shelf.orNew(b))
        g.downloads.start(b.id)
    }

    // ------------------------------------------------------------------------------------------ picked for you

    /** [wish]: what was asked for, or null for the ones on the home screen. */
    data class Picks(val list: List<Taste.Picked> = emptyList(), val busy: Boolean = false, val problem: String? = null, val wish: String? = null, val made: Long = 0)
    val picks = MutableStateFlow(Picks()); val wished = MutableStateFlow(Picks())
    /** The "what are you in the mood for" page is open. */
    val wishing = MutableStateFlow(false)
    private var picking: Job? = null; private var wishJob: Job? = null
    private val picksFile get() = java.io.File(Graph.app.filesDir, "picks.json")

    private fun loadPicks() = runCatching { org.json.JSONObject(picksFile.readText()).let { o -> picks.value = Picks(o.getJSONArray("l").let { a -> (0 until a.length()).map { Taste.Picked.from(a.getJSONObject(it)) } }, made = o.optLong("t")) } }
    /** Fresh ones each week, or once there's something new to go on. */
    fun refreshPicks(force: Boolean = false) {
        if (g.settings.ai == null) return
        if (picks.value.list.isEmpty() && !force) loadPicks()
        val p = picks.value; val shelf = g.shelf.all().filter { it.started || it.finished }
        if (shelf.isEmpty() && g.settings.tastes().isEmpty() || picking?.isActive == true) return
        val news = shelf.any { it.finished && it.played > p.made }
        if (!force && p.list.isNotEmpty() && !news && System.currentTimeMillis() - p.made < 7 * 86_400_000L) return
        picking = viewModelScope.launch {
            suggest(null, p.list.map { "${it.book.name} by ${it.book.author}" }) { picks.value = if (it.list.isEmpty() && it.busy) p.copy(busy = true) else it }
            val r = picks.value; if (r.problem == null && r.list.isNotEmpty()) runCatching { picksFile.writeText(org.json.JSONObject().put("t", r.made).put("l", org.json.JSONArray(r.list.map { it.json() })).toString()) }
            else if (r.list.isEmpty()) picks.value = p.copy(problem = r.problem)
        }
    }
    fun wish(text: String) { val t = text.trim(); if (t.isEmpty()) return; wishJob?.cancel(); wishJob = viewModelScope.launch { suggest(t, emptyList()) { wished.value = it } } }

    /** Asks the assistant and looks every answer up as it arrives. Anything the shop doesn't have is dropped, so nothing made-up is shown. */
    private suspend fun suggest(wish: String?, before: List<String>, show: (Picks) -> Unit) = kotlinx.coroutines.coroutineScope {
        show(Picks(busy = true, wish = wish))
        fun n(s: Shelved) = "${s.book.name} by ${s.book.authors.firstOrNull().orEmpty()}"
        val all = g.shelf.all(); val t = g.settings.tastes(); val old = System.currentTimeMillis() - 30 * 86_400_000L
        fun said(v: String) = t.values.filter { it.first == v }.map { it.second }
        val rated = t.filterValues { it.first != "skip" }.keys; val begun = all.filter { it.started && !it.finished && it.book.id !in rated }
        val drama = all.filter { it.started || it.finished }.let { l -> l.isNotEmpty() && l.count { it.book.edition.dramatised } * 3 >= l.size }
        val ask = Taste.prompt(said("loved"), said("fine") + all.filter { it.finished && it.book.id !in rated }.map(::n), said("no"), begun.filter { it.played >= old }.map(::n), begun.filter { it.played < old && it.fraction < 0.6 }.map(::n), g.shelf.wanted().map(::n), said("skip") + before, drama, wish)
        val got = arrayOfNulls<Taste.Picked>(40); val seen = HashSet<String>(); val jobs = ArrayList<Job>(); val gate = kotlinx.coroutines.sync.Semaphore(4); val lock = Any(); var answered = 0
        val have = all.map { it.book.workKey }.toSet() + t.values.map { it.second }.toSet()
        val wantsDrama = drama || wish != null && Edition.of(wish).dramatised
        fun now() = synchronized(lock) { got.filterNotNull().distinctBy { it.book.workKey } }
        fun take(text: String) = Taste.parse(text).forEachIndexed { i, x -> if (i < got.size && seen.add(x.title.lowercase())) { answered++; jobs += launch(Dispatchers.Default) { gate.acquire(); try {
            val r = runCatching { Taste.check(x, g.audible, wantsDrama) }.getOrNull()
            if (r != null && r.book.workKey !in have) { synchronized(lock) { got[i] = r }; show(Picks(now(), true, wish = wish)) }
        } finally { gate.release() } } } }
        try {
            var upTo = 0
            val r = Assistant().talk(g.settings.ai!!, Taste.SYSTEM, null, listOf(Assistant.Turn(true, ask)), "medium") { s -> val e = s.lastIndexOf('\n'); if (e > upTo) { upTo = e; viewModelScope.launch { take(s.take(e)) } } }
            take(r); while (jobs.any { it.isActive }) jobs.toList().forEach { it.join() }
            val l = now(); show(Picks(l, false, if (l.isEmpty()) (if (answered > 0) "None of its suggestions could be found in the shop. Try other words." else "The answer couldn't be read. Try again.") else null, wish, System.currentTimeMillis()))
        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { show(Picks(now(), false, e.message ?: "The AI service didn't answer.", wish)) }
    }
    fun rate(b: Book, v: String?) { g.settings.setTaste(b, v); g.shelf.changes.value++ }
    fun notForMe(b: Book) { g.settings.setTaste(b, "skip"); picks.value = picks.value.copy(list = picks.value.list.filter { it.book.id != b.id }); wished.value = wished.value.copy(list = wished.value.list.filter { it.book.id != b.id }); val r = picks.value; runCatching { picksFile.writeText(org.json.JSONObject().put("t", r.made).put("l", org.json.JSONArray(r.list.map { it.json() })).toString()) } }

    // ------------------------------------------------------------------------------------------ links from outside

    fun arrived(text: String) {
        val magnet = Regex("magnet:\\?[^\\s\"<>]+").find(text)?.value
        if (magnet == null) {
            val link = Regex("(?:stremio|https?)://\\S+manifest\\.json").find(text)?.value
            if (link != null) viewModelScope.launch { toast.value = addAddon(link) ?: "Addon added" } else if (text.isNotBlank()) text.lines().first().take(80).let { put.value = put.value.first + 1 to it; find(it, true) }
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
    suspend fun addAddon(link: String): String? { return runCatching { BookAddon(link).load().link }.fold({ u -> g.settings.addons = (g.settings.addons + u).distinct(); testAddon(u); null }, { it.message ?: "That addon didn't answer." }) }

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

    // Last, so that everything above exists before any of it starts.
    init { load(); if (g.settings.torboxKey.isNotBlank()) checkKey() }
}
