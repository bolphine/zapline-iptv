package com.zapline.books

import org.json.JSONArray
import org.json.JSONObject
import java.util.TreeMap

/** What was said between two moments of the audiobook (milliseconds from the start of the whole book). */
data class Heard(val fromMs: Long, val toMs: Long, val text: String)

/**
 * What the app knows about the story up to where the listener is: the book's own text when there is one, otherwise
 * what has been recognised from the audio. Everything it answers stops at the listener's place, so it can't spoil anything.
 */
class Memory(private val names: List<String> = emptyList()) {
    private val heard = TreeMap<Long, Heard>()
    /** Moments where the spoken words were found in the text: time → word. */
    private val anchors = TreeMap<Long, Int>()
    var text: BookText? = null; private set
    var totalMs: Long = 0
    /** Chapter names and start times from the audio, for when there's no text. */
    var audioChapters: List<Pair<String, Long>> = emptyList()

    @Synchronized fun setText(t: BookText?) { text = t; anchors.clear(); cache = null; t?.let { b -> heard.values.toList().forEach { h -> anchor(b, h) } } }

    @Synchronized fun add(h: Heard) {
        if (h.text.isBlank()) return
        // Hearing a stretch again replaces what was there.
        heard.subMap(h.fromMs - 40_000, h.toMs).values.filter { it.toMs > h.fromMs + 1_000 && it.fromMs < h.toMs - 1_000 }.map { it.fromMs }.forEach { heard.remove(it) }
        heard[h.fromMs] = h
        text?.let { anchor(it, h) }
        cache = null
    }

    private fun anchor(b: BookText, h: Heard): BookText.Match? {
        val m = b.locate(h.text, near = wordAt(h.fromMs)) ?: return null
        // An anchor that would put time and text out of order is a false match, unless it's the older one that's wrong.
        val before = anchors.lowerEntry(h.fromMs); val after = anchors.higherEntry(h.fromMs)
        if (before != null && before.value > m.toWord || after != null && after.value < m.fromWord) { if (m.strength < 0.35) return null; anchors.entries.removeIf { (t, w) -> (t < h.fromMs && w > m.toWord) || (t > h.fromMs && w < m.fromWord) } }
        anchors[h.fromMs] = m.fromWord; anchors[h.toMs] = m.toWord
        return m
    }

    val segments: List<Heard> @Synchronized get() = heard.values.toList()
    @Synchronized fun hasHeard(ms: Long) = heard.floorEntry(ms)?.value?.let { ms <= it.toMs } == true

    /** Roughly which word is being read at [ms]. */
    @Synchronized fun wordAt(ms: Long): Int? {
        val b = text ?: return null
        val lo = anchors.floorEntry(ms); val hi = anchors.ceilingEntry(ms)
        if (lo == null && hi == null) return if (totalMs > 0) (b.wordCount * (ms.toDouble() / totalMs)).toInt().coerceIn(0, b.wordCount - 1) else null
        val rate = rate(b)
        if (lo != null && hi != null && hi.key > lo.key) return (lo.value + (hi.value - lo.value) * ((ms - lo.key).toDouble() / (hi.key - lo.key))).toInt()
        val a = lo ?: hi!!
        return (a.value + (ms - a.key) * rate).toInt().coerceIn(0, b.wordCount - 1)
    }

    /** Words per millisecond: from two places far apart when known, otherwise ordinary reading speed. */
    private fun rate(b: BookText): Double {
        val a = anchors.firstEntry(); val z = anchors.lastEntry()
        if (a != null && z != null && z.key - a.key > 600_000 && z.value > a.value) return (z.value - a.value).toDouble() / (z.key - a.key)
        return if (totalMs > 0) (b.wordCount.toDouble() / totalMs).coerceIn(0.0018, 0.0035) else 0.0026
    }

    @Synchronized fun timeOf(word: Int): Long? {
        val b = text ?: return null
        val lo = anchors.entries.lastOrNull { it.value <= word }; val hi = anchors.entries.firstOrNull { it.value >= word }
        if (lo == null && hi == null) return if (totalMs > 0) (totalMs * (word.toDouble() / b.wordCount)).toLong() else null
        if (lo != null && hi != null && hi.value > lo.value) return lo.key + ((hi.key - lo.key) * ((word - lo.value).toDouble() / (hi.value - lo.value))).toLong()
        val a = lo ?: hi!!
        return (a.key + (word - a.value) / rate(b)).toLong().coerceIn(0, if (totalMs > 0) totalMs else Long.MAX_VALUE)
    }

    // ------------------------------------------------------------------------------------------ asking

    /** The last thing read out, with the names in it (the most recent name first). */
    data class Passage(val text: String, val names: List<Pair<String, IntRange>>, val exact: Boolean, val upTo: Int)

    /** Finds [h] (just recognised) in the book, or uses the recognised words themselves. */
    @Synchronized fun passage(h: Heard): Passage {
        add(h)
        val b = text
        if (b != null) {
            val m = b.locate(h.text, near = wordAt(h.fromMs))
            if (m != null) {
                val r = b.passage(m.fromWord, m.toWord)
                val end = maxOf(b.charAt(m.toWord), r.last + 1).coerceAtMost(b.text.length)
                val s = b.text.substring(r.first, r.last + 1)
                val hits = Names.find(b.text, r.first, r.last + 1, plainWords(b)).map { it.name to (it.start - r.first until it.end - r.first) }
                return Passage(s, latestFirst(hits), true, end)
            }
        }
        val known = names + (story(Long.MAX_VALUE).cast.people.filter { it.mentions.size > 2 }.map { it.name })
        val hits = Names.find(h.text).map { n -> (Names.closest(n.name, known) ?: n.name) to (n.start until n.end) }
        return Passage(h.text, latestFirst(hits), false, -1)
    }

    private fun latestFirst(l: List<Pair<String, IntRange>>) = l.sortedByDescending { it.second.first }
    private var plainFor: Pair<BookText, Set<String>>? = null
    /** Ordinary words of this book, so "Will" at the start of a sentence isn't taken for a person. */
    private fun plainWords(b: BookText): Set<String> = plainFor?.takeIf { it.first === b }?.second ?: run {
        val lo = HashMap<String, Int>(); val up = HashMap<String, Int>()
        Regex("\\p{L}+").findAll(b.text).forEach { m -> val v = m.value; val k = v.lowercase(); if (v[0].isUpperCase()) up.merge(k, 1, Int::plus) else lo.merge(k, 1, Int::plus) }
        lo.filter { (k, n) -> n * 2 >= (up[k] ?: 0) }.keys.also { plainFor = b to it }
    }

    /** The story so far, as one text with everyone in it. */
    class Story(val text: String, val upTo: Int, val cast: Cast, val fromBook: Boolean, private val time: (Int) -> Long?) {
        fun timeOf(q: Quote): Long? = time(q.at)
        fun known(name: String): Known? = cast.find(name)?.let { cast.known(it, upTo) }
    }
    private var cache: Pair<String, Story>? = null

    /** Everything up to [ms]; with the book's text this is exact even for parts never recognised. [upTo]: a more exact place, when known. */
    @Synchronized fun story(ms: Long, upTo: Int = -1): Story {
        val b = text
        val place = if (upTo > 0) upTo else if (b != null) wordAt(ms)?.let { b.charAt(it) } ?: 0 else 0
        val key = if (b != null) "t$place" else "h${heard.headMap(ms, true).size}:$ms"
        cache?.takeIf { it.first == key }?.let { return it.second }
        val s = if (b != null) {
            Story(b.text, place, Cast(b.text, b.chapters, place.coerceIn(1, b.text.length)), true) { at -> timeOf(b.wordAt(at)) }
        } else {
            val sb = StringBuilder(); val at = TreeMap<Int, Heard>(); val ch = ArrayList<Pair<String, Int>>()
            val segs = heard.values.filter { it.fromMs < ms }
            var chap: String? = null
            segs.forEach { h ->
                audioChapters.lastOrNull { it.second <= h.fromMs + 2000 }?.first?.let { c -> if (c != chap) { chap = c; ch += c to sb.length } }
                at[sb.length] = h; sb.append(h.text.trim()).append(if (h.text.trim().lastOrNull() in setOf('.', '!', '?', '"')) "\n" else " ")
            }
            val t = sb.toString()
            Story(t, t.length, Cast(t, ch, loose = true), false) { p -> at.floorEntry(p)?.let { e -> e.value.fromMs + ((p - e.key).toDouble() / e.value.text.length.coerceAtLeast(1) * (e.value.toMs - e.value.fromMs)).toLong() } }
        }
        cache = key to s
        return s
    }

    /**
     * Who the listener most likely means: someone named just now, but rather the one they've hardly met than the hero
     * they've been hearing about for hours, and a person before a place.
     */
    fun likeliest(p: Passage, s: Story): String? = p.names.map { it.first }.distinct().take(8).mapIndexedNotNull { i, n ->
        val c = s.cast.find(n) ?: return@mapIndexedNotNull null
        val times = c.mentions.count { it < s.upTo }.coerceAtLeast(1)
        n to -(i * 0.5 + kotlin.math.ln(times.toDouble()) * 1.1 + (if (s.cast.isPlace(c)) 6.0 else 0.0))
    }.maxByOrNull { it.second }?.first ?: p.names.firstOrNull()?.first

    // ------------------------------------------------------------------------------------------ keeping

    @Synchronized fun json(): JSONObject = JSONObject().put("heard", JSONArray(heard.values.map { JSONArray().put(it.fromMs).put(it.toMs).put(it.text) })).put("anchors", JSONArray(anchors.map { JSONArray().put(it.key).put(it.value) }))
    @Synchronized fun load(o: JSONObject) {
        val h = o.optJSONArray("heard"); if (h != null) for (i in 0 until h.length()) h.getJSONArray(i).let { heard[it.getLong(0)] = Heard(it.getLong(0), it.getLong(1), it.getString(2)) }
        val a = o.optJSONArray("anchors"); if (a != null) for (i in 0 until a.length()) a.getJSONArray(i).let { anchors[it.getLong(0)] = it.getInt(1) }
        cache = null
    }
}
