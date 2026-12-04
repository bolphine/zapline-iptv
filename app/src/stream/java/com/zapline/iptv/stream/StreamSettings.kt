package com.zapline.iptv.stream

import android.content.Context
import android.media.MediaCodecList
import android.os.Build
import android.view.Display
import android.hardware.display.DisplayManager
import com.zapline.iptv.data.SharedPrefsStore
import com.zapline.iptv.data.KeyValueStore

/** Zapline Stream's own settings. */
class StreamSettings(ctx: Context) {
    val store: KeyValueStore = SharedPrefsStore(ctx.getSharedPreferences("stream", Context.MODE_PRIVATE))
    private val p = store

    var torboxKey: String get() = p.getString("torboxKey", "")!!; set(v) = p.edit().putString("torboxKey", v.trim()).apply()
    /** 2160, 1080 or 720. */
    var maxHeight: Int get() = p.getInt("maxHeight", 2160); set(v) = p.edit().putInt("maxHeight", v).apply()
    /** Connection speed to stay under, Mb/s (0 = no limit). */
    var maxMbps: Int get() = p.getInt("maxMbps", 80); set(v) = p.edit().putInt("maxMbps", v).apply()
    var allowUncached: Boolean get() = p.getBoolean("allowUncached", true); set(v) = p.edit().putBoolean("allowUncached", v).apply()
    var usenet: Boolean get() = p.getBoolean("usenet", true); set(v) = p.edit().putBoolean("usenet", v).apply()
    var minSeeders: Int get() = p.getInt("minSeeders", 3); set(v) = p.edit().putInt("minSeeders", v).apply()
    var autoSkip: Boolean get() = p.getBoolean("autoSkip", false); set(v) = p.edit().putBoolean("autoSkip", v).apply()
    var prepareAhead: Boolean get() = p.getBoolean("prepareAhead", true); set(v) = p.edit().putBoolean("prepareAhead", v).apply()
    var subtitles: Boolean get() = p.getBoolean("subtitles", true); set(v) = p.edit().putBoolean("subtitles", v).apply()
    /** Spoken language wanted (ISO 639-1). */
    var language: String get() = p.getString("language", "en")!!; set(v) = p.edit().putString("language", v).apply()
    var blockWords: String get() = p.getString("blockWords", "")!!; set(v) = p.edit().putString("blockWords", v).apply()
    /** Stremio addon manifest URLs, one per line. */
    var addons: List<String>
        get() = p.getString("addons", "")!!.lines().map { it.trim() }.filter { it.startsWith("http") || it.startsWith("stremio://") }
        set(v) = p.edit().putString("addons", v.joinToString("\n")).apply()
    var accent: Int get() = p.getInt("accent", 0xFF7FD1C7.toInt()); set(v) = p.edit().putInt("accent", v).apply()

    fun rules(device: Device) = PickRules(
        maxHeight = maxHeight, maxMbps = maxMbps, deviceDolbyVision = device.dolbyVision, deviceHdr = device.hdr,
        deviceHevc = device.hevc, deviceAv1 = device.av1, language = language, allowUncached = allowUncached, minSeeders = minSeeders,
        blockWords = blockWords.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() },
    )

    val subtitleLangs: Set<String> get() = setOf(when (language) {
        "en" -> "eng"; "es" -> "spa"; "fr" -> "fre"; "de" -> "ger"; "it" -> "ita"; "pt" -> "por"; "nl" -> "dut"; "pl" -> "pol"; else -> "eng"
    }, "eng")
}

/** What this phone can show: decided once from its decoders and screen. */
data class Device(val dolbyVision: Boolean, val hdr: Boolean, val hevc: Boolean, val av1: Boolean, val summary: String) {
    companion object {
        fun detect(ctx: Context): Device {
            val codecs = try { MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { !it.isEncoder } } catch (_: Exception) { emptyList() }
            fun has(mime: String) = codecs.any { c -> c.supportedTypes.any { it.equals(mime, ignoreCase = true) } }
            val display = try { (ctx.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager).getDisplay(Display.DEFAULT_DISPLAY) } catch (_: Exception) { null }
            @Suppress("DEPRECATION")
            val hdrTypes = try { display?.hdrCapabilities?.supportedHdrTypes?.toList() ?: emptyList() } catch (_: Exception) { emptyList() }
            val dvScreen = hdrTypes.contains(Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION)
            val dv = has("video/dolby-vision") && dvScreen
            val hdr = hdrTypes.isNotEmpty()
            val hevc = has("video/hevc")
            val av1 = Build.VERSION.SDK_INT >= 29 && codecs.any { c -> !c.name.startsWith("c2.android") && !c.name.startsWith("OMX.google") && c.supportedTypes.any { it.equals("video/av01", true) } }
            val parts = listOfNotNull("HEVC".takeIf { hevc }, "AV1".takeIf { av1 }, "HDR".takeIf { hdr }, "Dolby Vision".takeIf { dv })
            return Device(dv, hdr, hevc, av1, if (parts.isEmpty()) "Standard video" else parts.joinToString(" · "))
        }
    }
}
