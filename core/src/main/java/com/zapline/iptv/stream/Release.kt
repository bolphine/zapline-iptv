package com.zapline.iptv.stream

/**
 * What a release name says about a file: resolution, HDR, codec, audio, source, language.
 * Torrent names are messy ("Dune.Part.Two.2024.2160p.UHD.BluRay.REMUX.DV.HDR10.HEVC.TrueHD.7.1.Atmos-FGT"),
 * so this is a set of forgiving token checks rather than a strict grammar.
 */
data class Release(
    val raw: String,
    /** 2160, 1080, 720, 480 or 0 when it doesn't say. */
    val height: Int,
    val dolbyVision: Boolean,
    val hdr: Boolean,
    val hdr10Plus: Boolean,
    val codec: String?,          // HEVC, AV1, AVC, …
    val tenBit: Boolean,
    val audio: Audio,
    val channels: String?,       // "7.1", "5.1", "2.0"
    val source: SourceKind,
    val threeD: Boolean,
    val season: Int?,
    val episode: Int?,
    /** A whole season or more in one torrent. */
    val pack: Boolean,
    /** Spoken languages named in the title (ISO 639-1); empty when it doesn't say (usually English). */
    val languages: Set<String>,
    val multiAudio: Boolean,
    val group: String?,
) {
    enum class Audio(val label: String, val rank: Int) {
        ATMOS("Atmos", 9), TRUEHD("TrueHD", 8), DTSX("DTS:X", 8), DTSHDMA("DTS-HD MA", 7), DDP("DD+", 6),
        DTS("DTS", 5), DD("Dolby Digital", 4), FLAC("FLAC", 4), AAC("AAC", 2), MP3("MP3", 1), OPUS("Opus", 2), UNKNOWN("", 3),
    }

    enum class SourceKind(val label: String, val rank: Int) {
        REMUX("Remux", 9), BLURAY("Blu-ray", 8), WEBDL("WEB-DL", 7), WEBRIP("WEBRip", 6), HDTV("HDTV", 4),
        DVD("DVD", 3), UNKNOWN("", 5), SCREENER("Screener", 0), TELESYNC("Telesync", 0), CAM("Cam", 0),
    }

    val resolutionLabel: String get() = when { height >= 2000 -> "4K"; height >= 1000 -> "1080p"; height >= 700 -> "720p"; height > 0 -> "${height}p"; else -> "" }

    /** Picture extras worth showing, best first: "Dolby Vision", "HDR10+", "HDR". */
    val hdrLabel: String? get() = when { dolbyVision -> "Dolby Vision"; hdr10Plus -> "HDR10+"; hdr -> "HDR"; else -> null }

    /** Cam, telesync and screener copies: never picked automatically. */
    val junk: Boolean get() = source.rank == 0

    companion object {
        private fun has(t: String, vararg re: String) = re.any { Regex(it, RegexOption.IGNORE_CASE).containsMatchIn(t) }

        private val langWords = mapOf(
            "it" to "\\b(ita|italian|italiano)\\b", "fr" to "\\b(french|vff|vf2|vfq|truefrench|fra)\\b", "de" to "\\b(german|deutsch|ger)\\b",
            "es" to "\\b(spanish|castellano|esp|latino|lat)\\b", "pt" to "\\b(portuguese|dublado|por|pt-br)\\b", "ru" to "\\b(russian|rus)\\b",
            "hi" to "\\b(hindi|hin)\\b", "ta" to "\\b(tamil|tam)\\b", "te" to "\\b(telugu|tel)\\b", "ja" to "\\b(japanese|jpn)\\b",
            "ko" to "\\b(korean|kor)\\b", "zh" to "\\b(chinese|mandarin|chi)\\b", "pl" to "\\b(polish|pl|plsub|lektor)\\b",
            "nl" to "\\b(dutch|nl)\\b", "tr" to "\\b(turkish|tur)\\b", "ar" to "\\b(arabic|ara)\\b", "en" to "\\b(english|eng)\\b",
        )

        fun parse(name: String): Release {
            // Separators to spaces so \b works on "Dune.Part.Two" and "DD+5.1" alike.
            val t = name.replace('_', ' ').replace(Regex("[.\\[\\]()]"), " ").replace(Regex("\\s+"), " ")
            val tl = t.lowercase()
            val height = when {
                has(t, "\\b(2160p|4k|uhd|2160i)\\b") -> 2160
                has(t, "\\b(1080p|1080i|fhd)\\b") -> 1080
                has(t, "\\b(720p)\\b") -> 720
                has(t, "\\b(576p|480p|sd|dvdrip|xvid)\\b") -> 480
                else -> 0
            }
            val dv = has(t, "\\b(dv|dovi|dolby ?vision)\\b")
            val hdr10p = has(t, "\\bhdr10(\\+|plus|p)")
            val hdr = dv || hdr10p || has(t, "\\bhdr(10)?\\b", "\\bhlg\\b")
            val codec = when {
                has(t, "\\b(x265|h ?265|hevc)\\b") -> "HEVC"
                has(t, "\\bav1\\b") -> "AV1"
                has(t, "\\b(x264|h ?264|avc)\\b") -> "AVC"
                has(t, "\\b(xvid|divx)\\b") -> "XviD"
                has(t, "\\bvc-?1\\b") -> "VC-1"
                else -> null
            }
            val audio = when {
                has(t, "\\batmos\\b") -> Audio.ATMOS
                has(t, "\\btrue ?hd\\b") -> Audio.TRUEHD
                has(t, "\\bdts ?-?x\\b") -> Audio.DTSX
                has(t, "\\bdts ?-?hd( ?ma)?\\b", "\\bdts ?ma\\b") -> Audio.DTSHDMA
                has(t, "\\b(ddp|dd\\+|e-?ac-?3|eac3|dolby digital plus)") -> Audio.DDP
                has(t, "\\bdts\\b") -> Audio.DTS
                has(t, "\\b(dd|ac-?3|dolby digital)\\b", "\\bdd5\\b") -> Audio.DD
                has(t, "\\bflac\\b") -> Audio.FLAC
                has(t, "\\baac\\b") -> Audio.AAC
                has(t, "\\bopus\\b") -> Audio.OPUS
                has(t, "\\bmp3\\b") -> Audio.MP3
                else -> Audio.UNKNOWN
            }
            val ch = Regex("(?<![0-9])([257])[ .]([01])(?![0-9])").find(name.replace(Regex("[^0-9.\\s+a-zA-Z]"), " "))?.let { "${it.groupValues[1]}.${it.groupValues[2]}" }
                ?.takeIf { it in setOf("7.1", "5.1", "2.0", "2.1", "5.0", "7.0") }
            val source = when {
                has(t, "\\bremux\\b") -> SourceKind.REMUX
                has(t, "\\b(hd-?cam|cam-?rip|camrip|cam)\\b") && !has(t, "\\bwebcam\\b") -> SourceKind.CAM
                has(t, "\\b(telesync|hdts|ts-?rip|telecine|hdtc)\\b", "\\bts\\b(?! ?[0-9])") -> SourceKind.TELESYNC
                has(t, "\\b(dvdscr|screener|scr|bdscr)\\b") -> SourceKind.SCREENER
                has(t, "\\b(bluray|blu-ray|bdrip|brrip|bd ?remux|uhd ?bluray|bd25|bd50)\\b") -> SourceKind.BLURAY
                has(t, "\\b(web-?dl|webdl|amzn|nf|dsnp|atvp|hmax|max|pcok|hulu|itunes)\\b") -> SourceKind.WEBDL
                has(t, "\\b(webrip|web-?rip|web)\\b") -> SourceKind.WEBRIP
                has(t, "\\b(hdtv|pdtv|dsr)\\b") -> SourceKind.HDTV
                has(t, "\\b(dvd|dvdrip|dvd5|dvd9)\\b") -> SourceKind.DVD
                else -> SourceKind.UNKNOWN
            }
            // S01E02, S01E02E03, 1x02, "Season 1", S01 alone (pack), S01-S05 (pack)
            // "Pack name / file name": the file says which episode it is.
            val across = SeasonRange.acrossSeasons(name) != null
            val parts = if (" / " in t) listOf(t.substringAfterLast(" / "), t.substringBeforeLast(" / ")) else listOf(t)
            val se = parts.firstNotNullOfOrNull { p -> if (across && p == parts.last()) null else Regex("\\bs(\\d{1,2}) ?e(\\d{1,3})", RegexOption.IGNORE_CASE).find(p) ?: Regex("\\b(\\d{1,2})x(\\d{2,3})\\b").find(p) }
            val seasonOnly = Regex("\\b(?:s|season ?)(\\d{1,2})\\b(?! ?e\\d)", RegexOption.IGNORE_CASE).find(t)
            val multiSeason = across || SeasonRange.of(name).size > 1 || has(t, "\\bs\\d{1,2} ?- ?s?\\d{1,2}\\b", "\\bseasons?\\b ?\\d+ ?(-|to|&) ?\\d+", "\\bcomplete( series)?\\b", "\\bcollection\\b")
            val season = se?.groupValues?.get(1)?.toInt() ?: seasonOnly?.groupValues?.get(1)?.toInt()
            val episode = se?.groupValues?.get(2)?.toInt()
            val langs = langWords.filter { (_, re) -> has(t, re) }.keys
            val group = Regex("-([A-Za-z0-9]+)(?:\\.[a-z0-9]{2,4})?\\s*$").find(name.trim())?.groupValues?.get(1)
            return Release(
                raw = name, height = height, dolbyVision = dv, hdr = hdr, hdr10Plus = hdr10p, codec = codec,
                tenBit = has(t, "\\b10 ?bit\\b") || hdr, audio = audio, channels = ch, source = source,
                threeD = has(t, "\\b3d\\b", "\\bhsbs\\b", "\\bh-?ou\\b"),
                season = season, episode = episode, pack = (season != null && episode == null) || multiSeason,
                languages = langs, multiAudio = has(t, "\\b(multi|dual ?audio|multi ?audio)\\b"), group = group,
            )
        }
    }
}
