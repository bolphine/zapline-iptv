package com.zapline.iptv.media

import java.io.ByteArrayOutputStream
import java.util.Locale

/** One sound or subtitle track inside a film. */
data class FileTrack(val id: Long, val kind: Kind, val lang: String, val name: String, val codec: String, val channels: Int = 0, val default: Boolean = false, val forced: Boolean = false, val aside: Boolean = false) {
    enum class Kind { VIDEO, AUDIO, SUBTITLES, OTHER }

    /** How likely a TV's own player is to manage it: 0 fine, 1 perhaps, 2 often not, 3 hardly ever. */
    val trouble: Int get() = when (codec) { "DTS", "DTS-HD" -> 2; "Dolby TrueHD" -> 3; "FLAC", "Opus", "Vorbis", "PCM", "ALAC" -> 1; "PGS", "VobSub" -> 2; else -> 0 }
    /** Commentary, or sound described for blind viewers: never the one to start with. */
    val extra: Boolean get() = aside || Regex("(?i)comment|descri|isolated|karaoke").containsMatchIn(name)

    /** The language spoken: what the track is called counts for more than its tag, which is often missing or wrong. */
    val tongue: String get() = Languages3.named(name) ?: Languages3.two(lang)

    /** "English · Dolby Digital+ 5.1", with the file's own name for it when that says more. */
    val label: String get() {
        val ch = when (channels) { 0 -> ""; 1 -> " mono"; 2 -> " stereo"; 6 -> " 5.1"; 7 -> " 6.1"; 8 -> " 7.1"; else -> " $channels ch" }
        val told = name.trim().takeIf { n -> n.isNotEmpty() && !Regex("(?i)(surround|stereo|mono|dolby|digital|plus|dts|aac|e?-?ac-?3|ddp?|true-?hd|atmos|flac|opus|kbps|kb/s|khz|srt|subrip|pgs|ass|[\\d.@+/|,:()\\[\\]\\s-])*").matches(Languages3.without(n, tongue)) }
        return listOfNotNull(Languages3.name(tongue) ?: "Unknown language", told, if (forced && kind == Kind.SUBTITLES && told?.contains("forced", true) != true) "foreign parts only" else null, if (kind == Kind.AUDIO) (codec + ch).trim() else null).joinToString(" · ")
    }
}

/** Language codes as files write them ("ger", "deu", "de-DE") brought to one form ("de"), and their names. */
object Languages3 {
    private val three: Map<String, String> by lazy { HashMap<String, String>().apply {
        Locale.getISOLanguages().forEach { l -> try { put(Locale(l).isO3Language, l) } catch (_: Exception) {} }
        putAll(mapOf("fre" to "fr", "ger" to "de", "dut" to "nl", "chi" to "zh", "cze" to "cs", "gre" to "el", "per" to "fa", "rum" to "ro", "slo" to "sk", "alb" to "sq", "arm" to "hy", "baq" to "eu", "bur" to "my",
            "geo" to "ka", "ice" to "is", "mac" to "mk", "mao" to "mi", "may" to "ms", "tib" to "bo", "wel" to "cy", "pob" to "pt", "ell" to "el", "scr" to "hr", "scc" to "sr")) } }
    fun two(code: String?): String { val c = code.orEmpty().lowercase(Locale.ROOT).substringBefore('-').substringBefore('_').trim(); return when { c.isEmpty() || c in setOf("und", "mis", "mul", "zxx", "unk") -> ""; c.length == 3 -> three[c] ?: c; c == "iw" -> "he"; c == "in" -> "id"; c == "ji" -> "yi"; c == "ua" -> "uk"; else -> c } }
    private val words = mapOf("en" to "english|eng", "it" to "italian[oa]?|ita", "fr" to "french|fran[cç]ais|vff|vfq|vf2?|truefrench", "de" to "german|deutsch", "es" to "spanish|espa[nñ]ol|castellano|latino", "pt" to "portuguese|portugu[eê]s|dublado",
        "ru" to "russian|русский|rus", "uk" to "ukrainian|українська", "hi" to "hindi", "ta" to "tamil", "te" to "telugu", "ja" to "japanese|jpn|日本語", "ko" to "korean|한국어", "zh" to "chinese|mandarin|cantonese|中文", "pl" to "polish|polski|lektor", "tr" to "turkish|türkçe", "ar" to "arabic",
        "nl" to "dutch|nederlands", "cs" to "czech|česky|čeština", "hu" to "hungarian|magyar", "sv" to "swedish|svenska", "da" to "danish|dansk", "no" to "norwegian|norsk", "fi" to "finnish|suomi", "th" to "thai")
        .mapValues { (_, w) -> Regex("(?iu)(?<![\\p{L}])($w)(?![\\p{L}])") }
    /** The one language named in [text], or null when it names none, or several. */
    fun named(text: String?): String? = if (text.isNullOrBlank()) null else words.filterValues { it.containsMatchIn(text) }.keys.singleOrNull()

    /** [text] less the name of its own language. */
    fun without(text: String, code: String): String = words[code]?.replace(text, "") ?: text

    fun name(code: String?): String? { val c = two(code).ifEmpty { return null }; return Locale(c).getDisplayLanguage(Locale.UK).takeIf { it.isNotBlank() && !it.equals(c, true) }?.replaceFirstChar { it.uppercase() } ?: c.uppercase(Locale.ROOT) }
}

/** Bytes to put in place of a file's own from [at] on. */
class Patch(val at: Long, val bytes: ByteArray) {
    companion object {
        /** Writes what falls in [b] (its first [n] bytes, which sit at [pos] in the file). */
        fun apply(l: List<Patch>, b: ByteArray, n: Int, pos: Long) { for (p in l) { val from = maxOf(p.at, pos); val to = minOf(p.at + p.bytes.size, pos + n); if (from < to) p.bytes.copyInto(b, (from - pos).toInt(), (from - p.at).toInt(), (to - p.at).toInt()) } }
    }
}

/**
 * The tracks in an MKV or MP4, and a way to show a player only some of them. A TV told to play a file picks its sound and
 * subtitles itself and can't be asked for others, so the list at the front of the file is rewritten as it passes through:
 * same length, with the tracks not wanted marked as nothing a player would use. The film itself isn't touched, so jumping about works as before.
 */
class FileTracks private constructor(val all: List<FileTrack>, private val edit: (keep: (FileTrack) -> Boolean, mark: Set<Long>) -> List<Patch>) {
    val audio get() = all.filter { it.kind == FileTrack.Kind.AUDIO }
    val subtitles get() = all.filter { it.kind == FileTrack.Kind.SUBTITLES }

    /** The sound a player starts with when left alone. */
    val usual: FileTrack? get() = audio.firstOrNull { it.default } ?: audio.firstOrNull()

    /** The sound to start with on a TV: the one chosen before ([label], else [lang]), else [prefer], in a form the TV knows. */
    fun bestAudio(label: String?, lang: String?, prefer: String?): FileTrack? = best(audio, usual?.id, label, lang, prefer)

    /** What to change so that only [audio] is there (null: leave the sound alone), and only [subtitle], or none when [noSubtitles]. */
    fun only(audio: Long?, subtitle: Long?, noSubtitles: Boolean): List<Patch> {
        val keep = { t: FileTrack -> when (t.kind) { FileTrack.Kind.AUDIO -> audio == null || t.id == audio; FileTrack.Kind.SUBTITLES -> if (subtitle != null) t.id == subtitle else !noSubtitles; else -> true } }
        val mark = setOfNotNull(audio?.takeIf { a -> this.audio.size > 1 || this.audio.any { it.id == a && !it.default } }, subtitle)
        return if (mark.isEmpty() && all.all(keep)) emptyList() else edit(keep, mark)
    }

    companion object {
        /**
         * Which of [audio] to start with, on the phone and on a TV alike: the one chosen for this show ([label], else [lang]), else the
         * main one in [prefer], and never a commentary or a description. When no track says it's in that language, one that doesn't say
         * what it is comes before one that says it's in another. [usual] is what a player would start with, which settles a tie.
         */
        fun best(audio: List<FileTrack>, usual: Long?, label: String?, lang: String?, prefer: String?): FileTrack? {
            audio.firstOrNull { label != null && it.label == label }?.let { return it }
            val main = audio.filter { !it.extra }.ifEmpty { audio }; val first = main.firstOrNull { it.id == usual } ?: main.firstOrNull() ?: return null
            fun of(l: String?) = Languages3.two(l).takeIf { it.isNotEmpty() }?.let { c -> main.filter { it.tongue == c } }?.ifEmpty { null }
            val pool = of(lang) ?: of(prefer) ?: main.filter { !prefer.isNullOrEmpty() && it.tongue.isEmpty() }.ifEmpty { null } ?: main.filter { it.tongue == first.tongue }
            return pool.minWithOrNull(compareBy({ it.trouble }, { if (it.id == first.id) 0 else 1 }, { -it.channels }))
        }

        /** Reads the list; null when the file is of another kind or makes no sense. */
        fun read(s: ByteSource): FileTracks? = try {
            val h = s.read(0, 12)
            when { h.size < 12 -> null; ByteSource.be(h, 0, 4) == 0x1A45DFA3L -> mkv(s); String(h, 4, 4, Charsets.ISO_8859_1) in setOf("ftyp", "moov", "free", "wide", "skip", "mdat") -> mp4(s); else -> null }?.takeIf { it.all.isNotEmpty() }
        } catch (e: java.io.InterruptedIOException) { throw e } catch (_: Exception) { null }

        // ------------------------------------------------------------------------------------ MKV

        /** An element of [b]: it starts at [start], its content at [data]. */
        private class El(val id: Long, val start: Int, val data: Int, val end: Int)

        /** Length of the number that starts with byte [f], as MKV writes them. */
        private fun len(f: Int) = Integer.numberOfLeadingZeros(f and 0xff) - 23

        private fun kids(b: ByteArray, from: Int, end: Int): List<El> {
            val out = ArrayList<El>(); var p = from
            while (p < end) {
                val i = len(b[p].toInt()); if (i > 4 || p + i >= end) break; val z = len(b[p + i].toInt()); if (z > 8 || p + i + z > end) break
                val size = ByteSource.be(b, p + i, z) and ((1L shl (7 * z)) - 1); val d = p + i + z; if (size > end - d) break
                out += El(ByteSource.be(b, p, i), p, d, d + size.toInt()); p = d + size.toInt()
            }
            return out
        }

        private fun mkv(s: ByteSource): FileTracks? {
            fun head(p: Long): Triple<Long, Long, Long>? { val h = s.read(p, 12); if (h.size < 2) return null; val i = len(h[0].toInt()); if (i > 4 || h.size <= i) return null; val z = len(h[i].toInt()); if (z > 8 || h.size < i + z) return null
                val v = ByteSource.be(h, i, z) and ((1L shl (7 * z)) - 1); return Triple(ByteSource.be(h, 0, i), p + i + z, if (v == (1L shl (7 * z)) - 1) Long.MAX_VALUE / 4 else v) }
            val (_, d0, z0) = head(0) ?: return null; val (sid, seg, _) = head(d0 + z0) ?: return null; if (sid != 0x18538067L) return null
            var p = seg; var at = -1L; var pointed = -1L
            while (p < seg + 8_000_000) {
                val (id, d, z) = head(p) ?: break
                if (id == 0x1654AE6BL) { at = p; break }
                if (id == 0x1F43B675L) break   // the picture starts here
                if (id == 0x114D9B74L && z < 100_000) {
                    val b = s.read(d, z.toInt())
                    for (k in kids(b, 0, b.size)) {
                        val l = kids(b, k.data, k.end)
                        val what = l.firstOrNull { it.id == 0x53ABL }?.let { ByteSource.be(b, it.data, it.end - it.data) }
                        val place = l.firstOrNull { it.id == 0x53ACL }?.let { ByteSource.be(b, it.data, it.end - it.data) }
                        if (what == 0x1654AE6BL && place != null) pointed = seg + place
                    }
                }
                p = d + z
            }
            if (at < 0) at = pointed.takeIf { it > 0 } ?: return null
            val (id, d, z) = head(at) ?: return null; if (id != 0x1654AE6BL || z > 16_000_000) return null
            val b = s.read(d, z.toInt()); if (b.size < z) return null
            val entries = kids(b, 0, b.size); val byEl = HashMap<Int, FileTrack>()
            for (e in entries) if (e.id == 0xAEL) {
                val l = kids(b, e.data, e.end); fun n(i: Long, or: Long) = l.firstOrNull { it.id == i }?.let { ByteSource.be(b, it.data, (it.end - it.data).coerceAtMost(8)) } ?: or
                fun t(i: Long) = l.firstOrNull { it.id == i }?.let { String(b, it.data, it.end - it.data, Charsets.UTF_8).trimEnd('\u0000') }
                val codec = t(0x86L).orEmpty(); val sound = l.firstOrNull { it.id == 0xE1L }
                byEl[e.start] = FileTrack(n(0xD7L, 0), when (n(0x83L, 0)) { 1L -> FileTrack.Kind.VIDEO; 2L -> FileTrack.Kind.AUDIO; 17L -> FileTrack.Kind.SUBTITLES; else -> FileTrack.Kind.OTHER },
                    t(0x22B59DL)?.ifEmpty { null } ?: t(0x22B59CL) ?: "eng", t(0x536EL).orEmpty(), codecName(codec), if (n(0x83L, 0) == 2L) sound?.let { a -> kids(b, a.data, a.end).firstOrNull { it.id == 0x9FL }?.let { ByteSource.be(b, it.data, it.end - it.data).toInt() } } ?: 1 else 0,
                    n(0x88L, 1) == 1L, n(0x55AAL, 0) == 1L, n(0x55AFL, 0) == 1L || n(0x55ACL, 0) == 1L)
            }
            val room = (d - at).toInt() + b.size   // the whole element, which is what gets rewritten
            return FileTracks(entries.mapNotNull { byEl[it.start] }) { keep, mark ->
                fun write(named: Boolean): ByteArray? {
                    var body = ByteArrayOutputStream()
                    fun put(stretch: Int) { body = ByteArrayOutputStream(); var more = stretch
                        for (e in entries.sortedBy { e -> byEl[e.start]?.let { if (keep(it)) 0 else 1 } ?: 0 }) { val t = byEl[e.start]
                            when {
                                e.id == 0xECL || e.id == 0xBFL -> {}   // filler, and a checksum that would no longer be right
                                t == null -> body.write(b, e.start, e.end - e.start)
                                // Still in the list, since the film's data names it and some players give up on a number they can't
                                // find, but as a "control" track, which players pass over.
                                !keep(t) -> { val c = ByteArrayOutputStream(); for (k in kids(b, e.data, e.end)) if (k.id in setOf(0xD7L, 0x73C5L, 0x86L)) c.write(b, k.start, k.end - k.start); c.write(byteArrayOf(0x83.toByte(), 0x81.toByte(), 0x20))
                                    body.write(0xAE); body.write(size(c.size().toLong(), 4 + more)); more = 0; c.writeTo(body) }
                                else -> { val c = ByteArrayOutputStream()
                                    for (k in kids(b, e.data, e.end)) if (k.id != 0xBFL && k.id != 0xECL && !(t.id in mark && k.id in setOf(0x88L, 0x55AAL, 0xB9L)) && (named || k.id != 0x536EL)) c.write(b, k.start, k.end - k.start)
                                    if (t.id in mark) { c.write(byteArrayOf(0x88.toByte(), 0x81.toByte(), 1)); if (t.kind == FileTrack.Kind.SUBTITLES) c.write(byteArrayOf(0x55, 0xAA.toByte(), 0x81.toByte(), 1)) }
                                    body.write(0xAE); body.write(size(c.size().toLong(), 4 + more)); more = 0; c.writeTo(body) }
                            } } }
                    put(0); if (room - 12 - body.size() == 1) put(1)
                    val left = room - 12 - body.size(); if (left < 0 || left == 1) return null
                    val out = ByteArrayOutputStream(room); out.write(byteArrayOf(0x16, 0x54, 0xAE.toByte(), 0x6B)); out.write(size(body.size().toLong(), 8)); body.writeTo(out)
                    // Filler after it, so everything behind stays where the file's own index says it is.
                    if (left >= 9) { out.write(0xEC); out.write(size(left - 9L, 8)); out.write(ByteArray(left - 9)) } else if (left >= 2) { out.write(0xEC); out.write(size(left - 2L, 1)); out.write(ByteArray(left - 2)) }
                    return out.toByteArray()
                }
                (write(true) ?: write(false))?.let { listOf(Patch(at, it)) } ?: emptyList()
            }
        }

        private fun size(v: Long, n: Int): ByteArray = ByteArray(n) { i -> (v shr (8 * (n - 1 - i))).toByte() }.also { it[0] = (it[0].toInt() or (0x80 shr (n - 1))).toByte() }

        private fun codecName(c: String) = when {
            c.startsWith("A_AAC") -> "AAC"; c.startsWith("A_EAC3") -> "Dolby Digital+"; c.startsWith("A_AC3") -> "Dolby Digital"; c.startsWith("A_TRUEHD") || c.startsWith("A_MLP") -> "Dolby TrueHD"
            c.startsWith("A_DTS") -> "DTS"; c.startsWith("A_MPEG") -> "MP3"; c.startsWith("A_FLAC") -> "FLAC"; c.startsWith("A_OPUS") -> "Opus"; c.startsWith("A_VORBIS") -> "Vorbis"; c.startsWith("A_PCM") -> "PCM"; c.startsWith("A_ALAC") -> "ALAC"
            c.startsWith("S_HDMV/PGS") -> "PGS"; c.startsWith("S_VOBSUB") -> "VobSub"; c.startsWith("S_TEXT/ASS") || c.startsWith("S_TEXT/SSA") -> "ASS"; c.startsWith("S_") -> "Text"; else -> c.substringAfter('_')
        }

        // ------------------------------------------------------------------------------------ MP4

        private class Box(val type: String, val name: Long, val data: Long, val end: Long)

        private fun mp4(s: ByteSource): FileTracks? {
            fun boxes(from: Long, end: Long): List<Box> { val out = ArrayList<Box>(); var p = from
                while (p + 8 <= end) { val h = s.read(p, 16); if (h.size < 8) break; var z = ByteSource.be(h, 0, 4); var n = 8; if (z == 1L && h.size == 16) { z = ByteSource.be(h, 8, 8); n = 16 } else if (z == 0L) z = end - p; if (z < n) break
                    out += Box(String(h, 4, 4, Charsets.ISO_8859_1), p + 4, p + n, p + z); if (out.last().type == "moov") break; p += z }
                return out }
            val moov = boxes(0, if (s.size > 0) s.size else Long.MAX_VALUE / 4).firstOrNull { it.type == "moov" } ?: return null
            val traks = boxes(moov.data, moov.end).filter { it.type == "trak" }; val where = HashMap<Long, Pair<Box, Box>>(); val list = ArrayList<FileTrack>(); var had = false
            for (t in traks) {
                val k = boxes(t.data, t.end); val tkhd = k.firstOrNull { it.type == "tkhd" } ?: continue; val m = k.firstOrNull { it.type == "mdia" }?.let { boxes(it.data, it.end) } ?: continue
                val id = s.u32(tkhd.data + if (s.u8(tkhd.data) == 1) 20 else 12); val on = s.u8(tkhd.data + 3) and 1 == 1
                val kind = m.firstOrNull { it.type == "hdlr" }?.let { String(s.read(it.data + 8, 4), Charsets.ISO_8859_1) }.let { when (it) { "vide" -> FileTrack.Kind.VIDEO; "soun" -> FileTrack.Kind.AUDIO; "sbtl", "subt", "clcp" -> FileTrack.Kind.SUBTITLES; else -> FileTrack.Kind.OTHER } }
                val l = m.firstOrNull { it.type == "mdhd" }?.let { h -> ByteSource.be(s.read(h.data + if (s.u8(h.data) == 1) 32 else 20, 2), 0, 2).toInt() } ?: 0
                val lang = if (l < 0x400) "" else String(CharArray(3) { ((l shr (10 - 5 * it) and 31) + 0x60).toChar() })
                val stsd = m.firstOrNull { it.type == "minf" }?.let { boxes(it.data, it.end) }?.firstOrNull { it.type == "stbl" }?.let { boxes(it.data, it.end) }?.firstOrNull { it.type == "stsd" }
                val e = stsd?.let { s.read(it.data + 8, 32) }?.takeIf { it.size >= 26 }
                val codec = when (val c = e?.let { String(it, 4, 4, Charsets.ISO_8859_1) }) { "mp4a" -> "AAC"; "ac-3" -> "Dolby Digital"; "ec-3" -> "Dolby Digital+"; "dtsc", "dtsh", "dtsl", "dtse" -> "DTS"; "mlpa" -> "Dolby TrueHD"; "Opus" -> "Opus"; "fLaC" -> "FLAC"; "alac" -> "ALAC"; ".mp3" -> "MP3"; "tx3g", "wvtt", "stpp", "c608" -> "Text"; "mp4s" -> "VobSub"; else -> c.orEmpty() }
                val name = k.firstOrNull { it.type == "udta" }?.let { boxes(it.data, it.end) }?.firstOrNull { it.type == "name" }?.let { String(s.read(it.data, (it.end - it.data).toInt().coerceIn(0, 200)), Charsets.UTF_8).trim('\u0000', ' ') }.orEmpty()
                // Of several sound tracks, the one switched on is the one players start with.
                val first = kind == FileTrack.Kind.AUDIO && on && !had; if (first) had = true
                list += FileTrack(id, kind, lang, name, codec, if (kind == FileTrack.Kind.AUDIO) e?.let { ByteSource.be(it, 24, 2).toInt() } ?: 0 else 0, if (kind == FileTrack.Kind.AUDIO) first else on); where[id] = t to tkhd
            }
            return FileTracks(list) { keep, mark -> list.flatMap { t -> val (trak, tkhd) = where[t.id]!!
                // "free" means "skip this", and both names are four letters.
                if (!keep(t)) listOf(Patch(trak.name, "free".toByteArray())) else if (t.id in mark) listOf(Patch(tkhd.data + 3, byteArrayOf((s.u8(tkhd.data + 3) or 3).toByte()))) else emptyList() } }
        }
    }
}
