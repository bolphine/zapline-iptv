package com.zapline.iptv.stream

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import org.json.JSONObject
import java.io.File

/**
 * Saves films and episodes to the phone for watching offline, using Android's download manager (it carries on
 * in the background, survives restarts and shows progress in the notification shade). Files go in the app's
 * own Movies folder, so no storage permission is needed.
 */
class Downloads(private val ctx: Context, private val settings: StreamSettings) {
    data class Item(val key: String, val title: Title, val season: Int?, val episode: Int?, val label: String, val id: Long, val file: String) {
        val code get() = if (season != null && episode != null) "S%02dE%02d".format(season, episode) else null
    }

    enum class State { NONE, RUNNING, DONE, FAILED }

    private val dm get() = ctx.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager

    fun start(t: Target, link: Playable, src: Source): Item {
        val ext = link.fileName.substringAfterLast('.', "mkv").take(4)
        val name = (t.label + "." + ext).replace(Regex("[^A-Za-z0-9 ._()-]"), "_")
        val dir = ctx.getExternalFilesDir(Environment.DIRECTORY_MOVIES)!!.also { it.mkdirs() }
        val f = File(dir, name)
        f.delete()
        val req = DownloadManager.Request(Uri.parse(link.url))
            .setTitle(t.label)
            .setDescription("Zapline Stream · ${src.label()}")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationUri(Uri.fromFile(f))
            .setAllowedOverMetered(true)
        link.headers.forEach { (k, v) -> req.addRequestHeader(k, v) }
        val id = dm.enqueue(req)
        val item = Item(t.key, t.title, t.season, t.ep, src.label(), id, f.absolutePath)
        save(all().filter { it.key != t.key } + item)
        return item
    }

    fun state(it: Item): Pair<State, Float> {
        dm.query(DownloadManager.Query().setFilterById(it.id))?.use { c ->
            if (!c.moveToFirst()) return (if (File(it.file).exists()) State.DONE else State.NONE) to 0f
            val st = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
            val done = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
            val total = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
            val f = if (total > 0) done.toFloat() / total else 0f
            return when (st) {
                DownloadManager.STATUS_SUCCESSFUL -> State.DONE to 1f
                DownloadManager.STATUS_FAILED -> State.FAILED to f
                else -> State.RUNNING to f
            }
        }
        return State.NONE to 0f
    }

    fun find(key: String): Item? = all().firstOrNull { it.key == key }

    /** The finished file for [key], if it's been downloaded. */
    fun localFile(key: String): File? = find(key)?.takeIf { state(it).first == State.DONE }?.let { File(it.file) }?.takeIf { it.exists() && it.length() > 0 }

    fun remove(key: String) {
        find(key)?.let { runCatching { dm.remove(it.id) }; File(it.file).delete() }
        save(all().filter { it.key != key })
    }

    fun all(): List<Item> = try {
        val a = org.json.JSONArray(settings.store.getString("downloads", "[]"))
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            Item(o.getString("key"), Library.titleFrom(o.getJSONObject("t")), o.optInt("s", -1).takeIf { it >= 0 }, o.optInt("e", -1).takeIf { it >= 0 },
                o.optString("label"), o.getLong("id"), o.getString("file"))
        }
    } catch (_: Exception) { emptyList() }

    private fun save(l: List<Item>) {
        val a = org.json.JSONArray()
        l.forEach { a.put(JSONObject().put("key", it.key).put("t", Library.titleJson(it.title)).put("s", it.season ?: -1).put("e", it.episode ?: -1)
            .put("label", it.label).put("id", it.id).put("file", it.file)) }
        settings.store.edit().putString("downloads", a.toString()).apply()
    }
}
