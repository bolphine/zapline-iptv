package com.zapline.iptv.stream

import com.zapline.iptv.model.Channel
import com.zapline.iptv.player.PlayEntry
import com.zapline.iptv.player.PlaybackHooks
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * Connects Zapline Stream to the shared player. Each film or episode in the player's queue is a PlayEntry whose
 * "versions" are slots: slot 0 is the best source, slot 1 the next… Links are only fetched when a slot plays,
 * so swiping to the next episode or film finds and fetches its sources then.
 */
class StreamPlayback(
    private val engine: StreamEngine,
    private val library: Library,
    private val settings: StreamSettings,
    private val skips: SkipTimes = SkipTimes(),
    private val subtitles: Subtitles = Subtitles(),
    private val downloads: Downloads? = null,
) : PlaybackHooks.Resolver, PlaybackHooks.Extras {

    private val targets = ConcurrentHashMap<String, Target>()
    private val segments = ConcurrentHashMap<String, Segments>()
    /** Which source each slot played, so labels and "same release next episode" work. */
    private val playedSource = ConcurrentHashMap<String, Source>()
    private val bg = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    companion object {
        const val SCHEME = "zstream:"
        fun entryKey(t: Target) = "vod|stream|${t.key}"
        private const val DEFAULT_SLOTS = 6
    }

    fun install() { PlaybackHooks.resolver = this; PlaybackHooks.extras = this }

    /** A queue entry for [t]; [known] = sources already found (from the title page), to size the slots. */
    fun entry(t: Target, known: SourceList? = null, keepPin: Boolean = false): PlayEntry {
        val key = entryKey(t)
        if (!keepPin) pinned.remove(t.key)
        targets[key] = t
        val n = known?.usable?.size?.coerceIn(1, 12) ?: DEFAULT_SLOTS
        val ep = t.episode
        val name = if (ep != null) "${t.title.name} · ${ep.code} · ${ep.name}" else t.title.name
        return PlayEntry(key, name, (0 until n).map { i -> Channel(name = "Source ${i + 1}", url = "$SCHEME${t.key}#$i", group = t.title.name, logo = t.title.poster) })
    }

    /** Entry that plays one particular source first (picked from the list), then the rest in order. */
    fun entryStartingWith(t: Target, list: SourceList, chosen: Source): PlayEntry {
        val order = listOf(chosen) + list.usable.filter { it.key != chosen.key }
        pinned[t.key] = order
        return entry(t, list, keepPin = true)
    }
    private val pinned = ConcurrentHashMap<String, List<Source>>()

    private fun slotOf(url: String) = url.substringAfterLast('#').toIntOrNull() ?: 0

    private suspend fun sourcesFor(t: Target): List<Source> = pinned[t.key] ?: engine.sources(t).usable

    // ------------------------------------------------------------------------------------------ Resolver

    override fun handles(url: String) = url.startsWith(SCHEME)

    override suspend fun resolve(entry: PlayEntry, ch: Channel, status: (String) -> Unit): PlaybackHooks.Resolved {
        val t = targets[entry.key] ?: throw IllegalStateException("This item isn't loaded any more. Open it again.")
        val slot = slotOf(ch.url)
        // Downloaded: play the file on the phone (works offline).
        if (slot == 0) downloads?.localFile(t.key)?.let { f ->
            bg.launch { loadSkips(t) }
            val prev = library.progress(t.title.id, t.season, t.ep)
            val resume = if (prev != null && !prev.finished && prev.positionMs > 30_000) prev.positionMs - 3_000 else 0L
            return PlaybackHooks.Resolved(Channel(name = "Downloaded · " + (downloads.find(t.key)?.label ?: ""), url = android.net.Uri.fromFile(f).toString(),
                group = t.title.name, logo = t.title.poster), emptyList(), resume)
        }
        if (slot == 0 && pinned[t.key] == null) status("Finding the best version…")
        val list = sourcesFor(t)
        if (list.isEmpty()) throw IllegalStateException(if (settings.torboxKey.isBlank()) "Add your TorBox API key in Settings." else "No sources found for this.")
        val src = list.getOrNull(slot) ?: throw IllegalStateException("No more sources to try.")
        // Skip times and subtitles load alongside the link.
        val subsJob: kotlinx.coroutines.Deferred<List<Subtitle>>? = if (settings.subtitles) bg.async {
            withTimeoutOrNull(5_000) { runCatching { subtitles.find(t.title.type, t.title.id, t.season, t.ep, settings.subtitleLangs) }.getOrNull() } ?: emptyList<Subtitle>()
        } else null
        bg.launch { loadSkips(t) }
        status(if (src.cached == true || src.owned || src.kind == Source.Kind.DIRECT) "Starting ${src.release.resolutionLabel.ifEmpty { "it" }}…" else "Getting it ready on TorBox…")
        val link = engine.link(src, t) { status(it) }
        playedSource[entry.key + "#" + slot] = src
        if (t.title.isSeries) library.rememberRelease(t.title.id, src)
        val prev = library.progress(t.title.id, t.season, t.ep)
        val resume = if (prev != null && !prev.finished && prev.positionMs > 30_000) prev.positionMs - 3_000 else 0L
        val subs = subsJob?.await().orEmpty().map { PlaybackHooks.Subtitle(it.url, it.lang, it.label) }
        return PlaybackHooks.Resolved(
            Channel(name = src.label(), url = link.url, group = t.title.name, logo = t.title.poster, userAgent = link.headers["User-Agent"],
                referrer = link.headers["Referer"], origin = link.headers["Origin"]),
            subs, resume,
        )
    }

    override fun failed(entry: PlayEntry, ch: Channel) {
        val t = targets[entry.key] ?: return
        val src = playedSource[entry.key + "#" + slotOf(ch.url)] ?: return
        engine.forgetLink(src, t)
    }

    override fun prepare(entry: PlayEntry) {
        val t = targets[entry.key] ?: return
        bg.launch { runCatching { engine.prepare(t) }; loadSkips(t) }
    }

    private suspend fun loadSkips(t: Target) {
        if (segments.containsKey(t.key)) return
        val s = runCatching { skips.get(t.title.id, t.season, t.ep, t.detail.tmdbId, if (t.title.isSeries) t.detail.tvdbId else null) }.getOrNull() ?: return
        segments[t.key] = s
    }

    // ------------------------------------------------------------------------------------------ Extras

    override fun skipAt(entry: PlayEntry, posMs: Long, durMs: Long): PlaybackHooks.Skip? {
        val t = targets[entry.key] ?: return null
        val (label, r) = segments[t.key]?.at(posMs, durMs) ?: return null
        return PlaybackHooks.Skip(label, r.first, r.last)
    }

    override fun upNextAt(entry: PlayEntry, durMs: Long): Long? {
        val t = targets[entry.key] ?: return null
        if (!t.title.isSeries) return null
        return segments[t.key]?.creditsStart()?.takeIf { it > durMs / 2 } ?: (durMs - 25_000).takeIf { durMs > 10 * 60_000L }
    }

    override fun progress(entry: PlayEntry, ch: Channel, posMs: Long, durMs: Long) {
        val t = targets[entry.key] ?: return
        library.record(t.title, t.season, t.ep, t.episode?.name, posMs, durMs)
    }

    override val autoSkip: Boolean get() = settings.autoSkip

    override fun subtitle(entry: PlayEntry): String? = targets[entry.key]?.episode?.let { "${it.code} · ${it.name}" }

    override fun versionLabel(entry: PlayEntry, ch: Channel): String? {
        val t = targets[entry.key] ?: return null
        val slot = slotOf(ch.url)
        val src = playedSource[entry.key + "#" + slot] ?: (pinned[t.key] ?: engine.peek(t)?.usable)?.getOrNull(slot) ?: return null
        return "${src.label()}  ·  ${src.availability()}"
    }
}
