package com.zapline.iptv.stream

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/** A film or episode saved to the phone, or on its way there. */
data class Kept(
    val key: String, val title: Title, val season: Int?, val episode: Int?, val episodeName: String?,
    /** "1080p · WEB-DL · 3.4 GB" */
    val label: String,
    /** The release's full name: which subtitles fit it. */
    val release: String,
    val file: String, val size: Long = 0, val done: Boolean = false, val added: Long = 0,
    /** Where it comes from, to carry on after a break. */
    val source: String = "", val url: String = "", val headers: Map<String, String> = emptyMap(), val runtimeMin: Int? = null,
    val paused: Boolean = false, val failed: String? = null,
    /** Started by Android's download manager (Zapline up to 2.5). */
    val dm: Long = -1,
) {
    val code get() = if (season != null && episode != null) "S%02dE%02d".format(season, episode) else null
    val waiting get() = !done && !paused && failed == null && dm < 0
    /** What's there so far. The ending stays a video's: shared folders only take those. */
    val part get() = File(file).let { File(it.parentFile, it.nameWithoutExtension + ".part." + it.extension) }

    fun json(): JSONObject = JSONObject().put("v", 2).put("key", key).put("t", Library.titleJson(title).put("description", title.description)).put("s", season ?: -1).put("e", episode ?: -1).put("en", episodeName.orEmpty())
        .put("label", label).put("rel", release).put("file", file).put("size", size).put("done", done).put("at", added).put("src", source).put("url", url).put("hd", JSONObject(headers))
        .put("rt", runtimeMin ?: 0).put("paused", paused).put("err", failed.orEmpty()).put("id", dm)

    companion object {
        fun from(o: JSONObject): Kept {
            val t = o.getJSONObject("t"); val file = o.getString("file")
            return Kept(o.getString("key"), Library.titleFrom(t).copy(description = t.optString("description").ifEmpty { null }), o.optInt("s", -1).takeIf { it >= 0 }, o.optInt("e", -1).takeIf { it >= 0 }, o.optString("en").ifEmpty { null },
                o.optString("label"), o.optString("rel").ifEmpty { File(file).name }, file, o.optLong("size"), o.optBoolean("done"), o.optLong("at"), o.optString("src"), o.optString("url"),
                o.optJSONObject("hd")?.let { h -> h.keys().asSequence().associateWith { h.getString(it) } } ?: emptyMap(), o.optInt("rt").takeIf { it > 0 }, o.optBoolean("paused"), o.optString("err").ifEmpty { null }, o.optLong("id", -1))
        }

        fun list(s: String): List<Kept> = try { val a = JSONArray(s); (0 until a.length()).mapNotNull { i -> runCatching { from(a.getJSONObject(i)) }.getOrNull() } } catch (_: Exception) { emptyList() }

        /** In the order they're watched: by show, then episode. */
        val order: Comparator<Kept> = compareBy({ it.title.name.lowercase().removePrefix("the ") }, { it.title.id }, { it.season ?: 0 }, { it.episode ?: 0 })

        /** The show's next saved episodes after [k]. */
        fun after(k: Kept, all: List<Kept>): List<Kept> = if (k.season == null) emptyList() else all.filter { it.title.id == k.title.id && it.season != null && (it.season > k.season || it.season == k.season && it.episode!! > k.episode!!) }.sortedWith(order)

        /** What to carry on with, from what's on the phone: things part watched, and a show's next saved episode. Latest first. */
        fun carryOn(all: List<Kept>, progress: (Kept) -> Watched?): List<Kept> = all.groupBy { it.title.id }.values.mapNotNull { l ->
            val last = l.mapNotNull { k -> progress(k)?.let { k to it } }.maxByOrNull { it.second.updated } ?: return@mapNotNull null
            val (k, w) = last
            (if (!w.finished) k.takeIf { w.positionMs > 60_000 } else after(k, l).firstOrNull { progress(it)?.finished != true })?.let { it to w.updated }
        }.sortedByDescending { it.second }.map { it.first }

        /** Details for the title page and player when none were saved: what the downloads themselves say. */
        fun detail(id: String, all: List<Kept>, saved: TitleDetail?): TitleDetail? {
            val l = all.filter { it.title.id == id }; val first = l.firstOrNull() ?: return saved
            val have = saved?.episodes.orEmpty()
            val missing = l.filter { k -> k.season != null && have.none { it.season == k.season && it.episode == k.episode } }.map { Episode(it.season!!, it.episode!!, it.episodeName ?: "Episode ${it.episode}", null, null, 0) }
            val base = saved ?: TitleDetail(first.title, first.runtimeMin, first.title.cast, first.title.director, emptyList(), null, null, null)
            return if (missing.isEmpty()) base else base.copy(episodes = (have + missing).sortedWith(compareBy({ it.season }, { it.episode })))
        }
    }
}

/**
 * Addons answer with a few seconds of video when something's wrong ("not cached", "limit reached"), and some releases hold
 * only a sample. Neither is the film: another source should be tried, and nothing marked as watched.
 */
object Clip {
    fun isOne(durMs: Long, runtimeMin: Int?, special: Boolean = false, bytes: Long = 0): Boolean {
        if (durMs <= 0) return false
        val run = runtimeMin ?: 0
        if (run <= 0) return durMs < 45_000 || durMs < 120_000 && bytes > 100L shl 20
        return run >= 5 && durMs < 120_000 || (!special || run < 5) && durMs < run * 60_000L * 15 / 100
    }

    /** By size, before it's downloaded: less than a tenth of a megabit a second is no film. */
    fun isOneBySize(bytes: Long, runtimeMin: Int?): Boolean = bytes in 1 until maxOf(3_000_000L, (runtimeMin ?: 0) * 600_000L)

    fun say(durMs: Long) = "That source sent a ${if (durMs < 90_000) "${(durMs + 500) / 1000}-second" else "${durMs / 60_000}-minute"} clip instead of the real thing."
}

/** Fetches a big file, carrying on from what's already there. */
class Fetcher(private val http: OkHttpClient) {
    /** The link doesn't work any more (expired, refused, or it isn't a video). */
    open class Gone(message: String) : IOException(message)
    /** An addon's few seconds of "something went wrong". */
    class Clipped : Gone("Every source only sent a short clip.")
    /** It's another file now than the one that was started. */
    class Changed : IOException("The file changed on the server.")
    class NoRoom(val missing: Long) : IOException("Not enough space: ${Source.sizeLabel(missing.coerceAtLeast(1 shl 20))} more is needed.")

    /** Returns the finished file's size. [stop] is asked all along; when it says so, null. [size]: known from an earlier start, or 0. */
    suspend fun fetch(url: String, headers: Map<String, String>, part: File, size: Long, stop: () -> Boolean, progress: (Long, Long) -> Unit): Long? = withContext(Dispatchers.IO) {
        var at = part.length()
        if (size > 0 && at == size) return@withContext size
        if (size in 1 until at) { part.delete(); at = 0 }
        val req = Request.Builder().url(url).header("Accept-Encoding", "identity").apply { headers.forEach { (k, v) -> header(k, v) }; if (at > 0) header("Range", "bytes=$at-") }.build()
        http.newCall(req).execute().use { r ->
            if (r.code == 416) { part.delete(); throw IOException("Starting again") }
            if (r.code in 400..499 && r.code != 408 && r.code != 429) throw Gone("The link stopped working (HTTP ${r.code}).")
            if (!r.isSuccessful) throw IOException("The server answered HTTP ${r.code}.")
            val body = r.body ?: throw IOException("The server sent nothing.")
            val type = body.contentType()?.let { "${it.type}/${it.subtype}" }.orEmpty()
            if (type.startsWith("text/") || type.endsWith("json")) throw Gone("The link gave a web page instead of a video.")
            if (r.code != 206) at = 0
            val total = (if (r.code == 206) r.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull() else null) ?: body.contentLength().takeIf { it > 0 }?.plus(at) ?: 0
            if (size > 0 && total > 0 && total != size) throw Changed()
            val room = part.parentFile!!.usableSpace - 100_000_000L
            if (total > 0 && room > 0 && total - at > room) throw NoRoom(total - at - room)
            progress(at, total)
            FileOutputStream(part, at > 0).use { o -> val b = ByteArray(256 * 1024); val inp = body.byteStream(); var shown = at
                while (true) { val n = inp.read(b); if (n < 0) break; o.write(b, 0, n); at += n; if (at - shown > 1_000_000) { shown = at; progress(at, total); if (stop()) return@withContext null } } }
            if (total > 0 && at < total) throw IOException("The connection dropped.")
            progress(at, total); at
        }
    }
}

/** What a download needs besides the film itself: subtitles, skip times and pictures. */
class KeptExtras(private val dir: File) {
    private fun safe(k: String) = k.replace(Regex("[^A-Za-z0-9_-]"), "_")
    private fun of(key: String) = File(dir, safe(key))
    private val pictures = File(dir, "pictures")
    private val known: MutableSet<String> by lazy { java.util.concurrent.ConcurrentHashMap.newKeySet<String>().apply { pictures.list()?.let { addAll(it) } } }
    private fun name(url: String) = java.security.MessageDigest.getInstance("SHA-1").digest(url.toByteArray()).joinToString("") { "%02x".format(it) }

    /** The saved copy of a picture, if there is one. */
    fun picture(url: String): File? = if (known.isEmpty()) null else name(url).takeIf { it in known }?.let { File(pictures, it) }
    fun savePicture(http: OkHttpClient, url: String) {
        val n = name(url); if (n in known) return
        http.newCall(Request.Builder().url(url).build()).execute().use { r -> if (!r.isSuccessful) return; val b = r.body!!.bytes(); pictures.mkdirs(); val t = File(pictures, "$n.new"); t.writeBytes(b); t.renameTo(File(pictures, n)); known += n }
    }

    fun saveSubtitles(key: String, l: List<Pair<Subtitle, SubtitleText>>) {
        val d = of(key).apply { mkdirs() }
        l.forEachIndexed { i, (_, t) -> File(d, "$i.srt").writeText(t.srt()) }
        File(d, "subtitles.json").writeText(JSONArray(l.mapIndexed { i, (s, _) -> JSONObject().put("f", "$i.srt").put("lang", s.lang).put("label", s.label).put("rel", s.release) }).toString())
    }
    fun subtitles(key: String): List<Subtitle> = try { val d = of(key); val a = JSONArray(File(d, "subtitles.json").readText()); (0 until a.length()).map { a.getJSONObject(it) }.map { Subtitle("file:" + File(d, it.getString("f")).path, it.getString("lang"), it.getString("label"), it.optString("rel")) } } catch (_: Exception) { emptyList() }

    fun saveSkips(key: String, s: Segments) {
        fun j(l: List<LongRange>) = JSONArray(l.map { JSONArray(listOf(it.first, it.last)) })
        File(of(key).apply { mkdirs() }, "skips.json").writeText(JSONObject().put("intro", j(s.intro)).put("recap", j(s.recap)).put("credits", j(s.credits)).put("preview", j(s.preview)).toString())
    }
    fun skips(key: String): Segments? = try { val o = JSONObject(File(of(key), "skips.json").readText())
        fun l(k: String) = o.getJSONArray(k).let { a -> (0 until a.length()).map { a.getJSONArray(it).let { r -> r.getLong(0)..r.getLong(1) } } }
        Segments(l("intro"), l("recap"), l("credits"), l("preview")) } catch (_: Exception) { null }

    fun complete(key: String) = File(of(key), "complete").exists()
    fun setComplete(key: String) { File(of(key).apply { mkdirs() }, "complete").writeText("1") }
    /** Which pictures a download uses. */
    fun uses(key: String, urls: Collection<String>) = File(of(key).apply { mkdirs() }, "pictures.txt").writeText(urls.joinToString("\n"))
    /** Forgets one download's extras, and the pictures no other download uses. */
    fun remove(key: String) { of(key).deleteRecursively(); val keep = dir.listFiles().orEmpty().flatMap { d -> File(d, "pictures.txt").takeIf { it.exists() }?.readLines().orEmpty() }.map(::name).toSet(); known.filter { it !in keep }.forEach { File(pictures, it).delete(); known -= it } }

    companion object { fun text(s: Subtitle): SubtitleText = SubtitleText.parse(File(s.url.removePrefix("file:")).readText()) }
}
