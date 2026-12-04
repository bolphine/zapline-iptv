package com.zapline.iptv.stream

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsBottomHeight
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.foundation.layout.RowScope
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.launch
import com.zapline.iptv.ui.Accents
import com.zapline.iptv.ui.Haptics
import com.zapline.iptv.ui.Palette
import com.zapline.iptv.ui.PrimaryButton

private enum class Tab(val label: String, val icon: ImageVector) { HOME("Home", Icons.Default.Home), SEARCH("Search", Icons.Default.Search), LIBRARY("Library", Icons.Default.VideoLibrary), SETTINGS("Settings", Icons.Default.Settings) }

@Composable
fun StreamRoot(vm: StreamViewModel, nav: StreamNav) {
    val hasKey by vm.hasKey.collectAsState()
    var skippedSetup by rememberSaveable { mutableStateOf(false) }
    val hasSources by vm.hasSources.collectAsState()
    var skippedSources by rememberSaveable { mutableStateOf(false) }
    if (!hasKey && !skippedSetup) { SetupScreen(vm) { skippedSetup = true }; return }
    if (hasKey && !hasSources && !skippedSources) { SourcesSetup(vm) { skippedSources = true }; return }
    var tab by rememberSaveable { mutableStateOf(Tab.HOME) }
    val title by vm.title.collectAsState()

    Box(Modifier.fillMaxSize().background(Palette.Ink)) {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f)) {
                when (tab) {
                    Tab.HOME -> HomeScreen(vm, nav)
                    Tab.SEARCH -> SearchScreen(vm)
                    Tab.LIBRARY -> LibraryScreen(vm, nav)
                    Tab.SETTINGS -> StreamSettingsScreen(vm)
                }
            }
            BottomBar(tab) { tab = it }
        }
        // The title page slides over everything; back closes it.
        AnimatedContent(title, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "title") { st ->
            if (st != null) {
                BackHandler { vm.title.value = null }
                TitleScreen(vm, st, nav)
            }
        }
    }
}

@Composable
private fun BottomBar(tab: Tab, onTab: (Tab) -> Unit) {
    val view = LocalView.current
    Column(Modifier.fillMaxWidth().background(Palette.Night)) {
        Row(Modifier.fillMaxWidth().height(64.dp), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
            Tab.entries.forEach { t ->
                val on = t == tab
                Column(Modifier.weight(1f).clickable { Haptics.tick(view); onTab(t) }.padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.clip(RoundedCornerShape(14.dp)).background(if (on) Palette.TallyDim else Color.Transparent).padding(horizontal = 18.dp, vertical = 4.dp)) {
                        Icon(t.icon, t.label, tint = if (on) Palette.Tally else Palette.Muted)
                    }
                    Text(t.label, style = MaterialTheme.typography.labelSmall, color = if (on) Palette.TallyText else Palette.Muted)
                }
            }
        }
        Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
    }
}

// ================================================================== home

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HomeScreen(vm: StreamViewModel, nav: StreamNav) {
    val h by vm.home.collectAsState()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        val hero = (h.rows.firstOrNull { it.title == FOR_YOU } ?: h.rows.firstOrNull { it.title == "Popular films" })?.items?.firstOrNull { it.background != null }
        item(key = "hero") {
            if (hero != null) Hero(hero, onOpen = { vm.open(hero) }, onPlay = { vm.open(hero) })
            else Spacer(Modifier.statusBarsPadding().height(24.dp))
        }
        if (h.upNext.isNotEmpty()) item(key = "upnext") {
            RowHeader("Continue watching")
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                items(h.upNext, key = { it.title.id }) { u -> UpNextCard(u) { vm.open(u.title.type, u.title.id, u.season, u.episode) } }
            }
        }
        if (h.loading && h.rows.isEmpty()) item { Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Palette.Tally) } }
        h.error?.let { e -> item { Notice(e, "Try again") { vm.loadHome() } } }
        h.rows.forEach { row ->
            item(key = "row:${row.title}") {
                RowHeader(row.title) {
                    Row(Modifier.clip(RoundedCornerShape(14.dp)).clickable { nav.playRow(row.items, 0) }.padding(horizontal = 10.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.SwapVert, null, Modifier.size(16.dp), tint = Palette.Muted)
                        Text("Feed", Modifier.padding(start = 4.dp), style = MaterialTheme.typography.labelMedium, color = Palette.Muted)
                    }
                }
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    itemsIndexed(row.items, key = { _, t -> t.id }) { i, t ->
                        Poster(t, Modifier.width(118.dp), onLong = { nav.playRow(row.items, i) }) { vm.open(t) }
                    }
                }
            }
        }
    }
}

@Composable
private fun Hero(t: Title, onOpen: () -> Unit, onPlay: () -> Unit) {
    Box(Modifier.fillMaxWidth().aspectRatio(0.95f).clickable(onClick = onOpen)) {
        AsyncImage(t.background, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color(0x6615131F), 0.35f to Color.Transparent, 0.7f to Color(0xB015131F), 1f to Palette.Ink)))
        Column(Modifier.align(Alignment.BottomStart).padding(20.dp)) {
            if (t.logo != null) AsyncImage(t.logo, t.name, Modifier.fillMaxWidth(0.62f).height(84.dp), contentScale = ContentScale.Fit, alignment = Alignment.CenterStart)
            else Text(t.name, style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
            Text(listOfNotNull(t.year, t.rating?.let { "★ $it" }, t.genres.take(2).joinToString(" · ").ifEmpty { null }).joinToString("   "),
                Modifier.padding(top = 10.dp), style = MaterialTheme.typography.labelLarge, color = Palette.Muted)
            Row(Modifier.padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ActionButton("Watch", Icons.Default.PlayArrow, accent = true, onClick = onPlay)
            }
        }
    }
}

@Composable
private fun RowHeader(text: String, trailing: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 22.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        trailing()
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Poster(t: Title, modifier: Modifier = Modifier, onLong: (() -> Unit)? = null, onClick: () -> Unit) {
    Column(modifier.clip(RoundedCornerShape(12.dp)).combinedClickable(onClick = onClick, onLongClick = onLong)) {
        Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(RoundedCornerShape(12.dp)).background(Palette.Dusk)) {
            Text(t.name, Modifier.align(Alignment.Center).padding(10.dp), style = MaterialTheme.typography.labelLarge, color = Palette.Muted, textAlign = TextAlign.Center)
            AsyncImage(t.poster, t.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            t.rating?.let {
                Text("★ $it", Modifier.align(Alignment.TopEnd).padding(6.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xB0000000)).padding(horizontal = 6.dp, vertical = 2.dp),
                    style = MaterialTheme.typography.labelSmall, color = Color.White)
            }
        }
        Text(t.name, Modifier.padding(top = 6.dp, start = 2.dp), style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(listOfNotNull(t.year, if (t.isSeries) "Series" else null).joinToString(" · "), Modifier.padding(start = 2.dp), style = MaterialTheme.typography.labelSmall, color = Palette.Faint, maxLines = 1)
    }
}

@Composable
private fun UpNextCard(u: UpNext, onClick: () -> Unit) {
    Column(Modifier.width(250.dp).clip(RoundedCornerShape(14.dp)).background(Palette.Night).clickable(onClick = onClick)) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Palette.Dusk)) {
            AsyncImage(if (u.season != null) "https://episodes.metahub.space/${u.title.id}/${u.season}/${u.episode}/w780.jpg" else u.title.background ?: u.title.poster,
                null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xAA000000)))))
            Icon(Icons.Default.PlayArrow, null, Modifier.align(Alignment.Center).size(44.dp).clip(CircleShape).background(Color(0x88000000)).padding(8.dp), tint = Color.White)
            if (u.fraction > 0f) Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(4.dp).background(Color(0x55FFFFFF))) {
                Box(Modifier.fillMaxWidth(u.fraction).fillMaxHeight().background(Palette.Tally))
            }
        }
        Column(Modifier.padding(12.dp)) {
            Text(u.title.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(when {
                u.isNextEpisode -> "Next: S%02dE%02d · %s".format(u.season, u.episode, u.episodeName ?: "")
                u.season != null -> "S%02dE%02d · %s left".format(u.season, u.episode, left(u))
                else -> "${left(u)} left"
            }, style = MaterialTheme.typography.bodySmall, color = if (u.isNextEpisode) Palette.TallyText else Palette.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

private fun left(u: UpNext): String {
    if (u.fraction <= 0f) return "?"
    val total = u.resumeMs / u.fraction
    val mins = ((total - u.resumeMs) / 60_000).toInt()
    return if (mins >= 60) "${mins / 60} h ${mins % 60} min" else "$mins min"
}

// ================================================================== search & library

@Composable
private fun SearchScreen(vm: StreamViewModel) {
    val q by vm.searchQuery.collectAsState()
    val st by vm.search.collectAsState()
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Text("Search", Modifier.padding(start = 20.dp, top = 16.dp), style = MaterialTheme.typography.headlineMedium)
        Field(q, { vm.search(it) }, "Films and series", Modifier.padding(16.dp), onSubmit = { vm.search(q, submit = true) })
        Box(Modifier.weight(1f)) {
            val results = st.results
            when {
                q.isBlank() -> Notice("Find any film or series", null)
                results != null && results.isNotEmpty() -> PosterGrid(results) { vm.hideSuggestions(); vm.open(it) }
                st.loading || (!st.done && !st.failed) -> Box(Modifier.fillMaxWidth().padding(40.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Palette.Tally) }
                st.failed -> Notice("Couldn't search right now. Check your connection.", "Try again") { vm.search(q, submit = true) }
                else -> Notice("Nothing found for \"$q\"", null)
            }
            // Suggestions as you type, over the results.
            if (st.showSuggestions && st.suggestions.isNotEmpty() && q.isNotBlank()) {
                Column(Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Palette.Night)
                    .border(1.dp, Palette.LineSoft, RoundedCornerShape(16.dp)).padding(vertical = 6.dp)) {
                    st.suggestions.forEach { t ->
                        Row(Modifier.fillMaxWidth().clickable { vm.hideSuggestions(); vm.open(t) }.padding(horizontal = 12.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.width(34.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(5.dp)).background(Palette.Dusk)) {
                                AsyncImage(t.poster, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                            }
                            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                                Text(t.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(listOfNotNull(t.year, if (t.isSeries) "Series" else "Film", t.cast.take(2).joinToString(", ").ifEmpty { null }).joinToString(" · "),
                                    style = MaterialTheme.typography.bodySmall, color = Palette.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                    Text("Show all results", Modifier.fillMaxWidth().clickable { vm.hideSuggestions() }.padding(horizontal = 12.dp, vertical = 10.dp),
                        style = MaterialTheme.typography.labelLarge, color = Palette.TallyText)
                }
            }
        }
    }
}

@Composable
private fun PosterGrid(items: List<Title>, onClick: (Title) -> Unit) {
    LazyVerticalGrid(GridCells.Adaptive(100.dp), contentPadding = PaddingValues(16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        items(items, key = { it.id }) { t -> Poster(t) { onClick(t) } }
    }
}

@Composable
private fun LibraryScreen(vm: StreamViewModel, nav: StreamNav) {
    var which by rememberSaveable { mutableIntStateOf(0) }
    val h by vm.home.collectAsState()
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Text("Library", Modifier.padding(start = 20.dp, top = 16.dp), style = MaterialTheme.typography.headlineMedium)
        Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Chip("Watchlist", which == 0) { which = 0 }
            Chip("History", which == 1) { which = 1 }
            Chip("Downloads", which == 2) { which = 2 }
        }
        if (which == 2) { DownloadsList(vm, nav); return@Column }
        @Suppress("UNUSED_EXPRESSION") h
        val items = if (which == 0) vm.library.watchlist() else vm.library.history().map { it.title }.distinctBy { it.id }
        if (items.isEmpty()) Notice(if (which == 0) "Your watchlist is empty" else "Nothing watched yet",
            if (which == 0) "Tap + on any film or series to save it here." else null)
        else PosterGrid(items) { vm.open(it) }
    }
}

@Composable
private fun DownloadsList(vm: StreamViewModel, nav: StreamNav) {
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { kotlinx.coroutines.delay(2000); tick++ } }
    @Suppress("UNUSED_EXPRESSION") tick
    val items = vm.downloads.all()
    if (items.isEmpty()) { Notice("No downloads", null); Hint("Open a film or episode and tap Download to watch it offline."); return }
    LazyColumn(contentPadding = PaddingValues(horizontal = 16.dp)) {
        items(items, key = { it.key }) { d ->
            val (state, f) = vm.downloads.state(d)
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(RoundedCornerShape(14.dp)).background(Palette.Night)
                .clickable { vm.open(d.title.type, d.title.id, d.season, d.episode) }.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.width(54.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(8.dp)).background(Palette.Dusk)) { AsyncImage(d.title.poster, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                    Text(d.title.name + (d.code?.let { " · $it" } ?: ""), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(when (state) { Downloads.State.DONE -> "Ready offline · ${d.label}"; Downloads.State.RUNNING -> "Downloading ${(f * 100).toInt()}%"; Downloads.State.FAILED -> "Failed"; else -> "Missing" },
                        style = MaterialTheme.typography.bodySmall, color = if (state == Downloads.State.DONE) Palette.TallyText else Palette.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Text("Delete", Modifier.clip(RoundedCornerShape(12.dp)).clickable { vm.downloads.remove(d.key); tick++ }.padding(8.dp), style = MaterialTheme.typography.labelLarge, color = Palette.Muted)
            }
        }
    }
}

// ================================================================== title page

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TitleScreen(vm: StreamViewModel, st: TitleState, nav: StreamNav) {
    var showSources by remember { mutableStateOf(false) }
    val d = st.detail
    Box(Modifier.fillMaxSize().background(Palette.Ink)) {
        if (d == null) {
            if (st.error != null) Notice(st.error, "Back") { vm.title.value = null }
            else Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Palette.Tally) }
        } else {
            val t = d.title
            var inList by remember(t.id) { mutableStateOf(vm.library.inWatchlist(t.id)) }
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 40.dp)) {
                item {
                    Box(Modifier.fillMaxWidth().aspectRatio(16f / 11f)) {
                        AsyncImage(t.background ?: t.poster, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color(0x8015131F), 0.3f to Color.Transparent, 1f to Palette.Ink)))
                        Column(Modifier.align(Alignment.BottomStart).padding(horizontal = 20.dp)) {
                            if (t.logo != null) AsyncImage(t.logo, t.name, Modifier.fillMaxWidth(0.66f).height(80.dp), contentScale = ContentScale.Fit, alignment = Alignment.CenterStart)
                            else Text(t.name, style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
                        }
                    }
                }
                item {
                    Column(Modifier.padding(horizontal = 20.dp)) {
                        Text(listOfNotNull(t.year, t.rating?.let { "★ $it" }, d.runtimeMin?.let { "$it min" }, t.genres.take(3).joinToString(" · ").ifEmpty { null }).joinToString("   "),
                            Modifier.padding(top = 10.dp), style = MaterialTheme.typography.labelLarge, color = Palette.Muted)
                        PlayArea(vm, st, nav, onSources = { showSources = true })
                        // Equal-width icon buttons with labels underneath: they fit any phone width without squashing.
                        Row(Modifier.padding(top = 14.dp).fillMaxWidth()) {
                            IconAction(if (inList) Icons.Default.Check else Icons.Default.Add, if (inList) "In list" else "Watchlist", lit = inList) { inList = vm.toggleWatchlist(t) }
                            IconAction(Icons.Default.Tune, "Sources") { showSources = true }
                            DownloadButton(vm, st)
                            d.trailerYoutube?.let { yt -> IconAction(Icons.Outlined.Movie, "Trailer") { nav.openUrl("https://www.youtube.com/watch?v=$yt") } }
                        }
                        DownloadNote(vm, st)
                        t.description?.let { Text(it, Modifier.padding(top = 16.dp), style = MaterialTheme.typography.bodyMedium, color = Palette.Muted) }
                        if (d.cast.isNotEmpty()) Text("With ${d.cast.take(4).joinToString(", ")}", Modifier.padding(top = 10.dp), style = MaterialTheme.typography.bodySmall, color = Palette.Faint)
                    }
                }
                if (t.isSeries) {
                    item {
                        LazyRow(Modifier.padding(top = 20.dp), contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(d.seasons) { s -> Chip(if (s == 0) "Specials" else "Season $s", st.season == s) { vm.pickSeason(s) } }
                        }
                    }
                    val eps = d.episodes.filter { it.season == st.season }
                    items(eps, key = { it.code }) { e -> EpisodeRow(vm, d, e, e == st.episode) {
                        vm.pickEpisode(e)
                        nav.play(vm.queueFor(d, e), 0)
                    } }
                }
                if (st.moreLike.isNotEmpty()) item(key = "morelike") {
                    RowHeader("More like this")
                    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(st.moreLike, key = { it.id }) { m -> Poster(m, Modifier.width(110.dp)) { vm.open(m) } }
                    }
                }
            }
            Box(Modifier.statusBarsPadding().padding(8.dp).clip(CircleShape).background(Color(0x88000000)).clickable { vm.title.value = null }.padding(10.dp)) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White)
            }
            if (showSources) SourcesSheet(vm, st, nav) { showSources = false }
        }
    }
}

/** The big Play button and what it will play. */
@Composable
private fun PlayArea(vm: StreamViewModel, st: TitleState, nav: StreamNav, onSources: () -> Unit) {
    val d = st.detail ?: return
    val best = st.sources?.best
    val prog = vm.library.progress(d.title.id, st.episode?.season, st.episode?.episode)
    val resume = prog != null && !prog.finished && prog.positionMs > 60_000
    val label = buildString {
        append(if (resume) "Resume" else "Play")
        st.episode?.let { append(" ${it.code}") }
    }
    Column(Modifier.padding(top = 16.dp)) {
        PrimaryButton(label, { nav.play(vm.queueFor(d, st.episode), 0) }, Modifier.fillMaxWidth(), enabled = st.episode != null || !d.title.isSeries)
        if (resume) Box(Modifier.padding(top = 8.dp).fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)).background(Palette.LineSoft)) {
            Box(Modifier.fillMaxWidth(prog!!.fraction).fillMaxHeight().background(Palette.Tally))
        }
        Row(Modifier.padding(top = 10.dp).clip(RoundedCornerShape(10.dp)).clickable(onClick = onSources).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            when {
                st.sourcesLoading -> { CircularProgressIndicator(Modifier.size(14.dp), color = Palette.Tally, strokeWidth = 2.dp); Text("  Finding the best version…", style = MaterialTheme.typography.bodySmall, color = Palette.Muted) }
                st.sourcesError != null -> Text(st.sourcesError, style = MaterialTheme.typography.bodySmall, color = Palette.Alert)
                best != null -> {
                    if (best.instant) Icon(Icons.Default.Bolt, null, Modifier.size(16.dp), tint = Palette.Tally)
                    Text(" ${best.label()}", style = MaterialTheme.typography.bodySmall, color = Palette.TallyText, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    Text(if (st.ready) "  · ready" else "  · ${best.availability().lowercase()}", style = MaterialTheme.typography.bodySmall, color = Palette.Muted, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun EpisodeRow(vm: StreamViewModel, d: TitleDetail, e: Episode, selected: Boolean, onClick: () -> Unit) {
    val prog = vm.library.progress(d.title.id, e.season, e.episode)
    val upcoming = e.released > System.currentTimeMillis()
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).clip(RoundedCornerShape(14.dp))
            .background(if (selected) Palette.TallyDim else Color.Transparent).clickable(enabled = !upcoming, onClick = onClick).padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(140.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(10.dp)).background(Palette.Dusk)) {
            AsyncImage(e.thumbnail, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            if (prog != null) Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(3.dp).background(Color(0x55FFFFFF))) {
                Box(Modifier.fillMaxWidth(if (prog.finished) 1f else prog.fraction).fillMaxHeight().background(Palette.Tally))
            }
            if (prog?.finished == true) Icon(Icons.Default.Check, "Watched", Modifier.align(Alignment.TopEnd).padding(4.dp).size(20.dp).clip(CircleShape).background(Palette.Tally).padding(3.dp), tint = Palette.OnTally)
        }
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text("${e.episode}. ${e.name}", style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(if (upcoming) "Coming ${java.text.SimpleDateFormat("d MMM", java.util.Locale.UK).format(java.util.Date(e.released))}" else e.overview ?: "",
                style = MaterialTheme.typography.bodySmall, color = Palette.Muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Every source, best first, in plain words. Picking one plays it (the rest stay as fallbacks). */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun SourcesSheet(vm: StreamViewModel, st: TitleState, nav: StreamNav, onClose: () -> Unit) {
    val d = st.detail ?: return
    var filter by remember { mutableStateOf("All") }
    var showHidden by remember { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Palette.Night) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Sources" + (st.episode?.let { " · ${it.code}" } ?: ""), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                Box(Modifier.clip(CircleShape).clickable { vm.loadSources(refresh = true) }.padding(8.dp)) { Icon(Icons.Default.Refresh, "Search again", tint = Palette.Muted) }
            }
            FlowRow(Modifier.padding(vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("All", "Instant", "4K", "1080p").forEach { f -> Chip(f, filter == f) { filter = f } }
            }
            val list = st.sources
            when {
                st.sourcesLoading -> Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Palette.Tally) }
                list == null -> Text(st.sourcesError ?: "", color = Palette.Muted)
                else -> {
                    val ok = list.ranked.filter { it.reason == null }.map { it.source }.filter { s ->
                        when (filter) {
                            "Instant" -> s.instant
                            "4K" -> s.release.height >= 2000
                            "1080p" -> s.release.height in 1000..1999
                            else -> true
                        }
                    }
                    val hidden = list.ranked.filter { it.reason != null }
                    LazyColumn(Modifier.fillMaxWidth().height(520.dp)) {
                        itemsIndexed(ok, key = { _, s -> s.key }) { i, s ->
                            SourceRow(s, i == 0 && filter == "All") {
                                onClose()
                                nav.play(vm.queueFor(d, st.episode, start = s), 0)
                            }
                        }
                        if (ok.isEmpty()) item { Text("Nothing matches this filter.", Modifier.padding(16.dp), color = Palette.Muted) }
                        if (hidden.isNotEmpty()) item {
                            Text(if (showHidden) "Hide ${hidden.size} left out" else "Show ${hidden.size} left out (cam copies, other episodes, other languages…)",
                                Modifier.fillMaxWidth().clickable { showHidden = !showHidden }.padding(16.dp), style = MaterialTheme.typography.labelLarge, color = Palette.Muted)
                        }
                        if (showHidden) items(hidden, key = { "x" + it.source.key }) { r ->
                            Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                                Text(r.source.title, style = MaterialTheme.typography.bodySmall, color = Palette.Faint, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(r.reason ?: "", style = MaterialTheme.typography.labelSmall, color = Palette.Alert)
                            }
                        }
                        list.notes.forEach { n -> item { Text(n, Modifier.padding(12.dp), style = MaterialTheme.typography.labelSmall, color = Palette.Faint) } }
                    }
                }
            }
            Spacer(Modifier.navigationBarsPadding().height(12.dp))
        }
    }
}

@Composable
private fun SourceRow(s: Source, best: Boolean, onClick: () -> Unit) {
    val instant = s.instant
    Column(
        Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(RoundedCornerShape(14.dp))
            .background(if (best) Palette.TallyDim else Palette.Dusk).clickable(onClick = onClick).padding(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (instant) Icon(Icons.Default.Bolt, "Instant", Modifier.size(18.dp), tint = Palette.Tally)
            Text(s.label().ifEmpty { "Unknown quality" }, Modifier.weight(1f).padding(start = if (instant) 4.dp else 0.dp), style = MaterialTheme.typography.titleSmall)
            if (best) Text("Best pick", style = MaterialTheme.typography.labelSmall, color = Palette.Tally)
        }
        Text(listOfNotNull(s.availability(), s.release.codec, s.origin).joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = if (instant) Palette.TallyText else Palette.Muted)
        Text(s.title, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.labelSmall, color = Palette.Faint, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun downloadState(vm: StreamViewModel, st: TitleState): Triple<String, Downloads.State, Float>? {
    val d = st.detail ?: return null
    if (d.title.isSeries && st.episode == null) return null
    val key = Target(d, st.episode).key
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(key) { while (true) { kotlinx.coroutines.delay(1500); tick++ } }
    @Suppress("UNUSED_EXPRESSION") tick
    val item = vm.downloads.find(key)
    val (state, frac) = item?.let { vm.downloads.state(it) } ?: (Downloads.State.NONE to 0f)
    return Triple(key, state, frac)
}

@Composable
private fun RowScope.DownloadButton(vm: StreamViewModel, st: TitleState) {
    val (key, state, frac) = downloadState(vm, st) ?: return
    when (state) {
        Downloads.State.DONE -> IconAction(Icons.Default.DownloadDone, "Downloaded", lit = true) {}
        Downloads.State.RUNNING -> IconAction(Icons.Default.Download, "${(frac * 100).toInt()}% · stop", lit = true) { vm.downloads.remove(key) }
        Downloads.State.FAILED -> IconAction(Icons.Default.Download, "Retry") { vm.download() }
        else -> IconAction(Icons.Default.Download, "Download") { vm.download() }
    }
}

@Composable
private fun RowScope.IconAction(icon: ImageVector, label: String, lit: Boolean = false, onClick: () -> Unit) {
    Column(Modifier.weight(1f).clip(RoundedCornerShape(14.dp)).clickable(onClick = onClick).padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(icon, label, Modifier.size(26.dp), tint = if (lit) Palette.Tally else Palette.Text)
        Text(label, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.labelMedium, color = if (lit) Palette.TallyText else Palette.Muted,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun DownloadNote(vm: StreamViewModel, st: TitleState) {
    val (_, state, _) = downloadState(vm, st) ?: return
    val note by vm.downloadNote.collectAsState()
    val text = when (state) {
        Downloads.State.DONE -> "Downloaded: plays offline, from Library → Downloads too."
        Downloads.State.NONE -> note
        else -> null
    } ?: return
    Text(text, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = Palette.Muted, maxLines = 3)
}

// ================================================================== setup & settings

@Composable
private fun SetupScreen(vm: StreamViewModel, onSkip: () -> Unit) {
    var key by remember { mutableStateOf("") }
    val err by vm.accountError.collectAsState()
    val acc by vm.account.collectAsState()
    Column(Modifier.fillMaxSize().background(Palette.Ink).statusBarsPadding().navigationBarsPadding().padding(24.dp), verticalArrangement = Arrangement.Center) {
        Text("Zapline Stream", style = MaterialTheme.typography.displaySmall, color = Palette.Tally, fontWeight = FontWeight.Bold)
        Text("Films and series through your TorBox account. Paste your API key to start.", Modifier.padding(top = 8.dp, bottom = 24.dp),
            style = MaterialTheme.typography.bodyLarge, color = Palette.Muted)
        Field(key, { key = it }, "TorBox API key", secret = true)
        Text("Find it at torbox.app → Settings → API key. Streaming needs a paid plan.", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = Palette.Faint)
        err?.let { Text(it, Modifier.padding(top = 10.dp), color = Palette.Alert, style = MaterialTheme.typography.bodySmall) }
        acc?.let { Text("Connected: $it", Modifier.padding(top = 10.dp), color = Palette.TallyText, style = MaterialTheme.typography.bodySmall) }
        PrimaryButton("Continue", { vm.saveKey(key) }, Modifier.fillMaxWidth().padding(top = 20.dp), enabled = key.length >= 20)
        Text("Look around first", Modifier.fillMaxWidth().clickable(onClick = onSkip).padding(16.dp), textAlign = TextAlign.Center, color = Palette.Muted)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StreamSettingsScreen(vm: StreamViewModel) {
    val s = vm.settings
    var tick by remember { mutableIntStateOf(0) }
    fun ch() { tick++ }
    @Suppress("UNUSED_EXPRESSION") tick
    val acc by vm.account.collectAsState()
    val err by vm.accountError.collectAsState()
    var key by remember { mutableStateOf(s.torboxKey) }
    var addons by remember { mutableStateOf(s.addons.joinToString("\n")) }
    var block by remember { mutableStateOf(s.blockWords) }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    Column(Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text("Settings", Modifier.padding(start = 4.dp, bottom = 12.dp), style = MaterialTheme.typography.headlineMedium)
        Card("TorBox") {
            Field(key, { key = it }, "API key", secret = true)
            Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Chip("Save and check", false) { vm.saveKey(key) }
            }
            acc?.let { Text(it, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = Palette.TallyText) }
            err?.let { Text(it, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = Palette.Alert) }
        }
        Card("Sources") { SourcesEditor(vm) }
        Card("Picking a version") {
            Label("Highest resolution")
            Chips(listOf(2160 to "4K", 1080 to "1080p", 720 to "720p"), s.maxHeight) { s.maxHeight = it; ch() }
            Label("Your connection")
            Chips(listOf(25 to "Slow", 50 to "Good", 80 to "Fast", 0 to "No limit"), s.maxMbps) { s.maxMbps = it; ch() }
            Hint("Very large files (remuxes) stutter on slower connections. Zapline avoids files heavier than this unless nothing else is available.")
            Label("Spoken language")
            Chips(listOf("en" to "English", "es" to "Spanish", "fr" to "French", "de" to "German", "it" to "Italian"), s.language) { s.language = it; ch() }
            Toggle("Allow sources that need downloading", "Only when nothing instant is available. TorBox downloads them first, which can take minutes.", s.allowUncached) { s.allowUncached = it; ch() }
            Toggle("Get the best version ready ahead", "Fetches the top instant pick's link when you open a title, so Play starts at once.", s.prepareAhead) { s.prepareAhead = it; ch() }
            Field(block, { block = it; s.blockWords = it }, "Words to avoid, comma separated (e.g. a release group)", Modifier.padding(top = 10.dp))
            Hint("This phone: ${vm.device.summary}. Dolby Vision-only files are avoided on phones that can't show them (wrong colours).")
        }
        Card("Watching") {
            Toggle("Skip intros and recaps automatically", "Otherwise a Skip button appears. Times come from TheIntroDB and IntroDB.", s.autoSkip) { s.autoSkip = it; ch() }
            Toggle("Subtitles", "English subtitles from OpenSubtitles are added to every film and episode.", s.subtitles) { s.subtitles = it; ch() }
            Hint("Audio out of sync? Open the player's settings: Audio sync is saved for each speaker and Bluetooth device.")
        }
        Card("Colour") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                (listOf(com.zapline.iptv.ui.Accent("Stream", Color(0xFF7FD1C7))) + Accents).forEach { a ->
                    Box(Modifier.size(36.dp).clip(CircleShape).background(a.color)
                        .border(3.dp, if (a.color == Palette.Tally) Color.White else Color.Transparent, CircleShape)
                        .clickable { Palette.setAccent(a.color); s.accent = a.color.toArgb(); com.zapline.iptv.data.Prefs(ctx).accent = a.color.toArgb() })
                }
            }
        }
        Text("Zapline Stream · free software (GPL v3) · github.com/bolphine/zapline-iptv", Modifier.padding(12.dp), style = MaterialTheme.typography.labelSmall, color = Palette.Faint)
        Spacer(Modifier.height(40.dp))
    }
}

/** Where sources come from: Stremio addon links already set up with the TorBox key. */
@Composable
private fun SourcesEditor(vm: StreamViewModel, onSaved: () -> Unit = {}) {
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var text by remember { mutableStateOf(vm.settings.addons.joinToString("\n")) }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    var names by remember { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(Unit) { names = vm.addonNames() }
    Text("TorBox stopped offering search in 2026, so finding sources is done by Stremio addons. Set one up with your TorBox key on its own page " +
        "(Torrentio, Comet, MediaFusion or AIOStreams), copy its install link, and paste it here. TorBox still does the rest: cache checks, links and playback.",
        style = MaterialTheme.typography.bodySmall, color = Palette.Muted)
    if (names.isNotEmpty()) Text("Using: ${names.joinToString(", ")}", Modifier.padding(top = 10.dp), style = MaterialTheme.typography.bodySmall, color = Palette.TallyText)
    Field(text, { text = it }, "https://…/manifest.json  or  stremio://…", Modifier.padding(top = 10.dp), singleLine = false)
    Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Chip(if (busy) "Checking…" else "Check and save", false) {
            if (busy) return@Chip
            busy = true
            scope.launch {
                problem = vm.saveAddons(text)
                names = vm.addonNames()
                busy = false
                if (problem == null && names.isNotEmpty()) onSaved()
            }
        }
    }
    problem?.let { Text(it, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = Palette.Alert) }
}

@Composable
private fun SourcesSetup(vm: StreamViewModel, onSkip: () -> Unit) {
    Column(Modifier.fillMaxSize().background(Palette.Ink).statusBarsPadding().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.Center) {
        Text("One more step", style = MaterialTheme.typography.headlineMedium, color = Palette.Tally, fontWeight = FontWeight.Bold)
        Text("Add where sources come from.", Modifier.padding(top = 6.dp, bottom = 16.dp), style = MaterialTheme.typography.bodyLarge, color = Palette.Muted)
        SourcesEditor(vm)
        Hint("If you use Stremio, it's the same link: in Stremio's addon list, share or copy the addon's link. Several links, one per line, are combined.")
        Text("Later", Modifier.fillMaxWidth().clickable(onClick = onSkip).padding(16.dp), textAlign = TextAlign.Center, color = Palette.Muted)
    }
}

// ================================================================== small parts

@Composable
private fun Card(title: String, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp).clip(RoundedCornerShape(18.dp)).background(Palette.Night).padding(16.dp)) {
        Text(title, Modifier.padding(bottom = 8.dp), style = MaterialTheme.typography.titleMedium)
        content()
    }
}

@Composable private fun Label(t: String) = Text(t, Modifier.padding(top = 12.dp, bottom = 6.dp), style = MaterialTheme.typography.labelLarge, color = Palette.Muted)
@Composable private fun Hint(t: String) = Text(t, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = Palette.Faint)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> Chips(opts: List<Pair<T, String>>, cur: T, onPick: (T) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        opts.forEach { (v, l) -> Chip(l, v == cur) { onPick(v) } }
    }
}

@Composable
private fun Chip(text: String, on: Boolean, onClick: () -> Unit) {
    Text(text, Modifier.clip(RoundedCornerShape(18.dp)).background(if (on) Palette.TallyDim else Palette.Dusk)
        .border(1.dp, if (on) Palette.Tally.copy(alpha = 0.7f) else Color.Transparent, RoundedCornerShape(18.dp))
        .clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 8.dp),
        style = MaterialTheme.typography.labelLarge, color = if (on) Palette.TallyText else Palette.Text, maxLines = 1, softWrap = false)
}

@Composable
private fun Toggle(title: String, body: String?, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!on) }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            body?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Palette.Muted) }
        }
        Switch(on, onChange, colors = SwitchDefaults.colors(checkedTrackColor = Palette.Tally, checkedThumbColor = Palette.OnTally))
    }
}

@Composable
private fun ActionButton(text: String, icon: ImageVector, accent: Boolean = false, onClick: () -> Unit) {
    Row(Modifier.clip(RoundedCornerShape(22.dp)).background(if (accent) Palette.Tally else Palette.Dusk).clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(18.dp), tint = if (accent) Palette.OnTally else Palette.Text)
        Text(text, Modifier.padding(start = 6.dp), style = MaterialTheme.typography.labelLarge, color = if (accent) Palette.OnTally else Palette.Text,
            maxLines = 1, softWrap = false)
    }
}

@Composable
private fun Field(value: String, onChange: (String) -> Unit, placeholder: String, modifier: Modifier = Modifier, secret: Boolean = false, singleLine: Boolean = true,
                  onSubmit: (() -> Unit)? = null) {
    Box(modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Palette.Dusk).padding(horizontal = 14.dp, vertical = 13.dp)) {
        if (value.isEmpty()) Text(placeholder, color = Palette.Faint, style = MaterialTheme.typography.bodyMedium)
        BasicTextField(value, onChange, singleLine = singleLine, minLines = if (singleLine) 1 else 3,
            textStyle = MaterialTheme.typography.bodyMedium.copy(color = Palette.Text), cursorBrush = SolidColor(Palette.Tally),
            visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None, modifier = Modifier.fillMaxWidth(),
            keyboardOptions = if (onSubmit != null) androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search) else androidx.compose.foundation.text.KeyboardOptions.Default,
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { onSubmit?.invoke() }))
    }
}

@Composable
private fun Notice(title: String, action: String?, onAction: () -> Unit = {}) {
    Column(Modifier.fillMaxWidth().padding(36.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center, color = Palette.Muted)
        action?.let { Text(it, Modifier.padding(top = 12.dp).clip(RoundedCornerShape(18.dp)).background(Palette.Dusk).clickable(onClick = onAction).padding(horizontal = 16.dp, vertical = 8.dp), color = Palette.Text) }
    }
}
