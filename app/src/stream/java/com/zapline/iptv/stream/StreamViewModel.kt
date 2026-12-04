package com.zapline.iptv.stream

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.util.Calendar

data class Row(val title: String, val items: List<Title>, val wide: Boolean = false)

data class HomeState(val upNext: List<UpNext> = emptyList(), val rows: List<Row> = emptyList(), val loading: Boolean = true, val error: String? = null)

/** The title page: details, the chosen season/episode, and its sources. */
data class TitleState(
    val type: String,
    val id: String,
    val detail: TitleDetail? = null,
    val error: String? = null,
    val season: Int? = null,
    /** Episode the Play button plays (series). */
    val episode: Episode? = null,
    val sources: SourceList? = null,
    val sourcesLoading: Boolean = false,
    val sourcesError: String? = null,
    /** The top pick's link is ready, so Play starts at once. */
    val ready: Boolean = false,
)

class StreamViewModel(app: Application) : AndroidViewModel(app) {
    val settings = StreamSettings(app)
    val device = Device.detect(app)
    val library = Library(settings.store)
    val cinemeta = Cinemeta()
    private var addonCache: Pair<List<String>, List<StremioAddon>>? = null
    // Tests point these at a local fake TorBox.
    val torbox = TorBox({ settings.torboxKey }, api = System.getProperty("zapline.torbox.api") ?: "https://api.torbox.app/v1/api")
    val engine = StreamEngine(torbox, ::addons, { settings.rules(device) }, library)
    val hasSources = MutableStateFlow(settings.addons.isNotEmpty())
    val downloads = Downloads(app, settings)
    val playback = StreamPlayback(engine, library, settings, downloads = downloads).also { it.install() }
    /** Message from the last download request ("Downloading to your phone…"). */
    val downloadNote = MutableStateFlow<String?>(null)

    val home = MutableStateFlow(HomeState())
    val title = MutableStateFlow<TitleState?>(null)
    val searchQuery = MutableStateFlow("")
    val searchResults = MutableStateFlow<List<Title>?>(null)
    val searching = MutableStateFlow(false)
    val account = MutableStateFlow<String?>(null)
    val accountError = MutableStateFlow<String?>(null)
    val hasKey = MutableStateFlow(settings.torboxKey.isNotBlank())

    private var titleJob: Job? = null
    private var searchJob: Job? = null

    init {
        loadHome()
        if (hasKey.value) checkAccount()
    }

    private fun addons(): List<StremioAddon> {
        val urls = settings.addons
        addonCache?.takeIf { it.first == urls }?.let { return it.second }
        val list = urls.map { StremioAddon(it) }
        addonCache = urls to list
        viewModelScope.launch { list.forEach { runCatching { it.load() } } }
        return list
    }

    // ------------------------------------------------------------------------------------------ account

    fun saveKey(k: String) { settings.torboxKey = k; hasKey.value = k.isNotBlank(); checkAccount() }

    fun checkAccount() = viewModelScope.launch {
        accountError.value = null
        try {
            val a = torbox.account()
            account.value = "${a.email} · ${a.planName}" + (a.expires?.let { " · until ${it.take(10)}" } ?: "")
            if (a.plan == 0) accountError.value = "Streaming needs a paid TorBox plan."
        } catch (e: Exception) { account.value = null; accountError.value = e.message ?: "Couldn't reach TorBox." }
    }

    /** Checks and saves addon links; returns a problem to show, or null when all loaded. */
    suspend fun saveAddons(text: String): String? {
        val urls = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val problems = ArrayList<String>()
        val good = urls.filter { u ->
            if (!u.startsWith("http") && !u.startsWith("stremio://")) { problems += "Not a link: ${u.take(40)}"; return@filter false }
            runCatching { StremioAddon(u).load() }.fold({ true }, { e -> problems += "${u.substringAfter("://").substringBefore('/')}: ${e.message ?: "didn't answer"}"; false })
        }
        settings.addons = good
        addonCache = null
        hasSources.value = good.isNotEmpty()
        title.value?.let { if (it.sourcesError != null) loadSources(refresh = true) }
        return problems.takeIf { it.isNotEmpty() }?.joinToString("\n")
    }

    /** Names of the added addons, loaded from their manifests. */
    suspend fun addonNames(): List<String> = addons().map { a -> runCatching { a.load().name }.getOrDefault(a.name) }

    // ------------------------------------------------------------------------------------------ home

    fun loadHome() = viewModelScope.launch {
        home.value = home.value.copy(loading = true, error = null)
        val year = Calendar.getInstance().get(Calendar.YEAR).toString()
        val genres = library.favouriteGenres(2)
        val specs = buildList {
            add(Triple("Popular films", "movie", "top" to null))
            add(Triple("Popular series", "series", "top" to null))
            add(Triple("New films this year", "movie", "year" to year))
            add(Triple("New series this year", "series", "year" to year))
            genres.forEach { g -> add(Triple("Because you watch ${g.lowercase()}", "movie", "top" to g)); add(Triple("$g series", "series", "top" to g)) }
            add(Triple("Best rated films", "movie", "imdbRating" to null))
            add(Triple("Best rated series", "series", "imdbRating" to null))
        }
        val rows = specs.map { (name, type, lg) ->
            async { runCatching { Row(name, cinemeta.catalog(type, lg.first, lg.second).take(30)) }.getOrNull() }
        }.awaitAll().filterNotNull().filter { it.items.isNotEmpty() }
        val watch = library.watchlist()
        val all = (if (watch.isNotEmpty()) listOf(Row("Your watchlist", watch)) else emptyList()) + rows
        home.value = HomeState(upNext(), all, loading = false, error = if (rows.isEmpty()) "Couldn't load the catalogue. Check your connection." else null)
    }

    /** Carry-on row, working out the next episode for finished shows. */
    suspend fun upNext(): List<UpNext> {
        val finishedSeries = library.history().filter { it.finished && it.title.isSeries }.distinctBy { it.title.id }.take(15)
        val details = finishedSeries.map { w -> viewModelScope.async { w.title.id to runCatching { cinemeta.detail("series", w.title.id) }.getOrNull() } }.awaitAll().toMap()
        return library.continueWatching { w ->
            val d = details[w.title.id] ?: return@continueWatching null
            val cur = d.episodes.firstOrNull { it.season == w.season && it.episode == w.episode } ?: return@continueWatching null
            d.next(cur)
        }
    }

    fun refreshUpNext() = viewModelScope.launch { home.value = home.value.copy(upNext = upNext(), rows = home.value.rows.let { rows ->
        val watch = library.watchlist()
        val rest = rows.filter { it.title != "Your watchlist" }
        (if (watch.isNotEmpty()) listOf(Row("Your watchlist", watch)) else emptyList()) + rest
    }) }

    // ------------------------------------------------------------------------------------------ search

    fun search(q: String) {
        searchQuery.value = q
        searchJob?.cancel()
        if (q.isBlank()) { searchResults.value = null; searching.value = false; return }
        searchJob = viewModelScope.launch {
            delay(350)
            searching.value = true
            searchResults.value = runCatching { cinemeta.search(q.trim()) }.getOrDefault(emptyList())
            searching.value = false
        }
    }

    // ------------------------------------------------------------------------------------------ title page

    fun open(t: Title) = open(t.type, t.id, null, null)

    fun open(type: String, id: String, season: Int?, episode: Int?) {
        titleJob?.cancel()
        title.value = TitleState(type, id)
        titleJob = viewModelScope.launch {
            val d = try { cinemeta.detail(type, id) } catch (e: Exception) { title.value = TitleState(type, id, error = e.message ?: "Couldn't load this title."); return@launch }
            val ep = if (d.title.isSeries) {
                d.episodes.firstOrNull { it.season == season && it.episode == episode } ?: suggestedEpisode(d)
            } else null
            title.value = TitleState(type, id, d, season = ep?.season ?: d.seasons.firstOrNull(), episode = ep)
            if (d.title.isSeries && ep == null) return@launch
            loadSources()
        }
    }

    /** The episode to carry on with: the one in progress, the one after the last finished, or the first. */
    private fun suggestedEpisode(d: TitleDetail): Episode? {
        val hist = library.history().filter { it.title.id == d.title.id && it.season != null }
        val last = hist.firstOrNull()
        val aired = d.episodes.filter { it.season > 0 && (it.released == 0L || it.released < System.currentTimeMillis()) }
        if (last != null) {
            val cur = d.episodes.firstOrNull { it.season == last.season && it.episode == last.episode }
            if (cur != null) return if (last.finished) d.next(cur)?.takeIf { it in aired } ?: cur else cur
        }
        return aired.firstOrNull() ?: d.episodes.firstOrNull()
    }

    fun pickSeason(s: Int) { title.value = title.value?.copy(season = s) }

    fun pickEpisode(e: Episode) {
        val st = title.value ?: return
        title.value = st.copy(episode = e, season = e.season, sources = null, ready = false, sourcesError = null)
        loadSources()
    }

    fun loadSources(refresh: Boolean = false) {
        val st = title.value ?: return
        val d = st.detail ?: return
        if (settings.torboxKey.isBlank()) { title.value = st.copy(sourcesError = "Add your TorBox API key in Settings to watch."); return }
        if (settings.addons.isEmpty()) { title.value = st.copy(sourcesError = NoSourcesConfigured().message); return }
        val target = Target(d, st.episode)
        title.value = st.copy(sourcesLoading = true, sourcesError = null, ready = false)
        viewModelScope.launch {
            try {
                val list = engine.sources(target, refresh)
                if (title.value?.let { it.id == st.id && it.episode == st.episode } != true) return@launch
                title.value = title.value?.copy(sources = list, sourcesLoading = false,
                    sourcesError = if (list.usable.isEmpty()) (list.notes.firstOrNull() ?: "No sources found. Try again later, or check Settings (quality limits, language).") else null)
                if (settings.prepareAhead && list.usable.isNotEmpty()) {
                    val ok = engine.prepare(target) != null
                    if (title.value?.let { it.id == st.id && it.episode == st.episode } == true) title.value = title.value?.copy(ready = ok)
                }
            } catch (e: Exception) {
                title.value = title.value?.copy(sourcesLoading = false, sourcesError = e.message ?: "Couldn't search.")
            }
        }
    }

    /** Downloads the film or chosen episode in its best source (instant ones only: no point waiting twice). */
    fun download() {
        val st = title.value ?: return
        val d = st.detail ?: return
        val t = Target(d, st.episode)
        viewModelScope.launch {
            downloadNote.value = "Getting the link…"
            try {
                val list = engine.sources(t)
                val src = list.usable.firstOrNull { it.instant } ?: list.best
                    ?: throw IllegalStateException("No sources to download.")
                val link = engine.link(src, t) { downloadNote.value = it }
                downloads.start(t, link, src)
                downloadNote.value = "Downloading ${Source.sizeLabel(link.sizeBytes) ?: ""} to your phone. You can watch it offline from Library."
            } catch (e: Exception) { downloadNote.value = e.message ?: "Couldn't start the download." }
        }
    }

    fun toggleWatchlist(t: Title): Boolean = library.toggleWatchlist(t).also { refreshUpNext() }

    // ------------------------------------------------------------------------------------------ building the player queue

    /** Queue for Play: the film, or this episode and the ones after it (for up-next and swiping). */
    fun queueFor(d: TitleDetail, ep: Episode?, start: Source? = null): List<com.zapline.iptv.player.PlayEntry> {
        val t = Target(d, ep)
        val known = engine.peek(t)
        val first = if (start != null && known != null) playback.entryStartingWith(t, known, start) else playback.entry(t, known)
        if (ep == null) return listOf(first)
        val after = d.episodes.filter { it.season > 0 && (it.season > ep.season || (it.season == ep.season && it.episode > ep.episode)) }
            .filter { it.released == 0L || it.released < System.currentTimeMillis() + 6 * 3600_000L }
            .sortedWith(compareBy({ it.season }, { it.episode })).take(40)
        return listOf(first) + after.map { playback.entry(Target(d, it)) }
    }

    /** Films in a row as a swipeable queue (vertical feed): each one's sources are found when it comes up. */
    suspend fun rowQueue(items: List<Title>, startAt: Int): Pair<List<com.zapline.iptv.player.PlayEntry>, Int> {
        val slice = items.drop((startAt - 5).coerceAtLeast(0)).take(25)
        val details = slice.map { t -> viewModelScope.async { runCatching { cinemeta.detail(t.type, t.id) }.getOrNull() } }.awaitAll()
        val entries = slice.zip(details).mapNotNull { (t, d) ->
            if (d == null) return@mapNotNull null
            val ep = if (t.isSeries) suggestedEpisode(d) ?: return@mapNotNull null else null
            playback.entry(Target(d, ep), engine.peek(Target(d, ep)))
        }
        val idx = entries.indexOfFirst { it.key.contains(items[startAt].id) }.coerceAtLeast(0)
        return entries to idx
    }
}
