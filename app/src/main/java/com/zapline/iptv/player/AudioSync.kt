package com.zapline.iptv.player

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink

/**
 * Sound for every file, and sound in time with the picture.
 *
 * - FFmpeg decodes the audio formats phones usually can't (DTS, DTS-HD, TrueHD, and AC-3/E-AC-3 on some
 *   models), which is why other players sometimes play films silently.
 * - The picture follows the audio clock, so shifting the clock by the delay moves the picture against the
 *   sound. The delay is kept per output: the phone speaker, wired headphones, and each Bluetooth device
 *   (Bluetooth adds its own lag, different for every headset), and applied again whenever that output is in use.
 */
/** Playback switches that differ on TVs (set by the TV player before creating a picture). */
object PlayerTuning {
    /** Video straight to the hardware (smoothest 4K on TV boxes). Not used while an audio delay is set. */
    @Volatile var tunneling = false
    /** Let Dolby / DTS go to the TV or soundbar undecoded when it can take them (HDMI). */
    @Volatile var passthrough = true
}

@OptIn(UnstableApi::class)
object AudioSync {
    /** Current delay in ms: positive when the sound arrives too early (the picture is moved earlier to match). */
    var delayMs by mutableIntStateOf(0); private set
    @Volatile private var offsetUs = 0L
    var route = "speaker"; private set
    var routeName = "Phone speaker"; private set

    fun renderersFactory(ctx: Context): DefaultRenderersFactory = object : DefaultRenderersFactory(ctx) {
        override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink {
            val base = DefaultAudioSink.Builder(context)
                .apply {
                    // Off: decode everything to PCM here instead of sending Dolby/DTS to the TV or soundbar.
                    @Suppress("DEPRECATION")
                    if (!PlayerTuning.passthrough) setAudioCapabilities(androidx.media3.exoplayer.audio.AudioCapabilities.DEFAULT_AUDIO_CAPABILITIES)
                }
                .setEnableFloatOutput(enableFloatOutput)
                .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                .build()
            return object : ForwardingAudioSink(base) {
                override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
                    val p = super.getCurrentPositionUs(sourceEnded)
                    return if (p == AudioSink.CURRENT_POSITION_NOT_SET) p else (p + offsetUs).coerceAtLeast(0)
                }
            }
        }
    }.setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)   // phone's decoder first, FFmpeg for the rest
        .setEnableDecoderFallback(true)

    /** Works out which output is playing and loads its saved delay. */
    fun refresh(ctx: Context) {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val outs = try { am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList() } catch (_: Exception) { emptyList() }
        val bt = outs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it.type == 26 /* BLE headset */ || it.type == 27 /* BLE speaker */ }
        val wired = outs.firstOrNull { it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES || it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET || it.type == AudioDeviceInfo.TYPE_USB_HEADSET }
        when {
            bt != null -> { route = "bt:${bt.productName}"; routeName = bt.productName?.toString()?.ifBlank { null } ?: "Bluetooth" }
            wired != null -> { route = "wired"; routeName = "Headphones" }
            else -> { route = "speaker"; routeName = "Phone speaker" }
        }
        apply(prefs(ctx).getInt("delay:$route", 0))
    }

    private var watching = false

    /** Loads the delay for the output in use and follows changes (headphones plugged in, Bluetooth connecting). */
    fun watch(ctx: Context) {
        val app = ctx.applicationContext
        refresh(app)
        if (watching) return
        watching = true
        val am = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.registerAudioDeviceCallback(object : android.media.AudioDeviceCallback() {
            override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>?) = refresh(app)
            override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>?) = refresh(app)
        }, android.os.Handler(android.os.Looper.getMainLooper()))
    }

    fun set(ctx: Context, ms: Int) {
        apply(ms.coerceIn(-3000, 3000))
        prefs(ctx).edit().putInt("delay:$route", delayMs).apply()
    }

    private fun apply(ms: Int) { delayMs = ms; offsetUs = ms * 1000L }
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("audio_sync", Context.MODE_PRIVATE)
}
