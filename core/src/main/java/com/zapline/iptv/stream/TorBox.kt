package com.zapline.iptv.stream

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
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

/**
 * TorBox: its search API finds torrents and Usenet posts by IMDb ID (and says which are cached), and its main
 * API adds them to the account and hands back a direct link. No other services needed.
 */
class TorBox(
    private val key: () -> String,
    private val http: OkHttpClient = defaultClient,
    private val api: String = "https://api.torbox.app/v1/api",
    private val searchApi: String = "https://search-api.torbox.app",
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
        "DOWNLOAD_TOO_LARGE" -> "This is bigger than your TorBox plan allows."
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

    // ------------------------------------------------------------------------------------------ search

    /** Torrents and Usenet posts for a film ([season] null) or an episode, with cache status. */
    suspend fun search(imdb: String, season: Int? = null, episode: Int? = null, usenet: Boolean = true): List<Source> = coroutineScope {
        val q = buildString {
            append("?metadata=false&check_cache=true&check_owned=true")
            if (season != null) append("&season=$season")
            if (episode != null) append("&episode=$episode")
        }
        val t = async { runCatching { parseSearch(get("$searchApi/torrents/imdb:$imdb$q"), "torrents", Source.Kind.TORRENT) } }
        val u = if (usenet) async { runCatching { parseSearch(get("$searchApi/usenet/imdb:$imdb$q"), "nzbs", Source.Kind.USENET) } } else null
        val tr = t.await(); val ur = u?.await()
        if (tr.isFailure && (ur == null || ur.isFailure)) throw tr.exceptionOrNull()!!
        tr.getOrDefault(emptyList()) + (ur?.getOrDefault(emptyList()) ?: emptyList())
    }

    internal fun parseSearch(j: JSONObject, field: String, kind: Source.Kind): List<Source> {
        val arr = j.optJSONObject("data")?.optJSONArray(field) ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val title = o.optString("raw_title").ifBlank { o.optString("title") }.ifBlank { return@mapNotNull null }
            Source(
                title = title,
                sizeBytes = o.optLong("size", 0),
                seeders = o.optInt("last_known_seeders", -1),
                cached = if (o.has("cached")) o.optBoolean("cached") else null,
                owned = o.optBoolean("owned", false),
                kind = kind,
                hash = o.optString("hash").takeIf { it.isNotBlank() && it != "null" },
                magnet = o.optString("magnet").takeIf { it.startsWith("magnet:") },
                nzb = o.optString("nzb").takeIf { it.startsWith("http") },
                origin = o.optString("tracker").takeIf { it.isNotBlank() && it != "null" }?.let { "TorBox · $it" } ?: "TorBox",
            )
        }.filter { it.kind != Source.Kind.USENET || it.nzb != null }
    }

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
        return when (s.kind) {
            Source.Kind.DIRECT -> Playable(s.url!!, s.title, s.sizeBytes, s.headers)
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

    private suspend fun fileLink(type: String, idParam: String, id: Long, season: Int?, episode: Int?, fileIdx: Int?, maxWaitMs: Long, status: (String) -> Unit): Playable {
        val start = System.currentTimeMillis()
        var wait = 700L
        while (true) {
            val item = get("$api/$type/mylist?id=$id&bypass_cache=true").optJSONObject("data")
                ?: throw TorBoxException("TorBox lost track of this download.")
            val files = item.optJSONArray("files")?.let { a ->
                (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let { f -> FilePicker.File(f.optInt("id", i), f.optString("name").ifBlank { f.optString("short_name") }, f.optLong("size")) } }
            } ?: emptyList()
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
