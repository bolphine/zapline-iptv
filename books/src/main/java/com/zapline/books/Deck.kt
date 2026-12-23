package com.zapline.books

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.zapline.iptv.media.Chapter
import com.zapline.iptv.media.FileByteSource
import com.zapline.iptv.media.HttpByteSource
import com.zapline.iptv.media.MediaInfo
import com.zapline.iptv.media.MediaProbe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** What's playing, on the whole book's clock. */
data class Now(
    val book: Shelved? = null,
    val posMs: Long = 0,
    val playing: Boolean = false,
    val loading: Boolean = false,
    val speed: Float = 1f,
    /** Sleep timer: milliseconds left, 0 = off; [sleepAtChapterEnd] stops when the chapter does. */
    val sleepLeftMs: Long = 0,
    val sleepAtChapterEnd: Boolean = false,
    /** "Finding a copy…", "Downloading on TorBox · 40%" */
    val status: String? = null,
    val error: String? = null,
) {
    val chapter: Int get() = book?.chapterIndex(posMs) ?: 0
    val chapterInfo: Chapter? get() = book?.chapters?.getOrNull(chapter)
    val durMs: Long get() = book?.durationMs ?: 0
}

/** Plays books: one place for the phone's screens, the lock screen, headphones and the car. Main thread only. */
@OptIn(UnstableApi::class)
class Deck(private val ctx: Context) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val state = MutableStateFlow(Now())
    val now: StateFlow<Now> = state
    private val settings get() = Graph.settings
    private var opening: Job? = null
    private var probing: Job? = null
    private var ticking: Job? = null
    private var pausedAt = 0L
    private var savedAt = 0L

    private var exo: ExoPlayer? = null
    /** What the media session sees: next / previous are skips or chapters, not files. */
    val player: Player by lazy { Remote(engine()) }

    private fun engine(): ExoPlayer = exo ?: ExoPlayer.Builder(ctx, DefaultMediaSourceFactory(Audio.factory(ctx)))
        .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(), true)
        .setHandleAudioBecomingNoisy(true).setWakeMode(C.WAKE_MODE_NETWORK)
        // Speech is small: keep up to a quarter of an hour ready, so tunnels and dead spots go unnoticed.
        .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(120_000, 900_000, 1_000, 2_500).setBackBuffer(60_000, true).setTargetBufferBytes(40 shl 20).build())
        .setSeekBackIncrementMs(settings.back * 1000L).setSeekForwardIncrementMs(settings.forward * 1000L)
        .build().also { p ->
            exo = p
            p.addListener(object : Player.Listener {
                override fun onIsPlayingChanged(on: Boolean) {
                    if (on) startTicking() else { pausedAt = SystemClock.elapsedRealtime(); keep(true) }
                    push()
                }
                override fun onPlaybackStateChanged(s: Int) {
                    if (s == Player.STATE_READY) learnLength()
                    if (s == Player.STATE_ENDED) finished()
                    push()
                }
                override fun onMediaItemTransition(i: MediaItem?, reason: Int) { learnLength(); push() }
                override fun onPlayerError(e: PlaybackException) {
                    val m = generateSequence<Throwable>(e) { it.cause }.mapNotNull { it.message }.firstOrNull { "TorBox" in it || "shelf" in it }
                    state.value = state.value.copy(error = m ?: when (e.errorCode) {
                        in 2000..2999 -> "Lost the connection. Tap play to carry on."
                        in 3000..4999 -> "This file can't be played. Try another copy."
                        else -> "Playback stopped (${e.errorCodeName})."
                    })
                    keep(true); push()
                }
            })
            p.skipSilenceEnabled = settings.skipSilence
        }

    // ------------------------------------------------------------------------------------------ opening

    /** Plays [b] from [atMs] (default: where it was left), finding a copy first when it hasn't got one. */
    fun play(b: Book, atMs: Long? = null, copy: Copy? = null, start: Boolean = true) {
        val cur = state.value
        if (copy == null && cur.book?.book?.id == b.id && exo?.mediaItemCount ?: 0 > 0 && cur.error == null) { atMs?.let(::seekTo); if (start) resume(); return }
        opening?.cancel(); probing?.cancel()
        keep(true)
        exo?.stop(); exo?.clearMediaItems()
        val s = Graph.shelf.orNew(b)
        state.value = Now(s, atMs ?: s.positionMs, loading = true, speed = s.speed, status = if (s.tracks.isEmpty() || copy != null) "Finding a copy…" else null)
        opening = scope.launch {
            try {
                val ready = if (s.tracks.isEmpty() || copy != null) fetch(s, copy) else s
                load(ready, atMs ?: ready.positionMs, start)
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { state.value = state.value.copy(loading = false, status = null, error = e.message ?: "Couldn't open this book.") }
        }
    }

    /** Finds and opens a copy; the shelf remembers it. */
    suspend fun fetch(s: Shelved, copy: Copy? = null): Shelved {
        fun say(t: String) { scope.launch { if (state.value.book?.book?.id == s.book.id) state.value = state.value.copy(status = t) } }
        val pick = copy ?: run {
            val f = Graph.finder.find(s.book)
            f.best ?: throw java.io.IOException(when {
                f.copies.isNotEmpty() -> "Found ${f.copies.size} results, but none look like this book. Check them under Copies."
                Graph.settings.torboxKey.isBlank() && Graph.settings.addons.isEmpty() -> "Nothing is set up to find this book yet. Add your TorBox key or an audiobook addon in Settings, or try a free classic."
                f.notes.isNotEmpty() -> "No copy found. ${f.notes.first()}"
                else -> "No copy of this book was found."
            })
        }
        say(if (pick.ready == true) "Opening…" else "Getting it ready…")
        val o = Graph.finder.open(pick, s.book, ::say)
        val same = s.copyKey == pick.key
        val n = s.copy(tracks = o.tracks, chapters = if (same) s.chapters else emptyList(), copyKey = pick.key, copyName = pick.title, probed = false, wanted = false, positionMs = s.positionMs)
        Graph.shelf.save(n)
        Graph.who.adoptText(n, o.text)
        return n
    }

    private fun load(s: Shelved, atMs: Long, start: Boolean) {
        val p = engine()
        Graph.shelf.save(s.copy(played = System.currentTimeMillis()))
        settings.lastBook = s.book.id
        val at = if (s.finished) 0L else atMs
        if (s.finished) Graph.shelf.update(s.book.id) { it.copy(finished = false) }
        val (i, off) = s.locate(at)
        state.value = Now(Graph.shelf.get(s.book.id), at, loading = true, speed = s.speed)
        p.setMediaItems(s.tracks.indices.map { item(s, it, s.chapterAt(at)?.title) }, i, off)
        p.setPlaybackSpeed(s.speed)
        p.prepare()
        p.playWhenReady = start
        voice()
        Graph.who.open(s.book.id)
        if (!s.probed) probe(s)
        startTicking()
        scope.launch(Dispatchers.IO) { CoverProvider.fetch(ctx, s.book.id) }
    }

    private fun item(s: Shelved, i: Int, chapter: String?) = MediaItem.Builder().setUri(Audio.uri(s.book.id, i)).setMediaId("${s.book.id}|$i").setMediaMetadata(meta(s, chapter)).build()

    fun meta(s: Shelved, chapter: String?): MediaMetadata = MediaMetadata.Builder().setTitle(chapter ?: s.book.title).setArtist(if (chapter != null) s.book.title else s.book.author).setSubtitle(s.book.title).setAlbumTitle(s.book.title)
        .setAlbumArtist(s.book.author).setArtworkUri(CoverProvider.uri(s.book.id)).setIsPlayable(true).setIsBrowsable(false).setMediaType(MediaMetadata.MEDIA_TYPE_AUDIO_BOOK_CHAPTER).build()

    /** Reads lengths and chapters from the files' headers, in the background while the book already plays. */
    private fun probe(s: Shelved) {
        probing = scope.launch {
            val gate = Semaphore(4)
            val infos: List<MediaInfo?> = withContext(Dispatchers.IO) { coroutineScope { s.tracks.mapIndexed { i, t -> async { gate.withPermit {
                if (s.tracks.size > 1 && t.durationMs > 0) null
                else withTimeoutOrNull(45_000) { runCatching { runInterruptible {
                    val f = Graph.downloads.file(s, i)
                    if (f != null) FileByteSource(f).use { MediaProbe.probe(it) } else MediaProbe.probe(HttpByteSource(Web.client, Graph.links.get(t), t.headers, Web.AGENT))
                } }.getOrNull() }
            } } }.awaitAll() } }
            val known = if (s.book.archive == null && !s.book.id.startsWith("own:")) runCatching { Graph.names.get(s.book.id, settings.region) }.getOrNull() else null
            val cur = Graph.shelf.get(s.book.id) ?: return@launch
            if (cur.copyKey != s.copyKey) return@launch
            // The player's own measurements win; then the headers; a missing one is judged by its size.
            val byteRate = infos.indices.filter { (infos[it]?.durationMs ?: 0) > 0 && s.tracks[it].size > 0 }.let { l -> if (l.isEmpty()) 0.0 else l.sumOf { s.tracks[it].size }.toDouble() / l.sumOf { infos[it]!!.durationMs } }
            val tracks = cur.tracks.mapIndexed { i, t -> val d = infos.getOrNull(i)?.durationMs ?: 0
                t.copy(durationMs = if (t.durationMs > 0) t.durationMs else if (d > 0) d else if (byteRate > 0 && t.size > 0) (t.size / byteRate).toLong() else 0) }
            val before = where()
            val ch = Chaptering.build(tracks, infos, known, s.book)
            Graph.shelf.save(cur.copy(tracks = tracks, chapters = ch, probed = tracks.all { it.durationMs > 0 }))
            relearn(before)
        }
    }

    /** The player knows a file's exact length once it's open. */
    private fun learnLength() {
        val p = exo ?: return; val s = state.value.book ?: return
        val i = p.currentMediaItemIndex; val d = p.duration
        val t = s.tracks.getOrNull(i) ?: return
        if (d <= 0 || kotlin.math.abs(d - t.durationMs) < 1_500) return
        val before = where()
        val cur = Graph.shelf.get(s.book.id) ?: return
        val shift = d - t.durationMs; val end = cur.starts().getOrElse(i) { 0 } + t.durationMs
        Graph.shelf.save(cur.copy(tracks = cur.tracks.mapIndexed { k, x -> if (k == i) x.copy(durationMs = d) else x },
            // Chapters after this file move with it.
            chapters = if (cur.tracks.size > 1) cur.chapters.map { c -> Chapter(c.title, if (c.startMs >= end && t.durationMs > 0) c.startMs + shift else c.startMs, if (c.endMs >= end && t.durationMs > 0) c.endMs + shift else c.endMs) } else cur.chapters))
        relearn(before)
    }

    private fun where() = (exo?.currentMediaItemIndex ?: 0) to (exo?.currentPosition ?: 0L)
    private fun relearn(@Suppress("UNUSED_PARAMETER") before: Pair<Int, Long>) {
        val s = Graph.shelf.get(state.value.book?.book?.id ?: return) ?: return
        state.value = state.value.copy(book = s); push()
    }

    // ------------------------------------------------------------------------------------------ controls

    private fun globalPos(): Long { val p = exo ?: return state.value.posMs; val s = state.value.book ?: return 0; if (p.mediaItemCount == 0) return state.value.posMs; return s.starts().getOrElse(p.currentMediaItemIndex) { 0 } + p.currentPosition }

    fun toggle() { val p = exo; if (p == null || p.mediaItemCount == 0) { state.value.book?.let { play(it.book) } ?: resumeLast() } else if (p.playWhenReady && p.playbackState != Player.STATE_IDLE && p.playbackState != Player.STATE_ENDED) p.pause() else resume() }

    fun resume() {
        val p = exo ?: return
        state.value = state.value.copy(error = null)
        if (settings.smartRewind && pausedAt > 0) {
            val away = SystemClock.elapsedRealtime() - pausedAt
            // A minute's pause needs a couple of seconds to pick the thread up again; a day's, half a minute.
            val back = when { away < 20_000 -> 0L; away < 5 * 60_000 -> 3_000L; away < 3600_000 -> 10_000L; else -> 25_000L }
            if (back > 0) skip(-back)
        }
        pausedAt = 0
        if (p.playbackState == Player.STATE_IDLE) p.prepare()
        if (p.playbackState == Player.STATE_ENDED) seekTo(0)
        p.play()
    }
    fun pause() { exo?.pause() }

    /** Opens the last book without being told which (a button on headphones, or the car asking to carry on). */
    fun resumeLast(start: Boolean = true): Boolean { val s = lastBook() ?: return false; play(s.book, start = start); return true }
    fun lastBook(): Shelved? = settings.lastBook?.let(Graph.shelf::get)?.takeIf { it.tracks.isNotEmpty() } ?: Graph.shelf.listening().firstOrNull { it.tracks.isNotEmpty() }

    fun seekTo(ms: Long) {
        val s = state.value.book ?: return; val p = exo ?: return
        val t = ms.coerceIn(0, (s.durationMs - 500).coerceAtLeast(0))
        val (i, off) = s.locate(t)
        p.seekTo(i, off); state.value = state.value.copy(posMs = t); keep(true); push()
    }
    /** Skips over file boundaries too. */
    fun skip(ms: Long) = seekTo(globalPos() + ms)

    fun chapter(delta: Int) {
        val s = state.value.book ?: return; val pos = globalPos(); val i = s.chapterIndex(pos)
        val to = if (delta < 0 && s.chapters.getOrNull(i)?.let { pos - it.startMs > 5_000 } == true) i else i + delta
        s.chapters.getOrNull(to.coerceAtLeast(0))?.let { seekTo(it.startMs) }
    }

    fun speed(v: Float) {
        val x = (Math.round(v * 20) / 20f).coerceIn(0.5f, 3.5f)
        exo?.setPlaybackSpeed(x); settings.speed = x
        state.value.book?.let { b -> Graph.shelf.update(b.book.id) { it.copy(speed = x) } }
        state.value = state.value.copy(speed = x); push()
    }
    /** The car's button: the usual speeds in turn. */
    fun nextSpeed() { val l = listOf(1f, 1.2f, 1.5f, 1.75f, 2f, 0.8f); val c = state.value.speed; speed(l[(l.indexOfFirst { kotlin.math.abs(it - c) < 0.04f } + 1) % l.size]) }

    fun silence(on: Boolean) { settings.skipSilence = on; exo?.skipSilenceEnabled = on }

    private var fx: android.media.audiofx.DynamicsProcessing? = null
    /** Louder, evener voices: a gentle compressor for quiet narrators and noisy trains. */
    fun voice() {
        val p = exo ?: return
        try {
            fx?.release(); fx = null
            if (!settings.boost || android.os.Build.VERSION.SDK_INT < 28) return
            val c = android.media.audiofx.DynamicsProcessing.Config.Builder(0, 2, true, 1, true, 1, false, 0, true).build()
            fx = android.media.audiofx.DynamicsProcessing(0, p.audioSessionId, c).apply {
                setMbcBandAllChannelsTo(0, android.media.audiofx.DynamicsProcessing.MbcBand(true, 20000f, 6f, 120f, 3f, -28f, 8f, -80f, 1f, 0f, 9f))
                setLimiterAllChannelsTo(android.media.audiofx.DynamicsProcessing.Limiter(true, true, 0, 1f, 60f, 10f, -1f, 0f)); enabled = true
            }
        } catch (_: Exception) { fx = null }
    }

    fun mark(note: String = "", quote: String = "", at: Long = globalPos()): Bookmark? {
        val b = state.value.book ?: return null
        val m = Bookmark(at, note, quote, System.currentTimeMillis())
        Graph.shelf.update(b.book.id) { it.copy(bookmarks = (it.bookmarks + m).sortedBy { x -> x.atMs }) }
        relearn(where()); return m
    }

    /** The shelf's copy changed (bookmarks, chapters, cover): show the new one. */
    fun refresh() = relearn(where())

    fun stopAndForget(id: String) { if (state.value.book?.book?.id == id) { opening?.cancel(); probing?.cancel(); exo?.stop(); exo?.clearMediaItems(); state.value = Now() } }

    // ------------------------------------------------------------------------------------------ sleep

    private var sleepJob: Job? = null
    private var sleepUntil = 0L
    private val shake = object : SensorEventListener {
        private var last = 0L
        override fun onSensorChanged(e: SensorEvent) {
            val g = kotlin.math.sqrt(e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2])
            val t = SystemClock.elapsedRealtime()
            if (g > 21f && t - last > 2_000) { last = t; if (sleepUntil > 0 || t - sleptAt < 60_000) { extend() } }
        }
        override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    }
    private var sleptAt = 0L
    private var lastMinutes = 15

    fun sleep(minutes: Int) {
        sleepJob?.cancel(); exo?.volume = 1f; sleepUntil = 0
        state.value = state.value.copy(sleepLeftMs = 0, sleepAtChapterEnd = false)
        if (minutes <= 0) { sensors(false); return }
        lastMinutes = minutes
        sleepUntil = SystemClock.elapsedRealtime() + minutes * 60_000L
        sensors(settings.shakeExtends)
        sleepJob = scope.launch {
            while (true) {
                val left = sleepUntil - SystemClock.elapsedRealtime()
                // The last half minute fades out, so it doesn't wake you by stopping.
                exo?.volume = (left / 30_000f).coerceIn(0f, 1f)
                state.value = state.value.copy(sleepLeftMs = left.coerceAtLeast(0))
                if (left <= 0) break
                delay(if (left < 31_000) 200 else 1_000)
            }
            fellAsleep()
        }
    }
    fun sleepAtChapterEnd() { sleep(0); state.value = state.value.copy(sleepAtChapterEnd = true); sleepChapter = state.value.chapter; sensors(settings.shakeExtends) }
    private var sleepChapter = -1
    private fun extend() { val was = sleepUntil == 0L; sleep(lastMinutes); if (was) resume(); (ctx.getSystemService(Context.VIBRATOR_SERVICE) as? android.os.Vibrator)?.vibrate(android.os.VibrationEffect.createOneShot(60, 120)) }
    private fun fellAsleep() {
        pause(); exo?.volume = 1f; sleepUntil = 0; sleptAt = SystemClock.elapsedRealtime()
        state.value = state.value.copy(sleepLeftMs = 0, sleepAtChapterEnd = false)
        // For a minute afterwards, a shake still brings it back.
        scope.launch { delay(60_000); if (sleepUntil == 0L) sensors(false) }
    }
    private fun sensors(on: Boolean) {
        val m = ctx.getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return
        m.unregisterListener(shake)
        if (on) m.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { m.registerListener(shake, it, SensorManager.SENSOR_DELAY_UI) }
    }

    // ------------------------------------------------------------------------------------------ keeping up

    private fun startTicking() {
        if (ticking?.isActive == true) return
        ticking = scope.launch {
            var last = SystemClock.elapsedRealtime()
            var shownChapter = -1
            while (true) {
                val p = exo ?: break
                val t = SystemClock.elapsedRealtime()
                if (p.isPlaying) { val d = t - last; if (d in 1..5_000) { counted += d; if (counted > 15_000) { settings.addListened(counted); counted = 0 } } }
                last = t
                push(); keep(false)
                val n = state.value
                if (n.sleepAtChapterEnd && n.chapter > sleepChapter) { fellAsleep() }
                if (n.book != null && n.chapter != shownChapter && p.mediaItemCount > 0) { shownChapter = n.chapter; showChapter(n) }
                Graph.who.follow(n)
                if (!p.isPlaying && !p.playWhenReady) { if (counted > 0) { settings.addListened(counted); counted = 0 }; break }
                delay(500)
            }
        }
    }
    private var counted = 0L

    /** The lock screen and car show the chapter's name: swapped without interrupting the sound. */
    private fun showChapter(n: Now) {
        val p = exo ?: return; val s = n.book ?: return; val i = p.currentMediaItemIndex
        val cur = p.currentMediaItem ?: return
        val m = meta(s, n.chapterInfo?.title)
        if (cur.mediaMetadata.title != m.title) p.replaceMediaItem(i, cur.buildUpon().setMediaMetadata(m).build())
    }

    private fun push() {
        val p = exo ?: return
        val had = p.mediaItemCount > 0
        state.value = state.value.copy(posMs = globalPos(), playing = p.isPlaying, loading = if (had) p.playbackState == Player.STATE_BUFFERING && p.playWhenReady else state.value.loading, status = if (had) null else state.value.status)
    }

    private fun keep(force: Boolean) {
        val b = state.value.book ?: return; val p = exo ?: return
        if (p.mediaItemCount == 0 || p.playbackState == Player.STATE_ENDED) return
        val t = SystemClock.elapsedRealtime()
        if (!force && t - savedAt < 5_000) return
        savedAt = t; Graph.shelf.place(b.book.id, globalPos())
    }

    private fun finished() {
        val b = state.value.book ?: return
        Graph.shelf.update(b.book.id) { it.copy(finished = true, positionMs = 0, played = System.currentTimeMillis()) }
        relearn(where())
        if (settings.autoNext) scope.launch { nextInSeries(b.book)?.let { play(it) } }
    }

    suspend fun nextInSeries(b: Book): Book? {
        val s = b.mainSeries ?: return null; val n = s.number?.toDoubleOrNull() ?: return null
        return runCatching { Graph.audible.series(s.id).firstOrNull { x -> (x.series.firstOrNull { it.id == s.id }?.number?.toDoubleOrNull() ?: 0.0) > n && !x.upcoming() } }.getOrNull()
    }

    /** Headphones, lock screen, watches and cars press "next" and "previous": for a book that means skipping, or chapters. */
    private inner class Remote(p: Player) : ForwardingPlayer(p) {
        private val extra = intArrayOf(Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM, Player.COMMAND_SEEK_BACK, Player.COMMAND_SEEK_FORWARD)
        override fun getAvailableCommands(): Player.Commands = super.getAvailableCommands().buildUpon().addAll(*extra).build()
        override fun isCommandAvailable(c: Int) = c in extra || super.isCommandAvailable(c)
        private fun go(d: Int) { if (settings.buttonsSkipChapters) chapter(d) else skip(if (d > 0) settings.forward * 1000L else -settings.back * 1000L) }
        override fun seekToNext() = go(1)
        override fun seekToPrevious() = go(-1)
        override fun seekToNextMediaItem() = go(1)
        override fun seekToPreviousMediaItem() = go(-1)
        override fun hasNextMediaItem() = true
        override fun hasPreviousMediaItem() = true
        override fun seekBack() = skip(-settings.back * 1000L)
        override fun seekForward() = skip(settings.forward * 1000L)
        override fun play() { if (mediaItemCount == 0) resumeLast() else resume() }
        override fun setPlaybackSpeed(s: Float) = speed(s)
    }
}
