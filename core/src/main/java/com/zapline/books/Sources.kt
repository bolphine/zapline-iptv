package com.zapline.books

import com.zapline.iptv.stream.TorBox
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import org.json.JSONObject

/**
 * One audio file. [where] is a web link, a file on the phone, or "torbox:torrents:<item>:<file>" (its real link is
 * fetched when it's played, because debrid links stop working after a few hours and books take days).
 */
data class Track(
    val where: String, val name: String, val size: Long = 0, val durationMs: Long = 0, val headers: Map<String, String> = emptyMap(),
    /** The addon page this link came from, and when: its links go stale too, and a new one is asked for there. */
    val page: String? = null, val got: Long = 0,
) {
    fun json(): JSONObject = JSONObject().put("w", where).put("n", name).put("s", size).put("d", durationMs).apply { if (headers.isNotEmpty()) put("h", JSONObject(headers)); if (page != null) put("p", page).put("g", got) }
    companion object { fun from(o: JSONObject) = Track(o.getString("w"), o.optString("n"), o.optLong("s"), o.optLong("d"), o.optJSONObject("h")?.let { h -> h.keys().asSequence().associateWith { h.optString(it) } } ?: emptyMap(), o.str("p"), o.optLong("g")) }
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
    /** What the place itself calls it ([title] can have more on the end), and its picture. */
    val name: String = title,
    val cover: String? = null,
) {
    enum class Kind { TORRENT, LIBRARY, ADDON, FREE }
    val key get() = hash?.lowercase() ?: ref ?: title
    val format: String? get() = Regex("(?i)\\b(m4b|m4a|mp3|flac|aac|opus|ogg)\\b").find(title)?.value?.uppercase()
    val kbps: Int? get() = Regex("(?i)\\b(\\d{2,3}) ?k(?:b(?:ps|/s)?|bps)?\\b").find(title)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 16..512 }
}

/** [problem] is the one line to show when there's nothing to play. */
data class Found(val copies: List<Ranked>, val notes: List<String>, val problem: String? = notes.firstOrNull(), val waiting: List<String> = emptyList()) {
    data class Ranked(val copy: Copy, val score: Double, val reason: String?)
    val best get() = copies.firstOrNull { it.reason == null }?.copy
}

/** What the listener's own places have for words typed by hand, whatever book it is. */
data class Look(val copies: List<Copy> = emptyList(), val notes: List<String> = emptyList(), val waiting: List<String> = emptyList())

/** Decides which copies really are the book asked for, and which is best. */
object Matcher {
    private val noise = setOf("the", "a", "an", "of", "and", "to", "in", "audiobook", "audio", "book", "unabridged", "novel", "mp3", "m4b", "by", "read")
    /** Lower-case words without accents or apostrophes. Written out by hand because it runs thousands of times while someone types. */
    fun words(s: String): List<String> {
        val t = Names.plain(s.lowercase()); val out = ArrayList<String>(); val w = StringBuilder()
        fun end() { if (w.isNotEmpty()) { out += w.toString(); w.setLength(0) } }
        for (c in t) when { c == '\'' || c == '’' -> {}; c == '&' -> { end(); out += "and" }; Character.isLetterOrDigit(c) -> w.append(c); else -> end() }
        end(); return out
    }
    private fun strong(s: String) = words(s).filter { it !in noise }.ifEmpty { words(s) }

    /** The words that name this book. "The Lord of the Rings: The Return of the King" is about the king, not the series; "Dune: Book One…" is Dune. */
    fun short(b: Book): String {
        val s = shortTitle(b.title); val rest = b.title.substringBefore(" (").substringBefore(" [").substringAfter(": ", "").trim()
        if (rest.isEmpty() || rest == s) return s
        val w = strong(s).toSet()
        val shared = b.series.any { strong(it.name).toSet() == w } || b.authors.any { a -> words(a).containsAll(w) }
        return if (shared && !Regex("(?i)^(a|an|the)? ?(novel|book|volume|definitive|complete)\\b").containsMatchIn(rest)) rest else s
    }

    private val suffix = setOf("jr", "sr", "phd", "md", "ii", "iii")
    /** The part of a name that every listing has: "J.K. Rowling", "JK Rowling" and "Rowling, J. K." all have "rowling". */
    fun surname(name: String): String = words(name).let { w -> w.lastOrNull { it !in suffix } ?: w.lastOrNull() ?: "" }

    fun tidy(s: String) = s.lowercase().replace(Regex("[\u2018\u2019\u02BC`´]"), "'").replace(Regex("[^\\p{L}\\p{N}'-]+"), " ").replace(Regex("(^|\\s)[-']+|[-']+(?=\\s|$)"), "$1").replace(Regex("\\s+"), " ").trim()

    /**
     * What to type into a search box, best first. Sites match every word as written, so anything they might write
     * another way (initials, curly apostrophes, subtitles, punctuation) is left out rather than risked.
     */
    fun queries(b: Book): List<String> {
        val t = tidy(short(b)); val by = b.authors.firstOrNull()?.let(::surname).orEmpty()
        val plain = t.split(' ').filter { '\'' !in it }.joinToString(" ")
        // Dramatised listings are few among many, and each site words them its own way.
        if (b.edition.dramatised) return listOfNotNull("$t $by".trim(), "$t dramatized", b.edition.part?.let { "$t part $it" }, "$t graphic audio", "$t dramatised").distinct()
        return listOfNotNull("$t $by".trim(), t, "$plain $by".trim().takeIf { plain != t && words(plain).count { w -> w !in noise } >= 2 }).filter { it.isNotEmpty() }.distinct()
    }

    /** Title without the parts sellers add: "Dune: Book One in the Dune Chronicles" → "Dune". */
    fun shortTitle(t: String) = t.substringBefore(" (").substringBefore(" [").let { b -> b.substringBefore(": ").let { if (words(it).any { w -> w !in noise }) it else b } }.trim()

    fun reject(c: Copy, b: Book): String? = work(c, b) ?: run {
        val e = Edition.of(c.name); val w = b.edition
        when {
            // A part number says as much: plain readings aren't sold in parts.
            w.dramatised && !e.dramatised && e.part == null -> "Not the dramatised version"
            !w.dramatised && e.dramatised -> "The dramatised version"
            e.part != null && w.part != null && e.part != w.part -> "Part ${e.part}, not part ${w.part}"
            e.part != null && w.part == null -> "Only part ${e.part}${e.of?.let { " of $it" } ?: ""}"
            else -> null
        }
    }

    /** Why a copy isn't this book at all, whichever edition. */
    fun work(c: Copy, b: Book): String? {
        val have = words(c.title).toSet()
        val want = strong(short(b))
        val hit = want.count { it in have }
        if (hit < want.size && hit < want.size * 0.8) return "Another book"
        val surnames = b.authors.map(::surname).filter { it.isNotEmpty() }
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
        if (b.edition.part != null && Edition.of(c.name).part == b.edition.part) s += 10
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
        val a = files.filter { audio.containsMatchIn(it.path) && !Regex("(?i)\\bsample\\b").containsMatchIn(it.path) }.let { l ->
            // A set of all the parts: only this one's files, when the files say which is which.
            val e = b.edition; if (e.part == null || e.of == null) return@let l
            val mine = l.filter { f -> Edition.of(f.path).let { it.part == e.part && (it.of == e.of || it.of == null) } }
            if (mine.isNotEmpty() && l.any { f -> Edition.of(f.path).let { it.part != null && it.part != e.part && (it.of == e.of || it.of == null) } }) mine else l
        }
        if (a.size <= 1) return a
        val want = strong(short(b)).toSet()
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
class BookAddon(link: String, private val http: OkHttpClient = Web.patient) {
    var base = address(link).removeSuffix("/").removeSuffix("/manifest.json").removeSuffix("/configure"); private set
    /** The link that worked, to keep. */
    val link get() = "$base/manifest.json"
    var name = base.substringAfter("://").substringBefore('/'); private set
    private var catalogs: List<Pair<String, String>>? = null

    /** Reads what the addon offers; complains when it can't search for books. */
    suspend fun load(): BookAddon {
        val j = JSONObject(try { ask("$base/manifest.json", http) } catch (e: javax.net.ssl.SSLException) {
            // "Unable to parse TLS packet header": an addon on the home network usually speaks plain http, whatever its link says.
            if (!base.startsWith("https://") || !local(base.substringAfter("://"))) throw java.io.IOException("The addon's secure connection failed. Check the link.", e)
            base = "http://" + base.substringAfter("://")
            ask("$base/manifest.json", http)
        })
        name = j.str("name") ?: name
        catalogs = j.optJSONArray("catalogs").objects().filter { c ->
            val t = c.optString("type"); val searchable = c.optJSONArray("extra").objects().any { it.optString("name") == "search" } || "search" in c.optJSONArray("extraSupported").strings()
            searchable && (Regex("(?i)audio|book|other").containsMatchIn(t) || Regex("(?i)audio ?book|book").containsMatchIn(c.optString("name") + c.optString("id"))) && t !in setOf("movie", "series")
        }.map { it.optString("type") to it.optString("id") }
        if (catalogs!!.isEmpty()) throw java.io.IOException("$name doesn't offer audiobooks.")
        return this
    }

    private val asked = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, kotlinx.coroutines.Deferred<List<Copy>>>>()
    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)

    /**
     * One question is asked once: the search screen, a book's page and the play button want the same answer, and the
     * second one waits for (or already has) the first one's. Failures aren't kept.
     */
    suspend fun search(q: String, page: Int = 1): List<Copy> {
        val now = System.currentTimeMillis(); val k = "$page $q"
        val d = synchronized(asked) { asked[k]?.takeIf { now - it.first < 10 * 60_000 && !(it.second.isCompleted && it.second.getCompletionExceptionOrNull() != null) }?.second ?: scope.async { turn.withPermit { fetch(q, page) }.onEach { seen[it.key] = it } }.also { asked[k] = now to it } }
        return d.await()
    }
    /** Two questions at a time: each makes the addon open a dozen pages, and a site that's asked for too many at once leaves some out. */
    private val turn = kotlinx.coroutines.sync.Semaphore(2)
    /** Everything it has listed, for whatever was asked: another part of a set was often in the same answer. */
    private val seen = java.util.concurrent.ConcurrentHashMap<String, Copy>()
    fun known(): List<Copy> = seen.values.toList()
    fun forget() { asked.clear(); seen.clear() }

    private suspend fun fetch(q: String, page: Int): List<Copy> {
        val c = catalogs ?: load().catalogs!!
        val skip = if (page > 1) "&skip=${(page - 1) * PAGE}" else ""
        return c.flatMap { (type, id) ->
            JSONObject(ask("$base/catalog/${enc(type)}/${enc(id)}/search=${enc(q)}$skip.json", http)).optJSONArray("metas").objects().mapNotNull { m ->
                val d = listOfNotNull(m.str("name"), m.str("description"), m.str("releaseInfo")).joinToString(" · ")
                val (hash, magnet, listed) = torrentIn(m.optString("id"))
                // BusTAudioBooks takes everything in square brackets out of a name, and with it "[Dramatized Adaptation] [Part 2 of 2]". Its id has the whole name.
                val own = listed ?: m.str("name")
                Copy(own?.let { n -> n + (Regex("(?i)\\b(m4b|mp3|flac|m4a)\\b").find(d)?.value?.let { f -> if (n.contains(f, true)) "" else " $f" } ?: "") + (if (m.str("description") != null) " · " + m.str("description")!!.replace("\n", " · ").take(160) else "") } ?: return@mapNotNull null,
                    Copy.Kind.ADDON, name, com.zapline.iptv.stream.StremioAddon.sizeFrom(d), ready = when { Regex("⏳|will download|not cached|uncached|adds to", RegexOption.IGNORE_CASE).containsMatchIn(d) -> false; Regex("⚡|instant|\\bcached", RegexOption.IGNORE_CASE).containsMatchIn(d) -> true; else -> null },
                    hash = hash, magnet = magnet, name = own, cover = m.str("poster")?.takeIf { it.startsWith("http") }, ref = "$base/stream/${enc(m.str("type") ?: type)}/${enc(m.optString("id"))}.json")
            }
        }.ifEmpty { if (page == 1) trouble(q)?.let { throw java.io.IOException(it) }; emptyList() }
    }

    /**
     * An addon answers "no results" even when the place it searches is down. BusTAudioBooks says what really happened
     * at another address; other addons don't have it, and then an empty list is just an empty list.
     */
    private suspend fun trouble(q: String): String? = try {
        val (code, body) = Web.answer("$base/app/search?q=${enc(q)}", http)
        if (code < 500) null else JSONObject(body).str("error")?.let(::plainly)
    } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { null }

    companion object {
        const val PAGE = 12
        /** stremio:// links are https, except to an addon on the home network. One on this phone is always plain http, whatever its link says. */
        fun address(link: String): String = link.trim().let { l ->
            val rest = l.removePrefix("stremio://")
            when { rest != l -> (if (local(rest)) "http://" else "https://") + rest; Regex("^https://(localhost|127\\.)").containsMatchIn(l) -> "http://" + l.removePrefix("https://"); else -> l }
        }
        private fun local(rest: String) = Regex("^(localhost|127\\.|10\\.|192\\.168\\.|172\\.(1[6-9]|2\\d|3[01])\\.)").containsMatchIn(rest)

        fun plainly(e: String): String = when {
            Regex("(?i)no search source").containsMatchIn(e) -> "It has nowhere to search. Open its set-up page and add a search source."
            Regex("(?i)cloudflare").containsMatchIn(e) -> "The site it searches wants a human check, which the addon can't answer."
            Regex("(?i)fetch failed|enotfound|econn|etimedout|timeout|timed out|aborted").containsMatchIn(e) -> "The addon is running, but the site it searches can't be reached."
            else -> Regex("(?i)http (\\d{3})").find(e)?.let { "The site it searches answered with an error (${it.groupValues[1]})." } ?: e.take(160)
        }

        private suspend fun ask(url: String, http: OkHttpClient): String = try { Web.text(url, http) }
            catch (e: java.net.ConnectException) { throw java.io.IOException(if (local(url.substringAfter("://"))) "The addon isn't running. Start it again, then retry." else "The addon didn't answer.", e) }
            catch (e: java.net.SocketTimeoutException) { throw java.io.IOException("The addon took too long to answer.", e) }

        /** The torrent behind a result, when its id says so (BusTAudioBooks packs it in). */
        private fun torrentIn(id: String): Triple<String?, String?, String?> = runCatching {
            val o = JSONObject(String(java.util.Base64.getUrlDecoder().decode(id.substringAfter(':')), Charsets.UTF_8))
            val m = o.str("m")?.takeIf { it.startsWith("magnet:") }
            val h = (o.str("h") ?: m?.let(Torznab::hashOf))?.lowercase()?.takeIf { Regex("[a-f0-9]{40}").matches(it) }
            val n = o.str("n")?.let(BookText::entities)?.replace(Regex("\\s+"), " ")?.trim()
            if (h == null) Triple(null, null, n) else Triple(h, m ?: "magnet:?xt=urn:btih:$h", n)
        }.getOrDefault(Triple(null, null, null))

        /** The book's files from an addon, or a message saying what it's waiting for. */
        suspend fun files(ref: String, http: OkHttpClient = Web.patient): List<Track> {
            val s = JSONObject(ask(ref, http)).optJSONArray("streams").objects()
            val now = System.currentTimeMillis()
            val t = s.mapNotNull { o ->
                val url = o.str("url")?.takeIf { it.startsWith("http") } ?: return@mapNotNull null
                val h = o.optJSONObject("behaviorHints")
                val head = h?.optJSONObject("proxyHeaders")?.optJSONObject("request")?.let { r -> r.keys().asSequence().associateWith { r.optString(it) } } ?: emptyMap()
                Track(url, h?.str("filename") ?: (o.str("title") ?: o.str("description") ?: o.str("name") ?: "").lines().first(), h?.optLong("videoSize") ?: 0, headers = head, page = ref, got = now)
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
    private val grace: Long = 8_000,
) {
    /** Everything there is, once every place has answered. */
    suspend fun find(b: Book): Found { var f = Found(emptyList(), emptyList()); watch(b).collect { f = it }; return f }

    /** Something to play, as soon as there is one. The free recording only wins when the others had a fair chance. */
    suspend fun first(b: Book): Found = coroutineScope {
        val ch = watch(b).produceIn(this); var last = Found(emptyList(), emptyList()); var until: Long? = null
        while (true) {
            last = (until.let { u -> if (u == null) ch.receiveCatching() else withTimeoutOrNull((u - System.currentTimeMillis()).coerceAtLeast(1)) { ch.receiveCatching() } })?.getOrNull() ?: break
            val c = last.best ?: continue
            if (c.ready == true && (c.kind != Copy.Kind.FREE || b.archive != null)) break
            if (c.ready == true && until == null) until = System.currentTimeMillis() + grace
        }
        ch.cancel(); last
    }

    private var shelf: Pair<Long, List<Copy>>? = null
    private suspend fun library(): List<Copy> = shelf?.takeIf { System.currentTimeMillis() - it.first < 60_000 }?.second
        ?: torbox.library().map { Copy(it.name, Copy.Kind.LIBRARY, "Your TorBox", it.size, ready = it.ready, hash = it.hash, ref = "${it.type}:${it.id}") }.also { shelf = System.currentTimeMillis() to it }
    /** Ask everything afresh next time. */
    fun forget() { shelf = null; addons().forEach { it.forget() } }
    private suspend fun cached(l: List<Copy>): List<Copy> { val h = l.mapNotNull { it.hash }; val c = if (h.isEmpty()) emptySet() else runCatching { torbox.cachedHashes(h) }.getOrDefault(emptySet()); return l.map { it.copy(ready = it.hash in c) } }

    /** Asks each place at once; [each] is told whenever one has answered (or given up). */
    private class Place(val name: () -> String, val main: Boolean, val limit: Long, val ask: suspend () -> List<Copy>)
    private suspend fun gather(places: List<Place>, each: suspend (List<Copy>, main: List<String>, side: List<String>, waiting: List<String>) -> Unit) = coroutineScope {
        val got = ArrayList<Copy>(); val main = ArrayList<String>(); val side = ArrayList<String>(); val left = places.toMutableList(); val lock = kotlinx.coroutines.sync.Mutex()
        lock.withLock { each(emptyList(), emptyList(), emptyList(), left.filter { it.main }.map { it.name() }) }
        places.forEach { p -> launch {
            var note: String? = null
            val l = withTimeoutOrNull(p.limit) { try { p.ask() } catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e; note = "${p.name()}: ${e.message ?: "no answer"}"; emptyList() } } ?: run { note = "${p.name()} took too long"; emptyList() }
            lock.withLock { got += l; note?.let { (if (p.main) main else side) += it }; left -= p; each(got.toList(), main.toList(), side.toList(), left.filter { it.main }.map { it.name() }) }
        } }
    }

    /** Copies of [b] as they turn up: a new answer whenever a place replies. [Found.waiting] names those still looking. */
    fun watch(b: Book): Flow<Found> = channelFlow {
        val short = Matcher.short(b); val qs = Matcher.queries(b)
        /** Each wording in turn until one finds this book; the next doesn't wait long for the one before. */
        suspend fun each(wait: Long, f: suspend (String) -> List<Copy>): List<Copy> = coroutineScope {
            val ch = kotlinx.coroutines.channels.Channel<Result<List<Copy>>>(kotlinx.coroutines.channels.Channel.UNLIMITED)
            val out = ArrayList<Copy>(); var begun = 0; var done = 0; var failed: Throwable? = null; var answered = false
            fun next() { val q = qs[begun++]; launch { ch.send(try { Result.success(f(q)) } catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e; Result.failure(e) }) } }
            next()
            while (done < begun) {
                val r = if (begun < qs.size) withTimeoutOrNull(wait) { ch.receive() } else ch.receive()
                if (r == null) { next(); continue }
                done++; r.onSuccess { out += it; answered = true }.onFailure { failed = it }
                if (out.any { Matcher.reject(it, b) == null }) break
                // A place that's down stays down: no use asking it in other words.
                if (done == begun && begun < qs.size && r.isSuccess) next()
            }
            coroutineContext.cancelChildren()
            if (!answered) failed?.let { throw it }
            out
        }
        val searchers = addons(); val index = if (hasKey()) indexers() else emptyList()
        val places = buildList {
            if (b.archive != null) add(Place({ "LibriVox" }, false, 5_000) { listOf(Copy("${b.title} – ${b.author}", Copy.Kind.FREE, "LibriVox", ready = true, ref = b.archive)) })
            else if (!b.edition.dramatised) add(Place({ "LibriVox" }, false, 20_000) { free.search((short + " " + (b.authors.firstOrNull() ?: "")).trim(), 6).filter { f -> Matcher.words(f.title).containsAll(Matcher.words(short)) }.map { Copy("${it.title} – ${it.author} (free recording)", Copy.Kind.FREE, "LibriVox", ready = true, ref = it.archive) } })
            if (hasKey()) add(Place({ "Your TorBox" }, false, 20_000) { library() })
            // An addon reads a dozen pages for each search, so it gets longer, above all when it runs on the phone itself.
            searchers.forEach { a -> add(Place({ a.name }, true, 90_000) {
                a.known().filter { Matcher.work(it, b) == null }.takeIf { l -> l.any { Matcher.reject(it, b) == null } } ?: run { each(9_000) { q ->
                    // A full page without this book in it may just mean it's on the next one.
                    val l = a.search(q); if (l.size >= 9 && l.none { Matcher.reject(it, b) == null }) l + runCatching { a.search(q, 2) }.getOrDefault(emptyList()) else l
                } }
            }) }
            index.forEach { t -> add(Place({ t.name }, true, 40_000) { cached(each(2_500, t::search)) }) }
        }
        gather(places) { got, main, side, waiting ->
            val copies = Matcher.rank(got, b); val asked = searchers.map { it.name } + index.map { it.name }
            val others = copies.filter { it.copy.kind != Copy.Kind.LIBRARY }; val near = others.filter { Matcher.work(it.copy, b) == null }
            send(Found(copies, main + side, when {
                copies.any { it.reason == null } -> null
                near.isNotEmpty() -> "Only another version was found: ${near.first().reason!!.replaceFirstChar { it.lowercase() }}. See Copies."
                main.isNotEmpty() -> main.first()
                others.isNotEmpty() -> "Found ${others.size} results, but none look like this book. Check them under Copies."
                asked.isNotEmpty() -> "${asked.joinToString(" and ")} found nothing for this book."
                hasKey() -> "It isn't in your TorBox account, and nothing is set up to search for new books. Add an audiobook addon in Settings, or open a magnet link for it."
                else -> "Nothing is set up to find this book yet. Add an audiobook addon or your TorBox key in Settings, or try a free classic."
            }, waiting))
        }
    }

    val canLook get() = hasKey() || addons().isNotEmpty()

    /** What the listener's places have for [text] exactly as typed: for editions no shop lists. */
    fun look(text: String, pages: Int = 1): Flow<Look> = channelFlow {
        val q = Matcher.tidy(text); val w = Matcher.words(text)
        val places = buildList {
            if (hasKey()) add(Place({ "Your TorBox" }, false, 20_000) { library().filter { c -> val h = Matcher.words(c.title); w.all { x -> h.any { it.startsWith(x) } } } })
            addons().forEach { a -> add(Place({ a.name }, true, 90_000) { (1..pages).flatMap { p -> if (p == 1) a.search(q) else runCatching { a.search(q, p) }.getOrDefault(emptyList()) } }) }
            if (hasKey()) indexers().forEach { t -> add(Place({ t.name }, true, 40_000) { cached(t.search(q)) }) }
        }
        gather(places) { got, main, side, waiting -> send(Look(got.distinctBy { it.key }.withIndex().sortedWith(compareBy({ if (it.value.kind == Copy.Kind.LIBRARY) 0 else 1 }, { if (it.value.ready == true) 0 else 1 }, { it.index })).map { it.value }, main + side, waiting)) }
    }

    data class Opened(val tracks: List<Track>, val text: Track?)

    /** Turns a copy into its audio files. [status] says what's happening while a debrid service fetches it. */
    suspend fun open(c: Copy, b: Book, status: (String) -> Unit = {}): Opened = withContext(Dispatchers.IO) {
        when (c.kind) {
            Copy.Kind.FREE -> Opened(free.tracks(c.ref!!), null)
            // With a TorBox key the app fetches it itself: the addon is then only needed for searching, not every time the book is played.
            Copy.Kind.ADDON -> (if (c.hash != null && c.magnet != null && hasKey()) try { open(c.copy(kind = Copy.Kind.TORRENT, ref = null), b, status) } catch (_: com.zapline.iptv.stream.TorBoxException) { null } else null) ?: run {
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

/** A book made from a listing no shop has, with what's known about the same work in another edition. */
object Listing {
    fun book(c: Copy, known: List<Book>): Book {
        val e = Edition.of(c.name); val same = known.filter { Matcher.work(c, it) == null }
        same.firstOrNull { it.edition.dramatised == e.dramatised && it.edition.part == e.part && (e.dramatised || !it.abridged) }?.let { return it }
        val id = "own:" + (c.hash ?: Integer.toHexString(c.key.hashCode()))
        val kin = same.filter { it.edition.dramatised == e.dramatised }.distinctBy { it.edition.part }; val base = kin.firstOrNull() ?: same.firstOrNull()
        val tag = e.label?.let { " (${it.replace(" · ", ", ")})" }.orEmpty()
        if (base != null) return base.copy(id = id, title = Matcher.short(base) + tag, subtitle = null, narrators = if (e.dramatised) listOf("a full cast") else emptyList(), rating = null, ratings = 0, archive = null, textUrl = null,
            // Every part in one: as long as all of them together.
            minutes = kin.takeIf { e.part == null && e.dramatised && it.isNotEmpty() && it.size == it.first().edition.of }?.sumOf { it.minutes } ?: 0, cover = base.cover ?: c.cover, coverSmall = base.coverSmall ?: c.cover)
        val plain = c.name.replace(Regex("[\\[({][^\\])}]*[\\])}]"), " ").replace(Regex("(?i)\\b(unabridged|m4b|mp3|m4a|flac|\\d{2,3} ?kbps|\\d+ of \\d+)\\b"), " ").replace(Regex("[._]+"), " ").replace(Regex("\\s+"), " ").trim(' ', '-', '–', ',')
        val parts = plain.split(Regex(" [-–—] ")).map { it.trim() }.filter { it.isNotEmpty() }
        return Book(id, (parts.firstOrNull() ?: c.name).take(90) + tag, authors = parts.drop(1).take(1), cover = c.cover, coverSmall = c.cover)
    }
}

/**
 * Working web links for tracks. Debrid links stop working after a few hours and a book takes days, so they're asked
 * for again when they're old or refused: from TorBox, or from the addon page they came from.
 */
class Links(private val finder: BookFinder, private val now: () -> Long = System::currentTimeMillis) {
    private val life = 2 * 3600_000L
    private val known = java.util.concurrent.ConcurrentHashMap<String, Pair<String, Long>>()
    private val pages = HashMap<String, Pair<List<Track>, Long>>()
    private val refused = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private fun key(t: Track) = t.page.orEmpty() + "|" + t.where

    fun renewable(t: Track) = t.page != null || t.where.startsWith("torbox:")

    fun get(t: Track): String {
        if (!renewable(t)) return t.where
        val k = key(t)
        if (t.page != null && k !in refused && now() - t.got < life) return t.where
        known[k]?.takeIf { now() - it.second < life }?.let { return it.first }
        val url = if (t.page == null) kotlinx.coroutines.runBlocking { finder.link(t) } else try { fromPage(t) } catch (e: java.io.IOException) {
            // Old, but nobody has said it's dead: worth a try when the addon isn't there to ask.
            if (k !in refused) return t.where
            throw java.io.IOException("This book's link has run out, and the addon it came from can't renew it. ${e.message}", e)
        }
        known[k] = url to now()
        return url
    }

    /** The link was refused: the next [get] fetches a new one. */
    fun forget(t: Track) { val k = key(t); known.remove(k); refused += k; if (t.page != null) synchronized(pages) { pages.remove(t.page) } }

    /** One question to the addon brings the links of every part, so parts asked for together wait for the same answer. */
    private fun fromPage(t: Track): String = synchronized(pages) {
        val l = pages[t.page]?.takeIf { now() - it.second < life }?.first ?: kotlinx.coroutines.runBlocking { BookAddon.files(t.page!!) }.also { pages[t.page!!] = it to now() }
        (l.firstOrNull { it.name == t.name && it.size == t.size } ?: l.firstOrNull { it.name == t.name } ?: l.singleOrNull())?.where ?: throw java.io.IOException("The addon no longer has this part.")
    }
}
