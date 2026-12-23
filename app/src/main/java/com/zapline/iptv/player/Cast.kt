package com.zapline.iptv.player

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.mediarouter.media.MediaRouteSelector
import androidx.mediarouter.media.MediaRouter
import com.zapline.iptv.model.Channel
import com.google.android.gms.cast.CastMediaControlIntent
import com.google.android.gms.cast.HlsSegmentFormat
import com.google.android.gms.cast.HlsVideoSegmentFormat
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaLoadRequestData
import com.google.android.gms.cast.MediaMetadata
import com.google.android.gms.cast.MediaStatus
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastOptions
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.OptionsProvider
import com.google.android.gms.cast.framework.SessionManagerListener
import com.google.android.gms.cast.framework.SessionProvider
import com.google.android.gms.cast.framework.media.CastMediaOptions
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import com.google.android.gms.common.images.WebImage

/** Uses Google's Default Media Receiver, so no receiver app has to be registered. */
class CastOptionsProvider : OptionsProvider {
    override fun getCastOptions(context: Context): CastOptions {
        // Zapline shows its own casting notification from CastService (which also keeps the relay running with
        // the screen off), so the framework's one is turned off to avoid two.
        val media = CastMediaOptions.Builder().setNotificationOptions(null).build()
        return CastOptions.Builder()
            .setReceiverApplicationId(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID)
            .setStopReceiverApplicationWhenEndingSession(true)
            .setCastMediaOptions(media)
            .build()
    }

    override fun getAdditionalSessionProviders(context: Context): List<SessionProvider>? = null
}

/**
 * Chromecast / Google TV casting with our own device picker (no AppCompat dialogs).
 * On phones without Google Play services [available] is false and casting is hidden.
 */
class Caster(ctx: Context, private val onConnected: (Boolean) -> Unit) {
    enum class State { IDLE, CONNECTING, LOADING, BUFFERING, PLAYING, PAUSED, ERROR }

    class Device(val id: String, val name: String, val description: String?, val connecting: Boolean, val selected: Boolean, internal val tv: com.zapline.iptv.cast.Tv? = null)

    internal val app = ctx.applicationContext
    private val cast: CastContext? = try { CastContext.getSharedInstance(app) } catch (_: Throwable) { null }
    private val router: MediaRouter? = if (cast == null) null else try { MediaRouter.getInstance(app) } catch (_: Throwable) { null }
    private val selector: MediaRouteSelector? = try { cast?.mergedSelector } catch (_: Throwable) { null }
        ?: try { MediaRouteSelector.Builder().addControlCategory(CastMediaControlIntent.categoryForCast(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID)).build() } catch (_: Throwable) { null }

    /** Google Cast needs Play services; TVs like LG's don't (see [TvLink]). */
    val available get() = cast != null && router != null && selector != null || film

    var devices by mutableStateOf<List<Device>>(emptyList()); private set
    var deviceName by mutableStateOf<String?>(null); private set
    var state by mutableStateOf(State.IDLE); private set
    var message by mutableStateOf<String?>(null); private set
    var scanning by mutableStateOf(false); private set
    /** Title on the TV right now. */
    var nowTitle by mutableStateOf<String?>(null); private set
    var positionMs by mutableStateOf(0L); private set
    var durationMs by mutableStateOf(0L); private set
    /** A film or episode is up, not a live channel: only those can go to TVs without Google Cast. */
    var film = false
    /** The film on the TV ended by itself (Google Cast; [TvLink] sees to its own). */
    var onFinished: (() -> Unit)? = null
    /** Where the film on the TV is, now and then, to be saved. */
    var onPlace: ((Long, Long) -> Unit)? = null
    val onTv get() = TvLink.session != null
    /** Turned off with the TV's own remote, or played to the end: "play" puts it on again. */
    var stopped by mutableStateOf(false); private set
    private var wasTv = false

    private var loadedUrl: String? = null
    private var client: RemoteMediaClient? = null

    // ------------------------------------------------------------------ discovery

    private val routerCallback = object : MediaRouter.Callback() {
        override fun onRouteAdded(r: MediaRouter, route: MediaRouter.RouteInfo) = refreshDevices()
        override fun onRouteRemoved(r: MediaRouter, route: MediaRouter.RouteInfo) = refreshDevices()
        override fun onRouteChanged(r: MediaRouter, route: MediaRouter.RouteInfo) = refreshDevices()
        override fun onRouteSelected(r: MediaRouter, route: MediaRouter.RouteInfo, reason: Int) = refreshDevices()
        override fun onRouteUnselected(r: MediaRouter, route: MediaRouter.RouteInfo, reason: Int) = refreshDevices()
    }

    private val tvs = java.util.concurrent.ConcurrentHashMap<String, com.zapline.iptv.cast.Tv>()
    @Volatile private var finder: Any? = null
    private val ui = android.os.Handler(android.os.Looper.getMainLooper())

    /** Back on this screen after a while: the TV may have been let go of meanwhile. */
    fun sync() { if (wasTv && !onTv) { wasTv = false; quiet = client != null; detached(null); quiet = false } }

    fun startScan() {
        if (film) { val me = Any(); finder = me; scanning = true
            kotlin.concurrent.thread(isDaemon = true, name = "tv-find") { TvLink.find(app, { finder !== me }) { t -> tvs[t.id] = t; ui.post { refreshDevices() } } } }
        refreshDevices()
        val r = router ?: return; val s = selector ?: return
        try {
            r.addCallback(s, routerCallback, MediaRouter.CALLBACK_FLAG_PERFORM_ACTIVE_SCAN or MediaRouter.CALLBACK_FLAG_REQUEST_DISCOVERY)
            scanning = true
            refreshDevices()
        } catch (_: Throwable) {}
    }

    fun stopScan() {
        finder = null
        try { router?.removeCallback(routerCallback) } catch (_: Throwable) {}
        scanning = false
    }

    private fun refreshDevices() {
        val own = if (film) tvs.values.map { Device("tv:" + it.id, it.name, "The TV's own player · plays most files", false, false, it) }.sortedBy { it.name.lowercase() } else emptyList()
        val r = router; val s = selector
        if (r == null || s == null) { devices = own; return }
        devices = own + try {
            r.routes.filter { !it.isDefaultOrBluetooth && it.isEnabled && it.matchesSelector(s) }.map {
                Device(it.id, it.name, (it.description?.takeIf { d -> d.isNotBlank() } ?: "Google Cast") + (if (own.isNotEmpty()) " · fewer file types" else ""), it.connectionState == MediaRouter.RouteInfo.CONNECTION_STATE_CONNECTING, it.isSelected)
            }.sortedBy { it.name.lowercase() }
        } catch (_: Throwable) { emptyList() }
    }

    fun connect(d: Device) {
        d.tv?.let { tv ->
            if (client != null) { quiet = true; endGoogle(); quiet = false }
            state = State.CONNECTING; message = null; deviceName = tv.name
            TvLink.listener = tvListener; TvLink.connect(app, tv); onConnected(true); return
        }
        if (onTv) { quiet = true; TvLink.disconnect(); quiet = false }
        val r = router ?: return
        val route = r.routes.firstOrNull { it.id == d.id } ?: return
        state = State.CONNECTING; message = null; deviceName = d.name
        try { r.selectRoute(route) } catch (e: Throwable) { state = State.ERROR; message = "Couldn't connect to ${d.name}" }
    }

    /** Changing from one TV to another: the phone shouldn't start playing in between. */
    private var quiet = false

    fun disconnect() { if (onTv) TvLink.disconnect() else endGoogle() }

    private fun endGoogle() {
        try { cast?.sessionManager?.endCurrentSession(true) } catch (_: Throwable) {}
        try { router?.unselect(MediaRouter.UNSELECT_REASON_STOPPED) } catch (_: Throwable) {}
    }

    // ------------------------------------------------------------------ session

    private val remoteCallback = object : RemoteMediaClient.Callback() {
        override fun onStatusUpdated() = updateFromRemote()
    }

    private val listener = object : SessionManagerListener<CastSession> {
        override fun onSessionStarted(s: CastSession, id: String) = attached(s)
        override fun onSessionResumed(s: CastSession, wasSuspended: Boolean) = attached(s)
        override fun onSessionEnded(s: CastSession, error: Int) = left(null)
        override fun onSessionStarting(s: CastSession) { state = State.CONNECTING; deviceName = s.castDevice?.friendlyName ?: deviceName }
        override fun onSessionStartFailed(s: CastSession, error: Int) = left("Couldn't connect to the TV. Check it's on the same Wi-Fi.")
        override fun onSessionEnding(s: CastSession) {}
        override fun onSessionResuming(s: CastSession, id: String) {}
        override fun onSessionResumeFailed(s: CastSession, error: Int) = left(null)
        override fun onSessionSuspended(s: CastSession, reason: Int) { state = State.CONNECTING; message = "Reconnecting to the TV…" }
    }

    private fun attached(s: CastSession) {
        deviceName = s.castDevice?.friendlyName ?: "TV"
        client?.unregisterCallback(remoteCallback)
        client = s.remoteMediaClient?.also { it.registerCallback(remoteCallback) }
        if (state == State.CONNECTING || state == State.IDLE) state = State.LOADING
        message = null
        CastService.show(app, deviceName ?: "TV", nowTitle)
        onConnected(true)
    }

    /** Google Cast let go. When that's because the film moved to a TV's own player, nothing else changes. */
    private fun left(msg: String?) { if (onTv) { client?.unregisterCallback(remoteCallback); client = null } else detached(msg) }

    private fun detached(msg: String?) {
        client?.unregisterCallback(remoteCallback)
        client = null
        val was = deviceName != null && state != State.IDLE
        deviceName = null; loadedUrl = null; nowTitle = null
        state = if (msg != null) State.ERROR else State.IDLE
        message = msg
        CastProxy.stopLive()
        CastService.stop(app)
        positionMs = 0; durationMs = 0; stopped = false
        if (!quiet && (was || msg == null)) onConnected(false)
    }

    val connected: Boolean get() = client != null || onTv

    private val tvListener: (com.zapline.iptv.cast.TvSession.Status) -> Unit = { x -> fromTv(x) }
    private fun fromTv(x: com.zapline.iptv.cast.TvSession.Status) {
        val s = TvLink.session ?: run { wasTv = false; return detached(null) }
        wasTv = true; stopped = x.state == com.zapline.iptv.cast.TvSession.State.STOPPED || x.state == com.zapline.iptv.cast.TvSession.State.FINISHED
        deviceName = s.tv.name; positionMs = x.positionMs; durationMs = x.durationMs; message = x.message; x.title?.let { nowTitle = it }
        state = when (x.state) {
            com.zapline.iptv.cast.TvSession.State.LOADING -> if (x.positionMs > 0 && x.durationMs > 0) State.BUFFERING else State.LOADING
            com.zapline.iptv.cast.TvSession.State.PLAYING -> State.PLAYING
            com.zapline.iptv.cast.TvSession.State.PAUSED, com.zapline.iptv.cast.TvSession.State.STOPPED, com.zapline.iptv.cast.TvSession.State.FINISHED -> State.PAUSED
            com.zapline.iptv.cast.TvSession.State.ERROR, com.zapline.iptv.cast.TvSession.State.LOST -> State.ERROR
            else -> State.IDLE
        }
    }
    private val ticker = object : Runnable { override fun run() {
        client?.let { c -> try { if (c.hasMediaSession()) { positionMs = c.approximateStreamPosition; durationMs = c.streamDuration.coerceAtLeast(0); if (film && state == State.PLAYING && durationMs > 0 && ++ticks % 5 == 0) onPlace?.invoke(positionMs, durationMs) } } catch (_: Throwable) {} }
        ui.postDelayed(this, 1_000)
    } }
    private var ticks = 0

    fun start() {
        ui.removeCallbacks(ticker); ui.post(ticker)
        TvLink.listener = tvListener; if (onTv) fromTv(TvLink.status)
        val sm = cast?.sessionManager ?: return
        kotlin.concurrent.thread(isDaemon = true) { try { CastProxy.port() } catch (_: Exception) {} }   // bind off the main thread
        try {
            sm.addSessionManagerListener(listener, CastSession::class.java)
            sm.currentCastSession?.takeIf { it.isConnected }?.let { attached(it) }
        } catch (_: Throwable) {}
    }

    fun stop() {
        ui.removeCallbacks(ticker); if (TvLink.listener === tvListener) TvLink.listener = null
        try { cast?.sessionManager?.removeSessionManagerListener(listener, CastSession::class.java) } catch (_: Throwable) {}
        stopScan()
    }

    // ------------------------------------------------------------------ playback

    private var lastChannelUrl: String? = null

    /**
     * Sends [ch] to the TV. Live TS streams go through the phone ([CastProxy]) and become HLS;
     * HLS is relayed with CORS; films go direct unless the provider needs special headers.
     */
    fun load(ch: Channel, title: String, live: Boolean, positionMs: Long, force: Boolean = false) {
        val c = client ?: return
        if (!force && ch.url == lastChannelUrl && state != State.ERROR && state != State.IDLE) return
        lastChannelUrl = ch.url
        val needsHeaders = !ch.userAgent.isNullOrBlank() || !ch.referrer.isNullOrBlank() || !ch.origin.isNullOrBlank()
        val kind = CastProxy.kindOf(ch.url, live)
        val prepared = if (kind == CastProxy.Kind.FILE && !needsHeaders) null else try { CastProxy.prepare(ch, live) } catch (_: Exception) { null }
        if (prepared == null && kind == CastProxy.Kind.LIVE_TS) {
            CastProxy.stopLive()
            state = State.ERROR
            message = "Live channels are sent to the TV through this phone, so the phone needs to be on the same Wi-Fi as the TV."
            return
        }
        val url = prepared?.url ?: ch.url
        val meta = MediaMetadata(if (live) MediaMetadata.MEDIA_TYPE_GENERIC else MediaMetadata.MEDIA_TYPE_MOVIE).apply {
            putString(MediaMetadata.KEY_TITLE, title)
            putString(MediaMetadata.KEY_SUBTITLE, if (live) "Live · Zapline" else "Zapline")
            ch.logo?.takeIf { it.startsWith("http") }?.let { try { addImage(WebImage(android.net.Uri.parse(it))) } catch (_: Exception) {} }
        }
        val info = MediaInfo.Builder(url)
            .setStreamType(if (live) MediaInfo.STREAM_TYPE_LIVE else MediaInfo.STREAM_TYPE_BUFFERED)
            .setContentType(if (prepared != null && prepared.kind != CastProxy.Kind.FILE) "application/x-mpegURL" else mimeOf(ch.url))
            .setMetadata(meta)
            .apply {
                if (prepared?.kind == CastProxy.Kind.LIVE_TS) {
                    setHlsSegmentFormat(HlsSegmentFormat.TS)
                    setHlsVideoSegmentFormat(HlsVideoSegmentFormat.MPEG2_TS)
                }
            }
            .build()
        state = State.LOADING; message = null; nowTitle = title; loadedUrl = url
        deviceName?.let { CastService.show(app, it, title) }
        try {
            c.load(MediaLoadRequestData.Builder().setMediaInfo(info).setAutoplay(true)
                .setCurrentTime(if (live) 0 else positionMs).build())
                .setResultCallback { r ->
                    if (!r.status.isSuccess && loadedUrl == url) {
                        state = State.ERROR
                        message = failureText(live, prepared?.kind)
                    }
                }
        } catch (e: Throwable) {
            state = State.ERROR; message = "Couldn't send this to the TV"
        }
    }

    private fun failureText(live: Boolean, kind: CastProxy.Kind?) = when {
        live -> "The TV couldn't play this channel. Try another version, or a different channel. " +
            "Chromecasts play H.264 video with AAC audio; some HD/4K channels use formats they can't decode."
        kind == null -> "The TV couldn't play this file. Chromecasts handle MP4 best; some MKV or AVI files won't play."
        else -> "The TV couldn't play this."
    }

    private fun updateFromRemote() {
        val s = client?.mediaStatus ?: return
        state = when (s.playerState) {
            MediaStatus.PLAYER_STATE_PLAYING -> State.PLAYING
            MediaStatus.PLAYER_STATE_PAUSED -> State.PAUSED
            MediaStatus.PLAYER_STATE_BUFFERING -> State.BUFFERING
            MediaStatus.PLAYER_STATE_LOADING -> State.LOADING
            MediaStatus.PLAYER_STATE_IDLE -> when (s.idleReason) {
                MediaStatus.IDLE_REASON_ERROR -> { message = failureText(s.mediaInfo?.streamType == MediaInfo.STREAM_TYPE_LIVE, CastProxy.Kind.HLS); State.ERROR }
                MediaStatus.IDLE_REASON_FINISHED -> { if (state != State.IDLE && film) { if (durationMs > 0) onPlace?.invoke(durationMs, durationMs); onFinished?.invoke() }; State.IDLE }
                else -> if (state == State.LOADING) State.LOADING else State.IDLE
            }
            else -> state
        }
        if (state == State.PLAYING) message = null
    }

    fun failed(m: String) { state = State.ERROR; message = m }

    fun togglePause() {
        if (onTv) return TvLink.toggle()
        val c = client ?: return
        try { if (state == State.PLAYING || state == State.BUFFERING) c.pause() else c.play() } catch (_: Throwable) {}
    }

    fun seekTo(ms: Long) {
        if (onTv) return TvLink.seekTo(ms)
        try { client?.seek(com.google.android.gms.cast.MediaSeekOptions.Builder().setPosition(ms.coerceAtLeast(0)).build()); positionMs = ms } catch (_: Throwable) {}
    }

    fun seekBy(ms: Long) {
        if (onTv) return TvLink.seekBy(ms)
        val c = client ?: return
        try {
            c.seek(com.google.android.gms.cast.MediaSeekOptions.Builder().setPosition((c.approximateStreamPosition + ms).coerceAtLeast(0)).build())
        } catch (_: Throwable) {}
    }

    fun setVolumeStep(up: Boolean) {
        if (onTv) return TvLink.louder(up)
        val s = try { cast?.sessionManager?.currentCastSession } catch (_: Throwable) { null } ?: return
        try { s.volume = (s.volume + if (up) 0.05 else -0.05).coerceIn(0.0, 1.0) } catch (_: Throwable) {}
    }

    companion object {
        fun mimeOf(url: String): String {
            val path = url.substringBefore('?').lowercase()
            return when {
                path.endsWith(".m3u8") || path.contains("m3u8") -> "application/x-mpegURL"
                path.endsWith(".mpd") -> "application/dash+xml"
                path.endsWith(".mp4") || path.endsWith(".m4v") -> "video/mp4"
                path.endsWith(".mkv") -> "video/x-matroska"
                path.endsWith(".webm") -> "video/webm"
                path.endsWith(".ts") -> "video/mp2t"
                else -> "video/mp4"
            }
        }
    }
}
