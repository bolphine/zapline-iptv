package com.zapline.iptv.stream

/** One line on screen, from [startMs] to [endMs]. */
data class Cue(val startMs: Long, val endMs: Long, val text: String, val italic: Boolean = false)

/**
 * Downloaded subtitles (SRT or VTT) as plain cues. The app draws these itself, so their timing, size and place on
 * screen can change instantly while watching.
 */
class SubtitleText(val cues: List<Cue>) {
    private val starts = LongArray(cues.size) { cues[it].startMs }

    /** Everything showing at [posMs] (lines can overlap). */
    fun at(posMs: Long): List<Cue> {
        var i = starts.binarySearch(posMs).let { if (it >= 0) it else -it - 2 }
        while (i + 1 < starts.size && starts[i + 1] <= posMs) i++
        val out = ArrayList<Cue>(2)
        var k = i
        while (k >= 0 && k > i - 6) { if (posMs < cues[k].endMs) out.add(0, cues[k]); k-- }
        return out
    }

    /** The first cue starting after [posMs] (to jump the timing to "this line is being said now"). */
    fun nearest(posMs: Long): Cue? = cues.minByOrNull { kotlin.math.abs(it.startMs - posMs) }

    fun withoutSoundDescriptions(): SubtitleText = SubtitleText(cues.mapNotNull { c ->
        val t = c.text.replace(Regex("\\[[^\\]]*\\]|\\([^)]*\\)|♪[^♪]*♪?"), "").replace(Regex("(?m)^\\s*-?\\s*[A-Z][A-Z .'\\d]{1,20}:\\s*"), "")
            .lines().map { it.trim() }.filter { it.isNotEmpty() && it != "-" }.joinToString("\n")
        if (t.isBlank()) null else c.copy(text = t)
    })

    /** As an .srt file, for players that aren't this app. */
    fun srt(): String = buildString { fun t(ms: Long) = "%02d:%02d:%02d,%03d".format(java.util.Locale.ROOT, ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60, ms % 1000)
        cues.forEachIndexed { i, c -> append(i + 1).append("\r\n").append(t(c.startMs)).append(" --> ").append(t(c.endMs)).append("\r\n").append(if (c.italic) "<i>${c.text}</i>" else c.text).append("\r\n\r\n") } }

    companion object {
        private val time = Regex("(?:(\\d{1,3}):)?(\\d{1,2}):(\\d{2})[.,](\\d{1,3})\\s*-->\\s*(?:(\\d{1,3}):)?(\\d{1,2}):(\\d{2})[.,](\\d{1,3})")

        fun parse(raw: String): SubtitleText {
            val lines = raw.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n').split('\n')
            val out = ArrayList<Cue>()
            var i = 0
            while (i < lines.size) {
                val m = time.find(lines[i])
                if (m == null) { i++; continue }
                val g = m.groupValues
                fun ms(h: String, mi: String, s: String, f: String) = ((h.toLongOrNull() ?: 0) * 3600 + mi.toLong() * 60 + s.toLong()) * 1000 + f.padEnd(3, '0').toLong()
                val a = ms(g[1], g[2], g[3], g[4]); val b = ms(g[5], g[6], g[7], g[8])
                i++
                val sb = ArrayList<String>()
                while (i < lines.size && lines[i].isNotBlank() && time.find(lines[i]) == null) { sb += lines[i]; i++ }
                // The next cue's number can sit right under this text when a blank line is missing.
                if (i < lines.size && time.find(lines[i]) != null && sb.lastOrNull()?.trim()?.toIntOrNull() != null) sb.removeAt(sb.size - 1)
                val joined = sb.joinToString("\n")
                val text = joined.replace(Regex("<[^>]*>|\\{\\\\[^}]*\\}"), "").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", " ").trim()
                if (text.isNotEmpty() && b > a) out += Cue(a, b, text, joined.trimStart().startsWith("<i>"))
            }
            return SubtitleText(out.sortedBy { it.startMs })
        }

        /** Tidies text whose encoding wasn't UTF-8 (older subtitle files). */
        fun decode(b: ByteArray): String {
            if (b.size >= 2 && b[0] == 0xFF.toByte() && b[1] == 0xFE.toByte()) return String(b, Charsets.UTF_16LE)
            if (b.size >= 2 && b[0] == 0xFE.toByte() && b[1] == 0xFF.toByte()) return String(b, Charsets.UTF_16BE)
            val u = String(b, Charsets.UTF_8)
            return if (u.count { it == '\uFFFD' } > 3) String(b, Charsets.ISO_8859_1) else u
        }
    }
}
