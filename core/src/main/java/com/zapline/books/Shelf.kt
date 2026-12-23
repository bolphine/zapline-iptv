package com.zapline.books

import com.zapline.iptv.media.Chapter
import com.zapline.iptv.media.MediaInfo
import org.json.JSONArray
import org.json.JSONObject

data class Bookmark(val atMs: Long, val note: String, val quote: String, val made: Long)

/** A book on the listener's shelf: which copy plays, its files and chapters, and where they are in it. */
data class Shelved(
    val book: Book,
    val tracks: List<Track> = emptyList(),
    /** Over the whole book, not per file. */
    val chapters: List<Chapter> = emptyList(),
    val copyKey: String? = null,
    val copyName: String? = null,
    val positionMs: Long = 0,
    val finished: Boolean = false,
    val wanted: Boolean = false,
    val speed: Float = 1f,
    val added: Long = 0,
    val played: Long = 0,
    val bookmarks: List<Bookmark> = emptyList(),
    /** Name of the saved text of the book, when there is one. */
    val textFile: String? = null,
    val wiki: String? = null,
    /** Lengths and chapters have been read from the files. */
    val probed: Boolean = false,
) {
    val durationMs: Long get() = tracks.sumOf { it.durationMs }.takeIf { it > 0 && tracks.all { t -> t.durationMs > 0 } } ?: (book.minutes * 60_000L)
    val fraction: Float get() = if (finished) 1f else if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    val started get() = positionMs > 10_000 && !finished
    val leftMs get() = (durationMs - positionMs).coerceAtLeast(0)

    /** Start of each file on the book's own clock. */
    fun starts(): LongArray { val a = LongArray(tracks.size); var t = 0L; tracks.forEachIndexed { i, x -> a[i] = t; t += x.durationMs }; return a }
    /** Which file, and where in it, for a moment of the book. */
    fun locate(ms: Long): Pair<Int, Long> {
        val s = starts(); if (s.isEmpty()) return 0 to 0L
        var i = s.indexOfLast { it <= ms }.coerceAtLeast(0)
        // Files whose length isn't known yet all "start" at the same moment: use the first of them.
        while (i > 0 && s[i] == s[i - 1] && tracks[i - 1].durationMs == 0L) i--
        return i to (ms - s[i]).coerceAtLeast(0)
    }
    fun chapterIndex(ms: Long): Int = chapters.indexOfLast { it.startMs <= ms }.coerceAtLeast(0)
    fun chapterAt(ms: Long): Chapter? = chapters.getOrNull(chapterIndex(ms))

    fun json(): JSONObject = JSONObject().put("book", book.json()).put("tracks", JSONArray(tracks.map { it.json() })).put("chapters", JSONArray(chapters.map { JSONArray().put(it.title).put(it.startMs).put(it.endMs) }))
        .put("copyKey", copyKey).put("copyName", copyName).put("pos", positionMs).put("finished", finished).put("wanted", wanted).put("speed", speed.toDouble()).put("added", added).put("played", played)
        .put("marks", JSONArray(bookmarks.map { JSONObject().put("t", it.atMs).put("n", it.note).put("q", it.quote).put("m", it.made) })).put("text", textFile).put("wiki", wiki).put("probed", probed)

    companion object {
        fun from(o: JSONObject) = Shelved(Book.from(o.getJSONObject("book")),
            // Books saved by 1.0 have the addon's page as the copy's key, but not with each part.
            o.optJSONArray("tracks").objects().map(Track::from).let { l -> val page = o.str("copyKey")?.takeIf { Regex("^https?://.+/stream/.+\\.json$").matches(it) }; if (page == null) l else l.map { t -> if (t.page == null && t.where.startsWith("http")) t.copy(page = page) else t } },
            o.optJSONArray("chapters").let { a -> if (a == null) emptyList() else (0 until a.length()).map { i -> a.getJSONArray(i).let { Chapter(it.getString(0), it.getLong(1), it.getLong(2)) } } },
            o.str("copyKey"), o.str("copyName"), o.optLong("pos"), o.optBoolean("finished"), o.optBoolean("wanted"), o.optDouble("speed", 1.0).toFloat(), o.optLong("added"), o.optLong("played"),
            o.optJSONArray("marks").objects().map { Bookmark(it.optLong("t"), it.optString("n"), it.optString("q"), it.optLong("m")) }, o.str("text"), o.str("wiki"), o.optBoolean("probed"))
    }
}

/** Works out a book's chapters from whatever its files and the catalogue say. */
object Chaptering {
    /**
     * [infos] = what each file said about itself. Order of trust: chapters inside the files; one file per chapter;
     * the catalogue's chapter times, when the recording is the same length; otherwise even stretches so there's
     * always something to jump by.
     */
    fun build(tracks: List<Track>, infos: List<MediaInfo?>, known: List<Chapter>?, book: Book): List<Chapter> {
        var at = 0L
        val total = tracks.sumOf { it.durationMs }
        if (total <= 0) return emptyList()
        val inside = infos.sumOf { it?.chapters?.size ?: 0 }
        val fits = known != null && known.size > 1 && kotlin.math.abs(known.last().endMs - total) < maxOf(20_000L, total / 100)
        if (inside > maxOf(1, tracks.size) || tracks.size == 1 && inside > 1) {
            val l = ArrayList<Chapter>()
            tracks.forEachIndexed { i, t ->
                val c = infos.getOrNull(i)?.chapters.orEmpty()
                if (c.isEmpty()) l += Chapter(Matcher.trackTitle(t.name, i, book), at, at + t.durationMs)
                else c.forEach { l += Chapter(it.title, at + it.startMs, at + (if (it.endMs > 0) it.endMs else t.durationMs)) }
                at += t.durationMs
            }
            // Files that only number their chapters borrow the real names when the count matches.
            val plain = l.count { generic(it.title) } > l.size * 0.7
            if (plain && fits && known!!.size == l.size) return l.mapIndexed { i, c -> c.copy(title = known[i].title) }
            return l.map { it.copy(title = nicer(it.title)) }
        }
        if (fits && known!!.size > tracks.size * 0.8) return known.map { it.copy(endMs = minOf(it.endMs, total)) }
        if (tracks.size > 1) return tracks.mapIndexed { i, t ->
            val tag = infos.getOrNull(i)?.title?.takeIf { it.length > 2 && !it.equals(book.title, true) && tracks.size < 400 }
            val name = tag?.let { Matcher.trackTitle(it, i, book) }?.takeIf { !it.startsWith("Part ") } ?: Matcher.trackTitle(t.name, i, book)
            Chapter(nicer(name), at, at + t.durationMs).also { at += t.durationMs }
        }.let { l -> if (l.map { it.title }.distinct().size < l.size / 2) l.mapIndexed { i, c -> c.copy(title = "Part ${i + 1}") } else l }
        if (fits) return known!!
        if (total < 40 * 60_000L) return listOf(Chapter(book.title, 0, total))
        val n = (total / (30 * 60_000L)).toInt().coerceAtLeast(2); val step = total / n
        return (0 until n).map { Chapter("Part ${it + 1}", it * step, if (it == n - 1) total else (it + 1) * step) }
    }

    private fun generic(t: String) = Regex("(?i)^\\W*(chapter|part|track|section|teil|kapitel)?\\W*\\d+\\W*$").matches(t)
    private fun nicer(t: String) = if (Regex("^0*\\d{1,3}$").matches(t.trim())) "Chapter ${t.trim().toInt()}" else t.trim()
}
