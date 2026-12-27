package com.zapline.iptv.stream

import com.zapline.iptv.data.KeyValueStore
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer

/** A file in the user's own TorBox account. */
data class Own(val type: String, val id: Long, val file: Int?, /** Chosen by hand for this title, so it plays first. */ val linked: Boolean, val progress: Int = 100)

/**
 * The user's own TorBox account as a place to play from. Downloads whose names match a film or show turn up in its
 * sources by themselves; any other can be linked to a title by hand, and then it's what plays.
 */
class Shelf(private val torbox: TorBox, private val kv: KeyValueStore, private val enabled: () -> Boolean) {
    /** A download chosen for a title. [pins]: files picked by hand, by "season:episode". */
    data class Link(val type: String, val id: Long, val hash: String?, val name: String, val pins: Map<String, Int> = emptyMap()) {
        fun isFor(i: TorBox.Item) = type == i.type && (id == i.id || hash != null && hash.equals(i.hash, true))
    }

    private val lock = Mutex()
    @Volatile private var cache: Pair<Long, List<TorBox.Item>>? = null

    /** Everything in the account, newest first. Kept for a minute, so what was just added there shows up. */
    suspend fun items(refresh: Boolean = false): List<TorBox.Item> = lock.withLock {
        cache?.takeIf { !refresh && System.currentTimeMillis() - it.first < 60_000 }?.let { return@withLock it.second }
        torbox.library(fresh = true).sortedByDescending { it.added }.also { cache = System.currentTimeMillis() to it }
    }
    fun forget() { cache = null }

    // ------------------------------------------------------------------------------------------ links

    fun links(titleId: String): List<Link> = try {
        val a = JSONArray(kv.getString("stream.own.$titleId", "[]"))
        (0 until a.length()).map { a.getJSONObject(it) }.map { o -> Link(o.getString("t"), o.getLong("i"), o.optString("h").ifEmpty { null }, o.optString("n"), o.optJSONObject("p")?.let { p -> p.keys().asSequence().associateWith { p.getInt(it) } } ?: emptyMap()) }
    } catch (_: Exception) { emptyList() }

    private fun save(titleId: String, l: List<Link>) {
        if (l.isEmpty()) { kv.edit().remove("stream.own.$titleId").apply(); return }
        kv.edit().putString("stream.own.$titleId", JSONArray(l.map { JSONObject().put("t", it.type).put("i", it.id).put("h", it.hash.orEmpty()).put("n", it.name).put("p", JSONObject(it.pins)) }).toString()).apply()
    }

    @Synchronized fun link(titleId: String, i: TorBox.Item) { val old = links(titleId); if (old.none { it.isFor(i) }) save(titleId, listOf(Link(i.type, i.id, i.hash, i.name)) + old) }
    @Synchronized fun unlink(titleId: String, l: Link) = save(titleId, links(titleId).filterNot { it.type == l.type && it.id == l.id })
    /** "This file is that episode": also places the ones around it, when their names don't say. */
    @Synchronized fun pin(titleId: String, i: TorBox.Item, season: Int?, episode: Int?, file: Int) { link(titleId, i); save(titleId, links(titleId).map { if (it.isFor(i)) it.copy(pins = it.pins + ("${season ?: 0}:${episode ?: 0}" to file)) else it }) }

    /** Adds a magnet link to the account and links it to the title. */
    suspend fun add(titleId: String, magnet: String): Link {
        val m = magnetOf(magnet) ?: throw TorBoxException("That isn't a magnet link. It should start with magnet:?")
        val id = torbox.addMagnet(m)
        val hash = Regex("(?i)btih:([a-z0-9]+)").find(m)!!.groupValues[1].lowercase()
        val l = Link("torrents", id, hash, Regex("[?&]dn=([^&]+)").find(m)?.groupValues?.get(1)?.let { runCatching { java.net.URLDecoder.decode(it, "UTF-8") }.getOrNull() } ?: "")
        synchronized(this) { save(titleId, listOf(l) + links(titleId).filterNot { it.id == id && it.type == l.type }) }
        forget(); return l
    }

    // ------------------------------------------------------------------------------------------ sources

    /** What's in the account for [t]: linked downloads, and those that match by name. */
    suspend fun sources(t: Target, refresh: Boolean = false): List<Source> {
        if (!enabled()) return emptyList()
        val all = items(refresh)
        loose(t.title.id)?.let { (type, id, file) -> return all.filter { it.type == type && it.id == id }.map { source(it, it.files.firstOrNull { f -> f.id == file }, true) } }
        val links = links(t.title.id)
        return all.mapNotNull { i ->
            val link = links.firstOrNull { it.isFor(i) }
            if (!i.ready) return@mapNotNull if (link != null || matches(i.name, t.title) && t.season.let { it == null || SeasonRange.holds(i.name, it) != false } && wantsEpisode(i.name, t)) source(i, null, link != null) else null
            val f = (if (link != null) fileFor(i, link, t) else find(i, t)) ?: return@mapNotNull null
            source(i, f, link != null)
        }
    }

    private fun wantsEpisode(name: String, t: Target) = Release.parse(name).let { it.episode == null || it.episode == t.ep }

    /** Which file of a linked download plays for [t]; null when its names don't say and none was picked. */
    fun fileFor(i: TorBox.Item, l: Link, t: Target): FilePicker.File? {
        l.pins["${t.season ?: 0}:${t.ep ?: 0}"]?.let { p -> i.files.firstOrNull { it.id == p }?.let { return it } }
        find(i, t, linked = true)?.let { return it }
        // Placed by one that was picked by hand: two episodes on is two files on.
        val ep = t.ep ?: return null
        for ((k, id) in l.pins) {
            val (s, e) = k.split(':').map { it.toInt() }; if (s != t.season) continue
            val at = i.files.firstOrNull { it.id == id } ?: continue; val folder = at.name.substringBeforeLast('/', "")
            val row = FilePicker.videos(i.files).filter { it.name.substringBeforeLast('/', "") == folder }.sortedWith(FilePicker.natural)
            row.getOrNull(row.indexOf(at) + ep - e)?.let { return it }
        }
        return null
    }

    private fun find(i: TorBox.Item, t: Target, linked: Boolean = false): FilePicker.File? {
        val named = matches(i.name, t.title)
        // A cheap look first: an account can hold tens of thousands of files.
        val start = t.title.name.removePrefix("The ").takeWhile { it.isLetterOrDigit() }.takeIf { s -> s.all { it.code < 128 } }.orEmpty()
        fun maybe(n: String) = n.contains(start, ignoreCase = true)
        if (!named && !linked && i.files.none { maybe(it.name.substringAfterLast('/')) }) return null
        val videos = FilePicker.videos(i.files); if (videos.isEmpty()) return null
        val own = videos.filter { val n = it.name.substringAfterLast('/'); maybe(n) && matches(n, t.title) }
        if (t.season == null || t.ep == null) {
            // A film. In a collection only a file with its name will do; the biggest one might be the sequel.
            val big = videos.maxOf { it.size }; val whole = videos.filter { it.size > big / 4 }
            return when { whole.size == 1 && (named || own.isNotEmpty() || linked) -> whole[0]; own.isNotEmpty() -> own.maxByOrNull { it.size }; linked -> videos.maxByOrNull { it.size }; else -> null }
        }
        val before = t.detail.episodes.count { it.season in 1 until t.season!! }.takeIf { it > 0 }
        return FilePicker.choose(if (named || linked) i.files else own, t.season, t.ep, absolute = before?.plus(t.ep!!))
    }

    private fun source(i: TorBox.Item, f: FilePicker.File?, linked: Boolean): Source {
        val base = f?.name?.substringAfterLast('/') ?: i.name
        return Source(if (f == null) i.name else StremioAddon.fullName(base, listOf(i.name), ""), sizeBytes = f?.size ?: i.size, cached = i.ready, owned = i.ready, kind = Source.Kind.TORRENT, hash = i.hash?.lowercase(),
            origin = if (linked) "Added by you" else "Your TorBox", own = Own(i.type, i.id, f?.id, linked, if (i.ready) 100 else i.progress))
    }

    // ------------------------------------------------------------------------------------------ files played on their own

    companion object {
        /** A magnet link in [s], which may be only a hash. */
        fun magnetOf(s: String): String? { val t = s.trim()
            return Regex("(?i)magnet:\\?\\S*btih:[a-z0-9]{32,40}\\S*").find(t)?.value ?: t.takeIf { Regex("(?i)[0-9a-f]{40}|[a-z2-7]{32}").matches(it) }?.let { "magnet:?xt=urn:btih:$it" } }

        /** A file that isn't any known title still plays, as a title of its own. */
        fun looseTitle(i: TorBox.Item, f: FilePicker.File) = Title("own:${i.type}:${i.id}:${f.id}", "movie", f.name.substringAfterLast('/').substringBeforeLast('.').replace(Regex("[._]+"), " ").trim())
        fun isLoose(titleId: String) = titleId.startsWith("own:")
        private fun loose(titleId: String): Triple<String, Long, Int>? = titleId.split(':').takeIf { it.size == 4 && it[0] == "own" }?.let { Triple(it[1], it[2].toLongOrNull() ?: -1, it[3].toIntOrNull() ?: -1) }

        private val tag = Regex("^\\s*(?:\\[[^\\]]*]|www\\.\\S+)[ ._-]*"); private val marks = Regex("\\p{M}+|['’`]"); private val gaps = Regex("[^\\p{L}\\p{N}]+")
        private fun words(s: String): List<String> = Normalizer.normalize(s.replace(tag, ""), Normalizer.Form.NFD).replace(marks, "").lowercase().replace("&", " and ").split(gaps).filter { it.isNotEmpty() }
        /** What comes after the name in a release: the year, the season, the quality. */
        private val after = Regex("(?:19|20)\\d\\d|s\\d{1,2}(?:e\\d{1,3})*|\\d{1,2}x\\d{2,3}|e\\d{1,3}|ep\\d{0,3}|episode|seasons?|series|complete|collection|trilogy|boxset|box|\\d{3,4}[pi]|4k|uhd|hdr\\w*|dv|remux|remastered|extended|unrated|uncut|directors|imax|proper|repack|multi|dual|bluray|blu|bdrip|brrip|bd|web\\w*|hdtv|dvd\\w*|hmax|max|nf|amzn|dsnp|x26\\d|h26\\d|h|hevc|avc|mkv|mp4|avi|m4v|aka|\\d{1,3}")

        /** Whether a release called [name] is [t]: the same words, then a year, season or quality (and the right year, if it gives one). */
        fun matches(name: String, t: Title): Boolean {
            fun trim(l: List<String>) = if (l.size > 1 && l[0] == "the") l.drop(1) else l
            val w = trim(words(name)); val n = trim(words(t.name))
            if (n.isEmpty() || w.size < n.size || w.take(n.size) != n) return false
            var rest = w.drop(n.size)
            if (t.isSeries && rest.firstOrNull() in setOf("us", "uk", "au", "nz")) rest = rest.drop(1)
            val next = rest.firstOrNull() ?: return true
            if (!after.matches(next)) return false
            // "Film 2" is another film; "Show 04" can be an episode.
            if (!t.isSeries && Regex("\\d{1,3}").matches(next)) return false
            val y = next.takeIf { Regex("(?:19|20)\\d\\d").matches(it) }?.toInt() ?: return true
            return t.yearNumber?.let { kotlin.math.abs(it - y) <= 1 || t.isSeries && y > it && rest.getOrNull(1)?.let { r -> Regex("s\\d.*|seasons?").matches(r) } == true } ?: true
        }

        /** What to search for to find out what a download is: the words before the year, season or quality. */
        fun nameOf(release: String): String { val w = words(release); val stop = w.withIndex().firstOrNull { (i, x) -> i > 0 && after.matches(x) && !(i == 1 && Regex("\\d{1,3}").matches(x)) }?.index ?: w.size; return w.take(stop).joinToString(" ") }

        /** Whether it holds episodes rather than a film. */
        fun looksLikeSeries(i: TorBox.Item) = Release.parse(i.name).let { it.season != null || it.pack } || FilePicker.videos(i.files).count { Release.parse(it.name.substringAfterLast('/')).episode != null } > 0
    }
}
