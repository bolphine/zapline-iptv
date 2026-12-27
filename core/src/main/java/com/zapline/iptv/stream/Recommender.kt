package com.zapline.iptv.stream

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Recommendations from what you actually watch, worked out on the phone (no account, nothing sent anywhere).
 *
 * A taste profile is built from your history: genres, actors and directors, weighted by how much of each thing
 * you watched (finished counts fully, a few minutes then abandoned counts against) and how recently. Candidates
 * come from the public catalogue (popular and best-rated lists in the genres you lean towards), are scored
 * against the profile, things you've seen are dropped, and the list is diversified so one genre or one actor
 * doesn't fill the whole row.
 */
class Recommender(private val catalog: suspend (type: String, list: String, genre: String?) -> List<Title>, private val history: () -> List<Watched>, private val watchlist: () -> List<Title>) {

    constructor(cinemeta: Cinemeta, library: Library) : this({ t, l, g -> cinemeta.catalog(t, l, g) }, library::history, library::watchlist)

    data class Profile(
        val genres: Map<String, Double>,
        val cast: Map<String, Double>,
        val directors: Map<String, Double>,
        /** Share of watching that's series rather than films, 0..1. */
        val seriesShare: Double,
        val meanYear: Double?,
        val seen: Set<String>,
        val strength: Double,
    ) {
        val empty get() = strength < 0.3
        fun topGenres(n: Int) = genres.entries.filter { it.value > 0 }.sortedByDescending { it.value }.take(n).map { it.key }
    }

    private val pool = ConcurrentHashMap<String, Pair<List<Title>, Long>>()

    // ------------------------------------------------------------------------------------------ profile

    fun profile(now: Long = System.currentTimeMillis()): Profile {
        val genres = HashMap<String, Double>(); val cast = HashMap<String, Double>(); val dirs = HashMap<String, Double>()
        var series = 0.0; var films = 0.0; var yearSum = 0.0; var yearW = 0.0; var strength = 0.0
        val seen = HashSet<String>()
        // One entry per title: a series' episodes add up (capped), so a binge counts more than a single film but not 50×.
        val byTitle = history().groupBy { it.title.id }
        for ((id, items) in byTitle) {
            val t = items.first().title
            val latest = items.maxOf { it.updated }
            val days = (now - latest) / 86_400_000.0
            val recency = 0.5.pow(days / 45.0)
            val engagement = items.sumOf { w ->
                when {
                    w.finished -> 1.0
                    w.fraction >= 0.1 -> 0.3 + w.fraction * 0.7
                    // Started, then abandoned after a couple of days: probably not to your taste.
                    days > 2 && w.fraction < 0.1 -> -0.35
                    else -> 0.1
                }
            }.coerceIn(-0.5, 3.0)
            if (items.any { it.finished || it.fraction > 0.05 }) seen += id
            add(t, engagement * recency, genres, cast, dirs)
            if (engagement > 0) {
                if (t.isSeries) series += engagement * recency else films += engagement * recency
                t.yearNumber?.let { yearSum += it * engagement * recency; yearW += engagement * recency }
                strength += engagement * recency
            }
        }
        // Saved for later counts as interest, a bit less than watching.
        for (t in watchlist()) {
            add(t, 0.6, genres, cast, dirs)
            strength += 0.3
            if (t.isSeries) series += 0.3 else films += 0.3
        }
        fun norm(m: Map<String, Double>): Map<String, Double> {
            val max = m.values.maxOfOrNull { abs(it) }?.takeIf { it > 0 } ?: return m
            return m.mapValues { it.value / max }
        }
        return Profile(norm(genres), norm(cast), norm(dirs), if (series + films > 0) series / (series + films) else 0.5,
            if (yearW > 0) yearSum / yearW else null, seen, strength)
    }

    private fun add(t: Title, w: Double, genres: MutableMap<String, Double>, cast: MutableMap<String, Double>, dirs: MutableMap<String, Double>) {
        if (t.genres.isNotEmpty()) { val each = w / sqrt(t.genres.size.toDouble()); t.genres.forEach { genres.merge(it, each, Double::plus) } }
        t.cast.take(4).forEachIndexed { i, c -> cast.merge(c, w * (1.0 - i * 0.15), Double::plus) }
        t.director.forEach { dirs.merge(it, w, Double::plus) }
    }

    // ------------------------------------------------------------------------------------------ scoring

    fun score(t: Title, p: Profile, maxPopularity: Double): Double {
        val genre = if (t.genres.isEmpty()) 0.0 else t.genres.sumOf { p.genres[it] ?: 0.0 } / sqrt(t.genres.size.toDouble())
        val cast = t.cast.take(5).sumOf { p.cast[it]?.coerceAtLeast(0.0) ?: 0.0 }.coerceAtMost(1.5)
        val director = t.director.sumOf { p.directors[it]?.coerceAtLeast(0.0) ?: 0.0 }.coerceAtMost(1.0)
        val rating = t.ratingNumber?.let { ((it - 6.0) / 3.0).coerceIn(0.0, 1.0) } ?: 0.3
        val popular = if (maxPopularity > 0) ln(1 + t.popularity) / ln(1 + maxPopularity) else 0.0
        val year = p.meanYear?.let { m -> t.yearNumber?.let { y -> exp(-((y - m) / 15.0).pow(2)) } } ?: 0.5
        val type = if (t.isSeries) p.seriesShare else 1 - p.seriesShare
        return 1.0 * genre + 0.55 * cast + 0.5 * director + 0.35 * rating + 0.2 * popular + 0.15 * year + 0.25 * type
    }

    /** How alike two titles are (for diversifying and "more like this"). */
    fun similarity(a: Title, b: Title): Double {
        val g = jaccard(a.genres, b.genres)
        val c = a.cast.take(5).count { it in b.cast.take(5) }.coerceAtMost(2) / 2.0
        val d = if (a.director.any { it in b.director }) 1.0 else 0.0
        return 0.6 * g + 0.25 * c + 0.15 * d
    }

    private fun jaccard(a: List<String>, b: List<String>): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val i = a.count { it in b }.toDouble()
        return i / (a.size + b.size - i)
    }

    /** Picks [n] that score well but aren't all the same: each pick is penalised by how much it resembles ones already picked. */
    fun diversify(scored: List<Pair<Title, Double>>, n: Int, lambda: Double = 0.72): List<Title> {
        if (scored.isEmpty()) return emptyList()
        val max = scored.maxOf { it.second }.takeIf { it > 0 } ?: 1.0
        val left = scored.sortedByDescending { it.second }.take(n * 4).toMutableList()
        val out = ArrayList<Title>()
        while (out.size < n && left.isNotEmpty()) {
            val best = left.maxBy { (t, s) -> lambda * (s / max) - (1 - lambda) * (out.maxOfOrNull { similarity(it, t) } ?: 0.0) }
            out += best.first; left.remove(best)
        }
        return out
    }

    // ------------------------------------------------------------------------------------------ candidates

    private suspend fun cached(type: String, list: String, genre: String?): List<Title> {
        val k = "$type|$list|$genre"
        pool[k]?.takeIf { System.currentTimeMillis() - it.second < 30 * 60_000L }?.let { return it.first }
        val l = try { catalog(type, list, genre) } catch (_: Exception) { emptyList() }
        if (l.isNotEmpty()) pool[k] = l to System.currentTimeMillis()
        return l
    }

    private suspend fun candidates(specs: List<Triple<String, String, String?>>): List<Title> = coroutineScope {
        specs.distinct().map { (t, l, g) -> async { cached(t, l, g) } }.awaitAll().flatten().distinctBy { it.id }
    }

    /** "Recommended for you". */
    suspend fun forYou(n: Int = 30): List<Title> {
        val p = profile()
        val types = when { p.seriesShare > 0.8 -> listOf("series"); p.seriesShare < 0.2 -> listOf("movie"); else -> listOf("movie", "series") }
        val specs = ArrayList<Triple<String, String, String?>>()
        types.forEach { t ->
            specs += Triple(t, "top", null)
            p.topGenres(4).forEach { g -> specs += Triple(t, "top", g); specs += Triple(t, "imdbRating", g) }
        }
        val pool = candidates(specs)
        val hide = p.seen + watchlist().map { it.id }
        val fresh = pool.filter { it.id !in hide }
        if (p.empty) return fresh.sortedByDescending { it.popularity }.take(n)
        val maxPop = fresh.maxOfOrNull { it.popularity } ?: 0.0
        return diversify(fresh.map { it to score(it, p, maxPop) }, n)
    }

    /** "More like this" for a title page. */
    suspend fun moreLike(seed: Title, n: Int = 20): List<Title> {
        val specs = ArrayList<Triple<String, String, String?>>()
        seed.genres.take(3).forEach { g -> specs += Triple(seed.type, "top", g); specs += Triple(seed.type, "imdbRating", g) }
        if (specs.isEmpty()) specs += Triple(seed.type, "top", null)
        val p = profile()
        val pool = candidates(specs).filter { it.id != seed.id }
        val maxPop = pool.maxOfOrNull { it.popularity } ?: 0.0
        val scored = pool.map { t ->
            val sim = similarity(seed, t)
            val quality = t.ratingNumber?.let { ((it - 6.0) / 3.0).coerceIn(0.0, 1.0) } ?: 0.3
            val popular = if (maxPop > 0) ln(1 + t.popularity) / ln(1 + maxPop) else 0.0
            val year = seed.yearNumber?.let { s -> t.yearNumber?.let { y -> exp(-((y - s) / 12.0).pow(2)) } } ?: 0.5
            val seenPenalty = if (t.id in p.seen) 0.6 else 0.0
            t to (2.0 * sim + 0.35 * quality + 0.2 * popular + 0.2 * year - seenPenalty)
        }
        return diversify(scored, n, lambda = 0.8)
    }

    /** "Because you watched X" rows for recent things you finished or got well into. */
    suspend fun becauseYouWatched(rows: Int = 2): List<Pair<Title, List<Title>>> = coroutineScope {
        val seeds = history().filter { !Shelf.isLoose(it.title.id) && (it.finished || it.fraction > 0.5) }.distinctBy { it.title.id }.take(rows).map { it.title }
        seeds.map { s -> async { s to moreLike(s, 20) } }.awaitAll().filter { it.second.isNotEmpty() }
    }
}
