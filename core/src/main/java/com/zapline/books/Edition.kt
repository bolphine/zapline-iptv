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
        private val alone = Regex("(?i)\\b(?:part|pt) ?(\\d)\\b")
        /** Words that say which edition is wanted rather than which book. */
        val words = setOf("dramatized", "dramatised", "dramatization", "dramatisation", "adaptation", "graphic", "graphicaudio", "cast", "full", "bbc", "radio", "drama", "part", "pt")

        fun of(text: String): Edition {
            val t = text.replace(Regex("[._]+"), " ").replace(Regex(" {2,}"), " ")
            val d = drama.containsMatchIn(t)
            if (whole.containsMatchIn(t)) return Edition(d)
            ofMany.find(t)?.let { m -> val a = m.groupValues[1].toInt(); val b = m.groupValues[2].toInt(); if (b in 2..12 && a in 1..b) return Edition(d, a, b) }
            return Edition(d, if (d) alone.find(t)?.groupValues?.get(1)?.toIntOrNull() else null)
        }
    }
}

val Book.edition: Edition get() = Edition.of(title).let { t -> if (t.dramatised || subtitle == null) t else t.copy(dramatised = Edition.of(subtitle).dramatised) }
/** The title without "(Part 1 of 2) (Dramatized Adaptation)" when that's shown as a label instead. */
val Book.name: String get() = if (edition.label != null) title.substringBefore(" (").substringBefore(" [").trim().ifEmpty { title } else title
/** Same for every listing of one recording, wherever it's listed. */
val Book.editionKey: String get() = Matcher.words(Matcher.short(this)).joinToString(" ") + "|" + authors.firstOrNull()?.let(Matcher::surname).orEmpty() + "|" + edition.dramatised + "|" + (edition.part ?: 0)
fun Book.sameWork(o: Book) = editionKey.substringBeforeLast('|').substringBeforeLast('|') == o.editionKey.substringBeforeLast('|').substringBeforeLast('|')

/** Puts what several shops list for a search into one list. */
object Shop {
    /** What was typed, without the words that only say which edition. */
    fun wanted(q: String) = Matcher.words(q).filter { it !in Edition.words && it !in setOf("audiobook", "audio", "unabridged") }

    /** Has every word that was typed, somewhere in its title, author, reader or series. */
    fun fits(b: Book, q: String): Boolean { val h = Matcher.words(b.title + " " + b.subtitle.orEmpty() + " " + b.authors.joinToString(" ") + " " + b.narrators.joinToString(" ") + " " + b.series.joinToString(" ") { it.name }); return wanted(q).let { w -> w.isNotEmpty() && w.withIndex().all { (i, x) -> h.any { it == x || (x.length > 2 || i == w.lastIndex) && it.startsWith(x) } } } }

    /**
     * [main] in the shop's own order, but with the book that was named first and all its editions right behind it;
     * then whatever [more] shops have that it doesn't.
     */
    fun merge(q: String, main: List<Book>, more: List<Book> = emptyList()): List<Book> {
        val have = main.map { it.editionKey }.toSet()
        val all = main + more.filter { fits(it, q) && it.editionKey !in have }
        val w = wanted(q); val drama = Edition.of(q).dramatised
        fun named(b: Book): Boolean { val t = Matcher.words(Matcher.short(b)); val by = Matcher.words(b.authors.joinToString(" ")); return t.isNotEmpty() && w.containsAll(t) && w.all { it in t || it in by } }
        return all.distinctBy { it.editionKey + "|" + it.narrators.firstOrNull() + "|" + it.abridged }.withIndex().sortedWith(compareBy(
            { if (named(it.value)) 0 else 1 }, { val e = it.value.edition; if (named(it.value) || drama) (if (e.dramatised == drama) 0 else 1) else 0 }, { if (named(it.value)) it.value.edition.part ?: 0 else 0 }, { it.index })).map { it.value }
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
