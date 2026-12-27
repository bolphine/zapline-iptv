package com.zapline.iptv.stream

import com.zapline.iptv.media.Chapter
import com.zapline.iptv.media.FileByteSource
import com.zapline.iptv.media.HttpByteSource
import com.zapline.iptv.media.MediaProbe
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

    private val bg = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    companion object {
        const val SCHEME = "zstream:"
        fun entryKey(t: Target) = "vod|stream|${t.key}"
        private const val DEFAULT_SLOTS = 12

        // Kept for as long as the app is, not per screen: a series on the TV carries on after the app has been closed and opened again.
        private val targets = ConcurrentHashMap<String, Target>()
        private val segments = ConcurrentHashMap<String, Segments>()
        /** Which source each slot played, so labels and "same release next episode" work. */
        private val playedSource = ConcurrentHashMap<String, Source>()
        private val pinned = ConcurrentHashMap<String, List<Source>>()
    }

    fun install() { PlaybackHooks.resolver = this; PlaybackHooks.extras = this }

    /** A queue entry for [t]; [known] = sources already found (from the title page), to size the slots. */
    fun entry(t: Target, known: SourceList? = null, keepPin: Boolean = false): PlayEntry {
        val key = entryKey(t)
        if (!keepPin) pinned.remove(t.key)
        targets[key] = t
        val n = known?.usable?.size?.coerceIn(1, 20) ?: DEFAULT_SLOTS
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
            return PlaybackHooks.Resolved(Channel(name = "Downloaded · " + (downloads.find(t.key)?.label ?: ""), url = android.net.Uri.fromFile(f).toString(),
                group = t.title.name, logo = t.title.poster), resumeAt(t), subtitles = { findSubtitles(t, f.name) },
                chapters = { kotlinx.coroutines.withContext(Dispatchers.IO) { FileByteSource(f).use { MediaProbe.probe(it) } }.chapters.map { PlaybackHooks.Mark(it.title, it.startMs, it.endMs) } })
        }
        if (slot == 0 && pinned[t.key] == null) status("Finding the best version…")
        val list = sourcesFor(t)
        if (list.isEmpty()) throw IllegalStateException(engine.peek(t)?.problem() ?: "No sources found for this.")
        val src = list.getOrNull(slot) ?: throw PlaybackHooks.NoMore("No more sources to try.")
        bg.launch { loadSkips(t) }
        status(if (src.instant) "Starting ${src.release.resolutionLabel.ifEmpty { "it" }}…" else "Getting it ready…")
        val link = engine.link(src, t) { status(it) }
        playedSource[entry.key + "#" + slot] = src
        if (t.title.isSeries) library.rememberRelease(t.title.id, src, Picker.sharpest(engine.peek(t)?.usable.orEmpty(), PickRules(language = settings.language, maxHeight = settings.maxHeight)))
        // Starting comes first: subtitles and chapters are fetched once the picture is on its way.
        return PlaybackHooks.Resolved(
            Channel(name = src.label(), url = link.url, group = t.title.name, logo = t.title.poster, userAgent = link.headers["User-Agent"],
                referrer = link.headers["Referer"], origin = link.headers["Origin"]),
            resumeAt(t), subtitles = { findSubtitles(t, src.title) },
            chapters = {
                val http = HttpByteSource(TorBox.defaultClient, link.url, link.headers)
                withTimeoutOrNull(20_000) { kotlinx.coroutines.runInterruptible(Dispatchers.IO) { MediaProbe.probe(http) } }?.chapters.orEmpty()
                    .map { PlaybackHooks.Mark(it.title, it.startMs, it.endMs) }
            },
        )
    }

    private fun resumeAt(t: Target): Long {
        val prev = library.progress(t.title.id, t.season, t.ep)
        return if (prev != null && !prev.finished && prev.positionMs > 30_000) prev.positionMs - 3_000 else 0L
    }

    private suspend fun findSubtitles(t: Target, release: String): List<PlaybackHooks.Subtitle> {
        if (!settings.subtitles || Shelf.isLoose(t.title.id)) return emptyList()
        val l = withTimeoutOrNull(12_000) { runCatching { subtitles.find(t.title.type, t.title.id, t.season, t.ep, settings.subtitleLangs, release) }.getOrNull() }.orEmpty()
        val r = Release.parse(release)
        return l.map { PlaybackHooks.Subtitle(it.url, it.lang, it.label, if (Subtitles.match(r, release, it.release) >= 6) "Made for this version" else "") }
    }

    override suspend fun subtitleText(s: PlaybackHooks.Subtitle) = subtitles.load(Subtitle(s.url, s.lang, s.label))

    override fun failed(entry: PlayEntry, ch: Channel) {
        val t = targets[entry.key] ?: return
        val src = playedSource[entry.key + "#" + slotOf(ch.url)] ?: return
        engine.forgetLink(src, t)
    }

    override fun prepare(entry: PlayEntry) {
        val t = targets[entry.key] ?: return
        bg.launch { runCatching { engine.prepare(t) }; loadSkips(t) }
    }

    private val skipsLoaded = ConcurrentHashMap.newKeySet<String>()

    private suspend fun loadSkips(t: Target) {
        if (Shelf.isLoose(t.title.id) || !skipsLoaded.add(t.key)) return
        val s = runCatching { skips.get(t.title.id, t.season, t.ep, t.detail.tmdbId, if (t.title.isSeries) t.detail.tvdbId else null) }.getOrNull() 
        if (s == null) { skipsLoaded.remove(t.key); return }
        val had = segments[t.key]
        // The databases' times were checked by people: they win over chapter names.
        segments[t.key] = if (had == null) s else Segments(s.intro.ifEmpty { had.intro }, s.recap.ifEmpty { had.recap }, s.credits.ifEmpty { had.credits }, s.preview.ifEmpty { had.preview })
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
    override val autoLighter: Boolean get() = settings.autoLighter

    /** Chapters named "Opening", "Credits"… fill in where the skip databases know nothing about this episode. */
    override fun chapters(entry: PlayEntry, marks: List<PlaybackHooks.Mark>, durMs: Long) {
        val t = targets[entry.key] ?: return
        val found = Segments.fromChapters(marks.map { Chapter(it.title, it.startMs, it.endMs) }, durMs)
        if (found.isEmpty) return
        val have = segments[t.key] ?: Segments()
        segments[t.key] = Segments(have.intro.ifEmpty { found.intro }, have.recap.ifEmpty { found.recap }, have.credits.ifEmpty { found.credits }, have.preview.ifEmpty { found.preview })
    }

    override fun segments(entry: PlayEntry, durMs: Long): List<PlaybackHooks.Skip> {
        val s = segments[targets[entry.key]?.key ?: return emptyList()] ?: return emptyList()
        fun f(n: String, l: List<LongRange>) = l.map { PlaybackHooks.Skip(n, it.first, if (it.last < 0) durMs else it.last) }
        return f("Recap", s.recap) + f("Intro", s.intro) + f("Credits", s.credits) + f("Preview", s.preview)
    }

    override suspend fun forTv(entry: PlayEntry, tried: Set<Int>): Int? {
        val t = targets[entry.key] ?: return null
        // One picked by hand, or already downloaded, is what was asked for.
        if (tried.isEmpty() && (pinned[t.key] != null || downloads?.localFile(t.key) != null)) return null
        val list = runCatching { kotlinx.coroutines.withContext(Dispatchers.IO) { sourcesFor(t) } }.getOrNull()?.take(entry.variants.size) ?: return null
        val pick = if (tried.isEmpty()) Picker.forTv(list, settings.language) else Picker.plainerForTv(list, tried.mapNotNull { list.getOrNull(it)?.key }.toSet(), settings.language)
        return pick?.let { p -> list.indexOfFirst { it.key == p.key } }?.takeIf { it > 0 || tried.isNotEmpty() }
    }

    override fun lighter(entry: PlayEntry, ch: Channel): Int? {
        val t = targets[entry.key] ?: return null
        val slot = slotOf(ch.url)
        val list = pinned[t.key] ?: engine.peek(t)?.usable ?: return null
        val now = list.getOrNull(slot) ?: return null
        val pick = Picker.lighter(now, list, settings.language) ?: return null
        return list.indexOfFirst { it.key == pick.key }.takeIf { it in entry.variants.indices }
    }

    override fun measured(mbps: Double) {
        // Rises quickly, falls slowly: one bad evening on the train shouldn't cap the sofa at 720p.
        val old = settings.measuredMbps
        settings.measuredMbps = if (old <= 0f) mbps.toFloat() else if (mbps > old) (old * 0.4f + mbps.toFloat() * 0.6f) else (old * 0.85f + mbps.toFloat() * 0.15f)
    }

    override val language: String get() = settings.language
    override fun tracks(entry: PlayEntry) = targets[entry.key]?.let { settings.tracks(it.title.id) }
    override fun rememberTracks(entry: PlayEntry, t: PlaybackHooks.Tracks) { targets[entry.key]?.let { settings.saveTracks(it.title.id, t) } }

    override fun about(entry: PlayEntry): PlaybackHooks.About? {
        val t = targets[entry.key] ?: return null
        val e = t.episode
        return if (e != null) PlaybackHooks.About(e.name, "${t.title.name} · ${e.code}", e.overview, e.thumbnail ?: t.title.background, "Season ${e.season}")
        else PlaybackHooks.About(t.title.name, listOfNotNull(t.title.year, t.detail.runtimeMin?.let { "$it min" }, t.title.rating?.let { "★ $it" }).joinToString("  ·  "), t.title.description, t.title.background)
    }

    override fun subtitle(entry: PlayEntry): String? = targets[entry.key]?.episode?.let { "${it.code} · ${it.name}" }

    private fun known(entry: PlayEntry, ch: Channel): Source? {
        val t = targets[entry.key] ?: return null; val slot = slotOf(ch.url)
        return playedSource[entry.key + "#" + slot] ?: (pinned[t.key] ?: engine.peek(t)?.usable)?.getOrNull(slot)
    }
    /** The file on the phone, which takes the first place when there is one. */
    private fun kept(entry: PlayEntry, ch: Channel) = targets[entry.key]?.takeIf { slotOf(ch.url) == 0 && downloads?.localFile(it.key) != null }?.let { downloads?.find(it.key) }

    override fun versionLabel(entry: PlayEntry, ch: Channel): String? = kept(entry, ch)?.let { "Downloaded  ·  ${it.label}" } ?: known(entry, ch)?.let { "${it.label()}  ·  ${it.availability()}" }
    override fun versionDetail(entry: PlayEntry, ch: Channel): String? = if (kept(entry, ch) != null) null else known(entry, ch)?.title?.lineSequence()?.firstOrNull { it.isNotBlank() }?.trim()
    override fun tvNote(entry: PlayEntry, ch: Channel): String? = if (kept(entry, ch) != null) null else known(entry, ch)?.let { Picker.tvNote(it) }
}
