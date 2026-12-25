package com.zapline.iptv.stream

import kotlin.math.ln
import kotlin.math.max

/** An addon's "several languages" without saying which. */
const val MULTI = "multi"

/** One way of watching a title: a torrent, a Usenet post or a direct link. */
data class Source(
    val title: String,
    val release: Release = Release.parse(title),
    val sizeBytes: Long = 0,
    /** -1 when unknown (Usenet, direct links). */
    val seeders: Int = -1,
    /** Already on TorBox, so it starts straight away; null when we couldn't tell. */
    val cached: Boolean? = null,
    /** Already in the user's TorBox account. */
    val owned: Boolean = false,
    val kind: Kind,
    val hash: String? = null,
    val magnet: String? = null,
    val nzb: String? = null,
    /** Playable link (from an addon that resolves through debrid itself). */
    val url: String? = null,
    /** Which file in the torrent, when the source says. */
    val fileIdx: Int? = null,
    /** Where it came from: "TorBox", or the addon's name. */
    val origin: String = "TorBox",
    val headers: Map<String, String> = emptyMap(),
    /** Languages the addon says are spoken in it. */
    val spoken: Set<String> = emptySet(),
) {
    enum class Kind { TORRENT, USENET, DIRECT }

    /** Every language it's said to have. */
    val languages: Set<String> get() = spoken + release.languages
    /** Whether [lang] is spoken in it; null when nothing says so either way (then it's usually English). */
    fun speaks(lang: String): Boolean? = when { lang in languages -> true; languages.isEmpty() || release.multiAudio || MULTI in spoken -> null; else -> false }

    val key: String get() = hash?.lowercase() ?: nzb ?: url ?: title

    /** Starts straight away: cached on TorBox, already in the account, or a ready link the addon didn't mark as needing a download. */
    val instant: Boolean get() = owned || cached == true || (kind == Kind.DIRECT && cached != false)

    /** "4K · Dolby Vision · Atmos 7.1 · Remux · 58 GB" */
    fun label(): String = listOfNotNull(
        release.resolutionLabel.ifEmpty { null },
        release.hdrLabel,
        release.audio.label.ifEmpty { null }?.let { a -> release.channels?.let { "$a $it" } ?: a },
        release.source.label.ifEmpty { null },
        languages.filter { it != MULTI }.takeIf { it.isNotEmpty() && it != listOf("en") }?.sortedBy { if (it == "en") 0 else 1 }?.let { l -> l.take(3).joinToString(" + ") { com.zapline.iptv.media.Languages3.name(it) ?: it } + if (l.size > 3) " + ${l.size - 3}" else "" } ?: if (languages.isEmpty() || languages == setOf(MULTI)) "Several languages".takeIf { release.multiAudio || MULTI in spoken } else null,
        sizeLabel(sizeBytes),
    ).joinToString(" · ")

    /** "Instant", "312 seeds", "Usenet" */
    fun availability(): String = when {
        owned -> "In your TorBox"
        instant -> "Instant"
        kind == Kind.USENET -> "Usenet · needs downloading"
        seeders >= 0 -> "$seeders seeds · needs downloading"
        else -> "Needs downloading"
    }

    companion object {
        fun sizeLabel(b: Long): String? = when {
            b <= 0 -> null
            b >= 1L shl 30 -> String.format(java.util.Locale.UK, "%.1f GB", b / (1L shl 30).toDouble()).replace(".0 GB", " GB")
            else -> "${b / (1L shl 20)} MB"
        }
    }
}

/** What to look for when choosing a source automatically. */
data class PickRules(
    val maxHeight: Int = 2160,
    /** Megabits per second the connection can sustain; bigger files than this per minute of runtime are avoided. 0 = no limit. */
    val maxMbps: Int = 80,
    val deviceDolbyVision: Boolean = false,
    val deviceHdr: Boolean = true,
    val deviceHevc: Boolean = true,
    val deviceAv1: Boolean = false,
    /** Spoken language wanted (ISO 639-1). */
    val language: String = "en",
    val allowUncached: Boolean = true,
    val minSeeders: Int = 3,
    /** Words to always avoid, e.g. "HDCAM", a release group. */
    val blockWords: List<String> = emptyList(),
    /** Torrents and Usenet posts can be opened (a TorBox key is set). Without one, only the addon's own links play. */
    val canFetch: Boolean = true,
)

/** Sorts sources best first, the way a person would pick: instant, sharpest the phone can show, best sound, then most seeds. */
object Picker {
    const val NEEDS_KEY = "Needs a TorBox key"

    data class Ranked(val source: Source, val score: Double, val reason: String?)

    /** Why a source can't be used at all (wrong episode, cam copy…), or null. */
    fun reject(s: Source, r: PickRules, season: Int?, episode: Int?): String? {
        val rel = s.release
        if (!r.canFetch && s.kind != Source.Kind.DIRECT) return NEEDS_KEY
        if (rel.junk) return "${rel.source.label} copy"
        if (rel.threeD) return "3D"
        if (r.blockWords.any { w -> w.isNotBlank() && s.title.contains(w, ignoreCase = true) }) return "Blocked word"
        if (season != null) {
            if (rel.season != null && rel.season != season && !(rel.pack && rangeCovers(s.title, season))) return "Different season"
            if (episode != null && rel.episode != null && rel.episode != episode && !episodeRangeCovers(s.title, episode)) return "Different episode"
        }
        if (!r.allowUncached && !s.instant) return "Not instant"
        if (s.kind != Source.Kind.USENET && !s.instant && s.seeders in 0 until r.minSeeders) return "Too few seeds"
        return null
    }

    /** Higher is better. [runtimeMin] lets us estimate the bitrate from the file size. */
    fun score(s: Source, r: PickRules, runtimeMin: Int?, episodeWanted: Boolean): Double {
        val rel = s.release
        var sc = 0.0
        // Instant beats everything: waiting for a download is the worst experience.
        sc += when {
            s.instant -> 1000.0
            s.kind == Source.Kind.USENET -> 300.0            // usenet downloads are fast and reliable
            else -> 200.0 + minOf(100.0, ln(max(1, s.seeders).toDouble()) * 15)
        }
        val h = if (rel.height == 0) 900 else rel.height
        sc += if (h > r.maxHeight) -60.0 else when { h >= 2000 -> 40.0; h >= 1000 -> 30.0; h >= 700 -> 18.0; else -> 6.0 }
        when {
            rel.dolbyVision && !r.deviceDolbyVision && !Regex("hdr", RegexOption.IGNORE_CASE).containsMatchIn(s.title.replace(Regex("(?i)dolby ?vision|dovi|\\bdv\\b"), "")) -> sc -= 30.0   // DV-only: wrong colours on phones without DV
            rel.hdr && r.deviceHdr -> sc += 5.0
            rel.hdr && !r.deviceHdr -> sc -= 4.0
        }
        if (rel.codec == "HEVC" && !r.deviceHevc) sc -= 40.0
        if (rel.codec == "AV1" && !r.deviceAv1) sc -= 40.0
        sc += rel.source.rank * 2.0
        sc += rel.audio.rank * 1.5 + when (rel.channels) { "7.1" -> 2.0; "5.1" -> 1.5; else -> 0.0 }
        // Spoken language: a dub in another language is useless, however quickly it starts, so it comes after everything that
        // may be right, instant or not. "MULTI" usually includes English.
        when (s.speaks(r.language)) { false -> sc -= 900.0; true -> sc += 1.0; null -> {} }
        // Too heavy for the connection: a 90 GB remux stutters on most phones' wifi.
        if (r.maxMbps > 0 && runtimeMin != null && runtimeMin > 0 && s.sizeBytes > 0 && !(episodeWanted && rel.pack)) {
            val mbps = s.sizeBytes * 8.0 / (runtimeMin * 60.0) / 1_000_000
            if (mbps > r.maxMbps) sc -= 25.0 + (mbps - r.maxMbps)
        }
        // A season pack for one episode: works, but slower to find the file. Small nudge only.
        if (episodeWanted && rel.pack) sc -= 3.0
        if (s.sizeBytes in 1 until 150L * (1 shl 20)) sc -= 20.0     // suspiciously tiny
        return sc
    }

    fun rank(sources: List<Source>, r: PickRules, season: Int? = null, episode: Int? = null, runtimeMin: Int? = null): List<Ranked> {
        val seen = HashSet<String>()
        return sources.filter { seen.add(it.key) }
            .map { s ->
                val why = reject(s, r, season, episode)
                Ranked(s, if (why != null) -10_000.0 else score(s, r, runtimeMin, episode != null), why)
            }
            .sortedWith(compareByDescending<Ranked> { it.score }.thenByDescending { it.source.seeders }.thenByDescending { it.source.sizeBytes })
    }

    /** Rough bitrate of a film or episode in Mb/s, from its size; null when unknown. */
    fun mbps(s: Source, runtimeMin: Int?): Double? =
        if (runtimeMin == null || runtimeMin <= 0 || s.sizeBytes <= 0 || s.release.pack) null else s.sizeBytes * 8.0 / (runtimeMin * 60.0) / 1_000_000

    /**
     * What to switch to when [playing] keeps stopping to load: the best version that's clearly lighter (by size when
     * known, by resolution otherwise) and starts at once. Null when nothing lighter is worth it.
     */
    fun lighter(playing: Source, usable: List<Source>, language: String = "en"): Source? = usable.filter { c ->
        c.key != playing.key && c.instant && (c.speaks(language) != false || playing.speaks(language) == false) && when {
            c.sizeBytes > 0 && playing.sizeBytes > 0 && c.release.pack == playing.release.pack -> c.sizeBytes < playing.sizeBytes * 0.6
            else -> c.release.height in 1 until playing.release.height
        }
    }.maxWithOrNull(compareBy<Source>({ if (it.release.height == playing.release.height) 1 else 0 }, { it.release.height }, { it.sizeBytes }))

    /** What a TV's own player is likely to trip over: 0 nothing, 1 perhaps the sound, 2 no sound or wrong colours. */
    fun tvTrouble(s: Source): Int {
        val r = s.release; val t = s.title
        val dolby = Regex("(?i)\\b(ddp|dd\\+|e-?ac-?3|ac-?3|dd ?[257]|ddpa?)").containsMatchIn(t.replace('.', ' ')) || r.audio == Release.Audio.DDP || r.audio == Release.Audio.DD
        val lossless = Regex("(?i)true-?hd").containsMatchIn(t) || r.audio == Release.Audio.TRUEHD || r.audio == Release.Audio.ATMOS && !dolby && r.source in setOf(Release.SourceKind.REMUX, Release.SourceKind.BLURAY)
        val dvOnly = r.dolbyVision && !r.hdr10Plus && !Regex("(?i)hdr").containsMatchIn(t)
        return when { lossless && !dolby || dvOnly -> 2; r.audio in setOf(Release.Audio.DTS, Release.Audio.DTSHDMA, Release.Audio.DTSX, Release.Audio.FLAC, Release.Audio.OPUS) && !dolby -> 1; else -> 0 }
    }
    fun tvNote(s: Source): String? = when (tvTrouble(s)) { 0 -> null; 1 -> "The sound may not play on some TVs"; else -> if (s.release.dolbyVision && !Regex("(?i)hdr").containsMatchIn(s.title)) "Dolby Vision only: the colours may be wrong" else "The sound may not play on a TV" }

    /** The version to send to a TV: the best one whose picture and sound its player is sure to know. [usable] is best first. */
    fun forTv(usable: List<Source>, language: String = "en"): Source? = spoken(usable, language).let { l -> l.filter { it.instant }.ifEmpty { l } }.minByOrNull { tvTrouble(it) }
    /** Those that may be in [language]; all of them when none is. */
    private fun spoken(l: List<Source>, language: String) = l.filter { it.speaks(language) != false }.ifEmpty { l }

    /** What to try when a TV wouldn't play the ones in [tried]: something plainer each time (H.264, up to 1080p, Dolby or AAC sound). */
    fun plainerForTv(usable: List<Source>, tried: Set<String>, language: String = "en"): Source? = spoken(usable.filter { it.key !in tried }, language).let { l -> l.filter { it.instant }.ifEmpty { l } }.minWithOrNull(
        compareBy({ tvTrouble(it) }, { if (it.release.codec == "AVC") 0 else if (it.release.codec == null) 1 else 2 }, { if (it.release.height in 1..1080) 0 else 1 }, { -it.release.height }))

    /** The tallest picture on offer that starts at once, may be in the right language and is within the limits. */
    fun sharpest(usable: List<Source>, r: PickRules): Int = usable.filter { it.instant && it.speaks(r.language) != false && it.release.height <= r.maxHeight }.maxOfOrNull { it.release.height } ?: 0

    /** Usable sources, best first. */
    fun usable(sources: List<Source>, r: PickRules, season: Int? = null, episode: Int? = null, runtimeMin: Int? = null): List<Source> =
        rank(sources, r, season, episode, runtimeMin).filter { it.reason == null }.map { it.source }

    private fun rangeCovers(title: String, season: Int): Boolean {
        val m = Regex("(?i)\\bs(\\d{1,2}) ?- ?s?(\\d{1,2})\\b").find(title) ?: Regex("(?i)seasons? ?(\\d{1,2}) ?(?:-|to|&) ?(\\d{1,2})").find(title)
        if (m != null) { val a = m.groupValues[1].toInt(); val b = m.groupValues[2].toInt(); return season in a..b }
        return Regex("(?i)\\bcomplete\\b").containsMatchIn(title)
    }

    private fun episodeRangeCovers(title: String, ep: Int): Boolean {
        val m = Regex("(?i)(?:\\d|\\b)e(\\d{1,3}) ?- ?e?(\\d{1,3})\\b").find(title) ?: return false
        return ep in m.groupValues[1].toInt()..m.groupValues[2].toInt()
    }
}

/** Picks the file to play inside a torrent or Usenet download. */
object FilePicker {
    data class File(val id: Int, val name: String, val size: Long)

    private val videoExt = Regex("(?i)\\.(mkv|mp4|m4v|avi|mov|ts|m2ts|webm|wmv|mpg|mpeg)$")

    fun isVideo(name: String) = videoExt.containsMatchIn(name) && !Regex("(?i)\\b(sample|trailer|featurette|extras?)\\b").containsMatchIn(name.substringAfterLast('/'))

    fun choose(files: List<File>, season: Int?, episode: Int?, fileIdx: Int? = null): File? {
        val videos = files.filter { isVideo(it.name) }.ifEmpty { files.filter { videoExt.containsMatchIn(it.name) } }
        if (videos.isEmpty()) return null
        if (episode != null) {
            val matches = videos.filter { f ->
                val base = f.name.substringAfterLast('/')
                val r = Release.parse(base)
                (r.episode == episode && (season == null || r.season == null || r.season == season)) ||
                    (r.episode == null && Regex("(?i)(?:\\be|ep|episode ?|\\b)0*$episode\\b").containsMatchIn(base.replace(Regex("(?i)(19|20)\\d\\d|\\d{3,4}p"), "")) &&
                        (season == null || f.name.contains(Regex("(?i)(s|season ?)0*$season\\b")) || r.season == null))
            }
            matches.maxByOrNull { it.size }?.let { return it }
            fileIdx?.let { i -> files.firstOrNull { it.id == i }?.let { return it } }
            return if (videos.size == 1) videos.first() else null
        }
        fileIdx?.let { i -> files.firstOrNull { it.id == i && isVideo(it.name) }?.let { return it } }
        return videos.maxByOrNull { it.size }
    }
}
