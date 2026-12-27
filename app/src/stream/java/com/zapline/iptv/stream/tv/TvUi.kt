package com.zapline.iptv.stream.tv

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.zapline.iptv.stream.Episode
import com.zapline.iptv.stream.FOR_YOU
import com.zapline.iptv.stream.Source
import com.zapline.iptv.stream.StreamViewModel
import com.zapline.iptv.stream.Title
import com.zapline.iptv.stream.TitleState
import com.zapline.iptv.stream.UpNext
import com.zapline.iptv.stream.noneOf
import com.zapline.iptv.ui.Palette
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What the TV screens can ask the activity to do. */
interface TvNav {
    fun play(list: List<com.zapline.iptv.player.PlayEntry>, index: Int)
    fun playRow(items: List<Title>, index: Int)
    fun voiceSearch()
    fun openUrl(url: String)
}

private enum class TvTab(val label: String, val icon: ImageVector) {
    HOME("Home", Icons.Default.Home), SEARCH("Search", Icons.Default.Search), LIBRARY("Library", Icons.Default.VideoLibrary), SETTINGS("Settings", Icons.Default.Settings)
}

/** State the activity sets from outside (voice results, search intents). */
class TvState {
    var tab by mutableStateOf(0)
    /** Bumped to move focus to the search field after voice input. */
    var searchTick by mutableIntStateOf(0)
}

// ================================================================== building blocks

/** Moves the remote's focus here as soon as the item is on screen (lists compose their items a moment later). */
suspend fun FocusRequester.focusSoon(): Boolean {
    repeat(40) {
        try { requestFocus(); return true } catch (_: IllegalStateException) {}
        delay(50)
    }
    return false
}

/** A focusable, clickable surface that grows and gets a bright outline when the remote lands on it. */
@Composable
fun TvFocusable(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    shape: RoundedCornerShape = RoundedCornerShape(12.dp),
    scale: Float = 1.08f,
    onFocus: (() -> Unit)? = null,
    focusRequester: FocusRequester? = null,
    content: @Composable (focused: Boolean) -> Unit,
) {
    val src = remember { MutableInteractionSource() }
    val focused by src.collectIsFocusedAsState()
    LaunchedEffect(focused) { if (focused) onFocus?.invoke() }
    Box(
        modifier
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .graphicsLayer { val s = if (focused) scale else 1f; scaleX = s; scaleY = s }
            .clip(shape)
            .border(if (focused) 3.dp else 0.dp, if (focused) Color.White else Color.Transparent, shape)
            .clickable(interactionSource = src, indication = null, onClick = onClick)
            // Always reachable with the D-pad, even if the TV reports touch input (clickable alone isn't focusable then).
            .focusable(interactionSource = src),
    ) { content(focused) }
}

@Composable
private fun TvButton(text: String, icon: ImageVector? = null, primary: Boolean = false, focusRequester: FocusRequester? = null, onClick: () -> Unit) {
    TvFocusable(onClick, shape = RoundedCornerShape(26.dp), scale = 1.05f, focusRequester = focusRequester) { f ->
        Row(Modifier.background(when { f -> Color.White; primary -> Palette.Tally; else -> Color(0x33FFFFFF) }).padding(horizontal = 22.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            icon?.let { Icon(it, null, Modifier.size(22.dp), tint = if (f) Color.Black else if (primary) Palette.OnTally else Color.White) }
            Text(text, Modifier.padding(start = if (icon != null) 8.dp else 0.dp), color = if (f) Color.Black else if (primary) Palette.OnTally else Color.White,
                style = MaterialTheme.typography.titleSmall, maxLines = 1)
        }
    }
}

@Composable
private fun TvChip(text: String, on: Boolean, onClick: () -> Unit) {
    TvFocusable(onClick, shape = RoundedCornerShape(20.dp), scale = 1.05f) { f ->
        Text(text, Modifier.background(when { f -> Color.White; on -> Palette.TallyDim; else -> Color(0x22FFFFFF) }).padding(horizontal = 16.dp, vertical = 8.dp),
            color = when { f -> Color.Black; on -> Palette.TallyText; else -> Color.White }, style = MaterialTheme.typography.labelLarge, maxLines = 1)
    }
}

@Composable
private fun TvPoster(t: Title, width: Dp = 116.dp, fr: FocusRequester? = null, onFocus: () -> Unit = {}, onClick: () -> Unit) {
    Column(Modifier.width(width)) {
        TvFocusable(onClick, Modifier.fillMaxWidth().aspectRatio(2f / 3f), onFocus = onFocus, focusRequester = fr) {
            Box(Modifier.fillMaxSize().background(Palette.Dusk)) {
                Text(t.name, Modifier.align(Alignment.Center).padding(8.dp), style = MaterialTheme.typography.labelMedium, color = Palette.Muted, textAlign = TextAlign.Center)
                AsyncImage(t.poster, t.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            }
        }
    }
}

// ================================================================== root

@Composable
fun TvRoot(vm: StreamViewModel, nav: TvNav, state: TvState) {
    val hasSources by vm.hasSources.collectAsState()
    var skipped by rememberSaveable { mutableStateOf(false) }
    val title by vm.title.collectAsState()
    Box(Modifier.fillMaxSize().background(Palette.Ink)) {
        if (!hasSources && !skipped) { TvSetup(vm) { skipped = true }; return@Box }
        Row(Modifier.fillMaxSize()) {
            TvRail(state.tab) { state.tab = it }
            Box(Modifier.weight(1f).fillMaxHeight()) {
                when (TvTab.entries[state.tab]) {
                    TvTab.HOME -> TvHome(vm, nav)
                    TvTab.SEARCH -> TvSearch(vm, nav, state)
                    TvTab.LIBRARY -> TvLibrary(vm)
                    TvTab.SETTINGS -> TvSettings(vm)
                }
            }
        }
        title?.let { st ->
            BackHandler { vm.title.value = null }
            TvTitle(vm, st, nav)
        }
    }
}

@Composable
private fun TvRail(tab: Int, onTab: (Int) -> Unit) {
    Column(Modifier.width(76.dp).fillMaxHeight().background(Color(0xFF110F19)).padding(vertical = 28.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Z", color = Palette.Tally, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(18.dp))
        TvTab.entries.forEachIndexed { i, t ->
            TvFocusable({ onTab(i) }, shape = RoundedCornerShape(14.dp), scale = 1.05f, onFocus = { onTab(i) }) { f ->
                Column(Modifier.background(if (f) Color.White else if (i == tab) Palette.TallyDim else Color.Transparent).padding(horizontal = 8.dp, vertical = 8.dp).width(52.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(t.icon, t.label, tint = if (f) Color.Black else if (i == tab) Palette.Tally else Palette.Muted)
                    Text(t.label, style = MaterialTheme.typography.labelSmall, color = if (f) Color.Black else Palette.Muted, maxLines = 1)
                }
            }
        }
    }
}

// ================================================================== home

@Composable
private fun TvHome(vm: StreamViewModel, nav: TvNav) {
    val h by vm.home.collectAsState()
    val seasons by vm.seasonsNow.collectAsState()
    var focused by remember { mutableStateOf<Title?>(null) }
    // The big picture follows the highlighted title, after a short pause so flicking along a row doesn't load every backdrop.
    var shown by remember { mutableStateOf<Title?>(null) }
    LaunchedEffect(focused) { delay(300); shown = focused }
    val first = remember { FocusRequester() }
    var focusedOnce by remember { mutableStateOf(false) }
    LaunchedEffect(h.rows.isNotEmpty(), h.upNext.isNotEmpty()) {
        if (!focusedOnce && (h.rows.isNotEmpty() || h.upNext.isNotEmpty())) focusedOnce = first.focusSoon()
    }
    val hero = shown ?: h.rows.firstOrNull { it.title == FOR_YOU }?.items?.firstOrNull() ?: h.rows.firstOrNull()?.items?.firstOrNull()
    Box(Modifier.fillMaxSize()) {
        hero?.background?.let { AsyncImage(it, null, Modifier.fillMaxWidth().aspectRatio(16f / 9f).align(Alignment.TopEnd), contentScale = ContentScale.Crop) }
        Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to Palette.Ink, 0.3f to Palette.Ink.copy(alpha = 0.92f), 0.55f to Palette.Ink.copy(alpha = 0.4f), 0.8f to Color.Transparent)))
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.3f to Color.Transparent, 0.62f to Palette.Ink)))
        Column(Modifier.fillMaxSize()) {
            Column(Modifier.padding(start = 40.dp, top = 36.dp, end = 360.dp).height(190.dp)) {
                if (hero != null) {
                    Text(hero.name, style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(listOfNotNull(hero.year, hero.rating?.let { "★ $it" }, if (hero.isSeries) "Series" else "Film", hero.genres.take(3).joinToString(" · ").ifEmpty { null }).joinToString("   "),
                        Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall, color = Palette.Muted)
                    hero.description?.let { Text(it, Modifier.padding(top = 10.dp), style = MaterialTheme.typography.bodyMedium, color = Palette.Muted, maxLines = 3, overflow = TextOverflow.Ellipsis) }
                }
            }
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 40.dp)) {
                if (h.upNext.isNotEmpty()) item(key = "upnext") {
                    TvRowHeader("Continue watching")
                    LazyRow(contentPadding = PaddingValues(horizontal = 40.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        itemsIndexed(h.upNext, key = { _, u -> u.title.id }) { i, u ->
                            TvUpNext(u, if (i == 0) first else null, onFocus = { focused = u.title }) { vm.open(u.title.type, u.title.id, u.season, u.episode) }
                        }
                    }
                }
                if (h.loading && h.rows.isEmpty()) item { Box(Modifier.fillMaxWidth().padding(40.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Palette.Tally) } }
                h.error?.let { e -> item { Column(Modifier.padding(40.dp)) { Text(e, color = Palette.Muted); Spacer(Modifier.height(12.dp)); TvButton("Try again") { vm.loadHome() } } } }
                fun rows(l: List<com.zapline.iptv.stream.Row>, from: Int) = itemsIndexed(l, key = { _, r -> r.title }) { i0, row ->
                    val ri = from + i0
                    TvRowHeader(row.title)
                    LazyRow(contentPadding = PaddingValues(horizontal = 40.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        itemsIndexed(row.items, key = { _, t -> t.id }) { i, t ->
                            TvPoster(t, fr = if (ri == 0 && i == 0 && h.upNext.isEmpty()) first else null, onFocus = { focused = t }) { vm.open(t) }
                        }
                        item {
                            // End of a row: play the whole row as a feed.
                            TvFocusable({ nav.playRow(row.items, 0) }, Modifier.width(116.dp).aspectRatio(2f / 3f)) { f ->
                                Column(Modifier.fillMaxSize().background(if (f) Color.White else Palette.Night), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                                    Icon(Icons.Default.SwapVert, null, tint = if (f) Color.Black else Palette.Muted)
                                    Text("Play as feed", Modifier.padding(top = 6.dp), color = if (f) Color.Black else Palette.Muted, style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                    }
                }
                rows(h.rows.take(1), 0)
                // What's in season, by mood.
                if (h.rows.isNotEmpty()) seasons.forEach { s -> itemsIndexed(s.groups, key = { _, g -> s.id + g.name }) { gi, g ->
                    TvRowHeader(if (gi == 0) s.heading(vm.today()) else g.name)
                    LazyRow(contentPadding = PaddingValues(horizontal = 40.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        itemsIndexed(if (gi == 0) s.today(vm.today()) else g.picks, key = { _, p -> p.key }) { _, p -> TvPoster(p.title, fr = null, onFocus = { focused = p.title }) { vm.openPick(p) } }
                    }
                } }
                rows(h.rows.drop(1), 1)
            }
        }
    }
}

@Composable
private fun TvRowHeader(t: String) = Text(t, Modifier.padding(start = 40.dp, top = 18.dp, bottom = 10.dp), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)

@Composable
private fun TvUpNext(u: UpNext, fr: FocusRequester?, onFocus: () -> Unit, onClick: () -> Unit) {
    Column(Modifier.width(240.dp)) {
        TvFocusable(onClick, Modifier.fillMaxWidth().aspectRatio(16f / 9f), focusRequester = fr, onFocus = onFocus) {
            Box(Modifier.fillMaxSize().background(Palette.Dusk)) {
                AsyncImage(if (u.season != null) "https://episodes.metahub.space/${u.title.id}/${u.season}/${u.episode}/w780.jpg" else u.title.background ?: u.title.poster,
                    null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                if (u.fraction > 0f) Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(4.dp).background(Color(0x55FFFFFF))) {
                    Box(Modifier.fillMaxWidth(u.fraction).fillMaxHeight().background(Palette.Tally))
                }
            }
        }
        Text(u.title.name, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(if (u.isNextEpisode) "Next: S%02dE%02d".format(u.season, u.episode) else if (u.season != null) "S%02dE%02d".format(u.season, u.episode) else "Resume",
            style = MaterialTheme.typography.bodySmall, color = if (u.isNextEpisode) Palette.TallyText else Palette.Muted)
    }
}

// ================================================================== title page

@Composable
private fun TvTitle(vm: StreamViewModel, st: TitleState, nav: TvNav) {
    var showSources by remember { mutableStateOf(false) }
    val d = st.detail
    val play = remember { FocusRequester() }
    Box(Modifier.fillMaxSize().background(Palette.Ink)) {
        if (d == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (st.error != null) Column(horizontalAlignment = Alignment.CenterHorizontally) { Text(st.error, color = Palette.Muted); Spacer(Modifier.height(12.dp)); TvButton("Back") { vm.title.value = null } }
                else CircularProgressIndicator(color = Palette.Tally)
            }
            return@Box
        }
        val t = d.title
        LaunchedEffect(t.id) { play.focusSoon() }
        AsyncImage(t.background ?: t.poster, null, Modifier.fillMaxWidth().aspectRatio(16f / 9f).align(Alignment.TopEnd), contentScale = ContentScale.Crop)
        Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to Palette.Ink, 0.35f to Palette.Ink.copy(alpha = 0.92f), 0.6f to Palette.Ink.copy(alpha = 0.4f), 0.85f to Color.Transparent)))
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.45f to Color.Transparent, 0.75f to Palette.Ink)))
        var inList by remember(t.id) { mutableStateOf(vm.library.inWatchlist(t.id)) }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 48.dp)) {
            item {
                Column(Modifier.padding(start = 56.dp, top = 48.dp).width(560.dp)) {
                    if (t.logo != null) AsyncImage(t.logo, t.name, Modifier.height(90.dp).fillMaxWidth(0.8f), contentScale = ContentScale.Fit, alignment = Alignment.CenterStart)
                    else Text(t.name, style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold)
                    Text(listOfNotNull(t.year, t.rating?.let { "★ $it" }, d.runtimeMin?.let { "$it min" }, t.genres.take(3).joinToString(" · ").ifEmpty { null }).joinToString("   "),
                        Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleSmall, color = Palette.Muted)
                    t.description?.let { Text(it, Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodyMedium, color = Palette.Muted, maxLines = 4, overflow = TextOverflow.Ellipsis) }
                    val best = st.sources?.best
                    Text(when {
                        st.sourcesLoading -> "Finding the best version…"
                        st.sourcesError != null -> st.sourcesError
                        best != null -> best.label() + if (st.ready) "  ·  ready" else "  ·  " + best.availability().lowercase()
                        else -> ""
                    }, Modifier.padding(top = 14.dp), style = MaterialTheme.typography.bodyMedium, color = if (st.sourcesError != null) Palette.Alert else Palette.TallyText, maxLines = 2)
                    val prog = vm.library.progress(t.id, st.episode?.season, st.episode?.episode)
                    val resume = prog != null && !prog.finished && prog.positionMs > 60_000
                    Row(Modifier.padding(top = 18.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        TvButton((if (resume) "Resume" else "Play") + (st.episode?.let { " ${it.code}" } ?: ""), Icons.Default.PlayArrow, primary = true, focusRequester = play) {
                            if (st.episode != null || !t.isSeries) nav.play(vm.queueFor(d, st.episode), 0)
                        }
                        TvButton("Sources", Icons.Default.Tune) { showSources = true }
                        TvButton(if (inList) "In watchlist" else "Watchlist", if (inList) Icons.Default.Check else Icons.Default.Add) { inList = vm.toggleWatchlist(t) }
                        d.trailerYoutube?.let { yt -> TvButton("Trailer", Icons.Outlined.Movie) { nav.openUrl("https://www.youtube.com/watch?v=$yt") } }
                    }
                }
            }
            if (t.isSeries) {
                item {
                    LazyRow(Modifier.padding(top = 28.dp), contentPadding = PaddingValues(horizontal = 56.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(d.seasons) { s -> TvChip(if (s == 0) "Specials" else "Season $s", st.season == s) { vm.pickSeason(s) } }
                    }
                }
                item {
                    val eps = d.episodes.filter { it.season == st.season }
                    LazyRow(Modifier.padding(top = 16.dp), contentPadding = PaddingValues(horizontal = 56.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        items(eps, key = { it.code }) { e -> TvEpisode(vm, d.title.id, e, e == st.episode) { vm.pickEpisode(e); nav.play(vm.queueFor(d, e), 0) } }
                    }
                }
            }
            if (st.moreLike.isNotEmpty()) item {
                Text("More like this", Modifier.padding(start = 56.dp, top = 26.dp, bottom = 10.dp), style = MaterialTheme.typography.titleMedium)
                LazyRow(contentPadding = PaddingValues(horizontal = 56.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    items(st.moreLike, key = { it.id }) { m -> TvPoster(m) { vm.open(m) } }
                }
            }
        }
        val scope = rememberCoroutineScope()
        if (showSources) TvSources(vm, st, nav) { showSources = false; scope.launch { play.focusSoon() } }
    }
}

@Composable
private fun TvEpisode(vm: StreamViewModel, id: String, e: Episode, selected: Boolean, onClick: () -> Unit) {
    val prog = vm.library.progress(id, e.season, e.episode)
    Column(Modifier.width(250.dp)) {
        TvFocusable(onClick, Modifier.fillMaxWidth().aspectRatio(16f / 9f)) {
            Box(Modifier.fillMaxSize().background(Palette.Dusk).border(if (selected) 2.dp else 0.dp, if (selected) Palette.Tally else Color.Transparent, RoundedCornerShape(12.dp))) {
                AsyncImage(e.thumbnail, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                if (prog != null) Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(4.dp).background(Color(0x55FFFFFF))) {
                    Box(Modifier.fillMaxWidth(if (prog.finished) 1f else prog.fraction).fillMaxHeight().background(Palette.Tally))
                }
            }
        }
        Text("${e.episode}. ${e.name}", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        e.overview?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Palette.Muted, maxLines = 2, overflow = TextOverflow.Ellipsis) }
    }
}

/** All sources, best first; choosing one plays it (the rest stay as fallbacks). */
@Composable
private fun TvSources(vm: StreamViewModel, st: TitleState, nav: TvNav, onClose: () -> Unit) {
    val d = st.detail ?: return
    BackHandler(onBack = onClose)
    val first = remember { FocusRequester() }
    var filter by remember { mutableStateOf("All") }
    Box(Modifier.fillMaxSize().background(Color(0xCC000000)), contentAlignment = Alignment.CenterEnd) {
        Column(Modifier.width(560.dp).fillMaxHeight().background(Palette.Night).padding(28.dp)) {
            Text("Sources" + (st.episode?.let { " · ${it.code}" } ?: ""), style = MaterialTheme.typography.headlineSmall)
            Row(Modifier.padding(vertical = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                listOf("All", "Instant", "4K", "1080p").forEach { f -> TvChip(f, filter == f) { filter = f } }
            }
            val list = st.sources?.ranked?.filter { it.reason == null }?.map { it.source }?.filter { s ->
                when (filter) { "Instant" -> s.instant; "4K" -> s.release.height >= 2000; "1080p" -> s.release.height in 1000..1999; else -> true }
            }.orEmpty()
            LaunchedEffect(list.isNotEmpty()) { if (list.isNotEmpty()) first.focusSoon() }
            if (st.sourcesLoading) CircularProgressIndicator(color = Palette.Tally)
            else if (list.isEmpty()) Text(st.sourcesError ?: noneOf(filter, st.sources?.ranked?.filter { it.reason != null }.orEmpty()), color = Palette.Muted)
            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                itemsIndexed(list, key = { _, s -> s.key }) { i, s ->
                    TvFocusable({ onClose(); nav.play(vm.queueFor(d, st.episode, start = s), 0) }, Modifier.fillMaxWidth(), scale = 1.02f,
                        focusRequester = if (i == 0) first else null) { f ->
                        Column(Modifier.fillMaxWidth().background(if (f) Color.White else Palette.Dusk).padding(14.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (s.instant) Icon(Icons.Default.Bolt, null, Modifier.size(18.dp), tint = if (f) Color.Black else Palette.Tally)
                                Text(s.label().ifEmpty { "Unknown quality" }, Modifier.weight(1f).padding(start = 4.dp), color = if (f) Color.Black else Color.White, style = MaterialTheme.typography.titleSmall)
                                if (i == 0 && filter == "All") Text("Best pick", color = if (f) Color.Black else Palette.Tally, style = MaterialTheme.typography.labelSmall)
                            }
                            Text(listOfNotNull(s.availability(), s.release.codec, s.origin.takeIf { s.own?.linked != false }).joinToString(" · "), color = if (f) Color.DarkGray else Palette.Muted, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
    }
}

// ================================================================== search

@Composable
private fun TvSearch(vm: StreamViewModel, nav: TvNav, state: TvState) {
    val q by vm.searchQuery.collectAsState()
    val st by vm.search.collectAsState()
    val field = remember { FocusRequester() }
    val results = remember { FocusRequester() }
    LaunchedEffect(state.searchTick, st.results?.size) { if (state.searchTick > 0 && !st.results.isNullOrEmpty()) results.focusSoon() }
    Column(Modifier.fillMaxSize().padding(start = 40.dp, top = 32.dp, end = 40.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TvFocusable(nav::voiceSearch, shape = CircleShape, scale = 1.1f) { f ->
                Box(Modifier.size(56.dp).background(if (f) Color.White else Palette.Tally), contentAlignment = Alignment.Center) {
                    Icon(Icons.Default.Mic, "Search by voice", tint = if (f) Color.Black else Palette.OnTally, modifier = Modifier.size(28.dp))
                }
            }
            Spacer(Modifier.width(16.dp))
            val src = remember { MutableInteractionSource() }
            val focused by src.collectIsFocusedAsState()
            Box(Modifier.weight(1f).height(56.dp).clip(RoundedCornerShape(28.dp)).background(Palette.Dusk)
                .border(if (focused) 3.dp else 0.dp, Color.White, RoundedCornerShape(28.dp)).padding(horizontal = 22.dp), contentAlignment = Alignment.CenterStart) {
                if (q.isEmpty()) Text("Search films and series, or press the mic", color = Palette.Faint, style = MaterialTheme.typography.titleMedium)
                BasicTextField(q, { vm.search(it) }, singleLine = true, interactionSource = src,
                    textStyle = MaterialTheme.typography.titleMedium.copy(color = Color.White), cursorBrush = SolidColor(Palette.Tally),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { vm.search(q, submit = true); state.searchTick++ }),
                    modifier = Modifier.fillMaxWidth().focusRequester(field))
            }
        }
        Spacer(Modifier.height(20.dp))
        val list = st.results ?: if (st.showSuggestions) st.suggestions else null
        when {
            q.isBlank() -> Text("Say a title into the remote's microphone, or type with the on-screen keyboard.", color = Palette.Muted, style = MaterialTheme.typography.titleSmall)
            list != null && list.isNotEmpty() -> LazyVerticalGrid(GridCells.Adaptive(116.dp), Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp), contentPadding = PaddingValues(bottom = 40.dp, top = 6.dp)) {
                items(list.size, key = { list[it].id }) { i ->
                    val t = list[i]
                    Column {
                        TvPoster(t, fr = if (i == 0) results else null) { vm.hideSuggestions(); vm.open(t) }
                        Text(t.name, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(listOfNotNull(t.year, if (t.isSeries) "Series" else "Film").joinToString(" · "), style = MaterialTheme.typography.labelSmall, color = Palette.Faint)
                    }
                }
            }
            st.loading || (!st.done && !st.failed) -> CircularProgressIndicator(color = Palette.Tally)
            st.failed -> Column { Text("Couldn't search right now.", color = Palette.Muted); Spacer(Modifier.height(10.dp)); TvButton("Try again") { vm.search(q, submit = true) } }
            else -> Text("Nothing found for \"$q\"", color = Palette.Muted, style = MaterialTheme.typography.titleSmall)
        }
    }
}

// ================================================================== library & settings

@Composable
private fun TvLibrary(vm: StreamViewModel) {
    var which by rememberSaveable { mutableIntStateOf(0) }
    val h by vm.home.collectAsState()
    @Suppress("UNUSED_EXPRESSION") h
    Column(Modifier.fillMaxSize().padding(start = 40.dp, top = 32.dp, end = 40.dp)) {
        Text("Library", style = MaterialTheme.typography.headlineMedium)
        Row(Modifier.padding(vertical = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TvChip("Watchlist", which == 0) { which = 0 }
            TvChip("History", which == 1) { which = 1 }
        }
        val items = if (which == 0) vm.library.watchlist() else vm.library.history().map { it.title }.distinctBy { it.id }
        if (items.isEmpty()) Text(if (which == 0) "Nothing saved yet. Add titles with Watchlist on their page." else "Nothing watched yet.", color = Palette.Muted)
        else LazyVerticalGrid(GridCells.Adaptive(116.dp), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(20.dp),
            contentPadding = PaddingValues(bottom = 40.dp)) {
            items(items, key = { it.id }) { t -> TvPoster(t) { vm.open(t) } }
        }
    }
}

/** First run: set up from a phone (QR), or type with the remote. */
@Composable
private fun TvSetup(vm: StreamViewModel, onSkip: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(56.dp)) {
        Text("Zapline Stream", style = MaterialTheme.typography.displaySmall, color = Palette.Tally, fontWeight = FontWeight.Bold)
        Text("Set up with your phone: scan the code, paste your addon link (MediaFusion, Torrentio, Comet…), and press Send.",
            Modifier.padding(top = 8.dp, bottom = 24.dp), style = MaterialTheme.typography.titleMedium, color = Palette.Muted)
        PhoneSetupPanel(vm)
        Spacer(Modifier.weight(1f))
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) { TvButton("Look around first") { onSkip() } }
    }
}

@Composable
private fun PhoneSetupPanel(vm: StreamViewModel) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var url by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    val acc by vm.account.collectAsState()
    val err by vm.accountError.collectAsState()
    DisposableEffect(Unit) {
        val ps = PhoneSetup(ctx, { vm.settings.torboxKey to vm.settings.addons.joinToString("\n") }) { key, addons ->
            scope.launch {
                if (key.isNotBlank()) vm.saveKey(key)
                val problem = if (addons.isNotBlank()) vm.saveAddons(addons) else null
                message = problem ?: "Received from your phone."
            }
        }
        url = ps.start()
        onDispose { ps.stop() }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        val u = url
        if (u != null) {
            val img = remember(u) { PhoneSetup.qr(u) }
            Box(Modifier.size(220.dp).clip(RoundedCornerShape(16.dp)).background(Color.White).padding(10.dp)) {
                androidx.compose.foundation.Image(img, "QR code for $u", Modifier.fillMaxSize())
            }
        }
        Column(Modifier.padding(start = 28.dp)) {
            Text(if (u != null) "Or open this on your phone (same Wi-Fi):" else "Couldn't start the phone setup page: is the TV on your home network?",
                style = MaterialTheme.typography.titleSmall, color = Palette.Muted)
            u?.let { Text(it, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.headlineSmall, color = Color.White) }
            acc?.let { Text("TorBox: $it", Modifier.padding(top = 18.dp), style = MaterialTheme.typography.titleSmall, color = Palette.TallyText) }
            err?.let { Text(it, Modifier.padding(top = 18.dp), style = MaterialTheme.typography.titleSmall, color = Palette.Alert) }
            val hasSources by vm.hasSources.collectAsState()
            Text(if (hasSources) "Sources: ${vm.settings.addons.size} addon link(s) set" else "Sources: none yet", Modifier.padding(top = 6.dp),
                style = MaterialTheme.typography.titleSmall, color = if (hasSources) Palette.TallyText else Palette.Muted)
            message?.let { Text(it, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodyMedium, color = Palette.Muted) }
        }
    }
}

@Composable
private fun TvSettings(vm: StreamViewModel) {
    val s = vm.settings
    var tick by remember { mutableIntStateOf(0) }
    @Suppress("UNUSED_EXPRESSION") tick
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 40.dp, top = 32.dp, end = 40.dp, bottom = 40.dp)) {
        Text("Settings", style = MaterialTheme.typography.headlineMedium)
        TvSection("TorBox and sources")
        PhoneSetupPanel(vm)
        TvSection("Highest resolution")
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { listOf(2160 to "4K", 1080 to "1080p", 720 to "720p").forEach { (v, l) -> TvChip(l, s.maxHeight == v) { s.maxHeight = v; tick++ } } }
        TvSection("Your connection")
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { listOf(25 to "Slow", 50 to "Good", 80 to "Fast", 0 to "No limit").forEach { (v, l) -> TvChip(l, s.maxMbps == v) { s.maxMbps = v; tick++ } } }
        TvSection("Spoken language")
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { listOf("en" to "English", "es" to "Spanish", "fr" to "French", "de" to "German", "it" to "Italian").forEach { (v, l) -> TvChip(l, s.language == v) { s.language = v; tick++ } } }
        TvSection("Watching")
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TvChip(if (s.seasonal) "Seasonal rows: on" else "Seasonal rows: off", s.seasonal) { s.seasonal = !s.seasonal; vm.loadSeasons(); tick++ }
            TvChip(if (s.autoSkip) "Skip intros automatically: on" else "Skip intros automatically: off", s.autoSkip) { s.autoSkip = !s.autoSkip; tick++ }
            TvChip(if (s.subtitles) "Subtitles: on" else "Subtitles: off", s.subtitles) { s.subtitles = !s.subtitles; tick++ }
            TvChip(if (s.allowUncached) "Sources that need downloading: allowed" else "Instant sources only", !s.allowUncached) { s.allowUncached = !s.allowUncached; tick++ }
        }
        TvSection("Playback on this TV")
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TvChip(if (TvTuning.passthrough(vm)) "Dolby/DTS to TV or soundbar: on" else "Dolby/DTS to TV or soundbar: off", TvTuning.passthrough(vm)) { TvTuning.setPassthrough(vm, !TvTuning.passthrough(vm)); tick++ }
            TvChip(if (TvTuning.frameRate(vm)) "Match frame rate: on" else "Match frame rate: off", TvTuning.frameRate(vm)) { TvTuning.setFrameRate(vm, !TvTuning.frameRate(vm)); tick++ }
            TvChip(if (TvTuning.tunneling(vm)) "Tunnelled video: on" else "Tunnelled video: off", TvTuning.tunneling(vm)) { TvTuning.setTunneling(vm, !TvTuning.tunneling(vm)); tick++ }
        }
        Text("Tunnelled video is smoothest for 4K on TV boxes. Turn it off if the picture stutters or audio sync adjustments don't apply.",
            Modifier.padding(top = 10.dp), style = MaterialTheme.typography.bodySmall, color = Palette.Faint)
        Text("This TV: ${vm.device.summary}", Modifier.padding(top = 18.dp), style = MaterialTheme.typography.bodySmall, color = Palette.Faint)
    }
}

@Composable
private fun TvSection(t: String) = Text(t, Modifier.padding(top = 26.dp, bottom = 12.dp), style = MaterialTheme.typography.titleMedium, color = Palette.Muted)

/** Playback switches for TVs, stored with the app's settings. */
object TvTuning {
    fun passthrough(vm: StreamViewModel) = vm.settings.store.getBoolean("tvPassthrough", true)
    fun setPassthrough(vm: StreamViewModel, on: Boolean) = vm.settings.store.edit().putBoolean("tvPassthrough", on).apply()
    fun frameRate(vm: StreamViewModel) = vm.settings.store.getBoolean("tvFrameRate", true)
    fun setFrameRate(vm: StreamViewModel, on: Boolean) = vm.settings.store.edit().putBoolean("tvFrameRate", on).apply()
    fun tunneling(vm: StreamViewModel) = vm.settings.store.getBoolean("tvTunneling", true)
    fun setTunneling(vm: StreamViewModel, on: Boolean) = vm.settings.store.edit().putBoolean("tvTunneling", on).apply()
}
