package com.zapline.books

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.Locale

/** The question sheet: what was just heard, whose names were in it, and what's known about the one picked. */
data class Asked(
    val book: Shelved,
    val atMs: Long,
    val working: String? = null,
    val passage: Memory.Passage? = null,
    val name: String? = null,
    val known: Known? = null,
    /** Worked out for [known]: when the first mention was said. */
    val firstAt: Long? = null,
    val answer: String? = null,
    val answering: Boolean = false,
    val wiki: WikiPage? = null,
    val wikiState: String? = null,
    val problem: String? = null,
    /** Every person met so far, for looking someone up by hand. */
    val everyone: List<Pair<String, Int>> = emptyList(),
    /** With an assistant: the scene, filling in while it's written, and the questions asked after it. */
    val scene: Guide.Scene? = null,
    val thinking: Boolean = false,
    val catchUp: Boolean = false,
    val talk: List<Reply> = emptyList(),
    /** [answer] tells the whole story. */
    val spoiled: Boolean = false,
)
data class Reply(val q: String, val a: String = "", val busy: Boolean = true)

/** "Who's that?": hears the last stretch, finds the names in it, and says who they are without spoiling anything. */
class WhosThat(private val ctx: Context) {
    private val scope get() = Graph.deck.scope
    private val dir = File(ctx.filesDir, "memory").apply { mkdirs() }
    private val texts = File(ctx.filesDir, "texts").apply { mkdirs() }
    private val wiki = Wiki(); private val ai = Assistant()
    val asked = MutableStateFlow<Asked?>(null)
    private var job: Job? = null
    private var loaded: Pair<String, Memory>? = null

    // ------------------------------------------------------------------------------------------ what's known about a book

    /** The memory of [id], read from disk the first time. */
    suspend fun memory(id: String): Memory? = gate.withLock { read(id) }
    /** One reader at a time: text arriving while a book is being opened must not be missed. */
    private val gate = kotlinx.coroutines.sync.Mutex()
    private suspend fun read(id: String): Memory? = withContext(Dispatchers.IO) {
        loaded?.takeIf { it.first == id }?.let { return@withContext it.second }
        val s = Graph.shelf.get(id) ?: return@withContext null
        // The blurb spells the main characters' names properly.
        val m = Memory(Names.find(s.book.summary.orEmpty()).map { it.name }.distinct().filter { n -> s.book.authors.none { it.contains(n) } })
        runCatching { File(dir, safeName(id) + ".json").takeIf { it.exists() }?.let { m.load(JSONObject(it.readText())) } }
        s.textFile?.let { f -> runCatching { m.setText(BookText.parse(f, File(texts, f).readBytes())) } }
        sync(m, s); loaded = id to m; m
    }
    private fun sync(m: Memory, s: Shelved) { m.totalMs = s.durationMs; m.audioChapters = s.chapters.map { it.title to it.startMs } }
    private fun keep(id: String, m: Memory) { try { File(dir, safeName(id) + ".json").writeText(m.json().toString()) } catch (_: Exception) {} }

    fun open(id: String) { scope.launch { memory(id); Graph.shelf.get(id)?.let { roster(it.book) } } }

    // ------------------------------------------------------------------------------------------ the series' wiki, for the assistant

    private val rosters = java.util.concurrent.ConcurrentHashMap<String, Wiki.Roster>()
    private val asking = kotlinx.coroutines.sync.Mutex()
    private fun about(b: Book) = safeName(b.mainSeries?.name ?: b.workKey) + "-" + safeName(b.workKey)

    /** Everyone in the series, properly spelled. Fetched once a month; null when it has no wiki. */
    suspend fun roster(b: Book): Wiki.Roster? = asking.withLock {
        if (Graph.settings.ai == null || !Graph.settings.aiKnows) return@withLock null
        val k = about(b); rosters[k]?.let { return@withLock it }
        withContext(Dispatchers.IO) {
            val f = File(dir, "wiki-$k.json"); val site = Graph.shelf.get(b.id)?.wiki
            val old = runCatching { JSONObject(f.readText()) }.getOrNull()?.takeIf { it.optString("asked") == site.orEmpty() && System.currentTimeMillis() - it.optLong("made") < (if (it.has("api")) 30 else 3) * 86_400_000L }
            if (old != null) return@withContext if (old.has("api")) Wiki.Roster.from(old).also { rosters[k] = it } else null
            val r = try { wiki.roster(b, site) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { return@withContext null }
            runCatching { f.writeText((r?.json() ?: JSONObject().put("made", System.currentTimeMillis())).put("asked", site.orEmpty()).toString()) }
            r?.also { rosters[k] = it }
        }
    }
    private val pages = java.util.concurrent.ConcurrentHashMap<String, String>()
    private suspend fun page(r: Wiki.Roster, title: String, most: Int = 6_000): String? = pages["${r.site}/$title"]?.take(most) ?: wiki.words(r, title, 6_000)?.also { pages["${r.site}/$title"] = it }?.take(most)
    private suspend fun plot(r: Wiki.Roster, b: Book): String? = page(r, b.name.substringBefore(":").trim())?.takeIf { it.length > 300 }

    /** Uses the book's text when the download came with it, or when it's a classic whose text is free. */
    fun adoptText(s: Shelved, t: Track?) {
        if (s.textFile != null) return
        scope.launch {
            val b = try {
                if (t != null) Web.bytes(withContext(Dispatchers.IO) { Graph.links.get(t) })
                else (s.book.textUrl ?: (if (s.book.archive != null) Graph.librivox.textFor(s.book.title) else null))?.let { Web.bytes(it) }
            } catch (_: Exception) { null } ?: return@launch
            saveText(s.book.id, if (t != null) "epub" else "txt", b)
        }
    }

    /** Checks and keeps a book's text. Returns what's wrong with it, or null when it's fine. */
    suspend fun saveText(id: String, ext: String, bytes: ByteArray): String? = withContext(Dispatchers.IO) {
        val name = safeName(id) + "." + ext
        val t = try { BookText.parse(name, bytes) } catch (e: Exception) { return@withContext e.message ?: "Couldn't read this file." }
        if (t.wordCount < 1_000) return@withContext "There's hardly any text in this file."
        gate.withLock {
            File(texts, name).writeBytes(bytes)
            Graph.shelf.update(id) { it.copy(textFile = name) }
            loaded?.takeIf { it.first == id }?.second?.setText(t)
        }
        withContext(Dispatchers.Main) { Graph.deck.refresh() }
        null
    }
    fun dropText(id: String) { Graph.shelf.get(id)?.textFile?.let { File(texts, it).delete() }; Graph.shelf.update(id) { it.copy(textFile = null) }; loaded?.takeIf { it.first == id }?.second?.setText(null); Graph.deck.refresh() }

    // ------------------------------------------------------------------------------------------ asking

    private var paused = false

    /** [catchUp]: the story so far instead of the scene. [of]: a book that isn't on the deck. [question]: go straight to that. */
    fun ask(catchUp: Boolean = false, of: Shelved? = null, question: String? = null) {
        val n = Graph.deck.now.value; val s = of ?: n.book ?: return
        val here = n.book?.book?.id == s.book.id; val at = if (here) n.posMs else s.positionMs
        job?.cancel()
        paused = here && n.playing && Graph.settings.pauseToAsk
        if (paused) Graph.deck.pause()
        session = null
        asked.value = Asked(s, at, working = if (Graph.ear.ready) "Listening back…" else "Finding your place…", catchUp = catchUp)
        job = scope.launch { if (Graph.settings.ai != null) guide(s, at, 60_000, catchUp, question) else listen(s, at, 40_000) }
    }

    /** What the assistant has been told and asked since the sheet was opened. */
    private class Session(val context: String, val roster: Wiki.Roster?, val turns: ArrayList<Assistant.Turn> = ArrayList())
    private var session: Session? = null

    /** Hears what hasn't been heard yet of the last [back] milliseconds, and gathers everything the assistant should know. */
    private suspend fun prepare(s: Shelved, at: Long, back: Long): Pair<Session, Memory.Passage?> {
        val m = memory(s.book.id) ?: throw java.io.IOException("This book isn't on your shelf any more."); sync(m, s)
        val knows = Graph.settings.aiKnows; val setup = Graph.settings.ai!!
        val r = scope.async { runCatching { roster(s.book) }.getOrNull() }
        var p: Memory.Passage? = null
        if (Graph.ear.ready) try {
            var from = (at - back).coerceAtLeast(0)
            while (from < at - 24_000 && m.hasHeard(from) && m.hasHeard(from + 12_000)) from += 12_000
            val h = withContext(Dispatchers.Default) { Graph.ear.hear(s, from, (at + 1_500).coerceAtMost(s.durationMs.coerceAtLeast(at + 1))) }
            p = withContext(Dispatchers.Default) { m.passage(h) }.takeIf { it.text.isNotBlank() }
            keep(s.book.id, m)
        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Throwable) { asked.update { it?.copy(problem = "Couldn't listen back (${e.message ?: e.javaClass.simpleName}), so this goes by your place in the book.") } }
        val ros = kotlinx.coroutines.withTimeoutOrNull(5_000) { r.await() }
        // Misheard names are put right here, so the words on screen and the questions use the real ones.
        val meant = if (ros == null || p == null) emptyList() else withContext(Dispatchers.Default) { p!!.names.map { it.first }.distinct().take(14).mapNotNull { n -> ros.meant(n).firstOrNull()?.let { n to it } } }
        if (p != null && !p.exact && meant.isNotEmpty()) p = p.copy(names = p.names.map { (n, x) -> (meant.firstOrNull { it.first == n }?.second ?: n) to x })
        val notes = if (ros == null) Guide.Notes() else kotlinx.coroutines.withTimeoutOrNull(4_000) {
            val plot = scope.async { plot(ros, s.book) }; val who = meant.map { it.second }.distinct().take(4).map { n -> scope.async { page(ros, n, 1_300)?.let { n to it } } }
            Guide.Notes(ros.here.ifEmpty { ros.all }, plot.await(), who.awaitAll().filterNotNull(), meant.filter { (h, x) -> !x.contains(h, true) })
        } ?: Guide.Notes(ros.here.ifEmpty { ros.all }, meant = meant)
        val st = withContext(Dispatchers.Default) { m.story(at, p?.upTo ?: -1) }
        val i = s.chapterIndex(at); val done = Graph.shelf.finished().map { it.book.name }.filter { it != s.book.name }
        val place = Place(s.book, at, s.durationMs, s.chapters.getOrNull(i)?.title, i + 1, s.chapters.size, done)
        val c = withContext(Dispatchers.Default) { Guide.context(place, st, Guide.budget(setup.model, knows), notes = notes) }
        return Session(c, ros) to p
    }

    private suspend fun guide(s: Shelved, at: Long, back: Long, catchUp: Boolean, question: String? = null) {
        try {
            val (x, p) = prepare(s, at, back); session = x
            asked.update { it?.copy(working = null, passage = p, thinking = question == null, scene = if (question == null) Guide.Scene() else null) }
            scope.launch { val m = memory(s.book.id) ?: return@launch; val l = people(m, at, p?.upTo ?: -1); asked.update { it?.copy(everyone = l) } }
            if (question != null) { reply(question); return }
            val q = if (catchUp) Guide.CATCH_UP else Guide.SCENE
            val a = ai.talk(Graph.settings.ai!!, Guide.system(Graph.settings.aiKnows), x.context, listOf(Assistant.Turn(true, q))) { t -> asked.update { it?.copy(scene = if (catchUp) Guide.Scene(t) else Guide.parse(t)) } }
            x.turns += Assistant.Turn(true, q); x.turns += Assistant.Turn(false, a)
            asked.update { it?.copy(thinking = false, scene = if (catchUp) Guide.Scene(a) else Guide.parse(a)) }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Throwable) {
            // No answer from the assistant: what the app knows by itself is still there.
            val m = memory(s.book.id); val l = m?.let { people(it, at) }.orEmpty()
            asked.update { it?.copy(working = null, thinking = false, scene = it.scene?.takeIf { x -> !x.empty }, problem = e.message ?: "The AI service didn't answer.", everyone = l) }
        }
    }

    /** Pages about whoever a question names, however they're spelled in it. */
    private suspend fun named(r: Wiki.Roster?, q: String, most: Int = 3_000): List<Pair<String, String>> {
        if (r == null) return emptyList()
        val l = withContext(Dispatchers.Default) { Regex("[\\p{L}'’-]{4,}").findAll(q).map { it.value }.filter { w -> w[0].isUpperCase() || w.lowercase() !in plain }.distinct().take(8).mapNotNull { r.meant(it).firstOrNull() }.distinct().take(2).toList() }
        return l.mapNotNull { n -> page(r, n, most)?.let { n to it } }
    }
    private val plain = "what when where which who's whos that this with have does they them their there then than from about just happened happening why would could should will were been being into some someone something mean means matter matters explain tell more between know known before after again still book chapter character people story scene part name said says going want wants talking speaking important called planet ship house family friend enemy brother sister father mother killed dead alive other side".split(' ').toSet()

    /** Something typed or tapped under the answer. */
    fun reply(question: String) {
        val q = question.trim(); if (q.isEmpty()) return
        asked.update { it?.copy(talk = it.talk + Reply(q)) }
        job = scope.launch {
            fun set(f: (Reply) -> Reply) = asked.update { a -> a?.copy(talk = a.talk.dropLast(1) + f(a.talk.last())) }
            try {
                val a = asked.value ?: return@launch; val x = session ?: prepare(a.book, a.atMs, 30_000).first.also { session = it }
                val full = Guide.with(q + (a.name?.let { n -> "\n(They were just looking at $n.)" } ?: "") + "\nAnswer in one to five short sentences.", named(x.roster, q))
                val r = ai.talk(Graph.settings.ai!!, Guide.system(Graph.settings.aiKnows), x.context, x.turns + Assistant.Turn(true, full)) { t -> set { it.copy(a = t) } }
                x.turns += Assistant.Turn(true, full); x.turns += Assistant.Turn(false, r); set { it.copy(a = r, busy = false) }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Throwable) { set { it.copy(a = e.message ?: "The AI service didn't answer.", busy = false) } }
        }
    }

    /** Back from one person to the scene. */
    fun scene() = asked.update { it?.copy(name = null, known = null, answer = null, wiki = null, wikiState = null, answering = false, spoiled = false) }

    /** The cast list on its own: everyone met so far in [s]. */
    fun openCast(s: Shelved, name: String? = null) {
        job?.cancel(); paused = false
        val at = Graph.deck.now.value.takeIf { it.book?.book?.id == s.book.id }?.posMs ?: s.positionMs
        asked.value = Asked(s, at, working = "Gathering everyone you've met…")
        job = scope.launch { val m = memory(s.book.id) ?: return@launch; sync(m, s); val l = people(m, at); asked.value = asked.value?.copy(working = null, everyone = l); if (name != null) pick(name) }
    }

    /** Goes further back when the name was said earlier. */
    fun further() { val a = asked.value ?: return; job?.cancel(); asked.value = a.copy(working = "Listening further back…", name = null, known = null, talk = emptyList(), problem = null); job = scope.launch { if (Graph.settings.ai != null) guide(a.book, a.atMs, 200_000, a.catchUp) else listen(a.book, a.atMs, 150_000) } }

    private suspend fun listen(s: Shelved, at: Long, back: Long) {
        val m = memory(s.book.id) ?: return
        sync(m, s)
        if (!Graph.ear.ready) {
            // No recogniser yet: with the text, the place can still be judged from the clock.
            asked.value = asked.value?.copy(working = null, everyone = people(m, at)); return
        }
        try {
            val h = withContext(Dispatchers.Default) { Graph.ear.hear(s, (at - back).coerceAtLeast(0), (at + 1_500).coerceAtMost(s.durationMs.coerceAtLeast(at + 1))) }
            val p = withContext(Dispatchers.Default) { m.passage(h) }
            keep(s.book.id, m)
            asked.value = asked.value?.copy(working = null, passage = p, problem = if (h.text.isBlank()) "Couldn't make out any words there." else null)
            val first = withContext(Dispatchers.Default) { m.likeliest(p, m.story(at, p.upTo)) }
            if (first != null) pick(first) else asked.value = asked.value?.copy(everyone = people(m, at))
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Throwable) { asked.value = asked.value?.copy(working = null, problem = "Couldn't listen back: ${e.message ?: e.javaClass.simpleName}", everyone = people(m, at)) }
        if (asked.value?.everyone.isNullOrEmpty()) asked.value = asked.value?.copy(everyone = people(m, at, asked.value?.passage?.upTo ?: -1))
    }

    private suspend fun people(m: Memory, at: Long, upTo: Int = -1) = withContext(Dispatchers.Default) { m.story(at, upTo).let { st -> st.cast.metBy(st.upTo, if (st.fromBook) 2 else 1).map { it.first.name to it.second } } }

    fun pick(name: String) {
        val a = asked.value ?: return
        asked.value = a.copy(name = name, known = null, firstAt = null, answer = null, wiki = null, wikiState = null, answering = Graph.settings.ai != null, spoiled = false)
        scope.launch {
            val m = memory(a.book.book.id) ?: return@launch
            val (st, k) = withContext(Dispatchers.Default) { m.story(a.atMs, a.passage?.upTo ?: -1).let { it to it.known(name) } }
            if (asked.value?.name != name) return@launch
            // The wiki's spelling is right; a recogniser's isn't.
            val shown = if (k == null || session?.roster != null && !st.fromBook) name else k.name
            val l = people(m, a.atMs, a.passage?.upTo ?: -1); asked.update { it?.copy(known = k, name = shown, firstAt = k?.let { x -> st.timeOf(x.first) }, everyone = l) }
            if (Graph.settings.ai != null) explain(shown)
        }
    }

    private suspend fun explain(name: String, spoil: Boolean = false) {
        val a = asked.value ?: return
        fun set(f: (Asked) -> Asked) = asked.update { if (it?.name == name) f(it) else it }
        set { it.copy(answering = true, answer = null, spoiled = spoil) }
        try {
            val x = session ?: prepare(a.book, a.atMs, 30_000).first.also { session = it }
            val real = x.roster?.let { r -> withContext(Dispatchers.Default) { r.meant(name).firstOrNull() } }
            val notes = real?.let { page(x.roster!!, it, if (spoil) 6_000 else 3_500)?.let { t -> listOf(it to t) } }.orEmpty()
            val q = Guide.with(if (spoil) Guide.about(name).substringBefore('?') + "?\n" + Guide.EVERYTHING else Guide.about(name), notes)
            val r = ai.talk(Graph.settings.ai!!, Guide.system(Graph.settings.aiKnows, spoil), x.context, (if (spoil) emptyList() else x.turns.toList()) + Assistant.Turn(true, q)) { t -> set { it.copy(answer = t) } }
            if (!spoil) { x.turns += Assistant.Turn(true, q); x.turns += Assistant.Turn(false, r) }
            set { it.copy(answering = false, answer = r) }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Throwable) { set { it.copy(answering = false, answer = e.message ?: "The AI service didn't answer.") } }
    }
    /** Spoilers and all, because they asked. */
    fun everything() { val n = asked.value?.name ?: return; scope.launch { explain(n, true) } }

    /** The fan wiki or Wikipedia: only when pressed, because it knows the ending. */
    fun lookUp() {
        val a = asked.value ?: return; val n = a.name ?: return
        asked.value = a.copy(wikiState = "Looking…")
        scope.launch {
            val p = runCatching { wiki.find(n, a.book.book, Graph.shelf.get(a.book.book.id)?.wiki) }.getOrNull()
            if (asked.value?.name == n) asked.value = asked.value?.copy(wiki = p, wikiState = if (p == null) "No page found for $n." else null)
        }
    }

    fun close() { job?.cancel(); asked.value = null; if (paused) { paused = false; Graph.deck.resume() } }

    /** Plays the moment a quote was said. The first guess comes from the text; listening there makes it exact. */
    fun playQuote(q: Quote, sayingSo: (String) -> Unit = {}) {
        val a = asked.value; val s = a?.book ?: Graph.deck.now.value.book ?: return
        scope.launch {
            val m = memory(s.book.id) ?: return@launch
            val st = withContext(Dispatchers.Default) { m.story(a?.atMs ?: Graph.deck.now.value.posMs, a?.passage?.upTo ?: -1) }
            var t = st.timeOf(q) ?: return@launch
            if (st.fromBook && Graph.ear.ready) {
                sayingSo("Finding the moment…")
                val word = m.text!!.wordAt(q.at)
                repeat(3) {
                    if (m.hasHeard(t)) return@repeat
                    val h = runCatching { Graph.ear.hear(s, (t - 10_000).coerceAtLeast(0), t + 16_000) }.getOrNull() ?: return@repeat
                    withContext(Dispatchers.Default) { m.add(h) }
                    m.timeOf(word)?.let { t = it }
                }
                keep(s.book.id, m)
            }
            job?.cancel(); paused = false; asked.value = null
            Graph.deck.mark("Where I was", at = Graph.deck.now.value.posMs)
            Graph.deck.seekTo((t - 4_000).coerceAtLeast(0)); Graph.deck.resume()
        }
    }

    // ------------------------------------------------------------------------------------------ following along

    private var following: Job? = null
    /** Start of the next stretch to hear, and where the book was a moment ago (to notice jumps). */
    private var due = -1L
    private var lastPos = -1L
    private var restJob: Job? = null

    /** While a book plays: hears each half minute once it's gone by, so the cast list builds itself. */
    fun follow(n: Now) {
        val s = n.book ?: return
        if (!n.playing || !Graph.ear.ready || following?.isActive == true) return
        val on = when (Graph.settings.follow) { 2 -> true; 1 -> charging(); else -> false }
        if (!on) { rest(); return }
        // With the book's text only a check every few minutes is needed; without it, everything.
        val m = loaded?.takeIf { it.first == s.book.id }?.second ?: return
        if (due < 0 || kotlin.math.abs(n.posMs - lastPos) > 8_000 || n.posMs > due + 90_000) due = n.posMs
        lastPos = n.posMs
        if (n.posMs < due + 29_000) return
        val from = due; due = from + if (m.text != null) 240_000L else 28_000L
        if (m.hasHeard(from + 14_000)) return
        following = scope.launch(Dispatchers.Default) {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            runCatching { sync(m, s); m.add(Graph.ear.hear(s, from, from + 28_000)); keep(s.book.id, m) }
        }
    }
    private fun rest() { if (restJob?.isActive != true) restJob = scope.launch(Dispatchers.Default) { kotlinx.coroutines.delay(100_000); Graph.ear.rest() } }
    private fun charging() = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)?.let { it != 0 } == true

    /** Bookmarks this moment with the words that were being said. */
    fun quoteMark() {
        val n = Graph.deck.now.value; val s = n.book ?: return
        val mark = Graph.deck.mark() ?: return
        if (!Graph.ear.ready) return
        scope.launch {
            val h = runCatching { Graph.ear.hear(s, (n.posMs - 14_000).coerceAtLeast(0), n.posMs + 1_000) }.getOrNull() ?: return@launch
            val m = memory(s.book.id)
            // The book's own words are better than what the recogniser thought it heard.
            val q = m?.text?.let { b -> b.locate(h.text, m.wordAt(n.posMs))?.let { x -> b.passage(x.fromWord, x.toWord).let { r -> b.text.substring(r.first, r.last + 1) } } } ?: h.text
            Graph.shelf.update(s.book.id) { it.copy(bookmarks = it.bookmarks.map { b -> if (b == mark) b.copy(quote = q.replace(Regex("\\s+"), " ").trim().takeLast(400)) else b }) }
            Graph.deck.refresh()
        }
    }

    // ------------------------------------------------------------------------------------------ recap and questions

    val said = MutableStateFlow<Pair<String, String?>?>(null)

    /** Without an assistant: simply the last words read. */
    fun recap() {
        val n = Graph.deck.now.value; val s = n.book ?: return
        val title = "Just before this"
        said.value = title to null
        scope.launch {
            val m = memory(s.book.id) ?: return@launch
            val r = runCatching {
                if (m.text == null && Graph.ear.ready && !m.hasHeard(n.posMs - 20_000)) m.add(Graph.ear.hear(s, (n.posMs - 112_000).coerceAtLeast(0), n.posMs))
                val st = withContext(Dispatchers.Default) { m.story(n.posMs) }
                if (st.upTo < 100) "Nothing has been heard yet. Play a little first."
                else st.text.substring((st.upTo - 1_400).coerceAtLeast(0), st.upTo).let { t -> t.substringAfter(". ", t).trim() }
            }
            said.value = title to (r.getOrNull() ?: r.exceptionOrNull()?.message ?: "That didn't work.")
        }
    }

    // ------------------------------------------------------------------------------------------ out loud, for the car

    private var tts: TextToSpeech? = null

    /** Hands-free: pauses, says who was just mentioned, and carries on. */
    fun aloud() {
        val n = Graph.deck.now.value; val s = n.book ?: return
        val was = n.playing
        scope.launch {
            Graph.deck.pause()
            val words = try {
                if (Graph.settings.ai != null) prepare(s, n.posMs, 45_000).let { (x, _) -> ai.talk(Graph.settings.ai!!, Guide.system(Graph.settings.aiKnows), x.context, listOf(Assistant.Turn(true, Guide.SPOKEN))) }
                else if (!Graph.ear.ready) "To answer that, open Zapline Books on your phone and download the listening model first."
                else {
                    val m = memory(s.book.id)!!; sync(m, s)
                    val p = withContext(Dispatchers.Default) { m.passage(Graph.ear.hear(s, (n.posMs - 35_000).coerceAtLeast(0), n.posMs)) }
                    keep(s.book.id, m)
                    val st = withContext(Dispatchers.Default) { m.story(n.posMs, p.upTo) }
                    val k = m.likeliest(p, st)?.let(st::known) ?: p.names.firstNotNullOfOrNull { st.known(it.first) }
                    when {
                        k == null -> "I didn't catch a name just then."
                        else -> spoken(k)
                    }
                }
            } catch (_: Throwable) { "Sorry, I couldn't listen back just then." }
            speak(words)
            if (was) Graph.deck.resume()
        }
    }

    fun spoken(k: Known): String {
        val new = k.timesNamed <= 1
        val a = StringBuilder(k.name).append(". ")
        a.append(if (new) "This is the first time they've been named." else "First mentioned" + (k.first.chapter?.let { " in $it" } ?: "") + ": " + k.first.text.trimEnd('.', '…', ',') + ".")
        k.facts.firstOrNull()?.let { a.append(" Then: ").append(it.text.trimEnd('.', '…', ',')).append(".") }
        if (k.with.isNotEmpty()) a.append(" Often with ").append(k.with.take(2).joinToString(" and ")).append(".")
        return a.toString()
    }

    private suspend fun speak(t: String) {
        val done = CompletableDeferred<Unit>()
        val ready = CompletableDeferred<Boolean>()
        val e = tts?.also { ready.complete(true) } ?: TextToSpeech(ctx) { ready.complete(it == TextToSpeech.SUCCESS) }.also { tts = it }
        if (kotlinx.coroutines.withTimeoutOrNull(5_000) { ready.await() } != true) { tts = null; return }
        e.language = Locale.UK
        e.setOnUtteranceProgressListener(object : UtteranceProgressListener() { override fun onStart(id: String?) {}; override fun onDone(id: String?) { done.complete(Unit) }; @Deprecated("") override fun onError(id: String?) { done.complete(Unit) } })
        e.speak(t, TextToSpeech.QUEUE_FLUSH, null, "who")
        kotlinx.coroutines.withTimeoutOrNull(45_000) { done.await() }
    }
}
