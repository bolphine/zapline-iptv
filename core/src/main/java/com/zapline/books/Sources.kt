package com.zapline.books

import com.zapline.iptv.stream.TorBox
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import org.json.JSONObject

/**
 * One audio file. [where] is a web link, a file on the phone, or "torbox:torrents:<item>:<file>" (its real link is
 * fetched when it's played, because debrid links stop working after a few hours and books take days).
 */
data class Track(val where: String, val name: String, val size: Long = 0, val durationMs: Long = 0, val headers: Map<String, String> = emptyMap()) {
    fun json(): JSONObject = JSONObject().put("w", where).put("n", name).put("s", size).put("d", durationMs).apply { if (headers.isNotEmpty()) put("h", JSONObject(headers)) }
    companion object { fun from(o: JSONObject) = Track(o.getString("w"), o.optString("n"), o.optLong("s"), o.optLong("d"), o.optJSONObject("h")?.let { h -> h.keys().asSequence().associateWith { h.optString(it) } } ?: emptyMap()) }
}

/** A copy of the book found somewhere. */
data class Copy(
    val title: String,
    val kind: Kind,
    val origin: String,
    val size: Long = 0,
    val seeders: Int = -1,
    /** Starts straight away; null when unknown. */
    val ready: Boolean? = null,
    val hash: String? = null,
    val magnet: String? = null,
    /** TorBox item ("torrents:123"), addon stream page, or archive id. */
    val ref: String? = null,
) {
    enum class Kind { TORRENT, LIBRARY, ADDON, FREE }
    val key get() = hash?.lowercase() ?: ref ?: title
    val format: String? get() = Regex("(?i)\\b(m4b|m4a|mp3|flac|aac|opus|ogg)\\b").find(title)?.value?.uppercase()
    val kbps: Int? get() = Regex("(?i)\\b(\\d{2,3}) ?k(?:b(?:ps|/s)?|bps)?\\b").find(title)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 16..512 }
}

data class Found(val copies: List<Ranked>, val notes: List<String>) {
    data class Ranked(val copy: Copy, val score: Double, val reason: String?)
    val best get() = copies.firstOrNull { it.reason == null }?.copy
}

/** Decides which copies really are the book asked for, and which is best. */
object Matcher {
    private val noise = setOf("the", "a", "an", "of", "and", "to", "in", "audiobook", "audio", "book", "unabridged", "novel", "mp3", "m4b", "by", "read")
    fun words(s: String) = Names.plain(s.lowercase()).replace("&", " and ").replace(Regex("['’]"), "").split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
    private fun strong(s: String) = words(s).filter { it !in noise }.ifEmpty { words(s) }

    /** Title without the parts sellers add: "Dune: Book One in the Dune Chronicles" → "Dune". */
    fun shortTitle(t: String) = t.substringBefore(" (").let { b -> b.substringBefore(": ").let { if (words(it).any { w -> w !in noise }) it else b } }.trim()

    fun reject(c: Copy, b: Book): String? {
        val have = words(c.title).toSet()
        val want = strong(shortTitle(b.title))
        val hit = want.count { it in have }
        if (hit < want.size && hit < want.size * 0.8) return "Another book"
        val surnames = b.authors.map { a -> words(a).last() }
        val author = surnames.isEmpty() || surnames.any { it in have }
        // One- or two-word titles match all sorts: the author has to be there too.
        if (!author && (want.size <= 2 || c.kind == Copy.Kind.TORRENT)) return "Another author"
        val n = b.mainSeries?.number?.toDoubleOrNull()
        val num = Regex("(?i)\\b(?:book|bk|vol|volume|#) ?0*(\\d{1,2})(?!\\d|[ .]?-)").find(c.title)?.groupValues?.get(1)?.toDoubleOrNull()
        if (n != null && num != null && num != n && b.mainSeries?.let { s -> strong(s.name).all { it in have } } == true && want.any { it in strong(b.mainSeries!!.name) }) return "Another book in the series"
        if (Regex("(?i)\\b(german|deutsch|hörbuch|french|français|audiolivre|spanish|español|audiolibro|italian|italiano|polish|audiobook pl|dutch|nederlands|russian)\\b").containsMatchIn(c.title) && b.language in setOf(null, "english")) return "Another language"
        if (Regex("(?i)\\b(epub|pdf|mobi|azw3|ebook)\\b").containsMatchIn(c.title) && c.format == null && c.size in 1..(40L shl 20)) return "Text, not audio"
        if (c.kind != Copy.Kind.LIBRARY && c.size > 0 && b.minutes > 60 && c.size * 8.0 / (b.minutes * 60) / 1000 < 14) return "Too small to be the whole book"
        return null
    }

    fun score(c: Copy, b: Book): Double {
        var s = when { c.kind == Copy.Kind.LIBRARY -> 1200.0; c.ready == true || c.kind == Copy.Kind.FREE -> 1000.0; c.kind == Copy.Kind.ADDON && c.ready == null -> 800.0; else -> 200.0 + minOf(80.0, Math.log(maxOf(1, c.seeders).toDouble()) * 16) }
        val have = words(c.title).toSet()
        s += b.narrators.count { n -> words(n).last() in have }.coerceAtMost(2) * 12.0
        s += when (c.format) { "M4B" -> 14.0; "M4A" -> 6.0; "FLAC" -> 2.0; "MP3" -> 5.0; else -> 0.0 }
        if (Regex("(?i)\\bunabridged\\b").containsMatchIn(c.title)) s += 4 else if (Regex("(?i)\\babridged\\b").containsMatchIn(c.title) && !b.abridged) s -= 60
        if (Regex("(?i)graphic ?audio|dramati[sz]ed|full cast").containsMatchIn(c.title) && !Regex("(?i)dramati[sz]ed|full.cast").containsMatchIn(b.title + b.subtitle.orEmpty())) s -= 40
        // About right for its length: 64–128 kbps speech. Whole-series bundles are far bigger and slower to open.
        if (c.size > 0 && b.minutes > 0) { val k = c.size * 8.0 / (b.minutes * 60) / 1000; s += when { k in 56.0..140.0 -> 12.0; k in 30.0..200.0 -> 6.0; k > 420 -> -14.0; else -> 0.0 } }
        val extra = words(c.title).count { it !in strong(b.title) && it !in noise }
        s -= minOf(8.0, extra * 0.4)
        return s
    }

    fun rank(l: List<Copy>, b: Book): List<Found.Ranked> = l.distinctBy { it.key }.map { c -> val r = reject(c, b); Found.Ranked(c, if (r == null) score(c, b) else -1000.0, r) }.sortedByDescending { it.score }

    // ------------------------------------------------------------------------------------------ files inside a download

    data class Entry(val id: Int, val path: String, val size: Long)
    private val audio = Regex("(?i)\\.(mp3|m4b|m4a|aac|flac|ogg|oga|opus|wav|wma)$")
    private val texts = Regex("(?i)\\.epub$")

    fun natural(a: String, b: String): Int {
        val x = Regex("\\d+|\\D+").findAll(a.lowercase()).map { it.value }.toList(); val y = Regex("\\d+|\\D+").findAll(b.lowercase()).map { it.value }.toList()
        for (i in 0 until minOf(x.size, y.size)) {
            val p = x[i]; val q = y[i]
            val c = if (p[0].isDigit() && q[0].isDigit()) (p.trimStart('0').ifEmpty { "0" }).let { m -> q.trimStart('0').ifEmpty { "0" }.let { n -> if (m.length != n.length) m.length - n.length else m.compareTo(n) } } else p.compareTo(q)
            if (c != 0) return c
        }
        return x.size - y.size
    }

    /** This book's audio files in listening order. In a bundle of several books, only this one's. */
    fun pick(files: List<Entry>, b: Book): List<Entry> {
        val a = files.filter { audio.containsMatchIn(it.path) && !Regex("(?i)\\bsample\\b").containsMatchIn(it.path) }
        if (a.size <= 1) return a
        val want = strong(shortTitle(b.title)).toSet()
        val seriesWords = b.series.flatMap { strong(it.name) }.toSet()
        fun closeness(s: String): Double { val w = words(s).toSet(); val own = want - seriesWords; val base = if (own.isEmpty()) want else own; return base.count { it in w }.toDouble() / base.size.coerceAtLeast(1) }
        val sorted = Comparator<Entry> { x, y -> natural(x.path, y.path) }
        // Folder per book, or one file per book.
        val root = a.map { it.path.split('/').dropLast(1) }.let { p -> var n = 0; while (p.all { it.size > n } && p.map { it[n] }.distinct().size == 1) n++; n }
        val groups = a.groupBy { it.path.split('/').drop(root).let { p -> if (p.size > 1) p[0] else "" } }
        val num = b.mainSeries?.number?.toDoubleOrNull()?.takeIf { it % 1.0 == 0.0 }?.toInt()
        fun numbered(s: String) = num != null && Regex("(?i)(?:^|book|bk|vol|#|\\[|\\() ?0*$num(?!\\d)").containsMatchIn(s.trim())
        if (groups.size > 1 && groups.keys.none { Regex("(?i)^(cd|disc|disk|part|pt|side)[ ._-]?\\d+").containsMatchIn(it) }) {
            val best = groups.entries.maxByOrNull { (k, _) -> closeness(k) * 2 + if (numbered(k)) 0.6 else 0.0 }!!
            if (best.key.isNotEmpty() && (closeness(best.key) >= 0.6 || numbered(best.key)) && groups.keys.count { closeness(it) >= closeness(best.key) && numbered(it) == numbered(best.key) } == 1) return pick(best.value.map { it.copy() }, b).ifEmpty { best.value.sortedWith(sorted) }
        }
        val m4b = a.filter { it.path.endsWith(".m4b", true) }
        if (m4b.size > 1) {
            val named = m4b.map { it to closeness(it.path.substringAfterLast('/')) + if (numbered(it.path.substringAfterLast('/'))) 0.4 else 0.0 }
            val top = named.maxOf { it.second }
            val win = named.filter { it.second == top }
            if (top >= 0.6 && win.size == 1 && named.any { it.second < top - 0.3 }) return listOf(win[0].first)
        }
        // The same book in two formats: keep one.
        if (m4b.isNotEmpty() && m4b.size < a.size && a.any { it.path.endsWith(".mp3", true) }) return m4b.sortedWith(sorted)
        return a.sortedWith(sorted)
    }

    /** The book's text, when the download includes it. */
    fun text(files: List<Entry>, b: Book): Entry? = files.filter { texts.containsMatchIn(it.path) && it.size < (60L shl 20) }.let { l -> if (l.size <= 1) l.firstOrNull() else { val w = strong(shortTitle(b.title)); l.maxByOrNull { e -> val h = words(e.path.substringAfterLast('/')).toSet(); w.count { it in h } } } }

    /** "03 - The Boy Who Lived.mp3" → "The Boy Who Lived"; plain numbers become "Part 3". */
    fun trackTitle(name: String, i: Int, b: Book?): String {
        var n = name.substringAfterLast('/').replace(audio, "").replace('_', ' ')
        if (b != null) n = n.replace(Regex(Regex.escape(shortTitle(b.title)), RegexOption.IGNORE_CASE), "").let { x -> b.authors.fold(x) { s, a -> s.replace(a, "", true) } }
        n = n.replace(Regex("^[\\s\\-–.,()\\[\\]]*\\d{1,3}(?:\\s*(?:of|/)\\s*\\d+)?[\\s\\-–.,)\\]]*"), "").replace(Regex("(?i)\\b(unabridged|audiobook|track)\\b"), "").replace(Regex("\\s+"), " ").trim(' ', '-', '–', '.', ',', '(', ')')
        return if (n.count { it.isLetter() } < 3 || Regex("(?i)^(part|cd|disc|pt)$").matches(n)) "Part ${i + 1}" else n
    }
}

/** A Stremio addon that offers audiobooks (its catalogue can be searched, and its streams are the book's files). */
class BookAddon(link: String, private val http: OkHttpClient = Web.client) {
    val base = link.trim().removeSuffix("/").removeSuffix("/manifest.json").replace(Regex("^stremio://"), "https://")
    var name = base.substringAfter("://").substringBefore('/'); private set
    private var catalogs: List<Pair<String, String>>? = null

    /** Reads what the addon offers; complains when it can't search for books. */
    suspend fun load(): BookAddon {
        val j = JSONObject(Web.text("$base/manifest.json", http))
        name = j.str("name") ?: name
        catalogs = j.optJSONArray("catalogs").objects().filter { c ->
            val t = c.optString("type"); val searchable = c.optJSONArray("extra").objects().any { it.optString("name") == "search" } || "search" in c.optJSONArray("extraSupported").strings()
            searchable && (Regex("(?i)audio|book|other").containsMatchIn(t) || Regex("(?i)audio ?book|book").containsMatchIn(c.optString("name") + c.optString("id"))) && t !in setOf("movie", "series")
        }.map { it.optString("type") to it.optString("id") }
        if (catalogs!!.isEmpty()) throw java.io.IOException("$name doesn't offer audiobooks.")
        return this
    }

    suspend fun search(q: String): List<Copy> {
        val c = catalogs ?: load().catalogs!!
        return c.flatMap { (type, id) ->
            JSONObject(Web.text("$base/catalog/${enc(type)}/${enc(id)}/search=${enc(q)}.json", http)).optJSONArray("metas").objects().mapNotNull { m ->
                val d = listOfNotNull(m.str("name"), m.str("description"), m.str("releaseInfo")).joinToString(" · ")
                Copy(m.str("name")?.let { n -> n + (Regex("(?i)\\b(m4b|mp3|flac|m4a)\\b").find(d)?.value?.let { f -> if (n.contains(f, true)) "" else " $f" } ?: "") + (if (m.str("description") != null) " · " + m.str("description")!!.replace("\n", " · ").take(160) else "") } ?: return@mapNotNull null,
                    Copy.Kind.ADDON, name, com.zapline.iptv.stream.StremioAddon.sizeFrom(d), ready = when { Regex("⏳|will download|not cached|uncached|adds to", RegexOption.IGNORE_CASE).containsMatchIn(d) -> false; Regex("⚡|instant|\\bcached", RegexOption.IGNORE_CASE).containsMatchIn(d) -> true; else -> null },
                    ref = "$base/stream/${enc(m.str("type") ?: type)}/${enc(m.optString("id"))}.json")
            }
        }
    }

    companion object {
        /** The book's files from an addon, or a message saying what it's waiting for. */
        suspend fun files(ref: String, http: OkHttpClient = Web.client): List<Track> {
            val s = JSONObject(Web.text(ref, http)).optJSONArray("streams").objects()
            val t = s.mapNotNull { o ->
                val url = o.str("url")?.takeIf { it.startsWith("http") } ?: return@mapNotNull null
                val h = o.optJSONObject("behaviorHints")
                val head = h?.optJSONObject("proxyHeaders")?.optJSONObject("request")?.let { r -> r.keys().asSequence().associateWith { r.optString(it) } } ?: emptyMap()
                Track(url, h?.str("filename") ?: (o.str("title") ?: o.str("description") ?: o.str("name") ?: "").lines().first(), h?.optLong("videoSize") ?: 0, headers = head)
            }
            if (t.isEmpty()) throw NotReady((s.firstNotNullOfOrNull { it.str("title") ?: it.str("description") } ?: "The addon has no files for this yet.").replace(Regex("^[⏳⚠️\\s]+"), ""))
            return t
        }
    }
}

class NotReady(message: String) : java.io.IOException(message)

/** An indexer the user runs or subscribes to (Prowlarr, Jackett, NZBHydra…), searched through the Torznab standard. */
class Torznab(private val link: String, private val http: OkHttpClient = Web.client) {
    val name: String get() = link.substringAfter("://").substringBefore('/').substringBefore(':')
    suspend fun search(q: String): List<Copy> {
        val sep = if ('?' in link) "&" else "?"
        return parse(Web.text("$link${sep}t=search&cat=3030&extended=1&q=${enc(q)}", http), name)
    }
    companion object {
        fun parse(xml: String, origin: String): List<Copy> {
            Regex("<error[^>]*description=\"([^\"]+)\"").find(xml)?.let { throw java.io.IOException(it.groupValues[1]) }
            return Regex("<item>([\\s\\S]*?)</item>").findAll(xml).mapNotNull { m ->
                val i = m.groupValues[1]
                fun tag(t: String) = Regex("<$t[^>]*>([\\s\\S]*?)</$t>").find(i)?.groupValues?.get(1)?.replace("<![CDATA[", "")?.replace("]]>", "")?.let(BookText::entities)?.trim()
                fun attr(n: String) = Regex("name=\"$n\"\\s+value=\"([^\"]*)\"", RegexOption.IGNORE_CASE).find(i)?.groupValues?.get(1)?.let(BookText::entities)
                val magnet = attr("magneturl") ?: listOfNotNull(tag("guid"), tag("link"), Regex("<enclosure[^>]*url=\"([^\"]+)\"").find(i)?.groupValues?.get(1)?.let(BookText::entities)).firstOrNull { it.startsWith("magnet:") }
                val hash = attr("infohash") ?: magnet?.let(::hashOf) ?: return@mapNotNull null
                Copy(tag("title") ?: return@mapNotNull null, Copy.Kind.TORRENT, origin, tag("size")?.toLongOrNull() ?: attr("size")?.toLongOrNull() ?: 0, attr("seeders")?.toIntOrNull() ?: -1, hash = hash.lowercase(), magnet = magnet ?: "magnet:?xt=urn:btih:$hash")
            }.toList()
        }
        fun hashOf(magnet: String) = Regex("(?i)btih:([a-f0-9]{40}|[a-z2-7]{32})").find(magnet)?.groupValues?.get(1)
        fun nameOf(magnet: String) = Regex("[?&]dn=([^&]+)").find(magnet)?.groupValues?.get(1)?.let { java.net.URLDecoder.decode(it, "UTF-8") }
    }
}

/** Looks everywhere the user has set up, at once. */
class BookFinder(
    private val torbox: TorBox,
    private val hasKey: () -> Boolean,
    private val addons: () -> List<BookAddon>,
    private val indexers: () -> List<Torznab>,
    private val free: LibriVox = LibriVox(),
) {
    suspend fun find(b: Book): Found = coroutineScope {
        val notes = java.util.Collections.synchronizedList(ArrayList<String>())
        val short = Matcher.shortTitle(b.title)
        val q = (short + " " + (b.authors.firstOrNull() ?: "")).trim()
        suspend fun <T> tryTo(who: String, f: suspend () -> List<T>): List<T> = withTimeoutOrNull(20_000) { try { f() } catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e; notes += "$who: ${e.message ?: "no answer"}"; emptyList() } } ?: run { notes += "$who took too long"; emptyList() }
        val jobs = buildList {
            b.archive?.let { a -> add(async { listOf(Copy("${b.title} – ${b.author}", Copy.Kind.FREE, "LibriVox", ready = true, ref = a)) }) }
            if (b.archive == null) add(async { tryTo("LibriVox") { free.search(q, 6).filter { f -> Matcher.words(f.title).containsAll(Matcher.words(short)) }.map { Copy("${it.title} – ${it.author} (free recording)", Copy.Kind.FREE, "LibriVox", ready = true, ref = it.archive) } } })
            if (hasKey()) add(async { tryTo("Your TorBox") { torbox.library().map { Copy(it.name, Copy.Kind.LIBRARY, "Your TorBox", it.size, ready = it.ready, hash = it.hash, ref = "${it.type}:${it.id}") } } })
            addons().forEach { a -> add(async { tryTo(a.name) { a.search(q).ifEmpty { a.search(short) } } }) }
            if (hasKey()) indexers().forEach { t -> add(async { tryTo(t.name) { t.search(q).ifEmpty { t.search(short) } } }) }
        }
        val all = jobs.awaitAll().flatten()
        val ask = all.filter { it.kind == Copy.Kind.TORRENT && it.hash != null }.map { it.hash!! }
        val cached = if (ask.isEmpty()) emptySet() else runCatching { torbox.cachedHashes(ask) }.getOrDefault(emptySet())
        Found(Matcher.rank(all.map { if (it.kind == Copy.Kind.TORRENT) it.copy(ready = it.hash in cached) else it }, b), notes)
    }

    data class Opened(val tracks: List<Track>, val text: Track?)

    /** Turns a copy into its audio files. [status] says what's happening while a debrid service fetches it. */
    suspend fun open(c: Copy, b: Book, status: (String) -> Unit = {}): Opened = withContext(Dispatchers.IO) {
        when (c.kind) {
            Copy.Kind.FREE -> Opened(free.tracks(c.ref!!), null)
            Copy.Kind.ADDON -> {
                var l: List<Track>? = null; var waited = 0
                while (l == null) {
                    try { l = BookAddon.files(c.ref!!) } catch (e: NotReady) { status(e.message!!); if (waited > 20 * 60) throw e; kotlinx.coroutines.delay(8_000); waited += 8 }
                }
                val files = l!!.mapIndexed { i, t -> Matcher.Entry(i, t.name.let { n -> if (Regex("\\.\\w{3,4}$").containsMatchIn(n)) n else "$n.mp3" }, t.size) }
                Opened(Matcher.pick(files, b).map { l[it.id] }, Matcher.text(files, b)?.let { l[it.id] })
            }
            Copy.Kind.LIBRARY, Copy.Kind.TORRENT -> {
                val (type, id) = c.ref?.split(':')?.let { it[0] to it[1].toLong() } ?: run { status("Adding to TorBox…"); "torrents" to torbox.addMagnet(c.magnet!!) }
                val files = torbox.waitForFiles(type, id, status = status)
                val e = files.map { Matcher.Entry(it.id, it.name, it.size) }
                val a = Matcher.pick(e, b)
                if (a.isEmpty()) throw java.io.IOException("There's no audio in this download.")
                fun t(x: Matcher.Entry) = Track("torbox:$type:$id:${x.id}", x.path, x.size)
                Opened(a.map(::t), Matcher.text(e, b)?.let(::t))
            }
        }
    }

    /** The link to play [t] from right now. */
    suspend fun link(t: Track): String = if (!t.where.startsWith("torbox:")) t.where else t.where.split(':').let { torbox.fileUrl(it[1], it[2].toLong(), it[3].toInt()) }
}
