package com.zapline.books

/**
 * Which recording of a book something is: the plain reading, or a dramatised one (GraphicAudio, BBC radio, full cast),
 * which is often sold in parts. Two editions of one book are different things to look for.
 */
data class Edition(val dramatised: Boolean = false, val part: Int? = null, val of: Int? = null) {
    val label: String? get() = listOfNotNull(if (dramatised) "Dramatised" else null, part?.let { "part $it" + (of?.let { n -> " of $n" } ?: "") }).joinToString(" · ").ifEmpty { null }?.replaceFirstChar { it.uppercase() }

    companion object {
        private val drama = Regex("(?i)dramati[sz](?:ed|ations?)|graphic ?audio|full[ -]?cast|\\bradio (?:play|drama)|\\baudio drama|[\\[(]GA[\\])]")
        private val whole = Regex("(?i)\\bparts? 1 ?(?:-|–|&|and|to|,) ?\\d|\\b1 ?[-–&] ?\\d{1,2} of \\d")
        private val ofMany = Regex("(?i)(?<!book )(?<!bk )(?<!\\d)(\\d{1,2}) ?of ?(\\d{1,2})(?!\\d)")
        private val dots = Regex("[._]+"); private val gaps = Regex(" {2,}")
        private val alone = Regex("(?i)\\b(?:part|pt) ?(\\d)\\b")
        /** Words that say which edition is wanted rather than which book. */
        val words = setOf("dramatized", "dramatised", "dramatization", "dramatisation", "adaptation", "graphic", "graphicaudio", "cast", "full", "bbc", "radio", "drama", "part", "pt")

        fun of(text: String): Edition {
            val t = text.replace(dots, " ").replace(gaps, " ")
            val d = drama.containsMatchIn(t)
            if (whole.containsMatchIn(t)) return Edition(d)
            ofMany.find(t)?.let { m -> val a = m.groupValues[1].toInt(); val b = m.groupValues[2].toInt(); if (b in 2..12 && a in 1..b) return Edition(d, a, b) }
            return Edition(d, if (d) alone.find(t)?.groupValues?.get(1)?.toIntOrNull() else null)
        }
    }
}

fun Book.sameWork(o: Book) = workKey == o.workKey

/** Puts what several shops list for a search into one list. */
object Shop {
    /** What was typed, without the words that only say which edition. */
    fun wanted(q: String) = Matcher.words(q).filter { it !in Edition.words && it !in setOf("audiobook", "audio", "unabridged") }

    /** Has every word that was typed, somewhere in its title, author, reader or series. */
    fun fits(b: Book, q: String): Boolean = fits(b, wanted(q))
    fun fits(b: Book, w: List<String>): Boolean = w.isNotEmpty() && w.withIndex().all { (i, x) -> b.allWords.any { it == x || (x.length > 2 || i == w.lastIndex) && it.startsWith(x) } }

    /**
     * [main] in the shop's own order, but with the book that was named first and all its editions right behind it;
     * then whatever [more] shops have that it doesn't.
     */
    fun merge(q: String, main: List<Book>, more: List<Book> = emptyList()): List<Book> {
        val have = main.map { it.editionKey }.toSet()
        val w = wanted(q); val all = main + more.filter { fits(it, w) && it.editionKey !in have }
        val drama = Edition.of(q).dramatised
        fun named(b: Book): Boolean { val t = b.shortWords; return t.isNotEmpty() && w.containsAll(t) && w.all { it in t || it in b.authorWords } }
        class Row(val b: Book, val i: Int) { val n = named(b); val e = b.edition }
        return all.distinctBy { it.editionKey + "|" + it.narrators.firstOrNull() + "|" + it.abridged }.mapIndexed { i, b -> Row(b, i) }.sortedWith(compareBy(
            { if (it.n) 0 else 1 }, { if (it.n || drama) (if (it.e.dramatised == drama) 0 else 1) else 0 }, { if (it.n) it.e.part ?: 0 else 0 }, { it.i })).map { it.b }
    }
}

/** Apple's audiobook shop: lists dramatised editions that Audible doesn't sell. Allows about 20 questions a minute. */
class Apple(private val http: okhttp3.OkHttpClient = Web.client, private val base: String = "https://itunes.apple.com") {
    private val cache = java.util.concurrent.ConcurrentHashMap<String, List<Book>>()
    suspend fun search(text: String, region: String, n: Int = 30): List<Book> {
        val c = when (val r = region.substringAfterLast('.')) { "com" -> "us"; "uk" -> "gb"; else -> r }
        val u = "$base/search?media=audiobook&country=$c&limit=$n&term=${enc(text)}"
        return cache[u] ?: org.json.JSONObject(Web.text(u, http)).optJSONArray("results").objects().mapNotNull(::parse).also { if (it.isNotEmpty()) cache[u] = it }
    }

    companion object {
        /** "Iron Gold (1 of 2) [Dramatized Adaptation] : Red Rising Saga 4 (Red Rising)" → title, and the series as subtitle. */
        fun parse(o: org.json.JSONObject): Book? {
            val id = o.optLong("collectionId").takeIf { it > 0 } ?: return null
            val full = o.str("collectionName") ?: return null
            val name = full.replace(Regex("(?i) ?\\(unabridged\\)"), ""); val head = name.substringBefore(" : ").trim()
            // A last bracket that isn't about the edition is the series.
            val tail = Regex(" \\(([^()]+)\\)$").find(head)?.takeIf { val e = Edition.of(it.value); !e.dramatised && e.part == null }
            val art = o.str("artworkUrl100")
            return Book("apple:$id", if (tail != null) head.removeSuffix(tail.value) else head, tail?.groupValues?.get(1) ?: name.substringAfter(" : ", "").trim().ifEmpty { null }?.takeIf { it.length < 80 },
                authors = o.str("artistName")?.split(Regex(", | & "))?.take(4).orEmpty(), cover = art?.replace("100x100", "600x600"), coverSmall = art?.replace("100x100", "300x300"),
                summary = o.str("description")?.let(Audible::plain), released = o.str("releaseDate")?.take(10), genres = listOfNotNull(o.str("primaryGenreName")), abridged = Regex("(?i)\\(abridged\\)").containsMatchIn(full))
        }
    }
}
