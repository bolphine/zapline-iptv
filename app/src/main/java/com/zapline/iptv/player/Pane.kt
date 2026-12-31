package com.zapline.iptv.player

import android.content.Context
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import com.zapline.iptv.data.DEFAULT_USER_AGENT
import com.zapline.iptv.data.Prefs
import com.zapline.iptv.data.Programme
import com.zapline.iptv.data.XtreamAuth
import com.zapline.iptv.lang.ChannelNames
import com.zapline.iptv.media.FileTrack
import com.zapline.iptv.media.FileTracks
import com.zapline.iptv.model.Channel
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One selectable audio, subtitle or video track. */
data class TrackOption(val label: String, val group: Tracks.Group, val index: Int, val selected: Boolean)

/**
 * One stream on screen: its own ExoPlayer, position in the play queue, version fallback,
 * resume points and track choices. The player screen runs one, multiview runs two.
 */
@OptIn(UnstableApi::class)
class Pane(private val ctx: Context, private val prefs: Prefs, val slot: Int) {

    var player by mutableStateOf<ExoPlayer?>(null); private set
    var index by mutableIntStateOf(0); private set
    var variantIndex by mutableIntStateOf(0); private set
    var error by mutableStateOf<String?>(null); private set
    private val statusState = mutableStateOf<String?>(null)
    private val clearStatus = Runnable { statusState.value = null }
    /** Short on-screen message ("Subtitles on", "Locked to landscape"); disappears by itself after a few seconds. */
    var status: String?
        get() = statusState.value
        set(v) {
            statusState.value = v
            statusHandler.removeCallbacks(clearStatus)
            if (v != null) statusHandler.postDelayed(clearStatus, 3_500)
        }
    private val statusHandler = android.os.Handler(android.os.Looper.getMainLooper())
    var playing by mutableStateOf(false); private set
    var buffering by mutableStateOf(false); private set
    /** Bumped whenever available tracks change, so the settings panel re-reads them. */
    var tracksTick by mutableIntStateOf(0); private set
    var muted by mutableStateOf(false); private set

    private var useHls = false
    // ---- versions whose links are fetched first (Zapline Stream) ----
    private var scope = MainScope()
    private var resolveJob: Job? = null
    /** What the current version turned into once fetched. */
    var resolved by mutableStateOf<PlaybackHooks.Resolved?>(null); private set
    private var refetched = false
    private val hook: PlaybackHooks.Resolver? get() = PlaybackHooks.resolver?.takeIf { r -> channel?.url?.let { r.handles(it) } == true }
    val hooked: Boolean get() = hook != null
    private var scopeAlive = true
    /** Fetching a source's link right now (switching takes a few seconds; the source list waits for it). */
    var fetchingLink by mutableStateOf(false); private set

    // ---- downloaded subtitles, drawn by the app so their timing can be moved while watching ----
    var extSubs by mutableStateOf<List<PlaybackHooks.Subtitle>>(emptyList()); private set
    var extSel by mutableIntStateOf(-1); private set
    var extText by mutableStateOf<com.zapline.iptv.stream.SubtitleText?>(null); private set
    var extLoading by mutableStateOf(false); private set
    /** Milliseconds the downloaded subtitles are shifted by: plus = later. */
    var subDelayMs by androidx.compose.runtime.mutableLongStateOf(0L)
    private var subJob: Job? = null
    private var lateJob: Job? = null
    private var tracksApplied = false

    // ---- chapters ----
    var chapters by mutableStateOf<List<PlaybackHooks.Mark>>(emptyList()); private set
    fun chapterAt(ms: Long): PlaybackHooks.Mark? = chapters.lastOrNull { it.startMs <= ms }

    /** Next or previous chapter; "previous" goes to this chapter's start first, like a disc player. */
    fun stepChapter(delta: Int): Boolean {
        val p = player ?: return false
        val i = chapters.indexOfLast { it.startMs <= p.currentPosition }
        val to = if (delta > 0) i + 1 else if (i >= 0 && p.currentPosition - chapters[i].startMs > 4_000) i else i - 1
        val c = chapters.getOrNull(to) ?: return false
        p.seekTo(c.startMs); status = c.title
        return true
    }

    // ---- too heavy for the connection ----
    private val transferred = java.util.concurrent.atomic.AtomicLong()
    private var lastTransferred = 0L
    private var lastLoading = false
    private val rates = ArrayList<Double>()
    private val stalls = ArrayDeque<Long>()
    private var lastSeekAt = 0L
    private var wasReady = false
    /** Variant to offer when this one keeps stopping to load; null when all is well. */
    var lighterOffer by mutableStateOf<Int?>(null)

    private val counter = object : androidx.media3.datasource.TransferListener {
        override fun onTransferInitializing(s: androidx.media3.datasource.DataSource, d: androidx.media3.datasource.DataSpec, net: Boolean) {}
        override fun onTransferStart(s: androidx.media3.datasource.DataSource, d: androidx.media3.datasource.DataSpec, net: Boolean) {}
        override fun onBytesTransferred(s: androidx.media3.datasource.DataSource, d: androidx.media3.datasource.DataSpec, net: Boolean, n: Int) { if (net) transferred.addAndGet(n.toLong()) }
        override fun onTransferEnd(s: androidx.media3.datasource.DataSource, d: androidx.media3.datasource.DataSpec, net: Boolean) {}
    }

    /** Every 2 s: how fast the file is arriving while the player is actually asking for more. */
    private fun sampleSpeed(p: ExoPlayer) {
        val now = transferred.get(); val got = now - lastTransferred
        lastTransferred = now
        val loading = p.isLoading
        if (loading && lastLoading && got > 0) {
            rates += got * 8.0 / 2.0 / 1_000_000
            if (rates.size == 6 || rates.size % 30 == 0) PlaybackHooks.extras?.measured(rates.sorted()[(rates.size * 3) / 4])
            if (rates.size > 200) rates.subList(0, 100).clear()
        }
        lastLoading = loading
    }

    private fun noteStall() {
        val now = android.os.SystemClock.elapsedRealtime()
        if (!hooked || now - lastSeekAt < 6_000) return
        stalls.addLast(now)
        while (stalls.isNotEmpty() && now - stalls.first() > 4 * 60_000) stalls.removeFirst()
        if (stalls.size < 3) return
        val e = entry ?: return; val ch = channel ?: return
        val to = PlaybackHooks.extras?.lighter(e, ch) ?: return
        stalls.clear()
        if (PlaybackHooks.extras?.autoLighter == true) { pickVersion(to); status = "Too heavy for your connection right now: switching to a lighter version" }
        else lighterOffer = to
    }

    // ---- voices and night listening ----
    private var dynamics: android.media.audiofx.DynamicsProcessing? = null
    /** 0 = as recorded, 1 = clearer voices, 2 = night (quiet parts up, loud parts down). */
    var voiceMode by mutableIntStateOf(prefs.p.getInt("voiceMode", 0)); private set

    fun chooseVoiceMode(m: Int) { voiceMode = m; prefs.p.edit().putInt("voiceMode", m).apply(); applyVoice() }

    private fun applyVoice() {
        val p = player ?: return
        try {
            dynamics?.release(); dynamics = null
            if (voiceMode == 0 || android.os.Build.VERSION.SDK_INT < 28 || p.audioSessionId == C.AUDIO_SESSION_ID_UNSET) return
            dynamics = VoiceEffects.attach(p.audioSessionId, voiceMode)
        } catch (_: Exception) { dynamics = null }
    }

    // ---- resuming ----
    /** Where this file should have opened (ms), until it's confirmed it got there. */
    private var resumeTarget = 0L
    private var resumeFallbackTried = false

    /**
     * Some files can't be jumped into (no seek index): the player opens them at the start. Rather than lose your
     * place, try the next source once, still aiming for the same spot.
     */
    private fun checkResumeLanded() {
        val target = resumeTarget
        if (target <= 0) return
        resumeTarget = 0
        val p = player ?: return
        val landed = p.isCurrentMediaItemSeekable && p.currentPosition > target - 60_000
        if (landed) return
        val n = entry?.variants?.size ?: 0
        if (!resumeFallbackTried && variantIndex + 1 < n && hooked) {
            resumeFallbackTried = true
            status = "This file can't jump to ${formatTime(target)}. Trying another source…"
            playVariant(variantIndex + 1)
        } else {
            status = "This file can't jump ahead, so it started from the beginning."
        }
    }

    // ---- leaving the app and coming back ----
    /** Paused in the background with everything kept (films and episodes), so coming back carries on instantly. */
    var parked = false; private set
    private var wasPlaying = false
    /** After this long away the player is let go (frees memory and the connection); coming back reopens at the same spot. */
    private val parkTimeout = Runnable { if (parked) { val keepPaused = !wasPlaying; release(); resumePaused = keepPaused } }
    /** Reopen paused (the viewer had paused before leaving). */
    var resumePaused = false

    fun park(maxMs: Long = 15 * 60_000L) {
        val p = player ?: return
        saveProgress()
        wasPlaying = p.playWhenReady
        p.pause()
        parked = true
        handler.removeCallbacks(watchdog)
        handler.postDelayed(parkTimeout, maxMs)
    }

    /** Back from the background. Returns false when the player was let go and has to be reopened. */
    fun unpark(): Boolean {
        handler.removeCallbacks(parkTimeout)
        if (!parked || player == null) return false
        parked = false
        handler.removeCallbacks(watchdog); handler.postDelayed(watchdog, 2_000)
        if (wasPlaying) player?.play()
        return true
    }

    // ---- volume above 100% ----
    private var boost: android.media.audiofx.LoudnessEnhancer? = null
    /** Extra loudness on top of the phone's maximum, 0..1 (VLC-style 100–200%). */
    var boostLevel by androidx.compose.runtime.mutableFloatStateOf(0f); private set

    fun setBoost(level: Float) {
        boostLevel = level.coerceIn(0f, 1f)
        val p = player ?: return
        try {
            if (boostLevel <= 0.001f) { boost?.enabled = false; return }
            val b = boost ?: android.media.audiofx.LoudnessEnhancer(p.audioSessionId).also { boost = it }
            b.setTargetGain((boostLevel * 1200).toInt())     // up to +12 dB
            b.enabled = true
        } catch (_: Exception) { boost = null }
    }
    private var triedAlternate = false
    var onEnded: (() -> Unit)? = null

    // ---- stall watchdog ----
    // IPTV streams often freeze without raising an error: endless buffering, or a picture that stops moving.
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private var stallSince = 0L
    private var frozenSince = 0L
    private var lastPosition = -1L
    private var healthySince = 0L
    private var reconnects = 0
    private val watchdog = object : Runnable {
        override fun run() { checkHealth(); handler.postDelayed(this, 2_000) }
    }

    /** Whether data saver applies right now (always, or on a metered connection). */
    val saverActive: Boolean
        get() = when (prefs.dataSaver) {
            2 -> true
            1 -> try {
                (ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager).isActiveNetworkMetered
            } catch (_: Exception) { false }
            else -> false
        }

    val items: List<PlayEntry> get() = PlayQueue.items
    val entry: PlayEntry? get() = items.getOrNull(index)
    val channel: Channel? get() = entry?.variants?.getOrNull(variantIndex)
    val isVod: Boolean get() = entry?.key?.startsWith("vod|") == true

    val versionLabel: String?
        get() {
            val e = entry ?: return null
            if (e.variants.size < 2) return null
            // Debrid sources take seconds to fetch: no one-tap cycling through them (pick one in Player settings → Source).
            if (hooked) return null
            return "${ChannelNames.versionLabel(e.variants[variantIndex].name)} ${variantIndex + 1}/${e.variants.size}"
        }

    // ---------------------------------------------------------------- lifecycle

    /** While casting, "playing" a channel sends it to the TV instead of starting the phone's player. */
    var castSink: ((PlayEntry, Channel, Long, PlaybackHooks.Resolved?) -> Unit)? = null
    /** Which version of an entry the TV is already playing, or null: then there's nothing to send. */
    var castHolds: ((String) -> Int?)? = null
    var castFailed: ((String) -> Unit)? = null
    /** The entry whose TV version has been looked for; after that, the version asked for is the one sent. */
    private var tvPicked: String? = null

    /** The TV moved on by itself: show that here, without sending anything. */
    fun follow(key: String, version: Int) { val i = items.indexOfFirst { it.key == key }; if (i >= 0) { index = i; variantIndex = version; resolved = null; status = null; error = null; resolveJob?.cancel(); fetchingLink = false; buffering = false } }

    fun stopLocal() {
        saveProgress()
        player?.stop()
        player?.clearMediaItems()
        playing = false; buffering = false; error = null; status = null
    }

    fun create() {
        if (player != null) return
        if (!scopeAlive) { scope = MainScope(); scopeAlive = true }
        AudioSync.watch(ctx)
        // Films: keep as much ready as memory allows (a wobble in the connection then goes unnoticed), and keep the last
        // 30 s so skipping back doesn't go to the network. Live: a minute at most, or it drifts behind.
        val heapMb = (ctx.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager).let { if (ctx.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_LARGE_HEAP != 0) it.largeMemoryClass else it.memoryClass }
        val p = ExoPlayer.Builder(ctx, AudioSync.renderersFactory(ctx))
            .setLoadControl(
                androidx.media3.exoplayer.DefaultLoadControl.Builder()
                    // Start as soon as 1.5 s is in after opening or a jump (default 2.5 s / 5 s), keep up to a minute ahead.
                    .setBufferDurationsMs(if (isVod) 60_000 else 20_000, if (isVod) 240_000 else 60_000, 1_500, 3_000)
                    .apply { if (isVod) { setBackBuffer(30_000, true); setTargetBufferBytes((heapMb * 0.42).toInt().coerceIn(48, 260) * 1024 * 1024) } }
                    .build()
            )
            .setAudioAttributes(AudioAttributes.DEFAULT, slot == 0)   // only the main pane takes audio focus
            .setHandleAudioBecomingNoisy(true)
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            .build()
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setPreferredAudioLanguage(wanted())
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !prefs.subtitlesOn)
            .setPreferredTextLanguage(wanted() ?: "en")
            .setSelectUndeterminedTextLanguage(true)
            .apply { if (saverActive) setMaxVideoSize(1280, 720).setMaxVideoBitrate(3_000_000) }
            .build()
        // TV boxes: video straight to the hardware ("tunnelled"), smoothest for 4K. Skipped while an audio delay is set,
        // because the delay works by shifting the clock the picture follows, which tunnelling bypasses.
        if (PlayerTuning.tunneling && AudioSync.delayMs == 0) (p.trackSelector as? androidx.media3.exoplayer.trackselection.DefaultTrackSelector)?.let { ts ->
            ts.setParameters(ts.buildUponParameters().setTunnelingEnabled(true))
        }
        p.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) = handleError(error)
            override fun onPositionDiscontinuity(a: Player.PositionInfo, b: Player.PositionInfo, reason: Int) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK) lastSeekAt = android.os.SystemClock.elapsedRealtime()
            }
            override fun onAudioSessionIdChanged(audioSessionId: Int) { applyVoice() }
            override fun onPlaybackStateChanged(state: Int) {
                buffering = state == Player.STATE_BUFFERING
                if (state == Player.STATE_BUFFERING && wasReady && player?.playWhenReady == true) noteStall()
                wasReady = state == Player.STATE_READY
                if ((state == Player.STATE_READY || state == Player.STATE_ENDED) && dropClip()) return
                if (state == Player.STATE_READY) {
                    checkResumeLanded()
                    error = null
                    if (authStage > 0) status = null
                    // Another player identity got in: use it for this provider from now on.
                    if (uaIndex > 0) { val c = channel; val ua = currentUa; if (c != null && ua != null) XtreamAuth.rememberUserAgent(prefs, c.url, ua) }
                    authStage = 0
                    busyRetries = 0
                    recordHealth()
                    if (isVod) channel?.let { com.zapline.iptv.data.SeriesWatch.record(prefs, it.url, finished = false) }
                }
                if (state == Player.STATE_ENDED && isVod) {
                    saveProgress(finished = true)
                    channel?.let { com.zapline.iptv.data.SeriesWatch.record(prefs, it.url, finished = true) }
                    onEnded?.invoke()
                }
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
            override fun onTracksChanged(tracks: Tracks) { tracksTick++; if (!tracks.isEmpty) applyRemembered() }
        })
        p.volume = if (muted) 0f else 1f
        player = p
        applyVoice()
        handler.removeCallbacks(watchdog)
        handler.postDelayed(watchdog, 2_000)
    }

    fun release() {
        resolveJob?.cancel()
        scope.cancel(); scopeAlive = false
        handler.removeCallbacks(parkTimeout)
        parked = false
        boost?.release(); boost = null
        dynamics?.release(); dynamics = null
        handler.removeCallbacks(watchdog)
        clearBusy()
        saveProgress()
        player?.release()
        player = null
        playing = false
    }

    // ---------------------------------------------------------------- navigation

    /** Starts entry [i] from its best version. */
    fun play(i: Int, recordRecent: Boolean = true) {
        if (items.isEmpty()) return
        resumeFallbackTried = false
        clearBusy(); busyRetries = 0
        saveProgress()
        index = i.coerceIn(0, items.size - 1)
        status = null
        reconnects = 0
        val e = entry ?: return
        if (castSink != null) castHolds?.invoke(e.key)?.let { variantIndex = it.coerceIn(0, e.variants.size - 1); return }
        if (recordRecent && !isVod) try { prefs.addRecent(e.key) } catch (_: Exception) {}
        tvPicked = null
        playVariant(startingVariant(e))
    }

    /** Best version normally; with data saver on, an HD or standard version before Full HD / 4K. */
    private fun startingVariant(e: PlayEntry): Int {
        if (e.variants.size < 2 || !saverActive) return 0
        // This library picks for the connection itself, and its first place may be a file on the phone.
        if (PlaybackHooks.resolver?.handles(e.variants[0].url) == true) return 0
        // Known sizes first: the sharpest working version at 720p or below.
        e.variants.indices.filter { com.zapline.iptv.data.Health[e.variants[it].url]?.let { s -> s.ok && s.height in 1..760 } == true }
            .maxByOrNull { com.zapline.iptv.data.Health[e.variants[it].url]!!.score }?.let { return it }
        val saverOrder = mapOf(1 to 0, 2 to 1, 4 to 2, 0 to 3, 3 to 4)
        return e.variants.indices.minByOrNull { saverOrder[ChannelNames.qualityRank(e.variants[it].name) % 10] ?: 5 } ?: 0
    }

    private fun checkHealth() {
        val p = player ?: return
        val now = android.os.SystemClock.elapsedRealtime()
        if (hooked) sampleSpeed(p)
        // Kept as it goes, so the place isn't lost if the phone dies or Android closes the app.
        if (isVod && p.isPlaying && now - keptAt > 10_000) { keptAt = now; saveProgress(ticking = true) }
        if (!p.playWhenReady || error != null || p.playbackState == Player.STATE_IDLE || p.playbackState == Player.STATE_ENDED) {
            stallSince = 0; frozenSince = 0; return
        }
        if (p.playbackState == Player.STATE_BUFFERING) {
            healthySince = 0
            // Films: opening deep into a big file (reading its index at the end, then jumping) can take a while on a
            // slow server; don't mistake that for a frozen stream. Live: 12 s of buffering means it's stuck.
            val limit = if (isVod) 45_000L else 12_000L
            if (stallSince == 0L) stallSince = now else if (now - stallSince > limit) reconnect()
            return
        }
        stallSince = 0
        if (p.playbackState == Player.STATE_READY && p.isPlaying) {
            val pos = p.currentPosition
            if (pos == lastPosition) {
                if (frozenSince == 0L) frozenSince = now else if (now - frozenSince > 8_000) reconnect()
            } else {
                frozenSince = 0; lastPosition = pos
                if (healthySince == 0L) healthySince = now else if (now - healthySince > 60_000) reconnects = 0
            }
        }
    }

    private var keptAt = 0L

    /** Reload the stream; after repeated stalls move to another version; after that, stop and say so. */
    private fun reconnect() {
        stallSince = 0; frozenSince = 0; lastPosition = -1
        reconnects++
        val n = entry?.variants?.size ?: 0
        when {
            reconnects > 3 -> {
                player?.stop()
                error = "This stream keeps freezing." + if (n > 1) " Tried other versions too." else ""
            }
            reconnects >= 2 && n > 1 -> {
                val next = (variantIndex + 1) % n
                status = "Stream froze, switching to ${ChannelNames.versionLabel(entry!!.variants[next].name)}"
                saveProgress(); playVariant(next)
            }
            else -> {
                status = "Stream froze, reconnecting"
                saveProgress(); channel?.let { start(it) }
            }
        }
    }

    /** Live channel with catch-up: replay the current programme from its start, as a seekable item after this one. */
    fun canStartOver(p: Programme?): Boolean {
        val e = entry ?: return false
        if (p == null || isVod) return false
        return com.zapline.iptv.data.Catchup.playEntry(e.key, e.name, e.variants, p, prefs.xtTimezone) != null
    }

    fun startOver(p: Programme): Boolean {
        val e = entry ?: return false
        val ce = com.zapline.iptv.data.Catchup.playEntry(e.key, e.name, e.variants, p, prefs.xtTimezone) ?: return false
        PlayQueue.items = items.toMutableList().apply { add(index + 1, ce) }
        play(index + 1, recordRecent = false)
        return true
    }

    fun step(delta: Int) {
        val n = items.size
        if (n == 0) return
        play(((index + delta) % n + n) % n)
    }

    fun retry() = play(index, recordRecent = false)

    /** Switch to version [v] (from the versions list), keeping the position for films and episodes. */
    fun pickVersion(v: Int) {
        val n = entry?.variants?.size ?: return
        if (v in 0 until n && v != variantIndex) { status = null; saveProgress(); playVariant(v) }
    }

    fun cycleVersion() {
        val n = entry?.variants?.size ?: return
        if (n > 1) { status = null; saveProgress(); playVariant((variantIndex + 1) % n) }
    }

    internal fun playVariant(v: Int) {
        val e = entry ?: return
        authStage = 0; uaIndex = 0; currentUa = null
        variantIndex = v.coerceIn(0, e.variants.size - 1)
        val ch = e.variants[variantIndex]
        triedAlternate = false
        refetched = false
        useHls = looksLikeHls(ch.url)
        start(ch)
    }

    /** This version plays: note its picture and sound, so the best working version is tried first next time. */
    private fun recordHealth() {
        val p = player ?: return
        val url = channel?.url ?: return
        handler.postDelayed({
            if (player !== p || channel?.url != url) return@postDelayed
            val v = p.videoFormat; val a = p.audioFormat
            com.zapline.iptv.data.Health.markWatched(
                url, v?.width ?: 0, v?.height ?: 0, v?.frameRate?.takeIf { it > 0 } ?: 0f,
                codecLabel(v?.sampleMimeType), codecLabel(a?.sampleMimeType), a?.channelCount?.takeIf { it > 0 } ?: 0,
                listOfNotNull(v?.averageBitrate, v?.peakBitrate, v?.bitrate).firstOrNull { it > 0 } ?: 0,
            )
        }, 1_500)   // formats settle a moment after the first frame
    }

    private fun codecLabel(mime: String?): String? = when (mime) {
        MimeTypes.VIDEO_H264 -> "H.264"; MimeTypes.VIDEO_H265 -> "HEVC"; MimeTypes.VIDEO_MPEG2 -> "MPEG-2"
        MimeTypes.AUDIO_AAC -> "AAC"; MimeTypes.AUDIO_AC3 -> "Dolby Digital"; MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_E_AC3_JOC -> "Dolby Digital+"
        MimeTypes.AUDIO_MPEG_L2 -> "MP2"; MimeTypes.AUDIO_MPEG -> "MP3"
        else -> null
    }

    // ---- account busy (connection limit) ----
    /** Shown while waiting for the account to have a free connection; null otherwise. */
    var busyText by mutableStateOf<String?>(null); private set
    /** When the next automatic try happens (elapsedRealtime), 0 when not waiting. */
    var busyRetryAt by mutableStateOf(0L); private set
    private var busyRetries = 0
    private val busyRetry = Runnable {
        busyRetryAt = 0; busyText = null; authStage = 0
        channel?.let { start(it) }
    }

    /**
     * The account's connections are all in use. Often that's our own previous channel still closing on the
     * provider's side (after zapping), so wait a few seconds and try again by itself; give up after a minute.
     */
    private fun waitForFreeConnection(st: XtreamAuth.Status) {
        busyRetries++
        buffering = false
        status = null
        if (busyRetries > 6) {
            busyText = null; busyRetryAt = 0
            error = "Your account is in use on another device (${st.activeConnections} of ${st.maxConnections} " +
                "connection${if (st.maxConnections == 1) "" else "s"}). Stop watching there, then tap Retry."
            return
        }
        val wait = if (busyRetries == 1) 5_000L else 10_000L
        busyText = "Your account is in use (${st.activeConnections} of ${st.maxConnections} connection${if (st.maxConnections == 1) "" else "s"}). " +
            if (busyRetries == 1) "Usually that's the last channel still closing." else "Is something playing on another device?"
        busyRetryAt = android.os.SystemClock.elapsedRealtime() + wait
        handler.removeCallbacks(busyRetry)
        handler.postDelayed(busyRetry, wait)
    }

    fun retryBusyNow() { handler.removeCallbacks(busyRetry); busyRetry.run() }

    fun cancelBusy() {
        handler.removeCallbacks(busyRetry)
        busyRetryAt = 0; busyText = null
        error = "Stopped waiting for a free connection."
    }

    private fun clearBusy() { handler.removeCallbacks(busyRetry); busyRetryAt = 0; busyText = null }

    // ---- provider sign-in recovery ----
    /** 0 = normal, 1 = signed in again, 2+ = trying other player identities. */
    private var authStage = 0
    private var uaIndex = 0
    private var currentUa: String? = null

    private fun start(original: Channel) {
        error = null
        resolveJob?.cancel()
        tracksApplied = false; foreign = false
        val r = PlaybackHooks.resolver
        if (r != null && r.handles(original.url)) { startHooked(r, original); return }
        resolved = null
        // Links downloaded under an older login are pointed at the current one.
        val fixed = XtreamAuth.withCurrentLogin(original.url, prefs)
        val ua = original.userAgent ?: currentUa ?: XtreamAuth.userAgentFor(prefs, fixed)
        currentUa = ua
        val ch = if (fixed != original.url || ua != original.userAgent) original.copy(url = fixed, userAgent = ua) else original
        val resumeAt = if (isVod) try { prefs.resumePosition(original.url) } catch (_: Exception) { 0L } else 0L
        castSink?.let { sink -> entry?.let { sink(it, ch, resumeAt, null) }; return }
        val p = player ?: return
        if (resumeAt > 0) {
            p.setMediaSource(buildSource(ctx, ch, useHls), resumeAt)
            status = "Resuming from ${formatTime(resumeAt)}"
        } else {
            p.setMediaSource(buildSource(ctx, ch, useHls))
        }
        p.prepare()
        p.playWhenReady = !resumePaused
        resumePaused = false
    }

    /** Fetch the link for this version (TorBox), then play it; on failure move to the next version. */
    private fun startHooked(r: PlaybackHooks.Resolver, original: Channel) {
        val e = entry ?: return
        val atIndex = index; val atVariant = variantIndex
        fun same() = index == atIndex && variantIndex == atVariant && entry === e
        resolved = null
        lateJob?.cancel(); subJob?.cancel()
        // Another version of the same film keeps the subtitles that were on; another film starts clean.
        if (lateKey != e.key) { extSubs = emptyList(); extSel = -1; extText = null; subDelayMs = 0; chapters = emptyList(); rates.clear() }
        lateKey = e.key
        tracksApplied = false; lighterOffer = null; stalls.clear(); wasReady = false
        buffering = true
        fetchingLink = true
        status = "Getting it ready…"
        player?.stop()
        resolveJob = scope.launch {
            try {
                // The best version for a phone isn't always one a TV's player knows (its sound, above all).
                if (castSink != null && variantIndex == 0 && tvPicked != e.key) { tvPicked = e.key; status = "Finding a version for the TV…"; val v = PlaybackHooks.extras?.forTv(e); if (same() && v != null && v != 0 && v in e.variants.indices) { playVariant(v); return@launch } }
                val res = withContext(Dispatchers.IO) { r.resolve(e, original) { msg -> handler.post { if (same()) status = msg } } }
                if (!same()) return@launch
                resolved = res
                fetchingLink = false
                status = null
                val ch = res.channel
                castSink?.let { sink -> buffering = false; sink(e, ch, res.resumeMs, res); return@launch }
                val p = player ?: return@launch
                useHls = looksLikeHls(ch.url)
                val src = buildSource(ctx, ch, useHls, counter)
                resumeTarget = res.resumeMs
                if (res.resumeMs > 0) { p.setMediaSource(src, res.resumeMs); status = "Resuming from ${formatTime(res.resumeMs)}" } else p.setMediaSource(src)
                p.prepare()
                p.playWhenReady = !resumePaused
                resumePaused = false
                loadLate(e, res)
            } catch (c: CancellationException) {
                throw c
            } catch (ex: Exception) {
                if (!same()) return@launch
                buffering = false
                fetchingLink = false
                val n = e.variants.size
                val msg = ex.message ?: "Couldn't get this version."
                val out = ex is PlaybackHooks.NoMore
                if (variantIndex + 1 < n && !out) {
                    lastFail = msg; status = "$msg Trying the next one…"
                    playVariant(variantIndex + 1)
                } else { status = null; castFailed?.invoke(msg); error = (if (out) lastFail ?: msg else msg) + (if (out) variantIndex else n).let { k -> if (k > 1) "\nTried all $k versions." else "" }; lastFail = null }
            }
        }
    }
    private var lastFail: String? = null

    private var lateKey: String? = null

    /** Subtitles and chapters, once the film itself is loading. */
    private fun loadLate(e: PlayEntry, res: PlaybackHooks.Resolved) {
        lateJob = scope.launch {
            launch {
                val marks = try { withContext(Dispatchers.IO) { res.chapters?.invoke() }.orEmpty() } catch (c: CancellationException) { throw c } catch (_: Exception) { emptyList() }
                if (marks.size > 1) {
                    chapters = marks
                    var tries = 0
                    while ((player?.duration ?: 0) <= 0 && tries++ < 60) kotlinx.coroutines.delay(500)
                    PlaybackHooks.extras?.chapters(e, marks, player?.duration ?: 0)
                }
            }
            val list = try { withContext(Dispatchers.IO) { res.subtitles?.invoke() }.orEmpty() } catch (c: CancellationException) { throw c } catch (_: Exception) { emptyList() }
            extSubs = list
            if (extSel >= 0 || list.isEmpty()) return@launch
            // Wait to see what the file itself carries: its own subtitles are always in time, so they win.
            var tries = 0
            while (player?.currentTracks?.isEmpty != false && tries++ < 40) kotlinx.coroutines.delay(300)
            val pref = PlaybackHooks.extras?.tracks(e)
            val on = pref?.subtitles ?: (prefs.subtitlesOn || foreign)
            if (on && !hasOwnSubtitles(pref?.subLang)) selectExternal(list.indexOfFirst { pref?.subLang != null && it.lang == pref.subLang }.coerceAtLeast(0), remember = false)
        }
    }

    private fun hasOwnSubtitles(lang: String?): Boolean {
        val want = lang?.take(2) ?: wanted() ?: "en"
        return player?.currentTracks?.groups?.any { g -> g.type == C.TRACK_TYPE_TEXT && (0 until g.length).any { i ->
            val f = g.getTrackFormat(i)
            g.isTrackSupported(i) && f.selectionFlags and C.SELECTION_FLAG_FORCED == 0 && (f.language == null || f.language!!.startsWith(want))
        } } == true
    }

    /** The language to watch in: English unless the settings say otherwise. Null: whatever the file starts with. */
    private fun wanted(): String? = PlaybackHooks.extras?.language ?: isoLang(prefs.audioLang)

    private fun asFileTrack(i: Int, o: TrackOption): FileTrack { val f = o.group.getTrackFormat(o.index); return FileTrack(i.toLong(), FileTrack.Kind.AUDIO, f.language.orEmpty(), f.label.orEmpty(), "", f.channelCount.coerceAtLeast(0), f.selectionFlags and C.SELECTION_FLAG_DEFAULT != 0, false, f.roleFlags and (C.ROLE_FLAG_COMMENTARY or C.ROLE_FLAG_DESCRIBES_VIDEO) != 0) }

    /** What's spoken isn't the language wanted, as far as the file says. */
    private var foreign = false

    /** The show's audio and subtitle choices from last time, and otherwise the right language. */
    private fun applyRemembered() {
        if (tracksApplied || !hooked && !isVod) return
        tracksApplied = true
        val e = entry ?: return
        val p = player ?: return
        foreign = applyAudio(p, PlaybackHooks.extras?.takeIf { hooked }?.tracks(e)).let { it.isNotEmpty() && wanted() != null && it != wanted() }
        // Not in the language wanted: read along, unless that was turned off.
        val t = PlaybackHooks.extras?.takeIf { hooked }?.tracks(e) ?: PlaybackHooks.Tracks()
        if (t.subtitles == null && !prefs.subtitlesOn && extSel < 0 && foreign && hasOwnSubtitles(null)) p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).build()
        t.subtitles?.let { on -> if (extSel < 0) p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !(on && hasOwnSubtitles(t.subLang))).build() }
    }

    /** Starts with the right sound track, and says which language that is ("" when the file doesn't). */
    private fun applyAudio(p: ExoPlayer, t: PlaybackHooks.Tracks?): String {
        val tracks = audioTracks()
        val pick = tracks.firstOrNull { t?.audioLabel != null && it.label == t.audioLabel }
            ?: (if (t?.audioLang == null && wanted() == null) null else FileTracks.best(tracks.mapIndexed(::asFileTrack), tracks.indexOfFirst { it.selected }.toLong(), t?.audioLabel, t?.audioLang, wanted())?.let { tracks[it.id.toInt()] })
        if (pick != null && !pick.selected) p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setOverrideForType(TrackSelectionOverride(pick.group.mediaTrackGroup, pick.index)).build()
        return (pick ?: tracks.firstOrNull { it.selected })?.let { asFileTrack(0, it).tongue }.orEmpty()
    }

    private fun remember(change: (PlaybackHooks.Tracks) -> PlaybackHooks.Tracks) {
        val e = entry ?: return
        val ex = PlaybackHooks.extras?.takeIf { hooked } ?: return
        ex.rememberTracks(e, change(ex.tracks(e) ?: PlaybackHooks.Tracks()))
    }

    /** Downloaded subtitles number [i], or -1 for none. If one doesn't download, the next is tried. */
    fun selectExternal(i: Int, remember: Boolean = true) {
        subJob?.cancel()
        extSel = i; extText = null; subDelayMs = 0
        val s = extSubs.getOrNull(i) ?: run { extSel = -1; return }
        player?.let { p -> p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build() }
        tracksTick++
        if (remember) remember { it.copy(subtitles = true, subLang = s.lang) }
        extLoading = true
        subJob = scope.launch {
            val t = try { withContext(Dispatchers.IO) { PlaybackHooks.extras?.subtitleText(s) } } catch (c: CancellationException) { throw c } catch (_: Exception) { null }
            extLoading = false
            if (t != null && t.cues.isNotEmpty()) extText = t
            else if (i + 1 < extSubs.size && extSubs[i + 1].lang == s.lang) selectExternal(i + 1, remember = false)
            else { extSel = -1; status = "Those subtitles didn't load" }
        }
    }

    fun togglePlay() {
        val p = player ?: return
        if (p.isPlaying) p.pause() else {
            if (p.playbackState == Player.STATE_IDLE) p.prepare()
            // Live: resuming after a pause jumps back to the live edge.
            if (!isVod && p.isCurrentMediaItemLive) p.seekToDefaultPosition()
            p.play()
        }
    }

    fun mute(m: Boolean) {
        muted = m
        player?.volume = if (m) 0f else 1f
    }

    // ---------------------------------------------------------------- errors

    /** What came is a few seconds of "something went wrong", not the film: try the next version, from where it was, and count nothing as watched. */
    private fun dropClip(): Boolean {
        val p = player ?: return false; val e = entry ?: return false; val ch = channel ?: return false
        if (!hooked || !isVod || p.duration <= 0) return false
        val why = PlaybackHooks.extras?.notReal(e, ch, p.duration) ?: return false
        p.stop(); buffering = false
        if (variantIndex + 1 < e.variants.size) { lastFail = why; playVariant(variantIndex + 1); status = "$why Trying another…" }
        else { status = null; error = "$why\nTried every version." }
        return true
    }

    private fun handleError(e: PlaybackException) {
        val p = player ?: return
        val n = entry?.variants?.size ?: 0
        val code = generateSequence<Throwable>(e) { it.cause }.filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()?.responseCode
        val ch = channel
        val hk = hook
        if (hk != null && ch != null) {
            val e2 = entry
            if (!refetched && e2 != null && (code != null || e.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)) {
                refetched = true
                hk.failed(e2, ch)
                saveProgress()
                status = "Link expired, getting a fresh one…"
                start(ch)
                return
            }
            if (e2 != null) hk.failed(e2, ch)
        }
        if (code != null && ch != null && slot == 0 && hk == null && XtreamAuth.isRefusal(code) && recoverRefusal(ch, code)) return
        when {
            e.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW -> { p.seekToDefaultPosition(); p.prepare() }
            // Many IPTV links have no extension: if the container guess was wrong, try the other one once.
            !triedAlternate && e.errorCode in formatErrors -> {
                triedAlternate = true
                useHls = !useHls
                channel?.let { start(it) }
            }
            // This version is dead: quietly move to the next version of the same channel.
            variantIndex + 1 < n -> {
                channel?.let { com.zapline.iptv.data.Health.markFailed(it.url, describe(e), busy = code != null && XtreamAuth.isRefusal(code)) }
                val next = entry!!.variants[variantIndex + 1]
                status = "That version failed, trying ${ChannelNames.versionLabel(next.name)}"
                playVariant(variantIndex + 1)
            }
            else -> {
                status = null
                channel?.let { com.zapline.iptv.data.Health.markFailed(it.url, describe(e), busy = code != null && XtreamAuth.isRefusal(code)) }
                error = describe(e) + if (n > 1) "\nTried all $n versions." else ""
            }
        }
    }

    private val formatErrors = setOf(
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
        PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
        PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
    )

    /**
     * The provider refused the stream. First sign in again (panels often forget a player after an update or
     * a while idle), then try other common player identities. Returns false when out of ideas.
     */
    private fun recoverRefusal(ch: Channel, code: Int): Boolean {
        val xtream = XtreamAuth.creds(prefs) != null && XtreamAuth.isXtreamStream(ch.url)
        // A user agent written into the playlist itself is the provider's own instruction; don't second-guess it.
        if (!xtream && ch.userAgent != null) return false
        val playingIndex = index; val playingVariant = variantIndex
        fun stillSame() = index == playingIndex && variantIndex == playingVariant && player != null
        when {
            authStage == 0 && xtream -> {
                authStage = 1
                status = "Signing in to your provider again…"
                buffering = true
                val ua = currentUa ?: DEFAULT_USER_AGENT
                Thread {
                    val st = XtreamAuth.login(prefs, ua, force = true)
                    handler.post {
                        if (!stillSame()) return@post
                        if (!st.ok) { buffering = false; status = null; error = st.message }
                        else if (st.full) waitForFreeConnection(st)
                        else channel?.let { start(it) }
                    }
                }.start()
                return true
            }
            // Signed in fine, still refused, and the provider says every connection is taken: wait for one.
            xtream && XtreamAuth.lastStatus?.full == true -> {
                waitForFreeConnection(XtreamAuth.lastStatus!!)
                return true
            }
            uaIndex + 1 < XtreamAuth.userAgents.size -> {
                authStage = maxOf(authStage, 2)
                uaIndex++
                currentUa = XtreamAuth.userAgents[uaIndex]
                status = "Provider refused (HTTP $code), trying another way in…"
                channel?.let { start(it.copy(userAgent = null)) }
                return true
            }
            else -> return false
        }
    }

    private fun describe(e: PlaybackException): String {
        val http = generateSequence<Throwable>(e) { it.cause }.filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()
        return when (e.errorCode) {
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> when (http?.responseCode) {
                in 401..403, 405, 406, 407, 429, in 451..470, 509, 511 ->
                    if (slot > 0) "Your provider refused a second stream. Many accounts only allow one connection at a time."
                    else "Your provider refused this stream (HTTP ${http?.responseCode}), even after signing in again. " +
                        "The account may be at its connection limit (another device watching?), or the provider has blocked this channel."
                404 -> "This channel isn't available on the server right now."
                else -> "The server returned an error (HTTP ${http?.responseCode ?: "?"})."
            }
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED -> "Couldn't connect to the stream."
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> "The stream timed out."
            PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED -> "Plain-http streams are blocked on this device."
            in 3000..3999 -> "This stream's format isn't recognised."
            in 4000..4999 -> "This phone can't decode this stream's video or audio."
            in 6000..6999 -> "This stream is DRM-protected."
            else -> "Playback failed (${e.errorCodeName})."
        }
    }

    // ---------------------------------------------------------------- progress

    fun saveProgress(finished: Boolean = false, ticking: Boolean = false) {
        val p = player ?: return
        if (!isVod) return
        val url = channel?.url ?: return
        val dur = p.duration
        if (dur <= 0) return
        val e = entry
        val ex = PlaybackHooks.extras
        if (hooked && e != null && ex != null) {
            val ch = channel!!; val at = if (finished) dur else p.currentPosition
            // Writing it out takes a moment: while the film runs, not on the thread that draws.
            if (ticking) scope.launch(Dispatchers.IO) { try { ex.progress(e, ch, at, dur) } catch (_: Exception) {} } else try { ex.progress(e, ch, at, dur) } catch (_: Exception) {}
            return
        }
        try { prefs.saveResume(url, if (finished) dur else p.currentPosition, dur) } catch (_: Exception) {}
    }

    // ---------------------------------------------------------------- tracks

    private fun options(type: Int, label: (Format) -> String): List<TrackOption> {
        val p = player ?: return emptyList()
        val out = ArrayList<TrackOption>()
        for (g in p.currentTracks.groups) {
            if (g.type != type) continue
            for (i in 0 until g.length) {
                if (!g.isTrackSupported(i)) continue
                out += TrackOption(label(g.getTrackFormat(i)), g, i, g.isTrackSelected(i))
            }
        }
        // Several identical labels ("English", "English") get numbered so they can be told apart.
        val counts = out.groupingBy { it.label }.eachCount()
        val seen = HashMap<String, Int>()
        return out.map { o -> if ((counts[o.label] ?: 0) > 1) o.copy(label = "${o.label} ${(seen.merge(o.label, 1, Int::plus))}") else o }
    }

    fun audioTracks() = options(C.TRACK_TYPE_AUDIO) { f ->
        val lang = langName(f.language) ?: f.label ?: "Audio"
        val ch = when (f.channelCount) { 1 -> "mono"; 2 -> "stereo"; 6 -> "5.1"; 8 -> "7.1"; else -> null }
        listOfNotNull(f.label?.takeIf { it != lang }?.let { "$lang, $it" } ?: lang, ch).joinToString(", ")
    }

    fun textTracks() = options(C.TRACK_TYPE_TEXT) { f ->
        val lang = langName(f.language) ?: f.label ?: "Subtitles"
        val cc = f.sampleMimeType == MimeTypes.APPLICATION_CEA608 || f.sampleMimeType == MimeTypes.APPLICATION_CEA708
        if (cc) "$lang (closed captions)" else lang
    }

    fun videoTracks() = options(C.TRACK_TYPE_VIDEO) { f ->
        val res = if (f.height > 0) "${f.height}p" else "Video"
        val br = if (f.bitrate > 0) "%.1f Mbps".format(f.bitrate / 1_000_000f) else null
        listOfNotNull(res, br).joinToString(", ")
    }

    val subtitlesOn: Boolean get() = extSel >= 0 || player?.trackSelectionParameters?.disabledTrackTypes?.contains(C.TRACK_TYPE_TEXT) == false

    /** null turns subtitles off. */
    fun selectText(o: TrackOption?) {
        val p = player ?: return
        val b = p.trackSelectionParameters.buildUpon()
        subJob?.cancel(); extSel = -1; extText = null
        remember { it.copy(subtitles = o != null, subLang = o?.group?.getTrackFormat(o.index)?.language ?: it.subLang) }
        if (o == null) b.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).clearOverridesOfType(C.TRACK_TYPE_TEXT)
        else b.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).setOverrideForType(TrackSelectionOverride(o.group.mediaTrackGroup, o.index))
        p.trackSelectionParameters = b.build()
        tracksTick++
    }

    /** Subtitles on with the best default track (quick CC button). */
    fun subtitlesDefault(on: Boolean) {
        val p = player ?: return
        if (!on) { subJob?.cancel(); extSel = -1; extText = null }
        else if (extSubs.isNotEmpty() && !hasOwnSubtitles(null)) { selectExternal(0); return }
        remember { it.copy(subtitles = on) }
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !on).clearOverridesOfType(C.TRACK_TYPE_TEXT).build()
        tracksTick++
    }

    fun selectAudio(o: TrackOption) {
        val p = player ?: return
        remember { it.copy(audioLang = o.group.getTrackFormat(o.index).language, audioLabel = o.label) }
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setOverrideForType(TrackSelectionOverride(o.group.mediaTrackGroup, o.index)).build()
        tracksTick++
    }

    /** null = automatic quality. */
    fun selectVideo(o: TrackOption?) {
        val p = player ?: return
        val b = p.trackSelectionParameters.buildUpon()
        if (o == null) b.clearOverridesOfType(C.TRACK_TYPE_VIDEO)
        else b.setOverrideForType(TrackSelectionOverride(o.group.mediaTrackGroup, o.index))
        p.trackSelectionParameters = b.build()
        tracksTick++
    }

    val videoAuto: Boolean
        get() = player?.trackSelectionParameters?.overrides?.keys?.none { it.type == C.TRACK_TYPE_VIDEO } != false

    fun setSpeed(s: Float) { player?.setPlaybackSpeed(s) }
    val speed: Float get() = player?.playbackParameters?.speed ?: 1f

    /** Technical details for the stream info panel. */
    fun streamInfo(): List<Pair<String, String>> {
        val p = player ?: return emptyList()
        val v = p.videoFormat; val a = p.audioFormat
        val out = ArrayList<Pair<String, String>>()
        if (v != null) {
            out += "Resolution" to "${v.width} × ${v.height}" + if (v.frameRate > 0) ", ${"%.0f".format(v.frameRate)} fps" else ""
            out += "Video" to codecName(v.sampleMimeType, v.codecs)
            if (v.bitrate > 0) out += "Bitrate" to "%.1f Mbps".format(v.bitrate / 1_000_000f)
        }
        if (a != null) {
            out += "Audio" to listOfNotNull(codecName(a.sampleMimeType, a.codecs),
                a.channelCount.takeIf { it > 0 }?.let { "$it ch" }, a.sampleRate.takeIf { it > 0 }?.let { "${it / 1000} kHz" }).joinToString(", ")
        }
        out += "Ready ahead" to "%.0f s".format(p.totalBufferedDuration / 1000f)
        if (rates.isNotEmpty()) out += "Connection" to "%.0f Mbps while loading".format(rates.sorted()[rates.size * 3 / 4])
        if (saverActive) out += "Data saver" to "On, up to 720p"
        out += "Container" to if (useHls) "HLS" else "Direct stream"
        channel?.url?.let { u -> try { java.net.URI(u).host }catch (_: Exception) { null } }?.let { out += "Server" to it }
        return out
    }

    companion object {
        fun formatTime(ms: Long): String {
            val s = ms / 1000
            return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
        }

        fun looksLikeHls(url: String): Boolean {
            val u = url.lowercase()
            val path = u.substringBefore('?')
            return path.endsWith(".m3u8") || path.endsWith(".m3u") || "m3u8" in u || "/hls/" in path
        }

        /** Language keys are ISO 639-1 except Ukrainian ("ua"). */
        fun isoLang(code: String): String? = when (code) { "" -> null; "ua" -> "uk"; else -> code }

        private fun langName(code: String?): String? {
            if (code.isNullOrBlank() || code == "und") return null
            val name = Locale.forLanguageTag(code).getDisplayLanguage(Locale.UK)
            return name.takeIf { it.isNotBlank() && !it.equals(code, true) }?.replaceFirstChar { it.uppercase() } ?: code.uppercase()
        }

        private fun codecName(mime: String?, codecs: String?): String = when {
            mime == null -> codecs ?: "Unknown"
            mime.contains("avc") -> "H.264"
            mime.contains("hevc") -> "H.265 / HEVC"
            mime.contains("av01") -> "AV1"
            mime.contains("vp9") -> "VP9"
            mime.contains("mp4a") || mime.contains("aac") -> "AAC"
            mime.contains("eac3") -> "Dolby Digital Plus"
            mime.contains("ac3") -> "Dolby Digital"
            mime.contains("mpeg") && mime.startsWith("audio") -> "MP2/MP3"
            mime.contains("mpeg2") -> "MPEG-2"
            else -> mime.substringAfter('/')
        }

        /** One connection pool for debrid links: jumping around a film reuses the open connection instead of making a new one. */
        private val pool by lazy {
            okhttp3.OkHttpClient.Builder().connectTimeout(12, java.util.concurrent.TimeUnit.SECONDS).readTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
                .connectionPool(okhttp3.ConnectionPool(4, 5, java.util.concurrent.TimeUnit.MINUTES)).build()
        }

        fun buildSource(ctx: Context, ch: Channel, hls: Boolean, counter: androidx.media3.datasource.TransferListener? = null): MediaSource {
            val headers = HashMap<String, String>()
            ch.referrer?.let { headers["Referer"] = it }
            ch.origin?.let { headers["Origin"] = it }
            val http: androidx.media3.datasource.DataSource.Factory = if (counter != null && !hls)
                androidx.media3.datasource.okhttp.OkHttpDataSource.Factory(pool).setUserAgent(ch.userAgent ?: DEFAULT_USER_AGENT).setDefaultRequestProperties(headers).setTransferListener(counter)
            else DefaultHttpDataSource.Factory()
                .setUserAgent(ch.userAgent ?: DEFAULT_USER_AGENT)
                .setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(15_000)
                .setReadTimeoutMs(20_000)
                .setDefaultRequestProperties(headers)
            val ds = DefaultDataSource.Factory(ctx, http)
            return if (hls) {
                HlsMediaSource.Factory(ds)
                    .setAllowChunklessPreparation(true)
                    .createMediaSource(MediaItem.Builder().setUri(ch.url).setMimeType(MimeTypes.APPLICATION_M3U8).build())
            } else {
                // Default TS reader includes CEA-608 captions, so broadcast closed captions can be switched on and off.
                val extractors = DefaultExtractorsFactory().setTsExtractorFlags(
                    DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS
                )
                ProgressiveMediaSource.Factory(ds, extractors).createMediaSource(MediaItem.fromUri(ch.url))
            }
        }
    }
}
