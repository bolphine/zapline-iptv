package com.zapline.iptv.stream

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

class TorBoxException(message: String, val code: String? = null) : IOException(message)

/** Something the player can open: a direct link with what we know about the file. */
data class Playable(val url: String, val fileName: String, val sizeBytes: Long, val headers: Map<String, String> = emptyMap())

/** TorBox's main API: which torrents it already has, adding them to the account, and direct links to the files. */
class TorBox(
    private val key: () -> String,
    private val http: OkHttpClient = defaultClient,
    private val api: String = "https://api.torbox.app/v1/api",
) {
    companion object {
        val defaultClient: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS).readTimeout(25, TimeUnit.SECONDS).build()
        private val terminalStates = setOf("error", "failed", "stalled (no seeds)", "missingfiles")
    }

    data class Account(val email: String, val plan: Int, val expires: String?) {
        val planName get() = when (plan) { 0 -> "Free"; 1 -> "Essential"; 2 -> "Pro"; 3 -> "Standard"; else -> "Plan $plan" }
    }

    // ------------------------------------------------------------------------------------------ plumbing

    private fun req(url: String) = Request.Builder().url(url).header("Authorization", "Bearer ${key()}").header("User-Agent", "ZaplineStream/1.0")

    private fun call(r: Request): JSONObject {
        http.newCall(r).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            val j = try { JSONObject(body) } catch (_: Exception) {
                throw TorBoxException(if (resp.code == 401 || resp.code == 403) "TorBox didn't accept your API key." else "TorBox replied with HTTP ${resp.code}.")
            }
            if (!j.optBoolean("success", resp.isSuccessful)) {
                val code = j.optString("error").takeIf { it.isNotBlank() && it != "null" }
                val detail = j.optString("detail").ifBlank { j.optString("message") }
                throw TorBoxException(friendly(code, detail, resp.code), code)
            }
            return j
        }
    }

    private fun friendly(code: String?, detail: String, http: Int) = when (code) {
        "BAD_TOKEN", "AUTH_ERROR", "NO_AUTH" -> "TorBox didn't accept your API key."
        "PLAN_RESTRICTED_FEATURE" -> "This needs a paid TorBox plan."
        "ACTIVE_LIMIT" -> "Your TorBox account has too many active downloads. Remove some in TorBox and try again."
        "DOWNLOAD_TOO_LARGE" -> "This is bigger than your TorBox plan takes: 200 GB for one download on Essential and Standard, 1 TB on Pro."
        "MONTHLY_LIMIT", "COOLDOWN_LIMIT" -> "You've hit TorBox's download limit for now."
        else -> detail.ifBlank { "TorBox error ${code ?: http}" }
    }

    private suspend fun get(url: String) = withContext(Dispatchers.IO) { call(req(url).get().build()) }
    private suspend fun post(url: String, form: Map<String, String>) = withContext(Dispatchers.IO) {
        call(req(url).post(FormBody.Builder().apply { form.forEach { (k, v) -> add(k, v) } }.build()).build())
    }

    // ------------------------------------------------------------------------------------------ account

    suspend fun account(): Account {
        val d = get("$api/user/me").getJSONObject("data")
        return Account(d.optString("email"), d.optInt("plan", -1), d.optString("premium_expires_at").takeIf { it.isNotBlank() && it != "null" })
    }

    // ------------------------------------------------------------------------------------------ cache

    /** Which of [hashes] TorBox already has (for sources from other addons). */
    suspend fun cachedHashes(hashes: Collection<String>): Set<String> {
        if (hashes.isEmpty()) return emptySet()
        val out = HashSet<String>()
        hashes.map { it.lowercase() }.distinct().chunked(100).forEach { chunk ->
            val d = get("$api/torrents/checkcached?hash=${chunk.joinToString(",")}&format=list&list_files=false").opt("data")
            when (d) {
                is JSONArray -> for (i in 0 until d.length()) d.optJSONObject(i)?.optString("hash")?.let { out += it.lowercase() }
                is JSONObject -> d.keys().forEach { out += it.lowercase() }
            }
        }
        return out
    }

    // ------------------------------------------------------------------------------------------ playing

    /**
     * Adds [s] to the account if needed, waits until its files are there, and returns a direct link to the right
     * file. [status] gets plain progress messages ("Downloading on TorBox · 34%"). Cancelling the coroutine stops waiting.
     */
    suspend fun resolve(s: Source, season: Int?, episode: Int?, maxWaitMs: Long = 20 * 60_000L, status: (String) -> Unit = {}): Playable {
        s.own?.let { o ->
            val f = if (o.file != null) FilePicker.File(o.file, s.title.substringAfterLast(" / "), s.sizeBytes)
                else FilePicker.choose(waitForFiles(o.type, o.id, maxWaitMs, status), season, episode) ?: throw TorBoxException(if (episode != null) "Couldn't tell which file is episode $episode. Pick it under Sources." else "No video file in this download.")
            status("Getting it from your TorBox…")
            return Playable(fileUrl(o.type, o.id, f.id), f.name.substringAfterLast('/'), f.size)
        }
        return when (s.kind) {
            Source.Kind.DIRECT -> {
                status("Getting the link from ${s.origin}…")
                followRedirects(s.url!!, s.headers).let { (url, size) -> Playable(url, s.title, size.takeIf { it > 0 } ?: s.sizeBytes, s.headers) }
            }
            Source.Kind.TORRENT -> {
                val magnet = s.magnet ?: s.hash?.let { "magnet:?xt=urn:btih:$it" } ?: throw TorBoxException("This source has no torrent link.")
                status(if (s.cached == true) "Getting it from TorBox…" else "Adding to TorBox…")
                val add = post("$api/torrents/createtorrent", mapOf("magnet" to magnet, "seed" to "3", "allow_zip" to "false"))
                val id = add.optJSONObject("data")?.let { it.optLong("torrent_id", it.optLong("id", -1)) } ?: -1
                if (id < 0) throw TorBoxException("TorBox didn't return a download for this torrent.")
                fileLink("torrents", "torrent_id", id, season, episode, s.fileIdx, maxWaitMs, status)
            }
            Source.Kind.USENET -> {
                status(if (s.cached == true) "Getting it from TorBox…" else "Adding to TorBox…")
                val add = post("$api/usenet/createusenetdownload", mapOf("link" to s.nzb!!, "name" to s.title))
                val id = add.optJSONObject("data")?.let { it.optLong("usenetdownload_id", it.optLong("id", -1)) } ?: -1
                if (id < 0) throw TorBoxException("TorBox didn't return a download for this post.")
                fileLink("usenet", "usenet_id", id, season, episode, null, maxWaitMs, status)
            }
        }
    }

    /**
     * Addon links (MediaFusion, Torrentio…) are usually redirects: the addon looks the file up on TorBox and then
     * points at TorBox's server. Following that once here means the player talks to TorBox directly, so every
     * jump in the file (resuming, seeking) skips the trip through the addon. Also catches dead links before playing.
     * Returns the final link and the file size when the server says.
     */
    suspend fun followRedirects(url: String, headers: Map<String, String> = emptyMap()): Pair<String, Long> = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(url).header("Range", "bytes=0-0").header("User-Agent", "ZaplineStream/1.0")
            .apply { headers.forEach { (k, v) -> header(k, v) } }.get().build()
        val client = http.newBuilder().followRedirects(true).followSslRedirects(true).readTimeout(30, TimeUnit.SECONDS).build()
        client.newCall(req).execute().use { r ->
            if (r.code >= 400) throw TorBoxException("This source didn't open (HTTP ${r.code}).")
            val type = r.header("Content-Type").orEmpty()
            if (type.startsWith("text/html") || type.startsWith("application/json")) throw TorBoxException("This source didn't give a video.")
            val size = r.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull() ?: -1L
            r.request.url.toString() to size
        }
    }

    // ------------------------------------------------------------------------------------------ the account's own downloads (used by Zapline Books)

    data class Item(val type: String, val id: Long, val name: String, val size: Long, val hash: String?, val ready: Boolean,
        val files: List<FilePicker.File> = emptyList(), /** 0 to 100 while it's downloading. */ val progress: Int = 0, val added: String = "", val state: String = "") {
        /** TorBox packs torrents of 100 files or more into one zip, unless told not to. */
        val zipped: Boolean get() = ready && files.isNotEmpty() && files.none { FilePicker.isVideo(it.name) } && files.any { Regex("(?i)\\.(zip|rar|7z)$").containsMatchIn(it.name) }
        val failed: Boolean get() = !ready && (state in terminalStates || state.startsWith("failed"))
    }

    /** The files in a list item. Their folder is part of what says which season they are, so it's put in front when missing. */
    private fun filesOf(o: JSONObject): List<FilePicker.File> {
        val a = o.optJSONArray("files") ?: return emptyList(); val name = o.optString("name")
        return (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let { f ->
            val n = f.optString("name").ifBlank { f.optString("short_name") }
            FilePicker.File(f.optInt("id", i), if (a.length() == 1 || name.isBlank() || n.startsWith("$name/")) n else "$name/$n", f.optLong("size")) } }
    }

    /** Everything in the account: torrents, web downloads and Usenet. TorBox renews its own copy of the list every ten minutes; [fresh] asks for it as it is now. */
    suspend fun library(fresh: Boolean = false): List<Item> = kotlinx.coroutines.coroutineScope {
        listOf("torrents", "webdl", "usenet").map { type ->
            async {
                val a = try { get("$api/$type/mylist?limit=1000" + if (fresh) "&bypass_cache=true" else "").optJSONArray("data") } catch (e: TorBoxException) { if (type == "torrents") throw e else null }
                if (a == null) emptyList() else (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { o ->
                    Item(type, o.optLong("id"), o.optString("name"), o.optLong("size"), o.optString("hash").takeIf { it.length >= 32 }, o.optBoolean("download_present") || o.optBoolean("download_finished") || o.optBoolean("cached"),
                        filesOf(o), (o.optDouble("progress", 0.0).takeIf { !it.isNaN() } ?: 0.0).let { p -> (p * 100).toInt().coerceIn(0, 100) }, o.optString("created_at"), o.optString("download_state").lowercase())
                }
            }
        }.awaitAll().flatten()
    }

    suspend fun addMagnet(magnet: String): Long {
        val id = post("$api/torrents/createtorrent", mapOf("magnet" to magnet, "seed" to "3", "allow_zip" to "false")).optJSONObject("data")?.let { it.optLong("torrent_id", it.optLong("id", -1)) } ?: -1
        if (id < 0) throw TorBoxException("TorBox didn't return a download for this torrent.")
        return id
    }

    /** The files in a download, waiting for it to finish if need be. */
    suspend fun waitForFiles(type: String, id: Long, maxWaitMs: Long = 30 * 60_000L, status: (String) -> Unit = {}): List<FilePicker.File> {
        val start = System.currentTimeMillis(); var wait = 700L
        while (true) {
            val item = get("$api/$type/mylist?id=$id&bypass_cache=true").optJSONObject("data") ?: throw TorBoxException("TorBox lost track of this download.")
            val a = item.optJSONArray("files")
            if ((item.optBoolean("download_present") || item.optBoolean("download_finished") || item.optBoolean("cached")) && a != null && a.length() > 0) return filesOf(item)
            val state = item.optString("download_state").lowercase()
            if (state in terminalStates || state.startsWith("failed")) throw TorBoxException("TorBox couldn't download this ($state).")
            if (System.currentTimeMillis() - start > maxWaitMs) throw TorBoxException("Still downloading on TorBox. It'll be in your TorBox library when it's done.")
            val pct = (item.optDouble("progress", 0.0) * 100).toInt().coerceIn(0, 100)
            status(if (pct > 0) "Downloading on TorBox · $pct%" else "Waiting for TorBox…")
            delay(wait); wait = minOf(wait * 2, 5_000L)
        }
    }

    suspend fun fileUrl(type: String, id: Long, file: Int): String {
        val param = when (type) { "usenet" -> "usenet_id"; "webdl" -> "web_id"; else -> "torrent_id" }
        val link = get("$api/$type/requestdl?token=${key()}&$param=$id&file_id=$file&zip_link=false&redirect=false").optString("data")
        if (!link.startsWith("http")) throw TorBoxException("TorBox didn't give a link for this file.")
        return link
    }

    private suspend fun fileLink(type: String, idParam: String, id: Long, season: Int?, episode: Int?, fileIdx: Int?, maxWaitMs: Long, status: (String) -> Unit): Playable {
        val start = System.currentTimeMillis()
        var wait = 700L
        while (true) {
            val item = get("$api/$type/mylist?id=$id&bypass_cache=true").optJSONObject("data")
                ?: throw TorBoxException("TorBox lost track of this download.")
            val files = filesOf(item)
            val state = item.optString("download_state").lowercase()
            val ready = item.optBoolean("download_present") || item.optBoolean("download_finished") || item.optBoolean("cached")
            if (ready && files.isNotEmpty()) {
                val f = FilePicker.choose(files, season, episode, fileIdx)
                    ?: throw TorBoxException(if (episode != null) "This download doesn't seem to include episode $episode." else "No video file in this download.")
                val link = get("$api/$type/requestdl?token=${key()}&$idParam=$id&file_id=${f.id}&zip_link=false&redirect=false").optString("data")
                if (!link.startsWith("http")) throw TorBoxException("TorBox didn't give a link for this file.")
                return Playable(link, f.name.substringAfterLast('/'), f.size)
            }
            if (state in terminalStates || state.startsWith("failed")) throw TorBoxException("TorBox couldn't download this (${state}).")
            if (System.currentTimeMillis() - start > maxWaitMs) throw TorBoxException("Still downloading on TorBox. Try again later or pick an instant source.")
            val pct = (item.optDouble("progress", 0.0) * 100).toInt().coerceIn(0, 100)
            val seeds = item.optInt("seeds", -1)
            status(when {
                state.contains("meta") -> "Finding the torrent…"
                pct > 0 -> "Downloading on TorBox · $pct%" + if (seeds > 0) " · $seeds seeds" else ""
                else -> "Waiting for TorBox…"
            })
            delay(wait)
            wait = minOf(wait * 2, 4_000L)
        }
    }
}
