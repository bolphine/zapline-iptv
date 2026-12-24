package com.zapline.iptv.cast

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import kotlin.math.abs

/** A film playing on a TV over DLNA: opens it, keeps track of where it is, and passes on what the remote control asks. */
class TvSession(val tv: Tv, private val speed: Double = 1.0, private val now: () -> Long = System::currentTimeMillis) {
    enum class State { IDLE, LOADING, PLAYING, PAUSED, STOPPED, FINISHED, ERROR, LOST }
    data class Status(val state: State = State.IDLE, val positionMs: Long = 0, val durationMs: Long = 0, val message: String? = null, val title: String? = null,
        /** The trouble is this file, so another version of the film might play. */
        val wrongFile: Boolean = false)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val flow = MutableStateFlow(Status()); val status: StateFlow<Status> = flow
    /** One request at a time: these TVs drop the second of two that overlap. */
    private val line = Mutex()
    private var watch: Job? = null; private var seeking: Job? = null
    private var accepted: Set<String>? = null
    /** Where it was told to go, until the TV says it's there: until then its answers are about the old place. */
    @Volatile private var target: Long? = null
    @Volatile private var targetAt = 0L
    @Volatile var film: Dlna.Film? = null; private set

    private suspend fun rest(ms: Long) = delay((ms / speed).toLong())
    private fun since(t: Long) = ((now() - t) * speed).toLong()

    /** Something else is coming: stop reporting on what's on now. */
    fun leave(title: String, startMs: Long) { watch?.cancel(); seeking?.cancel(); target = null; flow.value = Status(State.LOADING, startMs, 0, null, title) }

    /** After [leave], when nothing else came: the film from before is still on, so report on it again. */
    fun back(s: Status) { watch?.cancel(); flow.value = s; watch = scope.launch { try { follow(0) } catch (e: CancellationException) { throw e } catch (e: Exception) { fail(e) } } }

    fun open(f: Dlna.Film, startMs: Long = 0) {
        watch?.cancel(); seeking?.cancel(); film = f; target = null
        flow.value = Status(State.LOADING, startMs, 0, null, f.title)
        watch = scope.launch { try { begin(f, startMs); follow(startMs) } catch (e: CancellationException) { throw e } catch (e: Exception) { fail(e) } }
    }

    private fun fail(e: Exception) = flow.update { it.copy(state = if (e is TvRefused) State.ERROR else State.LOST, message = if (e is TvRefused) refusal(e) else "${tv.name} isn't answering. Check it's on and on the same Wi-Fi.", wrongFile = e is TvRefused && e.code !in setOf(401, 403, 801)) }
    private fun refusal(e: TvRefused) = when (e.code) { 714, 716 -> "${tv.name} won't open this kind of file."; 401, 403, 801 -> "${tv.name} didn't allow it. Look for a question on the TV, say yes, then try again."; else -> "${tv.name} couldn't open this (${e.message?.take(60)})." }

    private suspend fun begin(f: Dlna.Film, startMs: Long) = line.withLock {
        val types = accepted ?: Dlna.accepts(tv).also { accepted = it }
        runCatching { Dlna.stop(tv) }   // most TVs only take a new film once the last one is off
        val type = Dlna.typeFor(f.type, types); val full = Dlna.Film(f.url, f.title, type, f.size, f.durationMs, f.subtitles, f.picture)
        // Refused with everything? Then plainer: no subtitles, then no size and such either.
        val tries = listOfNotNull(full, if (f.subtitles != null) Dlna.Film(f.url, f.title, type, f.size, f.durationMs) else null, Dlna.Film(f.url, "Zapline", type))
        var last: TvRefused? = null
        for (t in tries) { try { Dlna.open(tv, t); last = null; break } catch (e: TvRefused) { last = e; rest(400) } }
        last?.let { throw it }
        for (i in 0..5) try { Dlna.play(tv); break } catch (e: TvRefused) { if (i == 5) throw e; rest(700) }   // 701: still opening
    }

    private suspend fun follow(startMs: Long) {
        val opened = now(); var began = false; var resume = startMs.takeIf { it > 0 }; var deaf = 0; var stops = 0; var busySince = 0L; var was = -1L; var moved = false; var opening = false
        while (true) {
            val (d, a) = try { line.withLock { Dlna.doing(tv) to Dlna.at(tv) }.also { deaf = 0 } } catch (e: IOException) {
                if (++deaf >= 8) throw IOException(e); rest(1_500); continue
            }
            currentCoroutineContext().ensureActive()
            val t = target
            val pos = if (t != null) { if (abs(a.positionMs - t) <= 6_000 || since(targetAt) > 18_000) { target = null; a.positionMs } else t } else a.positionMs
            val dur = if (a.durationMs > 0) a.durationMs else flow.value.durationMs
            if (d != Dlna.Doing.BUSY) busySince = 0L else if (busySince == 0L) busySince = now()
            if (d == Dlna.Doing.PLAYING) { if (was in 0 until a.positionMs) moved = true; was = a.positionMs }
            when (d) {
                Dlna.Doing.PLAYING, Dlna.Doing.PAUSED -> {
                    stops = 0
                    if (resume != null && d == Dlna.Doing.PLAYING) {
                        // Going to a place in the file only works once it's really open.
                        if (dur > 0 || since(opened) > 6_000) { val to = resume; resume = null; goTo(to) }
                        flow.update { it.copy(state = State.LOADING, durationMs = dur) }
                    } else {
                        if (a.positionMs > 0 || d == Dlna.Doing.PAUSED || since(opened) > 4_000) began = true
                        flow.update { it.copy(state = if (d == Dlna.Doing.PLAYING) State.PLAYING else State.PAUSED, positionMs = pos, durationMs = dur, message = null) }
                    }
                }
                Dlna.Doing.BUSY -> { opening = true; stops = 0; if (!began && since(opened) > 60_000) { flow.update { it.copy(state = State.ERROR, message = cant(), wrongFile = true) }; return }; if (busySince != 0L && since(busySince) > 1_500) flow.update { it.copy(state = State.LOADING) } }
                Dlna.Doing.STOPPED -> {
                    val s = flow.value; val end = s.durationMs > 0 && s.positionMs >= s.durationMs - 20_000
                    // One "stopped" can be the last film going away, or the gap before this one starts.
                    if (++stops >= if (began) 2 else if (opening) 4 else 10) {
                        flow.update { if (end) it.copy(state = State.FINISHED, positionMs = it.durationMs) else if (moved) it.copy(state = State.STOPPED) else it.copy(state = State.ERROR, message = cant(), wrongFile = true) }
                        return
                    }
                }
            }
            rest(if (d == Dlna.Doing.PAUSED) 2_000 else 1_000)
        }
    }
    private fun cant() = "${tv.name} couldn't play this version. Another one may work."

    private suspend fun goTo(ms: Long) { target = ms; targetAt = now(); flow.update { it.copy(positionMs = ms) }
        for (i in 0..3) try { line.withLock { Dlna.seek(tv, ms) }; return } catch (e: TvRefused) { if (i == 3) target = null else rest(800) } catch (_: IOException) { target = null; return } }

    /** Several taps in a row become one jump. */
    fun seekTo(ms: Long) {
        val s = flow.value; val to = ms.coerceIn(0, if (s.durationMs > 0) (s.durationMs - 5_000).coerceAtLeast(0) else Long.MAX_VALUE)
        target = to; targetAt = now(); flow.update { it.copy(positionMs = to) }
        seeking?.cancel(); seeking = scope.launch { rest(450); goTo(to) }
    }
    fun seekBy(ms: Long) = seekTo((target ?: flow.value.positionMs) + ms)

    fun toggle() { val s = flow.value; when (s.state) {
        State.PLAYING, State.LOADING -> { flow.update { it.copy(state = State.PAUSED) }; ask { Dlna.pause(tv) } }
        State.PAUSED -> { flow.update { it.copy(state = State.PLAYING) }; ask { Dlna.play(tv) } }
        // Stopped with the TV's own remote: carry on from there.
        State.STOPPED, State.ERROR, State.LOST -> film?.let { open(it, s.positionMs) }
        State.FINISHED -> film?.let { open(it, 0) }
        else -> {}
    } }
    fun louder(by: Int) = ask { Dlna.volume(tv)?.let { Dlna.volume(tv, it + by) } }
    private fun ask(f: () -> Unit) { scope.launch { line.withLock { runCatching(f) } } }

    /** Turns the film off and lets go of the TV. */
    fun close() { watch?.cancel(); seeking?.cancel(); val on = flow.value.state in setOf(State.LOADING, State.PLAYING, State.PAUSED); flow.update { it.copy(state = State.IDLE) }
        scope.launch { if (on) runCatching { Dlna.stop(tv) }; scope.cancel() } }
}
