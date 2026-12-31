package com.zapline.iptv.stream

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

class NoSourcesConfigured : IllegalStateException("Add a source in Settings: paste the link of a Stremio addon set up with your debrid service (MediaFusion, Torrentio, Comet, AIOStreams…).")

/** The sources found for one film or episode, ranked. */
data class SourceList(
    val ranked: List<Picker.Ranked>,
    /** Problems with individual providers ("Torrentio didn't answer"), shown quietly. */
    val notes: List<String>,
    val fetchedAt: Long = System.currentTimeMillis(),
) {
    val usable: List<Source> get() = ranked.filter { it.reason == null }.map { it.source }
    val best: Source? get() = usable.firstOrNull()

    /** Why there's nothing to play, in words, when something was found but none of it can be used. */
    fun problem(): String? = when {
        usable.isNotEmpty() -> null
        ranked.any { it.reason == Picker.NEEDS_KEY } -> "Your addon only sent plain torrents. Set it up with your debrid service on the addon's own page and paste its new link, or add a TorBox key in Settings."
        ranked.isNotEmpty() -> "Found ${ranked.size} sources, but none fit your settings (quality limits, language, instant only)."
        else -> notes.firstOrNull()
    }
}

/** What to play: a film, or one episode. */
data class Target(val detail: TitleDetail, val episode: Episode?) {
    val title get() = detail.title
    val season get() = episode?.season
    val ep get() = episode?.episode
    val key get() = Library.key(title.id, season, ep)
    val label get() = if (episode != null) "${title.name} · ${episode.code}" else title.name
}

/**
 * Finds sources from the user's addons in parallel, asks TorBox which torrents it already has, ranks them, and
 * gets the top pick's link ready ahead of time so pressing Play starts at once.
 * (TorBox retired its own search API in 2026, so finding sources is the addons' job; TorBox does the rest.)
 */
class StreamEngine(
    val torbox: TorBox,
    private val addons: () -> List<StremioAddon>,
    private val rules: () -> PickRules,
    private val library: Library?,
    /** Whether a TorBox key is set. Without one the addons' own links still play; plain torrents can't. */
    private val hasKey: () -> Boolean = { true },
    /** The user's own TorBox downloads. */
    private val shelf: Shelf? = null,
) {
    private val found = ConcurrentHashMap<String, SourceList>()
    private val links = ConcurrentHashMap<String, Pair<Playable, Long>>()
    // The title page, "get ready ahead" and the player often ask for the same thing at once: share one request.
    private val searching = ConcurrentHashMap<String, kotlinx.coroutines.Deferred<SourceList>>()
    private val fetching = ConcurrentHashMap<String, kotlinx.coroutines.Deferred<Playable>>()
    private val shared = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
    private val linkTtl = 3 * 3600_000L

    suspend fun sources(t: Target, refresh: Boolean = false): SourceList {
        if (refresh) bad.keys.removeAll { it.startsWith("${t.key}|") }
        if (!refresh) found[t.key]?.takeIf { System.currentTimeMillis() - it.fetchedAt < 15 * 60_000L }?.let { return it }
        val running = searching[t.key]?.takeIf { it.isActive && !refresh }
        val job = running ?: shared.async { search(t, refresh) }.also { searching[t.key] = it }
        try { return job.await() } finally { if (job.isCompleted) searching.remove(t.key, job) }
    }

    private suspend fun search(t: Target, refresh: Boolean): SourceList {
        val notes = ArrayList<String>()
        val list = if (Shelf.isLoose(t.title.id)) emptyList() else addons()
        if (list.isEmpty() && (shelf == null || !hasKey())) throw NoSourcesConfigured()
        val all = coroutineScope {
            val mine = async {
                if (shelf == null || !hasKey()) emptyList() else withTimeoutOrNull(12_000) {
                    try { shelf.sources(t, refresh) } catch (e: Exception) { synchronized(notes) { notes += "Your TorBox: ${e.message ?: "no answer"}" }; emptyList() }
                } ?: run { synchronized(notes) { notes += "Your TorBox took too long" }; emptyList() }
            }
            val ad = list.map { a ->
                async {
                    withTimeoutOrNull(12_000) {
                        try { a.streams(t.title.type, t.title.id, t.season, t.ep) } catch (e: Exception) { synchronized(notes) { notes += "${a.name}: ${e.message ?: "no answer"}" }; emptyList() }
                    } ?: run { synchronized(notes) { notes += "${a.name} took too long" }; emptyList() }
                }
            }
            val own = mine.await(); val have = own.mapNotNull { it.hash }.toSet()
            own + ad.awaitAll().flatten().filterNot { it.hash != null && it.hash.lowercase() in have }
        }
        if (all.isEmpty() && list.isEmpty() && notes.isEmpty()) throw NoSourcesConfigured()
        // Torrents from addons don't say whether TorBox has them: ask.
        val unknown = all.filter { it.kind == Source.Kind.TORRENT && it.cached == null && it.hash != null }.map { it.hash!! }
        val cached = if (unknown.isEmpty() || !hasKey()) emptySet() else try { torbox.cachedHashes(unknown) } catch (_: Exception) { emptySet() }
        val marked = all.map { s -> if (s.cached == null && s.hash != null && unknown.isNotEmpty() && hasKey()) s.copy(cached = s.hash.lowercase() in cached) else s }
        val r = rules().copy(canFetch = hasKey())
        val ranked = Picker.rank(marked, r, t.season, t.ep, t.detail.runtimeMin).let { list ->
            val lib = library
            if (lib == null || !t.title.isSeries) list
            else { val best = Picker.sharpest(list.filter { it.reason == null }.map { it.source }, r); list.map { it.copy(score = it.score + if (it.reason == null) lib.releaseBonus(t.title.id, it.source, best) else 0.0) } }.sortedByDescending { it.score }
        }
        return SourceList(ranked, notes).also { found[t.key] = it }
    }

    // Sources that sent an error clip a moment ago.
    private val bad = ConcurrentHashMap<String, Long>()
    fun isBad(s: Source, t: Target) = bad["${t.key}|${s.key}"]?.let { System.currentTimeMillis() - it < 10 * 60_000L } == true
    /** [s] sent something that isn't the film: leave it for ten minutes while there's anything else. */
    fun markBad(s: Source, t: Target) { bad["${t.key}|${s.key}"] = System.currentTimeMillis(); forgetLink(s, t) }
    /** Picked by hand: try it whatever happened before. */
    fun giveChance(s: Source, t: Target) { bad.remove("${t.key}|${s.key}") }

    /** Settings changed (addons, key, limits): search again next time. */
    fun forgetAll() { found.clear() }

    /** Sources already found for [t], without searching. */
    fun peek(t: Target): SourceList? = found[t.key]

    fun cachedLink(s: Source, t: Target): Playable? = links["${t.key}|${s.key}"]?.takeIf { System.currentTimeMillis() - it.second < linkTtl }?.first

    suspend fun link(s: Source, t: Target, status: (String) -> Unit = {}): Playable {
        if (isBad(s, t) && found[t.key]?.usable.orEmpty().any { !isBad(it, t) }) throw TorBoxException("That source sent an error clip a moment ago.")
        cachedLink(s, t)?.let { return it }
        val k = "${t.key}|${s.key}"
        // Already being fetched (e.g. "get ready ahead" when Play is pressed): wait for that one, don't add it twice.
        val job = fetching[k]?.takeIf { it.isActive } ?: shared.async {
            torbox.resolve(s, t.season, t.ep, status = status).also { links[k] = it to System.currentTimeMillis() }
        }.also { fetching[k] = it }
        try { return job.await() } finally { if (job.isCompleted) fetching.remove(k, job) }
    }

    fun forgetLink(s: Source, t: Target) { links.remove("${t.key}|${s.key}") }

    /** Gets the best instant source's link ready in the background. Never adds anything that would need downloading. */
    suspend fun prepare(t: Target): Playable? {
        val best = sources(t).usable.let { l -> l.firstOrNull { !isBad(it, t) } ?: l.firstOrNull() } ?: return null
        if (!best.instant) return null
        return try { link(best, t) } catch (_: Exception) { null }
    }
}
