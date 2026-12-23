package com.zapline.books

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class Series(val id: String, val name: String, val number: String?)

/** An audiobook as the catalogue knows it. [id] is its Audible number, or "librivox:…", "own:…" for others. */
data class Book(
    val id: String,
    val title: String,
    val subtitle: String? = null,
    val authors: List<String> = emptyList(),
    val narrators: List<String> = emptyList(),
    val series: List<Series> = emptyList(),
    val cover: String? = null,
    val coverSmall: String? = null,
    val summary: String? = null,
    val minutes: Int = 0,
    val rating: Double? = null,
    val ratings: Int = 0,
    val released: String? = null,
    val language: String? = null,
    val genres: List<String> = emptyList(),
    val abridged: Boolean = false,
    /** A free recording's own page (archive.org), and where its text is. */
    val archive: String? = null,
    val textUrl: String? = null,
) {
    val author get() = authors.joinToString(", ")
    val mainSeries: Series? get() = series.firstOrNull { !it.number.isNullOrBlank() } ?: series.firstOrNull()
    val length: String get() = if (minutes <= 0) "" else if (minutes < 60) "$minutes min" else "${minutes / 60} h ${minutes % 60} min"
    /** Worked out once: lists and searches ask for these all the time. */
    val edition: Edition by lazy(LazyThreadSafetyMode.PUBLICATION) { Edition.of(title).let { t -> if (t.dramatised || subtitle == null) t else t.copy(dramatised = Edition.of(subtitle).dramatised) } }
    /** The title without "(Part 1 of 2) (Dramatized Adaptation)" when that's shown as a label instead. */
    val name: String by lazy(LazyThreadSafetyMode.PUBLICATION) { if (edition.label != null) title.substringBefore(" (").substringBefore(" [").trim().ifEmpty { title } else title }
    /** Same for every listing of one recording, wherever it's listed. */
    val editionKey: String by lazy(LazyThreadSafetyMode.PUBLICATION) { workKey + "|" + edition.dramatised + "|" + (edition.part ?: 0) }
    val workKey: String by lazy(LazyThreadSafetyMode.PUBLICATION) { shortWords.joinToString(" ") + "|" + authors.firstOrNull()?.let(Matcher::surname).orEmpty() }
    internal val shortWords: List<String> by lazy(LazyThreadSafetyMode.PUBLICATION) { Matcher.words(Matcher.short(this)) }
    internal val authorWords: Set<String> by lazy(LazyThreadSafetyMode.PUBLICATION) { Matcher.words(authors.joinToString(" ")).toSet() }
    /** Every word it could be searched by. */
    internal val allWords: List<String> by lazy(LazyThreadSafetyMode.PUBLICATION) { Matcher.words(title + " " + subtitle.orEmpty() + " " + authors.joinToString(" ") + " " + narrators.joinToString(" ") + " " + series.joinToString(" ") { it.name }).distinct() }

    /** Coming out later. */
    fun upcoming(today: String = java.time.LocalDate.now().toString()) = released != null && released > today

    fun json(): JSONObject = JSONObject().put("id", id).put("title", title).put("subtitle", subtitle).put("authors", JSONArray(authors)).put("narrators", JSONArray(narrators))
        .put("series", JSONArray(series.map { JSONObject().put("id", it.id).put("name", it.name).put("n", it.number) })).put("cover", cover).put("coverSmall", coverSmall).put("summary", summary)
        .put("minutes", minutes).put("rating", rating).put("ratings", ratings).put("released", released).put("language", language).put("genres", JSONArray(genres)).put("abridged", abridged).put("archive", archive).put("textUrl", textUrl)

    companion object {
        fun from(o: JSONObject) = Book(o.getString("id"), o.optString("title"), o.str("subtitle"), o.optJSONArray("authors").strings(), o.optJSONArray("narrators").strings(),
            o.optJSONArray("series").objects().map { Series(it.optString("id"), it.optString("name"), it.str("n")) }, o.str("cover"), o.str("coverSmall"), o.str("summary"), o.optInt("minutes"),
            o.optDouble("rating").takeIf { !it.isNaN() }, o.optInt("ratings"), o.str("released"), o.str("language"), o.optJSONArray("genres").strings(), o.optBoolean("abridged"), o.str("archive"), o.str("textUrl"))
    }
}

internal fun JSONObject.str(k: String) = if (isNull(k)) null else optString(k).takeIf { it.isNotBlank() && it != "null" }
internal fun JSONArray?.strings(): List<String> = if (this == null) emptyList() else (0 until length()).mapNotNull { i -> optString(i).takeIf { it.isNotBlank() && it != "null" } }
internal fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }
internal fun enc(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

object Web {
    val client: OkHttpClient = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).dispatcher(okhttp3.Dispatcher().apply { maxRequestsPerHost = 16 }).build()
    /** For addons, which look things up themselves before they answer. */
    val patient: OkHttpClient by lazy { client.newBuilder().readTimeout(55, TimeUnit.SECONDS).build() }

    /** Asks without holding a thread, so giving up on a slow place really does give up. */
    private suspend fun <T> ask(r: Request, http: OkHttpClient, use: (okhttp3.Response) -> T): T {
        val x = kotlinx.coroutines.suspendCancellableCoroutine { c ->
            val call = http.newCall(r)
            c.invokeOnCancellation { call.cancel() }
            call.enqueue(object : okhttp3.Callback {
                override fun onFailure(call: okhttp3.Call, e: java.io.IOException) { if (c.isActive) c.resumeWith(Result.failure(e)) }
                override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) { c.resume(response) { _, v, _ -> v.close() } }
            })
        }
        return withContext(Dispatchers.IO) { x.use(use) }
    }
    const val AGENT = "ZaplineBooks/1.1 (https://github.com/bolphine/zapline-iptv)"
    suspend fun text(url: String, http: OkHttpClient = client, headers: Map<String, String> = emptyMap()): String =
        ask(Request.Builder().url(url).header("User-Agent", AGENT).apply { headers.forEach { (k, v) -> header(k, v) } }.build(), http) { r ->
            if (!r.isSuccessful) throw java.io.IOException("HTTP ${r.code}")
            r.body?.string().orEmpty()
        }
    /** The answer whatever its status, for when the reason for a failure is in it. */
    suspend fun answer(url: String, http: OkHttpClient = client): Pair<Int, String> =
        ask(Request.Builder().url(url).header("User-Agent", AGENT).build(), http) { r -> r.code to r.body?.string().orEmpty() }
    suspend fun bytes(url: String, http: OkHttpClient = client, max: Long = 60L shl 20): ByteArray = withContext(Dispatchers.IO) {
        http.newCall(Request.Builder().url(url).header("User-Agent", AGENT).build()).execute().use { r ->
            if (!r.isSuccessful) throw java.io.IOException("HTTP ${r.code}")
            if ((r.body?.contentLength() ?: 0) > max) throw java.io.IOException("That file is too big.")
            r.body!!.bytes()
        }
    }
}

/**
 * The list of audiobooks: Audible's public catalogue (every title, author, narrator, series, cover and length; no
 * account needed). Only used to look things up; nothing plays from there.
 */
class Audible(private val http: OkHttpClient = Web.client, var region: String = "co.uk", private val baseOverride: String? = null) {
    private val base get() = baseOverride ?: "https://api.audible.$region/1.0/catalog"
    private val groups = "contributors,media,product_attrs,product_desc,product_extended_attrs,rating,series,category_ladders"
    /** Enough for a list: half the size, so it's quicker. A book's own page fills in the rest. */
    private val brief = "contributors,media,product_attrs,product_desc,rating,series"
    private val cache = ConcurrentHashMap<String, Pair<Long, List<Book>>>()
    private val seen = ConcurrentHashMap<String, Book>()

    /** Books met before that fit [text], to show while the shop is still being asked. */
    fun recall(text: String, n: Int = 12): List<Book> { val w = Shop.wanted(text); return seen.values.filter { Shop.fits(it, w) }.sortedByDescending { it.ratings }.take(n) }

    private suspend fun list(path: String, key: String = "products"): List<Book> {
        cache["$region$path"]?.takeIf { System.currentTimeMillis() - it.first < 30 * 60_000L }?.let { return it.second }
        val l = JSONObject(Web.text("$base$path", http)).optJSONArray(key).objects().mapNotNull(::parse)
        if (l.isNotEmpty()) cache["$region$path"] = System.currentTimeMillis() to l
        l.forEach { if (it.language == null || it.language == "english") seen[it.id] = it }
        return l
    }

    private fun q(extra: String, n: Int, page: Int = 1, g: String = groups) = "/products?$extra&num_results=$n&page=${page - 1}&response_groups=$g&image_sizes=500,1024"

    suspend fun search(text: String, n: Int = 30, page: Int = 1) = list(q("keywords=${enc(text)}", n, page, brief)).filter { it.minutes > 0 || it.upcoming() }.sortedBy { if (it.language == null || it.language == "english") 0 else 1 }
    suspend fun byTitle(title: String, author: String?) = list(q("title=${enc(title)}" + (author?.let { "&author=${enc(it)}" } ?: ""), 10))
    suspend fun byAuthor(name: String, page: Int = 1) = list(q("author=${enc(name)}&products_sort_by=BestSellers", 40, page))
    suspend fun byNarrator(name: String, page: Int = 1) = list(q("narrator=${enc(name)}&products_sort_by=BestSellers", 40, page))
    /** [sort]: BestSellers, -ReleaseDate or AvgRating. */
    suspend fun browse(category: String?, sort: String = "BestSellers", page: Int = 1, n: Int = 30) = list(q((category?.let { "category_id=$it&" } ?: "") + "products_sort_by=$sort", n, page))
    suspend fun book(id: String): Book = parse(JSONObject(Web.text("$base/products/$id?response_groups=$groups&image_sizes=500,1024", http)).getJSONObject("product")) ?: throw java.io.IOException("Couldn't load this book.")

    /** Books people who liked [id] also liked. */
    suspend fun similar(id: String, n: Int = 20) = list("/products/$id/sims?num_results=$n&similarity_type=RawSimilarities&response_groups=$groups&image_sizes=500,1024", "similar_products")

    /** Every book of a series, in order: the plain readings, or the dramatised ones part by part. */
    suspend fun series(id: String, dramatised: Boolean = false): List<Book> {
        val kids = JSONObject(Web.text("$base/products/$id?response_groups=relationships", http)).getJSONObject("product").optJSONArray("relationships").objects()
            .filter { it.optString("relationship_to_product") == "child" }.map { it.optString("asin") to it.optString("sequence") }.distinctBy { it.first }.take(100)
        val books = kids.chunked(40).flatMap { c -> list("/products?asins=${c.joinToString(",") { it.first }}&num_results=50&response_groups=$groups&image_sizes=500,1024") }
        fun num(b: Book) = b.series.firstOrNull { it.id == id }?.number?.let { Regex("\\d+(\\.\\d+)?").find(it)?.value?.toDoubleOrNull() }
        // The same book can be listed several times (reissues, other narrators): keep the most rated of each number.
        return books.filter { !it.abridged }.let { l -> l.filter { it.edition.dramatised == dramatised }.ifEmpty { l } }.groupBy { (num(it) ?: it.title) to it.edition.part }.values.map { l -> l.maxByOrNull { it.ratings }!! }.sortedWith(compareBy({ num(it) ?: 999.0 }, { it.edition.part ?: 0 }, { it.released }))
    }

    companion object {
        /** Genres worth a shelf, per region (their numbers differ). */
        val genres: Map<String, List<Pair<String, String>>> = mapOf(
            "co.uk" to listOf("Sci-Fi & Fantasy" to "19378442031", "Crime & Thrillers" to "19378373031", "Fiction" to "19378253031", "Biography" to "19393912031", "History" to "19394237031", "Romance" to "19378419031", "Comedy" to "34003924031",
                "Self-development" to "19395215031", "Science" to "19395453031", "Business" to "19393964031", "Young adult" to "19377559031", "Children" to "19376662031", "Politics & society" to "19395077031", "Health" to "19394104031", "Travel" to "19395575031", "Sport" to "19395513031", "Classics" to ""),
            "com" to listOf("Sci-Fi & Fantasy" to "18580606011", "Crime & Thrillers" to "18574597011", "Fiction" to "18574426011", "Biography" to "18571951011", "History" to "18573518011", "Romance" to "18580518011", "Comedy" to "24427740011",
                "Business" to "18572029011", "Young adult" to "18580715011", "Children" to "18572091011", "Classics" to ""),
        )

        fun parse(o: JSONObject): Book? {
            val id = o.str("asin") ?: return null
            val title = o.str("title") ?: return null
            if (o.optString("content_type").let { it == "Podcast" || it == "Show" || it == "Episode" }) return null
            val r = o.optJSONObject("rating")?.optJSONObject("overall_distribution")
            val img = o.optJSONObject("product_images")
            return Book(id, title, o.str("subtitle"), o.optJSONArray("authors").objects().mapNotNull { it.str("name") }.filter { !it.contains(" - ") }.ifEmpty { o.optJSONArray("authors").objects().mapNotNull { it.str("name") } }.take(4),
                o.optJSONArray("narrators").objects().mapNotNull { it.str("name") }.take(8),
                o.optJSONArray("series").objects().map { Series(it.optString("asin"), it.optString("title"), it.str("sequence")) }.sortedBy { if (it.number == null) 1 else 0 },
                img?.str("1024") ?: img?.str("500"), img?.str("500"), o.str("publisher_summary")?.let(::plain), o.optInt("runtime_length_min"),
                r?.optDouble("display_average_rating")?.takeIf { !it.isNaN() && it > 0 }, r?.optInt("num_ratings") ?: 0, o.str("release_date"), o.str("language"),
                o.optJSONArray("category_ladders").objects().flatMap { l -> l.optJSONArray("ladder").objects().mapNotNull { it.str("name") } }.distinct().take(6), o.optString("format_type") == "abridged")
        }

        fun plain(h: String) = BookText.entities(h.replace(Regex("<br ?/?>|</p>|</li>", RegexOption.IGNORE_CASE), "\n").replace(Regex("<[^>]+>"), "")).replace(Regex("[ \\t]+"), " ").replace(Regex("\\n\\s*\\n+"), "\n\n").trim()
    }
}

/** Free recordings of out-of-copyright books, read by volunteers and kept on archive.org. They play with no debrid service at all. */
class LibriVox(private val http: OkHttpClient = Web.client, private val archive: String = "https://archive.org", private val librivox: String = "https://librivox.org") {
    private fun query(q: String, n: Int, page: Int) = "$archive/advancedsearch.php?q=${enc(q)}&fl%5B%5D=identifier&fl%5B%5D=title&fl%5B%5D=creator&fl%5B%5D=downloads&fl%5B%5D=runtime&fl%5B%5D=language&fl%5B%5D=description&sort%5B%5D=downloads+desc&rows=$n&page=$page&output=json"

    suspend fun popular(page: Int = 1, n: Int = 30) = run(query("collection:librivoxaudio AND language:(eng OR English)", n, page))
    suspend fun search(text: String, n: Int = 20): List<Book> {
        val words = text.replace(Regex("[^\\p{L}\\p{N} ]"), " ").trim().split(Regex("\\s+")).filter { it.length > 1 }.take(8)
        if (words.isEmpty()) return emptyList()
        return run(query("collection:librivoxaudio AND (" + words.joinToString(" AND ") { "(title:$it OR creator:$it)" } + ")", n, 1))
    }

    private suspend fun run(url: String) = JSONObject(Web.text(url, http)).optJSONObject("response")?.optJSONArray("docs").objects().map { d ->
        val id = d.getString("identifier")
        val c = d.opt("creator").let { if (it is JSONArray) it.strings() else listOfNotNull(it as? String) }
        val run = d.opt("runtime")?.toString()?.split(':')?.mapNotNull { it.trim().toDoubleOrNull() }.orEmpty()
        val desc = d.opt("description").let { if (it is JSONArray) it.strings().joinToString("\n") else it as? String }
        Book("librivox:$id", d.optString("title").replace(Regex("(?i) ?\\((version|dramatic).*?\\)"), "").trim(), authors = c, narrators = listOf("LibriVox volunteers"), cover = "$archive/services/img/$id", coverSmall = "$archive/services/img/$id",
            summary = desc?.let(Audible::plain), minutes = when (run.size) { 3 -> (run[0] * 60 + run[1]).toInt(); 2 -> run[0].toInt(); else -> 0 }, language = "english", genres = listOf("Free classic"), archive = id,
            textUrl = desc?.let { Regex("gutenberg\\.org/(?:etext|ebooks|files|cache/epub)/(\\d+)").find(it)?.groupValues?.get(1) }?.let { "https://www.gutenberg.org/ebooks/$it.txt.utf-8" })
    }

    /** The parts of a recording, in order, best sound first when there's a choice. */
    suspend fun tracks(id: String): List<Track> {
        val o = JSONObject(Web.text("$archive/metadata/$id", http))
        val files = o.optJSONArray("files").objects()
        val mp3 = files.filter { it.optString("name").endsWith(".mp3", true) }
        val pick = listOf("128Kbps MP3", "VBR MP3", "64Kbps MP3").firstNotNullOfOrNull { f -> mp3.filter { it.optString("format").equals(f, true) }.ifEmpty { null } } ?: mp3
        if (pick.isEmpty()) throw java.io.IOException("This recording has no audio files.")
        return pick.sortedWith(compareBy({ it.str("track")?.substringBefore('/')?.toIntOrNull() ?: 9999 }, { it.optString("name") })).map { f ->
            val n = f.optString("name")
            val len = f.str("length")?.let { l -> if (':' in l) l.split(':').fold(0.0) { a, p -> a * 60 + (p.toDoubleOrNull() ?: 0.0) } else l.toDoubleOrNull() } ?: 0.0
            Track("$archive/download/$id/${n.split('/').joinToString("/") { enc(it) }}", f.str("title") ?: n, f.optLong("size"), (len * 1000).toLong())
        }
    }

    /** Where the text the readers used is, from LibriVox's own record of the book. */
    suspend fun textFor(title: String): String? = runCatching {
        val b = JSONObject(Web.text("$librivox/api/feed/audiobooks/?title=${enc("^$title")}&format=json&extended=1&limit=3", http)).optJSONArray("books").objects()
        b.firstNotNullOfOrNull { it.str("url_text_source")?.let { u -> Regex("/(?:etext|ebooks|files|cache/epub)/(\\d+)").find(u)?.groupValues?.get(1) } }?.let { "https://www.gutenberg.org/ebooks/$it.txt.utf-8" }
    }.getOrNull()
}

/** Chapter names and times for books whose files don't have any (Audnexus, a free community service). */
class ChapterNames(private val http: OkHttpClient = Web.client, private val base: String = "https://api.audnex.us") {
    suspend fun get(asin: String, region: String): List<com.zapline.iptv.media.Chapter>? {
        val r = if (region == "com") "us" else region.substringAfterLast('.')
        val o = listOf(r, "us", "uk").distinct().firstNotNullOfOrNull { x -> runCatching { JSONObject(Web.text("$base/books/$asin/chapters?region=$x", http)) }.getOrNull()?.takeIf { it.has("chapters") } } ?: return null
        return o.optJSONArray("chapters").objects().map { com.zapline.iptv.media.Chapter(it.optString("title"), it.optLong("startOffsetMs"), it.optLong("startOffsetMs") + it.optLong("lengthMs")) }
    }
}
