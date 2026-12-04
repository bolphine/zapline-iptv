package com.zapline.iptv.stream.tv

import android.os.Build
import android.os.Bundle
import android.view.Display
import android.view.KeyEvent
import android.view.Surface
import android.view.SurfaceView
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import com.zapline.iptv.data.Prefs
import com.zapline.iptv.player.Pane
import com.zapline.iptv.player.PlayQueue
import com.zapline.iptv.player.PlayerHost
import com.zapline.iptv.player.PlayerTuning
import com.zapline.iptv.stream.StreamSettings
import com.zapline.iptv.ui.ZaplineTheme
import kotlin.math.abs
import kotlin.math.roundToInt

/** Panels over the TV picture. */
enum class TvPanel { NONE, AUDIO, SUBTITLES, SOURCE, PICTURE }

/** What the TV player screen shows, plus what the remote's keys do. */
class TvPlayerState(val host: PlayerHost) {
    var controls by mutableStateOf(true)
    var panel by mutableStateOf(TvPanel.NONE)
    var lastKey by mutableLongStateOf(0L)
    /** "+30 s" style feedback while skipping with the remote. */
    var seekHint by mutableStateOf<String?>(null)
    var feed = false
}

/**
 * The player on a TV: the same engine as the phone (sources, resume, skip times, audio decoding, audio sync),
 * driven by the remote, and tuned for TV boxes: tunnelled video, audio passed to the TV/soundbar, and the TV
 * switched to the film's frame rate.
 */
@OptIn(UnstableApi::class)
class TvPlayerActivity : ComponentActivity() {
    private lateinit var host: PlayerHost
    private lateinit var ui: TvPlayerState
    private var view: PlayerView? = null
    private var matchFrameRate = true
    private var originalMode = 0
    private var seekRepeat = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (PlayQueue.items.isEmpty()) { finish(); return }
        val st = StreamSettings(this)
        PlayerTuning.tunneling = st.store.getBoolean("tvTunneling", true)
        PlayerTuning.passthrough = st.store.getBoolean("tvPassthrough", true)
        matchFrameRate = st.store.getBoolean("tvFrameRate", true)
        val prefs = Prefs(this)
        val main = Pane(this, prefs, 0)
        host = PlayerHost(prefs, main) { slot -> Pane(this, prefs, slot) }
        ui = TvPlayerState(host).also { it.feed = PlayQueue.feed }
        PlayQueue.feed = false
        main.onEnded = { if (main.index + 1 < main.items.size) host.startUpNext() }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        originalMode = window.attributes.preferredDisplayModeId
        setContent { ZaplineTheme { TvPlayerScreen(ui, onView = { view = it }, onExit = { finish() }) } }
    }

    override fun onStart() {
        super.onStart()
        if (!::host.isInitialized) return
        if (!host.main.unpark()) {
            host.main.create()
            host.main.player?.setVideoChangeFrameRateStrategy(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF)   // we switch the TV's mode ourselves
            host.main.player?.addListener(object : Player.Listener {
                override fun onTracksChanged(tracks: androidx.media3.common.Tracks) { applyFrameRate() }
            })
            host.main.play(host.main.index)
        }
    }

    override fun onStop() {
        super.onStop()
        if (!::host.isInitialized) return
        if (host.main.player != null) host.main.park() else host.main.release()
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::host.isInitialized) host.main.release()
        resetFrameRate()
    }

    // ------------------------------------------------------------------ frame rate

    /** Switch the TV to the film's frame rate (24p films judder at 60 Hz). */
    private fun applyFrameRate() {
        if (!matchFrameRate) return
        val fps = host.main.player?.videoFormat?.frameRate?.takeIf { it > 0 } ?: return
        val surface = (view?.videoSurfaceView as? SurfaceView)?.holder?.surface
        try {
            when {
                Build.VERSION.SDK_INT >= 31 && surface != null && surface.isValid ->
                    surface.setFrameRate(fps, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE, Surface.CHANGE_FRAME_RATE_ALWAYS)
                Build.VERSION.SDK_INT >= 30 && surface != null && surface.isValid ->
                    surface.setFrameRate(fps, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE)
                else -> pickDisplayMode(fps)
            }
        } catch (_: Exception) {}
    }

    /** Older TVs: choose a display mode at the same resolution whose refresh rate is a whole multiple of the film's. */
    private fun pickDisplayMode(fps: Float) {
        @Suppress("DEPRECATION") val d: Display = windowManager.defaultDisplay
        val cur = d.mode
        val best = d.supportedModes.filter { it.physicalWidth == cur.physicalWidth && it.physicalHeight == cur.physicalHeight }
            .filter { m -> val r = m.refreshRate / fps; abs(r - r.roundToInt()) < 0.01f && r.roundToInt() >= 1 }
            .minByOrNull { it.refreshRate } ?: return
        if (best.modeId != cur.modeId) window.attributes = window.attributes.apply { preferredDisplayModeId = best.modeId }
    }

    private fun resetFrameRate() {
        try {
            val surface = (view?.videoSurfaceView as? SurfaceView)?.holder?.surface
            if (Build.VERSION.SDK_INT >= 30 && surface != null && surface.isValid) surface.setFrameRate(0f, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)
            if (window.attributes.preferredDisplayModeId != originalMode) window.attributes = window.attributes.apply { preferredDisplayModeId = originalMode }
        } catch (_: Exception) {}
    }

    // ------------------------------------------------------------------ remote

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (!::host.isInitialized) return super.dispatchKeyEvent(event)
        ui.lastKey = android.os.SystemClock.elapsedRealtime()
        val p = host.main.player
        val down = event.action == KeyEvent.ACTION_DOWN
        // Media keys always work.
        when (event.keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE -> { if (down) host.main.togglePlay(); return true }
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { if (down) seek(30_000); return true }
            KeyEvent.KEYCODE_MEDIA_REWIND -> { if (down) seek(-10_000); return true }
            KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_CHANNEL_UP -> { if (down) host.main.step(1); return true }
            KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_CHANNEL_DOWN -> { if (down) host.main.step(-1); return true }
        }
        if (ui.panel != TvPanel.NONE || ui.controls) {
            if (event.keyCode == KeyEvent.KEYCODE_BACK && down) {
                if (ui.panel != TvPanel.NONE) ui.panel = TvPanel.NONE else ui.controls = false
                return true
            }
            return super.dispatchKeyEvent(event)     // normal focus movement between the on-screen buttons
        }
        // Picture only (controls hidden): the remote acts directly on playback.
        if (host.upNextAt != 0L || TvSkip.visible) return super.dispatchKeyEvent(event)   // OK presses the focused "Skip"/"Play now"
        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                if (down && event.repeatCount == 0) { host.main.togglePlay(); ui.controls = true }
                return true
            }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (!down) { seekRepeat = 0; return true }
                // Holding skips faster: 10 s, then 30 s, then a minute per step.
                seekRepeat = event.repeatCount
                val step = when { seekRepeat > 20 -> 60_000L; seekRepeat > 6 -> 30_000L; else -> 10_000L }
                seek(if (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) -step else step)
                return true
            }
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (down && ui.feed && p != null) host.main.step(if (event.keyCode == KeyEvent.KEYCODE_DPAD_UP) -1 else 1)
                else if (down) ui.controls = true
                return true
            }
            KeyEvent.KEYCODE_MENU -> { if (down) { ui.controls = true; ui.panel = TvPanel.AUDIO }; return true }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun seek(delta: Long) {
        val p = host.main.player ?: return
        if (!host.main.isVod || p.duration <= 0) return
        val to = (p.currentPosition + delta).coerceIn(0L, p.duration - 1000)
        p.seekTo(to)
        ui.seekHint = (if (delta > 0) "+" else "−") + "${abs(delta) / 1000} s   " + Pane.formatTime(to) + " / " + Pane.formatTime(p.duration)
    }
}

/** Whether a Skip button is on screen (so OK goes to it instead of pausing). */
object TvSkip { @Volatile var visible = false }
