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
import kotlinx.coroutines.flow.MutableStateFlow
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
)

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

    fun open(id: String) { scope.launch { memory(id) } }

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

    fun ask() {
        val n = Graph.deck.now.value; val s = n.book ?: return
        job?.cancel()
        paused = n.playing && Graph.settings.pauseToAsk
        if (paused) Graph.deck.pause()
        asked.value = Asked(s, n.posMs, working = "Listening back…")
        job = scope.launch { listen(s, n.posMs, 40_000) }
    }

    /** The cast list on its own: everyone met so far in [s]. */
    fun openCast(s: Shelved, name: String? = null) {
        job?.cancel(); paused = false
        val at = Graph.deck.now.value.takeIf { it.book?.book?.id == s.book.id }?.posMs ?: s.positionMs
        asked.value = Asked(s, at, working = "Gathering everyone you've met…")
        job = scope.launch { val m = memory(s.book.id) ?: return@launch; sync(m, s); val l = people(m, at); asked.value = asked.value?.copy(working = null, everyone = l); if (name != null) pick(name) }
    }

    /** Goes further back when the name was said earlier. */
    fun further() { val a = asked.value ?: return; job?.cancel(); asked.value = a.copy(working = "Listening further back…", name = null, known = null); job = scope.launch { listen(a.book, a.atMs, 150_000) } }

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
        asked.value = a.copy(name = name, known = null, firstAt = null, answer = null, wiki = null, wikiState = null, answering = false)
        scope.launch {
            val m = memory(a.book.book.id) ?: return@launch
            val (st, k) = withContext(Dispatchers.Default) { m.story(a.atMs, a.passage?.upTo ?: -1).let { it to it.known(name) } }
            if (asked.value?.name != name) return@launch
            asked.value = asked.value?.copy(known = k, name = k?.name ?: name, firstAt = k?.let { st.timeOf(it.first) }, everyone = people(m, a.atMs, a.passage?.upTo ?: -1))
            if (k != null && Graph.settings.ai != null) explain(k, st)
        }
    }

    private suspend fun explain(k: Known, st: Memory.Story, question: String? = null) {
        val set = Graph.settings.ai ?: return; val b = asked.value?.book?.book ?: return
        asked.value = asked.value?.copy(answering = true)
        val r = runCatching { ai.ask(set, Assistant.RULES, Assistant.aboutPrompt(b, k, st, question)) }
        if (asked.value?.name == k.name) asked.value = asked.value?.copy(answering = false, answer = r.getOrElse { it.message })
    }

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

    /** "What's just happened?" in a few sentences (needs an AI key), or simply the last words read. */
    fun recap(question: String? = null) {
        val n = Graph.deck.now.value; val s = n.book ?: return
        val title = question ?: "The story so far"
        said.value = title to null
        scope.launch {
            val m = memory(s.book.id) ?: return@launch
            val set = Graph.settings.ai
            val r = runCatching {
                if (m.text == null && Graph.ear.ready && !m.hasHeard(n.posMs - 20_000)) m.add(Graph.ear.hear(s, (n.posMs - 112_000).coerceAtLeast(0), n.posMs))
                val st = withContext(Dispatchers.Default) { m.story(n.posMs) }
                if (st.upTo < 100) "Nothing has been heard yet. Play a little first."
                else if (set != null) ai.ask(set, Assistant.RULES, if (question == null) Assistant.recapPrompt(s.book, st) else Assistant.questionPrompt(s.book, st, question), 700)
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
                if (!Graph.ear.ready) "To answer that, open Zapline Books on your phone and download the listening model first."
                else {
                    val m = memory(s.book.id)!!; sync(m, s)
                    val p = withContext(Dispatchers.Default) { m.passage(Graph.ear.hear(s, (n.posMs - 35_000).coerceAtLeast(0), n.posMs)) }
                    keep(s.book.id, m)
                    val st = withContext(Dispatchers.Default) { m.story(n.posMs, p.upTo) }
                    val k = m.likeliest(p, st)?.let(st::known) ?: p.names.firstNotNullOfOrNull { st.known(it.first) }
                    when {
                        k == null -> "I didn't catch a name just then."
                        Graph.settings.ai != null -> runCatching { ai.ask(Graph.settings.ai!!, Assistant.RULES, Assistant.aboutPrompt(s.book, k, st)) }.getOrElse { spoken(k) }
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
