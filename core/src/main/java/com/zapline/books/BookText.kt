package com.zapline.books

import java.io.InputStream
import java.util.zip.ZipInputStream

/** The words of a book, with where each chapter starts. From an EPUB or a plain-text file. */
class BookText(val text: String, val chapters: List<Pair<String, Int>>) {
    /** Where each word starts, and a fingerprint of every run of three words, to find a spoken passage in the text. */
    private val starts: IntArray
    private val grams: LongArray        // (hash of 3 words) << 32 | word index, sorted
    val wordCount get() = starts.size

    init {
        val s = IntList(); val h = IntList()
        var i = 0; val n = text.length
        while (i < n) {
            if (!text[i].isLetterOrDigit()) { i++; continue }
            val a = i; var x = 7
            while (i < n && (text[i].isLetterOrDigit() || (text[i] == '\'' || text[i] == '’') && i + 1 < n && text[i + 1].isLetter())) { val c = text[i]; if (c.isLetterOrDigit()) x = x * 31 + fold(c); i++ }
            s.add(a); h.add(x)
        }
        starts = s.array()
        val hs = h.array()
        grams = LongArray((hs.size - 2).coerceAtLeast(0)) { (mix(hs[it], hs[it + 1], hs[it + 2]).toLong() shl 32) or it.toLong() }.also { it.sort() }
    }

    fun charAt(word: Int) = starts[word.coerceIn(0, starts.size - 1)]
    fun wordAt(char: Int): Int = starts.binarySearch(char).let { if (it >= 0) it else (-it - 2).coerceAtLeast(0) }
    fun chapterAt(char: Int): String? = chapters.lastOrNull { it.second <= char }?.first
    fun chapterIndexAt(char: Int): Int = chapters.indexOfLast { it.second <= char }

    data class Match(val fromWord: Int, val toWord: Int, val strength: Double)

    /**
     * Finds where a recognised passage is in the book. Speech recognition gets some words wrong, so every run of three
     * words votes for a place, and the place most of them agree on wins.
     */
    fun locate(spoken: String, near: Int? = null): Match? {
        val w = Regex("[\\p{L}\\p{N}]+(?:['’]\\p{L}+)?").findAll(spoken).map { m -> var x = 7; m.value.forEach { c -> if (c.isLetterOrDigit()) x = x * 31 + fold(c) }; x }.toList()
        if (w.size < 6 || grams.isEmpty()) return null
        val votes = HashMap<Int, Double>()
        for (i in 0 until w.size - 2) {
            val key = mix(w[i], w[i + 1], w[i + 2]).toLong() shl 32
            var p = grams.binarySearch(key).let { if (it >= 0) it else -it - 1 }
            val first = p
            while (p < grams.size && (grams[p] ushr 32) == (key ushr 32)) p++
            val c = p - first
            if (c == 0 || c > 60) continue
            // A phrase that's everywhere says little about where we are.
            for (k in first until p) { val at = (grams[k] and 0xffffffffL).toInt() - i; votes.merge(Math.floorDiv(at, 12), 1.0 / c, Double::plus) }
        }
        val best = votes.keys.maxByOrNull { b -> (votes[b]!! + (votes[b + 1] ?: 0.0)) * (if (near != null && kotlin.math.abs(b * 12 - near) < 6000) 1.6 else 1.0) } ?: return null
        val score = votes[best]!! + (votes[best + 1] ?: 0.0)
        if (score < 2.5 || score < (w.size - 2) * 0.08) return null
        // Now exactly: where most of the matching words sit, and the last of them.
        val offs = ArrayList<Int>(); var lastWord = -1; var lastSpoken = 0
        for (i in 0 until w.size - 2) {
            val key = mix(w[i], w[i + 1], w[i + 2]).toLong() shl 32
            var p = grams.binarySearch(key).let { if (it >= 0) it else -it - 1 }
            while (p < grams.size && (grams[p] ushr 32) == (key ushr 32)) {
                val pos = (grams[p] and 0xffffffffL).toInt(); val d = Math.floorDiv(pos - i, 12)
                if (d == best || d == best + 1) { offs += pos - i; if (pos + 2 > lastWord) { lastWord = pos + 2; lastSpoken = i + 2 } }
                p++
            }
        }
        val from = offs.sorted()[offs.size / 2].coerceIn(0, starts.size - 1)
        return Match(from, (lastWord + (w.size - 1 - lastSpoken)).coerceIn(from, starts.size - 1), score / (w.size - 2))
    }

    /** Whole sentences around a stretch of words. */
    fun passage(fromWord: Int, toWord: Int): IntRange {
        var a = charAt(fromWord); var b = charAt(toWord)
        while (a > 0 && !(text[a - 1] == '\n' || a > 1 && text[a - 1].isWhitespace() && text[a - 2] in ".!?”\"")) a--
        while (b < text.length && text[b] != '\n' && !(text[b] in ".!?" && (b + 1 >= text.length || text[b + 1].isWhitespace() || text[b + 1] in "”\""))) b++
        return a..minOf(text.length - 1, if (b + 1 < text.length && text[b + 1] in "”\"") b + 1 else b)
    }

    companion object {
        private fun fold(c: Char): Int = if (c.code < 128) c.lowercaseChar().code else Names.plain(c.lowercase())[0].code

        /** Contents pages list every chapter in a few lines: only headings with real text after them count. */
        private fun real(l: List<Pair<String, Int>>, end: Int) = l.filterIndexed { i, c -> (l.getOrNull(i + 1)?.second ?: end) - c.second > 400 || i > 0 && c.second - l[i - 1].second > 400 && Regex("(?i)^(book|part|volume)\\b").containsMatchIn(c.first) }

        private fun mix(a: Int, b: Int, c: Int): Int { var h = a * -1640531527 + b; h = (h xor (h ushr 15)) * -2048144789 + c; h = (h xor (h ushr 13)) * -1028477379; return h xor (h ushr 16) }

        fun parse(name: String, bytes: ByteArray): BookText = if (bytes.size > 2 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()) epub(bytes.inputStream()) else plain(String(bytes, Charsets.UTF_8))

        fun plain(raw: String): BookText {
            var t = raw.removePrefix("\uFEFF").replace("\r\n", "\n")
            Regex("\\*\\*\\* ?START OF[^\\n]*\\*\\*\\*").find(t)?.let { t = t.substring(it.range.last + 1) }
            Regex("\\*\\*\\* ?END OF").find(t)?.let { t = t.substring(0, it.range.first) }
            if (t.trimStart().startsWith("<")) t = html(t).second.replace(Regex("[\u0001\u0002]"), "")
            // Lines are wrapped: a single line break is just a space.
            t = t.replace(Regex("(?<=[^\\n])\\n(?=[^\\n])"), " ").replace(Regex("[ \\t]+"), " ").replace("_", "").trim()
            val ch = Regex("(?m)^ *((?:CHAPTER|Chapter|BOOK|Book|PART|Part|PROLOGUE|Prologue|EPILOGUE|Epilogue|LETTER|Letter|STAVE)\\b[^\\n]{0,80}|[IVXLC]{1,7}\\.?) *$").findAll(t).map { it.groupValues[1].trim() to it.range.first }.toList()
            return BookText(t, real(ch, t.length))
        }

        fun epub(input: InputStream): BookText {
            val files = HashMap<String, ByteArray>()
            ZipInputStream(input).use { z ->
                while (true) {
                    val e = z.nextEntry ?: break
                    val n = e.name.lowercase()
                    if (!e.isDirectory && (n.endsWith("html") || n.endsWith(".htm") || n.endsWith(".xml") || n.endsWith(".opf") || n.endsWith(".ncx"))) files[e.name] = z.readBytes()
                }
            }
            fun str(n: String) = files[n]?.let { String(it, Charsets.UTF_8) }
            val opfPath = str("META-INF/container.xml")?.let { Regex("full-path=\"([^\"]+)\"").find(it)?.groupValues?.get(1) } ?: files.keys.firstOrNull { it.endsWith(".opf") } ?: throw java.io.IOException("This isn't an EPUB book.")
            val opf = str(opfPath) ?: throw java.io.IOException("This EPUB is missing its contents.")
            val dir = opfPath.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
            fun attr(tag: String, a: String) = Regex("\\b$a\\s*=\\s*[\"']([^\"']*)").find(tag)?.groupValues?.get(1)
            val items = Regex("<(?:\\w+:)?item\\b[^>]*>").findAll(opf).mapNotNull { m -> attr(m.value, "id")?.let { id -> id to (attr(m.value, "href") ?: "") } }.toMap()
            val spine = Regex("<(?:\\w+:)?itemref\\b[^>]*>").findAll(opf).mapNotNull { attr(it.value, "idref") }.mapNotNull { items[it] }.toList()
            fun path(href: String) = java.net.URI(null, null, dir + java.net.URLDecoder.decode(href.substringBefore('#').replace("+", "%2B"), "UTF-8"), null).normalize().path
            // Chapter names from the table of contents, keyed by file.
            val toc = HashMap<String, String>()
            files.entries.firstOrNull { it.key.endsWith(".ncx") }?.let { (k, v) ->
                val base = k.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
                Regex("<navPoint[\\s\\S]*?<text>([\\s\\S]*?)</text>[\\s\\S]*?<content[^>]*src=\"([^\"]+)\"").findAll(String(v, Charsets.UTF_8)).forEach { m -> toc.putIfAbsent((base + java.net.URLDecoder.decode(m.groupValues[2].substringBefore('#'), "UTF-8")), entities(m.groupValues[1]).trim()) }
            }
            val sb = StringBuilder(); val ch = ArrayList<Pair<String, Int>>()
            for (href in spine) {
                val p = runCatching { path(href) }.getOrNull() ?: continue
                val body = html(str(p) ?: continue).second
                if (body.isBlank()) continue
                val before = sb.length
                // Headings come marked, so a file holding several chapters is split properly.
                var last = 0
                Regex("\u0001([^\u0002]*)\u0002").findAll(body).forEach { m -> sb.append(body, last, m.range.first); if (m.groupValues[1].isNotBlank()) ch += m.groupValues[1].trim().take(90) to sb.length; sb.append(m.groupValues[1]); last = m.range.last + 1 }
                sb.append(body, last, body.length)
                if (ch.none { it.second >= before }) toc[p]?.let { ch += it.take(90) to before }
                sb.append("\n\n")
            }
            Regex("\\*\\*\\* ?END OF TH").find(sb)?.let { sb.setLength(it.range.first) }
            if (sb.length < 500) throw java.io.IOException("Couldn't read any text in this EPUB (it may be copy-protected).")
            return BookText(sb.toString(), real(ch.filter { it.second < sb.length }, sb.length))
        }

        /** First heading, and the plain text. */
        fun html(src: String): Pair<String?, String> {
            val body = src.substringAfter("<body", src).let { if (it === src) it else it.substringAfter('>') }.replace(Regex("<(script|style|head|svg)\\b[\\s\\S]*?</\\1>", RegexOption.IGNORE_CASE), "")
            val head = Regex("<h[1-3][^>]*>([\\s\\S]*?)</h[1-3]>", RegexOption.IGNORE_CASE).find(body)?.groupValues?.get(1)?.let { entities(it.replace(Regex("<[^>]+>"), " ")).replace(Regex("\\s+"), " ").trim() }?.ifEmpty { null }
            val t = body.replace(Regex("\\s+"), " ").replace(Regex("<h[1-3][^>]*>(.*?)</h[1-3]>", RegexOption.IGNORE_CASE)) { m -> "\n\u0001" + m.groupValues[1].replace(Regex("<[^>]+>"), " ").replace(Regex(" +"), " ").trim() + "\u0002\n" }.replace(Regex("<br ?/?>|</(p|div|h[1-6]|li|blockquote|tr|section)>", RegexOption.IGNORE_CASE), "\n").replace(Regex("<[^>]+>"), "")
            return head to entities(t).replace(Regex("[ \\t\\u00a0]+"), " ").replace(Regex(" ?\\n ?"), "\n").replace(Regex("\\n{3,}"), "\n\n").trim()
        }

        private val named = mapOf("amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ", "mdash" to "—", "ndash" to "–", "hellip" to "…", "lsquo" to "‘", "rsquo" to "’", "ldquo" to "“", "rdquo" to "”", "eacute" to "é", "egrave" to "è", "ccedil" to "ç", "agrave" to "à", "ouml" to "ö", "uuml" to "ü", "auml" to "ä", "shy" to "")
        fun entities(s: String): String = s.replace(Regex("&(#x?[0-9a-fA-F]+|\\w+);")) { m ->
            val e = m.groupValues[1]
            when { e.startsWith("#x") -> e.drop(2).toIntOrNull(16)?.let { String(Character.toChars(it)) }; e.startsWith("#") -> e.drop(1).toIntOrNull()?.let { String(Character.toChars(it)) }; else -> named[e] } ?: m.value
        }
    }
}

private class IntList { private var a = IntArray(4096); private var n = 0; fun add(v: Int) { if (n == a.size) a = a.copyOf(n * 2); a[n++] = v }; fun array(): IntArray = a.copyOf(n) }
