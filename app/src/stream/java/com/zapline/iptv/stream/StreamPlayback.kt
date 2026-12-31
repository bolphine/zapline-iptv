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
    private val offline: () -> Boolean = { false },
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
        pinned[t.key] = order; engine.giveChance(chosen, t)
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
        fileFor(t, slot)?.let { f ->
            bg.launch { loadSkips(t) }
            return PlaybackHooks.Resolved(Channel(name = "Downloaded · " + (downloads?.find(t.key)?.label ?: ""), url = android.net.Uri.fromFile(f).toString(),
                group = t.title.name, logo = t.title.poster), resumeAt(t), subtitles = { findSubtitles(t, f.name) },
                chapters = { kotlinx.coroutines.withContext(Dispatchers.IO) { FileByteSource(f).use { MediaProbe.probe(it) } }.chapters.map { PlaybackHooks.Mark(it.title, it.startMs, it.endMs) } })
        }
        if (offline()) throw PlaybackHooks.NoMore(if (downloads?.localFile(t.key) != null) "The downloaded file didn't play." else "You're offline, and this isn't on your phone.")
        if (slot == 0 && pinned[t.key] == null) status("Finding the best version…")
        val list = sourcesFor(t)
        if (list.isEmpty()) throw IllegalStateException(engine.peek(t)?.problem() ?: "No sources found for this.")
        val src = list.getOrNull(slot) ?: throw PlaybackHooks.NoMore("No more sources to try.")
        bg.launch { loadSkips(t) }
        status(if (src.instant) "Starting ${src.release.resolutionLabel.ifEmpty { "it" }}…" else "Getting it ready…")
        val link = engine.link(src, t) { status(it) }
        playedSource[entry.key + "#" + slot] = src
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

    /** The file on the phone, when that's what this place in the list plays: the first, unless another version was picked by hand. */
    private fun fileFor(t: Target, slot: Int): java.io.File? = if (slot == 0 && (pinned[t.key] == null || offline())) downloads?.localFile(t.key) else null

    private fun resumeAt(t: Target): Long {
        val prev = library.progress(t.title.id, t.season, t.ep)
        return if (prev != null && !prev.finished && prev.positionMs > 30_000) prev.positionMs - 3_000 else 0L
    }

    private suspend fun findSubtitles(t: Target, release: String): List<PlaybackHooks.Subtitle> {
        val saved = downloads?.takeIf { it.localFile(t.key) != null }?.extras?.subtitles(t.key).orEmpty().map { PlaybackHooks.Subtitle(it.url, it.lang, it.label, "On your phone") }
        if (offline()) return saved
        if (!settings.subtitles || Shelf.isLoose(t.title.id)) return saved
        val l = withTimeoutOrNull(12_000) { runCatching { subtitles.find(t.title.type, t.title.id, t.season, t.ep, settings.subtitleLangs, release) }.getOrNull() }.orEmpty()
        if (l.isEmpty()) return saved
        val r = Release.parse(release)
        return l.map { PlaybackHooks.Subtitle(it.url, it.lang, it.label, if (Subtitles.match(r, release, it.release) >= 6) "Made for this version" else "") }
    }

    override suspend fun subtitleText(s: PlaybackHooks.Subtitle) = Subtitle(s.url, s.lang, s.label).let { if (s.url.startsWith("file:")) KeptExtras.text(it) else subtitles.load(it) }

    override fun failed(entry: PlayEntry, ch: Channel) {
        val t = targets[entry.key] ?: return
        val src = playedSource[entry.key + "#" + slotOf(ch.url)] ?: return
        engine.forgetLink(src, t)
    }

    override fun prepare(entry: PlayEntry) {
        val t = targets[entry.key] ?: return
        bg.launch { if (!offline() && downloads?.localFile(t.key) == null) runCatching { engine.prepare(t) }; loadSkips(t) }
    }

    private val skipsLoaded = ConcurrentHashMap.newKeySet<String>()

    private suspend fun loadSkips(t: Target) {
        if (Shelf.isLoose(t.title.id) || !skipsLoaded.add(t.key)) return
        downloads?.extras?.skips(t.key)?.let { segments.putIfAbsent(t.key, it) }
        if (offline()) { skipsLoaded.remove(t.key); return }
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
        val src = playedSource[entry.key + "#" + slotOf(ch.url)]
        if (isClip(t, slotOf(ch.url), src, durMs)) return
        library.record(t.title, t.season, t.ep, t.episode?.name, posMs, durMs)
        // It's really being watched: the next episode comes from the same release.
        if (src != null && t.title.isSeries && posMs > 60_000 && releaseKept.put(t.title.id, src.key) != src.key)
            library.rememberRelease(t.title.id, src, Picker.sharpest(engine.peek(t)?.usable.orEmpty(), PickRules(language = settings.language, maxHeight = settings.maxHeight)))
    }
    private val releaseKept = ConcurrentHashMap<String, String>()

    /** Lengths that were turned down as too short to be the film, and those that turned out to be right. */
    private val turnedDown = ConcurrentHashMap<String, List<Long>>(); private val right = ConcurrentHashMap<String, Long>()
    private fun near(a: Long, b: Long) = kotlin.math.abs(a - b) <= maxOf(a, b) * 3 / 100

    private fun isClip(t: Target, slot: Int, src: Source?, durMs: Long): Boolean = when {
        Shelf.isLoose(t.title.id) || right[t.key]?.let { near(it, durMs) } == true -> false
        // Your own file plays whatever its running time is said to be, unless it's plainly an error clip.
        durMs > 60_000 && fileFor(t, slot) != null -> false
        else -> Clip.isOne(durMs, t.detail.runtimeMin, t.season == 0, src?.fileBytes ?: 0)
    }
    override fun notReal(entry: PlayEntry, ch: Channel, durMs: Long): String? {
        val t = targets[entry.key] ?: return null; val src = playedSource[entry.key + "#" + slotOf(ch.url)]
        if (!isClip(t, slotOf(ch.url), src, durMs)) return null
        // Another one (or the same again) with the very same length: then it's the running time in the listing that's wrong.
        if (durMs >= 120_000) { val had = turnedDown[t.key].orEmpty(); if (had.any { near(it, durMs) }) { right[t.key] = durMs; return null }; turnedDown[t.key] = had + durMs }
        src?.let { engine.markBad(it, t) }
        return Clip.say(durMs)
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
        if (offline() || tried.isEmpty() && (pinned[t.key] != null || downloads?.localFile(t.key) != null)) return null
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
    private fun kept(entry: PlayEntry, ch: Channel) = targets[entry.key]?.takeIf { fileFor(it, slotOf(ch.url)) != null }?.let { downloads?.find(it.key) }

    override fun versionLabel(entry: PlayEntry, ch: Channel): String? = kept(entry, ch)?.let { "Downloaded  ·  ${it.label}" } ?: known(entry, ch)?.let { "${it.label()}  ·  ${it.availability()}" }
    override fun versionDetail(entry: PlayEntry, ch: Channel): String? = if (kept(entry, ch) != null) null else known(entry, ch)?.title?.lineSequence()?.firstOrNull { it.isNotBlank() }?.trim()
    override fun tvNote(entry: PlayEntry, ch: Channel): String? = if (kept(entry, ch) != null) null else known(entry, ch)?.let { Picker.tvNote(it) }
}
