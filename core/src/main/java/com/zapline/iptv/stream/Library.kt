package com.zapline.iptv.stream

import com.zapline.iptv.data.KeyValueStore
import org.json.JSONArray
import org.json.JSONObject

/** One thing watched: a film, or an episode of a series. */
data class Watched(
    val title: Title,
    val season: Int?,
    val episode: Int?,
    val episodeName: String?,
    val positionMs: Long,
    val durationMs: Long,
    val updated: Long,
) {
    val key get() = Library.key(title.id, season, episode)
    val fraction get() = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    /** Watched to (nearly) the end: credits, or the last 5%. */
    val finished get() = durationMs > 0 && (positionMs >= durationMs * 0.93 || durationMs - positionMs < 4 * 60_000L && positionMs > durationMs / 2)
}

/** A row on the home screen: carry on with this one. */
data class UpNext(val title: Title, val season: Int?, val episode: Int?, val episodeName: String?, val resumeMs: Long, val fraction: Float, val isNextEpisode: Boolean)

/**
 * What's been watched, how far, the watchlist, and which release a series was being watched in (so the next
 * episode comes from the same group: same audio, same subtitles timing). Stored as JSON in the settings store.
 */
class Library(private val kv: KeyValueStore) {
    companion object {
        fun key(id: String, season: Int?, episode: Int?) = if (season != null && episode != null) "$id:$season:$episode" else id
        private const val MAX = 400

        fun titleJson(t: Title) = JSONObject().put("id", t.id).put("type", t.type).put("name", t.name).put("poster", t.poster).put("background", t.background)
            .put("logo", t.logo).put("year", t.year).put("rating", t.rating).put("genres", JSONArray(t.genres))
            .put("cast", JSONArray(t.cast)).put("director", JSONArray(t.director))
        fun titleFrom(o: JSONObject) = Title(o.getString("id"), o.optString("type", "movie"), o.optString("name"), o.optString("poster").ifEmpty { null }.takeIf { it != "null" },
            o.optString("background").ifEmpty { null }.takeIf { it != "null" }, o.optString("logo").ifEmpty { null }.takeIf { it != "null" },
            o.optString("year").ifEmpty { null }.takeIf { it != "null" }, o.optString("rating").ifEmpty { null }.takeIf { it != "null" },
            o.optJSONArray("genres")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList(),
            cast = o.optJSONArray("cast")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList(),
            director = o.optJSONArray("director")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList())
    }

    @Volatile private var cache: MutableList<Watched>? = null

    private fun load(): MutableList<Watched> {
        cache?.let { return it }
        val arr = try { JSONArray(kv.getString("stream.history", "[]")) } catch (_: Exception) { JSONArray() }
        val l = (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            try {
                Watched(titleFrom(o.getJSONObject("t")), o.optInt("s", -1).takeIf { it >= 0 }, o.optInt("e", -1).takeIf { it >= 0 }, o.optString("en").ifEmpty { null },
                    o.optLong("p"), o.optLong("d"), o.optLong("u"))
            } catch (_: Exception) { null }
        // Up to 2.5, an addon's few seconds of "something went wrong" counted as the whole episode.
        }.filterNot { it.durationMs in 1..60_000 && !Shelf.isLoose(it.title.id) }.toMutableList()
        cache = l
        return l
    }

    private fun save(l: List<Watched>) {
        val arr = JSONArray()
        l.sortedByDescending { it.updated }.take(MAX).forEach { w ->
            arr.put(JSONObject().put("t", titleJson(w.title)).put("s", w.season ?: -1).put("e", w.episode ?: -1).put("en", w.episodeName ?: "")
                .put("p", w.positionMs).put("d", w.durationMs).put("u", w.updated))
        }
        kv.edit().putString("stream.history", arr.toString()).apply()
    }

    @Synchronized
    fun record(t: Title, season: Int?, episode: Int?, episodeName: String?, posMs: Long, durMs: Long, now: Long = System.currentTimeMillis()) {
        val l = load()
        l.removeAll { it.key == key(t.id, season, episode) }
        l.add(Watched(t, season, episode, episodeName, posMs, durMs, now))
        save(l)
    }

    fun progress(id: String, season: Int? = null, episode: Int? = null): Watched? = load().firstOrNull { it.key == key(id, season, episode) }
    fun history(): List<Watched> = load().sortedByDescending { it.updated }

    /** From the start again. */
    @Synchronized fun rewind(id: String, season: Int?, episode: Int?) { val l = load(); val w = progress(id, season, episode) ?: return; l.remove(w); l.add(w.copy(positionMs = 0)); save(l) }

    @Synchronized fun forget(id: String) { val l = load(); l.removeAll { it.title.id == id }; save(l) }

    /** Carry-on row: unfinished films and episodes, and the next episode of series where the last one was finished. */
    fun continueWatching(nextEpisode: (Watched) -> Episode?): List<UpNext> {
        val latestPerTitle = load().sortedByDescending { it.updated }.distinctBy { it.title.id }
        return latestPerTitle.mapNotNull { w ->
            when {
                !w.finished && w.positionMs > 60_000 -> UpNext(w.title, w.season, w.episode, w.episodeName, w.positionMs, w.fraction, false)
                w.finished && w.title.isSeries -> nextEpisode(w)?.takeIf { it.released == 0L || it.released < System.currentTimeMillis() }
                    ?.let { UpNext(w.title, it.season, it.episode, it.name, 0, 0f, true) }
                else -> null
            }
        }.take(20)
    }

    // ------------------------------------------------------------------------------------------ watchlist

    fun watchlist(): List<Title> = try {
        val a = JSONArray(kv.getString("stream.watchlist", "[]")); (0 until a.length()).map { titleFrom(a.getJSONObject(it)) }
    } catch (_: Exception) { emptyList() }

    fun inWatchlist(id: String) = watchlist().any { it.id == id }

    @Synchronized fun toggleWatchlist(t: Title): Boolean {
        val l = watchlist().toMutableList()
        val had = l.removeAll { it.id == t.id }
        if (!had) l.add(0, t)
        kv.edit().putString("stream.watchlist", JSONArray(l.map(::titleJson)).toString()).apply()
        return !had
    }

    // ------------------------------------------------------------------------------------------ same release next time

    /** Remembers which release a series is being watched in, and the sharpest there was at the time ([top], as a height). */
    fun rememberRelease(seriesId: String, s: Source, top: Int = s.release.height) {
        val r = s.release
        kv.edit().putString("stream.rel.$seriesId", JSONObject().put("group", r.group ?: "").put("h", r.height).put("top", maxOf(top, r.height)).put("origin", s.origin).toString()).apply()
    }

    /**
     * Bonus for sources that match the release a series was being watched in. None when there's now something sharper ([best])
     * than there was then, so a remaster isn't passed over for the old copy.
     */
    fun releaseBonus(seriesId: String, s: Source, best: Int = 0): Double {
        val o = try { JSONObject(kv.getString("stream.rel.$seriesId", null) ?: return 0.0) } catch (_: Exception) { return 0.0 }
        if (best > o.optInt("top", o.optInt("h"))) return 0.0
        var b = 0.0
        val g = o.optString("group")
        if (g.isNotEmpty() && s.release.group.equals(g, ignoreCase = true)) b += 12.0
        if (o.optInt("h") == s.release.height) b += 3.0
        return b
    }

    /** Genres watched most, for "Because you watch…" rows. */
    fun favouriteGenres(n: Int = 3): List<String> = load().flatMap { it.title.genres }.groupingBy { it }.eachCount()
        .entries.sortedByDescending { it.value }.take(n).map { it.key }
}
