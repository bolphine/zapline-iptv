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

data class SearchState(
    val query: String = "",
    val suggestions: List<Title> = emptyList(),
    val showSuggestions: Boolean = false,
    val results: List<Title>? = null,
    val loading: Boolean = false,
    /** Every source answered for this query (so an empty result really means none). */
    val done: Boolean = false,
    val failed: Boolean = false,
)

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
    /** "More like this", worked out from this title and your taste. */
    val moreLike: List<Title> = emptyList(),
    /** The top pick's link is ready, so Play starts at once. */
    val ready: Boolean = false,
)

/** A genre or list being browsed as a grid that keeps loading. */
data class BrowseState(val type: String, val genre: String?, val list: String = "top", val items: List<Title> = emptyList(), val loading: Boolean = true, val end: Boolean = false, val failed: Boolean = false)

/** An episode that hasn't aired yet, from a series you follow. */
data class Upcoming(val title: Title, val episode: Episode)

const val FOR_YOU = "Recommended for you"

class StreamViewModel(app: Application) : AndroidViewModel(app) {
    val settings = StreamSettings(app)
    val device = Device.detect(app)
    val library = Library(settings.store)
    /** The film library on the phone, and whether there's a connection. */
    val downloads = Downloads.of(app)
    val net = Net.of(app)
    /** No network use: chosen, or because there's none. */
    fun isOffline() = settings.offlineMode || net.down.value
    val cinemeta = Cinemeta(store = java.io.File(app.filesDir, "titles"), offline = ::isOffline, always = { downloads.items.value.map { it.title.id }.toSet() })
    private var addonCache: Pair<List<String>, List<StremioAddon>>? = null
    // Tests point these at a local fake TorBox.
    val torbox = TorBox({ settings.torboxKey }, api = System.getProperty("zapline.torbox.api") ?: "https://api.torbox.app/v1/api")
    /** The user's own TorBox downloads, and which title each belongs to. */
    val shelf = Shelf(torbox, settings.store) { settings.torboxKey.isNotBlank() }
    val engine = StreamEngine(torbox, ::addons, { settings.rules(device) }, library, hasKey = { settings.torboxKey.isNotBlank() }, shelf = shelf)
    /** An addon link opened from the browser ("Install" on its page), waiting to be saved. */
    val incomingAddon = MutableStateFlow<String?>(null)
    val hasSources = MutableStateFlow(settings.addons.isNotEmpty() || settings.torboxKey.isNotBlank())
    val recommender = Recommender(cinemeta, library)
    val playback = StreamPlayback(engine, library, settings, downloads = downloads, offline = ::isOffline).also { it.install() }
    /** Opened from a download's notification. */
    val showDownloads = MutableStateFlow(false)
    /** Message from the last download request ("Downloading to your phone…"). */
    val downloadNote = MutableStateFlow<String?>(null)

    val home = MutableStateFlow(HomeState())
    val title = MutableStateFlow<TitleState?>(null)
    val searchQuery = MutableStateFlow("")
    val search = MutableStateFlow(SearchState())
    private val suggest = Suggest()
    val account = MutableStateFlow<String?>(null)
    val accountError = MutableStateFlow<String?>(null)
    val hasKey = MutableStateFlow(settings.torboxKey.isNotBlank())

    private var titleJob: Job? = null
    private var searchJob: Job? = null
    private var suggestJob: Job? = null

    // ------------------------------------------------------------------------------------------ without a connection

    /** The screen with only what's on the phone: not shown, asked for, shown because there's no connection, or there's one again. */
    enum class Offline { NO, CHOSEN, NO_CONNECTION, BACK }
    val offline = MutableStateFlow(if (settings.offlineMode) Offline.CHOSEN else if (net.down.value) Offline.NO_CONNECTION else Offline.NO)
    /** "Open everything anyway", until the connection changes. */
    private var anyway = false

    private fun connectionChanged(down: Boolean) {
        if (down) { if (offline.value == Offline.BACK || offline.value == Offline.NO && !anyway) offline.value = Offline.NO_CONNECTION; return }
        anyway = false
        // Not pulled away from under a finger: it says there's a connection again, and goes the next time the app is opened.
        if (offline.value == Offline.NO_CONNECTION) offline.value = Offline.BACK
        if (!settings.offlineMode) { if (home.value.rows.none { it.title != "Your watchlist" } && !home.value.loading) { loadHome(); if (hasKey.value) checkAccount() }; downloads.kick(); fillIn() }
    }
    fun setOfflineMode(on: Boolean) { settings.offlineMode = on; offline.value = if (on) Offline.CHOSEN else if (net.down.value) Offline.NO_CONNECTION else Offline.NO; if (on) { title.value = null; browse.value = null; season.value = null } else { connectionChanged(net.down.value) } }
    fun leaveOffline() { if (settings.offlineMode) { setOfflineMode(false); return }; anyway = net.down.value; offline.value = Offline.NO; if (home.value.rows.isEmpty() && !home.value.loading) loadHome() }
    fun cameBack() { downloads.settle(); net.check(); if (offline.value == Offline.BACK) offline.value = Offline.NO; if (!isOffline()) { downloads.kick(); fillIn() } }

    /** A download's link ran out: the same file again if it's still there, else the best there is now. */
    private suspend fun renew(k: Kept, clip: Boolean): Triple<Playable, Source, Boolean> {
        val d = Kept.detail(k.title.id, listOf(k), detail(k.title.type, k.title.id))!!
        val t = Target(d, if (k.season == null) null else d.episodes.first { it.season == k.season && it.episode == k.episode })
        val l = engine.sources(t, refresh = !clip).usable
        if (clip) l.firstOrNull { it.key == k.source }?.let { engine.markBad(it, t) }
        val same = if (clip) null else l.firstOrNull { it.key == k.source } ?: l.firstOrNull { k.release.isNotEmpty() && it.title == k.release }
        val src = same ?: l.firstOrNull { it.instant && !engine.isBad(it, t) } ?: throw TorBoxException("No sources for it right now.")
        engine.forgetLink(src, t)
        return Triple(engine.link(src, t), src, same != null)
    }

    private var filling: Job? = null
    /** Keeps what each download needs to be watched without a connection: details, pictures, subtitles and skip times. */
    fun fillIn() { if (filling?.isActive == true) return
        filling = downloads.bg.launch { downloads.items.value.filter { !downloads.extras.complete(it.key) && it.failed == null }.forEach { k -> if (!isOffline()) runCatching { keepExtras(k) } } } }

    private suspend fun keepExtras(k: Kept) {
        val d = detail(k.title.type, k.title.id); val x = downloads.extras; val ep = d.episodes.firstOrNull { it.season == k.season && it.episode == k.episode }
        val pictures = listOfNotNull(d.title.poster, k.title.poster, d.title.background, d.title.logo, ep?.thumbnail, keptPicture(k)).distinct()
        x.uses(k.key, pictures); pictures.forEach { u -> runCatching { x.savePicture(TorBox.defaultClient, u) } }
        if (!Shelf.isLoose(k.title.id)) {
            val found = Subtitles().let { s -> s.find(k.title.type, k.title.id, k.season, k.episode, settings.subtitleLangs, k.release).groupBy { it.lang }.values.flatMap { l -> l.mapNotNull { one -> runCatching { one to s.load(one) }.getOrNull()?.takeIf { it.second.cues.isNotEmpty() } }.take(2) } }
            x.saveSubtitles(k.key, found)
            x.saveSkips(k.key, SkipTimes().get(k.title.id, k.season, k.episode, d.tmdbId, if (k.title.isSeries) d.tvdbId else null))
        }
        x.setComplete(k.key)
    }

    /** Plays a download, with the show's next ones after it. */
    fun playKept(k: Kept, fromStart: Boolean = false, play: (List<com.zapline.iptv.player.PlayEntry>) -> Unit) = viewModelScope.launch {
        if (fromStart) library.rewind(k.title.id, k.season, k.episode)
        val all = downloads.ready(); val d = Kept.detail(k.title.id, all + k, if (Shelf.isLoose(k.title.id)) null else cinemeta.saved(k.title.id)) ?: return@launch
        play((listOf(k) + Kept.after(k, all)).map { x -> playback.entry(Target(d, if (x.season == null) null else d.episodes.first { it.season == x.season && it.episode == x.episode })) })
    }
    fun progressOf(k: Kept) = library.progress(k.title.id, k.season, k.episode)

    // Below what it uses: these have to exist first.
    init {
        downloads.renew = ::renew
        if (isOffline()) home.value = HomeState(loading = false, error = "No connection.") else { loadHome(); if (hasKey.value) checkAccount() }
        viewModelScope.launch { net.down.collect { connectionChanged(it) } }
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

    fun saveKey(k: String) {
        settings.torboxKey = k; hasKey.value = k.isNotBlank()
        engine.forgetAll(); shelf.forget(); own.value = ShelfState()
        if (k.isBlank()) { account.value = null; accountError.value = null } else checkAccount()
        // Sources already listed may have become playable (or not).
        title.value?.let { if (it.detail != null) loadSources(refresh = true) }
    }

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
        engine.forgetAll()
        hasSources.value = good.isNotEmpty() || hasKey.value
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
        loadRecommendations()
    }

    /** Personal rows: "Recommended for you" and "Because you watched…", slotted in after the watchlist. */
    fun loadRecommendations() = viewModelScope.launch {
        val forYou = runCatching { recommender.forYou(30) }.getOrDefault(emptyList())
        val because = runCatching { recommender.becauseYouWatched(2) }.getOrDefault(emptyList())
        val personal = buildList {
            if (forYou.isNotEmpty() && !recommender.profile().empty) add(Row(FOR_YOU, forYou))
            because.forEach { (seed, l) -> add(Row("Because you watched ${seed.name}", l)) }
        }
        if (personal.isEmpty()) return@launch
        val rows = home.value.rows.filter { it.title != FOR_YOU && !it.title.startsWith("Because you watched ") }
        val at = if (rows.firstOrNull()?.title == "Your watchlist") 1 else 0
        home.value = home.value.copy(rows = rows.take(at) + personal + rows.drop(at))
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

    fun refreshUpNext() = viewModelScope.launch { loadSeasons(); home.value = home.value.copy(upNext = upNext(), rows = home.value.rows.let { rows ->
        val watch = library.watchlist()
        val rest = rows.filter { it.title != "Your watchlist" }
        (if (watch.isNotEmpty()) listOf(Row("Your watchlist", watch)) else emptyList()) + rest
    }) }

    // ------------------------------------------------------------------------------------------ seasons

    /** Every season's lists, and those going on now. */
    val allSeasons = MutableStateFlow<List<Season>>(emptyList())
    val seasonsNow = MutableStateFlow<List<Season>>(emptyList())
    /** The one whose page is open. */
    val season = MutableStateFlow<Season?>(null)
    /** This year's new films for a season, by its id. */
    val fresh = MutableStateFlow<Map<String, List<Title>>>(emptyMap())

    // Tests choose the day.
    fun today(): java.time.LocalDate = System.getProperty("zapline.today")?.let { java.time.LocalDate.parse(it) } ?: java.time.LocalDate.now()

    fun loadSeasons() = viewModelScope.launch {
        if (allSeasons.value.isEmpty()) allSeasons.value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            runCatching { Seasons.parse(StreamViewModel::class.java.getResourceAsStream("/seasons.txt")!!.use { it.readBytes().toString(Charsets.UTF_8) }) }.getOrDefault(emptyList()) }
        seasonsNow.value = if (settings.seasonal) Seasons.current(allSeasons.value, today()) else emptyList()
    }

    // Down here, since it needs everything above to exist already.
    init { loadSeasons() }

    fun openSeason(s: Season) { season.value = s }
    fun openPick(p: Pick) = open(p.title.type, p.title.id, p.season, p.episode)

    /** Any one of them you haven't watched lately. */
    fun surprise(s: Season) {
        val lately = library.history().filter { it.finished && System.currentTimeMillis() - it.updated < 60 * 86_400_000L }.map { it.title.id }.toSet()
        val l = s.picks.filter { !it.title.isSeries || it.season != null }; (l.filter { it.title.id !in lately && it.season != 0 }.ifEmpty { l }).randomOrNull()?.let { openPick(it) }
    }

    fun loadFresh(s: Season) { if (s.id !in fresh.value) viewModelScope.launch {
        val l = Seasons.fresh(s, today().let { if (s.id == "christmas" && it.monthValue < 9) it.year - 1 else it.year }, { g, q -> cinemeta.catalog("movie", "top", g, search = q) }, { suggest.titles(it) }, { cinemeta.detail(it.type, it.id); true })
        if (l.size >= 3) fresh.value = fresh.value + (s.id to l)
    } }

    // ------------------------------------------------------------------------------------------ browsing by genre

    val browse = MutableStateFlow<BrowseState?>(null)
    private var browseJob: Job? = null

    fun openBrowse(type: String, genre: String?, list: String = "top") {
        browseJob?.cancel()
        browse.value = BrowseState(type, genre, list)
        moreBrowse(first = true)
    }

    fun moreBrowse(first: Boolean = false) {
        val b = browse.value ?: return
        if (!first && (b.loading || b.end)) return
        browse.value = b.copy(loading = true, failed = false)
        browseJob = viewModelScope.launch {
            val got = runCatching { cinemeta.catalog(b.type, b.list, b.genre, skip = b.items.size) }
            val cur = browse.value ?: return@launch
            val new = got.getOrDefault(emptyList())
            val merged = (cur.items + new).distinctBy { it.id }
            browse.value = cur.copy(items = merged, loading = false, failed = got.isFailure, end = got.isSuccess && merged.size == cur.items.size)
        }
    }

    /** Next episodes of the series you watch or saved, soonest first. */
    val upcoming = MutableStateFlow<List<Upcoming>?>(null)

    fun loadUpcoming() = viewModelScope.launch {
        val now = System.currentTimeMillis()
        val series = (library.history().map { it.title } + library.watchlist()).filter { it.isSeries }.distinctBy { it.id }.take(40)
        upcoming.value = series.map { t -> async { runCatching { cinemeta.detail("series", t.id) }.getOrNull()?.let { d ->
            d.episodes.filter { it.season > 0 && it.released > now }.minByOrNull { it.released }?.let { Upcoming(d.title, it) }
        } } }.awaitAll().filterNotNull().sortedBy { it.episode.released }
    }

    fun removeFromContinue(id: String) { library.forget(id); refreshUpNext() }

    /** Continue watching, straight into the player. */
    fun playUpNext(u: UpNext, play: (List<com.zapline.iptv.player.PlayEntry>) -> Unit) = viewModelScope.launch {
        val d = runCatching { detail(u.title.type, u.title.id) }.getOrNull()
        if (d == null) { open(u.title.type, u.title.id, u.season, u.episode); return@launch }
        val ep = if (u.season != null) d.episodes.firstOrNull { it.season == u.season && it.episode == u.episode } else null
        if (u.season != null && ep == null) { open(u.title.type, u.title.id, u.season, u.episode); return@launch }
        play(queueFor(d, ep))
    }

    // ------------------------------------------------------------------------------------------ search

    /**
     * Typing: suggestions after a short pause (IMDb's search-as-you-type), full results a little later (the
     * catalogue plus those suggestions). "Nothing found" is only said once both have answered for exactly what's
     * typed; if either failed, it says so and offers to retry rather than claiming there's nothing.
     */
    fun search(q: String, submit: Boolean = false) {
        searchQuery.value = q
        searchJob?.cancel(); suggestJob?.cancel()
        val query = q.trim()
        if (query.isEmpty()) { search.value = SearchState(); return }
        if (submit) rememberSearch(query)
        search.value = search.value.copy(query = query, loading = true, failed = false, showSuggestions = !submit,
            results = if (search.value.query == query) search.value.results else search.value.results.takeIf { !it.isNullOrEmpty() })
        if (!submit) suggestJob = viewModelScope.launch {
            delay(150)
            val s = runCatching { suggest.titles(query) }.getOrNull() ?: return@launch
            if (search.value.query == query) search.value = search.value.copy(suggestions = s.take(8))
        }
        searchJob = viewModelScope.launch {
            delay(if (submit) 0 else 450)
            val sug = async { runCatching { suggest.titles(query) } }
            val films = async { runCatching { cinemeta.catalog("movie", search = query) } }
            val series = async { runCatching { cinemeta.catalog("series", search = query) } }
            val rs = listOf(sug.await(), films.await(), series.await())
            if (search.value.query != query) return@launch
            val merged = mergeResults(query, rs[0].getOrDefault(emptyList()), rs[1].getOrDefault(emptyList()), rs[2].getOrDefault(emptyList()))
            val anyFailed = rs.any { it.isFailure }
            search.value = search.value.copy(results = merged, loading = false, failed = merged.isEmpty() && anyFailed, done = !anyFailed || merged.isNotEmpty())
        }
    }

    fun rememberSearch(q: String) { if (q.length > 1) settings.recentSearches = listOf(q) + settings.recentSearches.filter { !it.equals(q, true) } }

    fun hideSuggestions() { search.value = search.value.copy(showSuggestions = false) }

    /** Catalogue results first where they exist (better artwork), IMDb's matches filling gaps; closest names first. */
    private fun mergeResults(q: String, sug: List<Title>, films: List<Title>, series: List<Title>): List<Title> {
        val byId = LinkedHashMap<String, Title>()
        val cat = ArrayList<Title>()
        for (i in 0 until maxOf(films.size, series.size)) { films.getOrNull(i)?.let(cat::add); series.getOrNull(i)?.let(cat::add) }
        val catIds = cat.associateBy { it.id }
        sug.forEach { s -> byId[s.id] = catIds[s.id] ?: s }       // IMDb's order is popularity-aware: keep it first
        cat.forEach { byId.putIfAbsent(it.id, it) }
        val qn = q.lowercase().replace(Regex("[^a-z0-9 ]"), "")
        return byId.values.withIndex().sortedWith(compareBy({ (_, t) ->
            val n = t.name.lowercase().replace(Regex("[^a-z0-9 ]"), "")
            // Exact name first; otherwise keep IMDb's popularity-aware order, then the catalogue's.
            if (n == qn) 0 else 1
        }, { it.index })).map { it.value }
    }

    // ------------------------------------------------------------------------------------------ title page

    fun open(t: Title) = open(t.type, t.id, null, null)

    fun open(type: String, id: String, season: Int?, episode: Int?) {
        titleJob?.cancel()
        title.value = TitleState(type, id)
        titleJob = viewModelScope.launch {
            val d = try { detail(type, id) } catch (e: Exception) { if (title.value?.id == id) title.value = TitleState(type, id, error = e.message ?: "Couldn't load this title."); return@launch }
            if (title.value?.id != id) return@launch   // closed while it was loading
            val ep = if (d.title.isSeries) {
                d.episodes.firstOrNull { it.season == season && it.episode == episode } ?: suggestedEpisode(d)
            } else null
            title.value = TitleState(type, id, d, season = ep?.season ?: d.seasons.firstOrNull(), episode = ep)
            launch {
                if (Shelf.isLoose(id)) return@launch
                val more = runCatching { recommender.moreLike(d.title, 20) }.getOrDefault(emptyList())
                if (title.value?.id == id) title.value = title.value?.copy(moreLike = more)
            }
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
        if (settings.addons.isEmpty() && !hasKey.value) { title.value = st.copy(sourcesError = NoSourcesConfigured().message); return }
        val target = Target(d, st.episode)
        title.value = st.copy(sourcesLoading = true, sourcesError = null, ready = false)
        viewModelScope.launch {
            try {
                val list = engine.sources(target, refresh)
                if (title.value?.let { it.id == st.id && it.episode == st.episode } != true) return@launch
                title.value = title.value?.copy(sources = list, sourcesLoading = false,
                    sourcesError = if (list.usable.isEmpty()) (list.problem() ?: "No sources found yet. New releases can take a while to appear.") else null)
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
        if (downloads.find(t.key)?.let { !it.done } == true) { downloads.resume(t.key); return }
        viewModelScope.launch {
            downloadNote.value = "Getting the link…"
            try {
                val list = engine.sources(t)
                val src = list.usable.firstOrNull { it.instant } ?: list.best
                    ?: throw IllegalStateException("No sources to download.")
                val link = engine.link(src, t) { downloadNote.value = it }
                downloads.add(t, link, src); fillIn()
                downloadNote.value = null
            } catch (e: Exception) { downloadNote.value = e.message ?: "Couldn't start the download." }
        }
    }

    fun toggleWatchlist(t: Title): Boolean = library.toggleWatchlist(t).also { refreshUpNext() }

    // ------------------------------------------------------------------------------------------ your own TorBox

    data class ShelfState(val items: List<TorBox.Item>? = null, val loading: Boolean = false, val error: String? = null)
    val own = MutableStateFlow(ShelfState())
    /** A download that couldn't be matched to a film or show: the user says what it is, or just plays it. */
    val unknown = MutableStateFlow<TorBox.Item?>(null)
    /** The one being looked up after a tap. */
    val opening = MutableStateFlow<TorBox.Item?>(null)
    private val looseTitles = java.util.concurrent.ConcurrentHashMap<String, Title>()

    fun loadShelf(refresh: Boolean = true) = viewModelScope.launch {
        if (!hasKey.value) return@launch
        own.value = own.value.copy(loading = true, error = null)
        own.value = try { ShelfState(shelf.items(refresh)) } catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e; own.value.copy(loading = false, error = e.message ?: "Couldn't reach TorBox.") }
    }

    /** Uses [i] for the open title. False when its file for this episode has to be picked by hand. */
    fun linkOwn(i: TorBox.Item): Boolean {
        val st = title.value ?: return true; val d = st.detail ?: return true
        shelf.link(d.title.id, i); ownChanged()
        val t = Target(d, st.episode)
        return !i.ready || shelf.links(d.title.id).firstOrNull { it.isFor(i) }?.let { shelf.fileFor(i, it, t) } != null
    }
    fun pinOwn(i: TorBox.Item, file: Int) { val st = title.value ?: return; shelf.pin(st.id, i, st.episode?.season, st.episode?.episode, file); ownChanged() }
    fun unlinkOwn(l: Shelf.Link) { val st = title.value ?: return; shelf.unlink(st.id, l); ownChanged() }
    /** Adds a magnet link for the open title; returns what went wrong, or null. */
    suspend fun addMagnet(text: String): String? {
        val st = title.value ?: return null
        return try { shelf.add(st.id, text); ownChanged(); loadShelf(); null } catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e; e.message ?: "TorBox didn't answer." }
    }
    fun ownChanged() { engine.forgetAll(); loadSources() }

    /** Opens the film or show a download is, set to play from it. */
    fun openOwn(i: TorBox.Item) {
        opening.value = i
        viewModelScope.launch {
            val names = listOf(i.name) + FilePicker.videos(i.files).take(1).map { it.name.substringAfterLast('/') }
            val series = Shelf.looksLikeSeries(i)
            val t = names.firstNotNullOfOrNull { n -> runCatching { suggest.titles(Shelf.nameOf(n)) }.getOrDefault(emptyList()).filter { Shelf.matches(n, it) }.let { l -> l.firstOrNull { it.isSeries == series } } }
            if (opening.value != i) return@launch
            opening.value = null
            if (t == null) unknown.value = i else assign(i, t)
        }
    }
    fun assign(i: TorBox.Item, t: Title) { unknown.value = null; shelf.link(t.id, i); engine.forgetAll(); open(t) }
    suspend fun titlesFor(q: String): List<Title> = if (q.isBlank()) emptyList() else runCatching { suggest.titles(q.trim()) }.getOrDefault(emptyList())

    /** Plays files of a download as they are, from [start] on. */
    fun queueLoose(i: TorBox.Item, start: FilePicker.File): List<com.zapline.iptv.player.PlayEntry> = FilePicker.videos(i.files).sortedWith(FilePicker.natural).dropWhile { it != start }.take(40)
        .map { f -> Shelf.looseTitle(i, f).let { looseTitles[it.id] = it; playback.entry(Target(looseDetail(it), null)) } }
    private fun looseDetail(t: Title) = TitleDetail(t, null, emptyList(), emptyList(), emptyList(), null, null, null)
    private suspend fun detail(type: String, id: String): TitleDetail = if (!Shelf.isLoose(id)) cinemeta.detail(type, id)
        else looseDetail(looseTitles[id] ?: downloads.items.value.firstOrNull { it.title.id == id }?.title ?: library.history().firstOrNull { it.title.id == id }?.title ?: throw IllegalStateException("This isn't in your TorBox any more."))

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
