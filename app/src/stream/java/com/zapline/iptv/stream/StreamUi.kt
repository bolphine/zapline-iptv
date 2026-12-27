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
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.CastConnected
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
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.RepeatMode
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.outlined.Info
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.sp
import com.zapline.iptv.ui.Accents
import com.zapline.iptv.ui.Haptics
import com.zapline.iptv.ui.Palette
import com.zapline.iptv.ui.PrimaryButton

private enum class Tab(val label: String, val icon: ImageVector) { HOME("Home", Icons.Default.Home), SEARCH("Search", Icons.Default.Search), LIBRARY("Library", Icons.Default.VideoLibrary), SETTINGS("Settings", Icons.Default.Settings) }

/** Room for the floating bar at the bottom of every list. */
internal val BarSpace = 116.dp

@Composable
fun StreamRoot(vm: StreamViewModel, nav: StreamNav) {
    val hasSources by vm.hasSources.collectAsState()
    var skipped by rememberSaveable { mutableStateOf(false) }
    if (!hasSources && !skipped) { SetupScreen(vm) { skipped = true }; return }
    var tab by rememberSaveable { mutableStateOf(Tab.HOME) }
    val title by vm.title.collectAsState()
    val browse by vm.browse.collectAsState()
    val season by vm.season.collectAsState()
    BackHandler(tab != Tab.HOME && title == null && browse == null && season == null) { tab = Tab.HOME }

    Box(Modifier.fillMaxSize().background(Palette.Ink)) {
        AnimatedContent(tab, transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(120)) }, label = "tab") { t ->
            when (t) {
                Tab.HOME -> HomeScreen(vm, nav)
                Tab.SEARCH -> SearchScreen(vm)
                Tab.LIBRARY -> LibraryScreen(vm, nav)
                Tab.SETTINGS -> StreamSettingsScreen(vm)
            }
        }
        FloatingBar(tab, Modifier.align(Alignment.BottomCenter)) { tab = it }
        AnimatedContent(browse != null, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "browse") { on ->
            if (on) browse?.let { BackHandler(title == null) { vm.browse.value = null }; BrowseScreen(vm, it) }
        }
        AnimatedContent(season, transitionSpec = { fadeIn() togetherWith fadeOut() }, contentKey = { it?.id }, label = "season") { s -> if (s != null) { BackHandler(title == null) { vm.season.value = null }; SeasonScreen(vm, nav, s) } }
        // The title page comes over everything; back closes it.
        AnimatedContent(title, transitionSpec = { fadeIn() togetherWith fadeOut() }, contentKey = { it?.id }, label = "title") { st ->
            if (st != null) {
                BackHandler { vm.title.value = null }
                TitleScreen(vm, st, nav, onPerson = { name -> vm.title.value = null; vm.browse.value = null; vm.season.value = null; tab = Tab.SEARCH; vm.search(name, submit = true) })
            }
        }
        OnTvBar(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = if (title == null && browse == null && season == null) 82.dp else 14.dp))
    }
}

/** What's playing on the TV, from anywhere in the app; tap for the remote control. */
@Composable
private fun OnTvBar(modifier: Modifier) {
    val s = com.zapline.iptv.player.TvLink.session ?: return; if (com.zapline.iptv.player.TvLink.key == null) return
    val x = com.zapline.iptv.player.TvLink.status; val ctx = androidx.compose.ui.platform.LocalContext.current
    val playing = x.state == com.zapline.iptv.cast.TvSession.State.PLAYING || x.state == com.zapline.iptv.cast.TvSession.State.LOADING
    Row(modifier.padding(horizontal = 14.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Palette.Dusk).border(1.dp, Color(0x22FFFFFF), RoundedCornerShape(20.dp))
        .clickable { ctx.startActivity(android.content.Intent(ctx, com.zapline.iptv.player.PlayerActivity::class.java).putExtra(com.zapline.iptv.player.PlayerActivity.EXTRA_TV, true)) }.padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Default.CastConnected, null, Modifier.size(22.dp), tint = Palette.Tally)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(x.title ?: "", style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(when (x.state) { com.zapline.iptv.cast.TvSession.State.LOADING -> "Starting on "; com.zapline.iptv.cast.TvSession.State.PLAYING -> "Playing on "; com.zapline.iptv.cast.TvSession.State.PAUSED -> "Paused on "; com.zapline.iptv.cast.TvSession.State.ERROR, com.zapline.iptv.cast.TvSession.State.LOST -> "Problem on "; else -> "Stopped on " } + s.tv.name,
                style = MaterialTheme.typography.bodySmall, color = Palette.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        androidx.compose.material3.IconButton({ com.zapline.iptv.player.TvLink.toggle() }) { Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, if (playing) "Pause on TV" else "Play on TV") }
        androidx.compose.material3.IconButton({ com.zapline.iptv.player.TvLink.disconnect() }) { Icon(Icons.Default.Close, "Stop playing on TV", tint = Palette.Muted) }
    }
}

/** Floats over the artwork; the current tab opens up to show its name. */
@Composable
private fun FloatingBar(tab: Tab, modifier: Modifier, onTab: (Tab) -> Unit) {
    val view = LocalView.current
    Box(modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Palette.Ink.copy(alpha = 0.92f)))).navigationBarsPadding().padding(top = 26.dp, bottom = 14.dp), contentAlignment = Alignment.Center) {
        Row(Modifier.clip(RoundedCornerShape(30.dp)).background(Palette.Dusk.copy(alpha = 0.97f)).border(1.dp, Color(0x14FFFFFF), RoundedCornerShape(30.dp)).padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Tab.entries.forEach { t ->
                val on = t == tab
                Row(Modifier.clip(RoundedCornerShape(24.dp)).background(if (on) Palette.Tally else Color.Transparent).clickable { Haptics.tick(view); onTab(t) }
                    .animateContentSize().height(46.dp).padding(horizontal = if (on) 18.dp else 17.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(t.icon, t.label, Modifier.size(23.dp), tint = if (on) Palette.OnTally else Palette.Muted)
                    if (on) Text(t.label, Modifier.padding(start = 8.dp), style = MaterialTheme.typography.labelLarge, color = Palette.OnTally)
                }
            }
        }
    }
}

// ================================================================== home

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HomeScreen(vm: StreamViewModel, nav: StreamNav) {
    val h by vm.home.collectAsState()
    var kind by rememberSaveable { mutableStateOf("all") }
    val listState = rememberLazyListState()
    fun ok(t: Title) = kind == "all" || t.type == kind
    val rows = remember(h.rows, kind) { h.rows.map { r -> r.copy(items = r.items.filter(::ok)) }.filter { it.items.size >= 3 || it.title == "Your watchlist" && it.items.isNotEmpty() } }
    val seasons by vm.seasonsNow.collectAsState()
    // In season, the first two big cards are for it.
    val festive = remember(seasons, kind) { seasons.map { s -> s to s.today(vm.today(), 100).filter { ok(it.title) } }.filter { it.second.size >= 3 } }
    val featured = remember(rows, festive, h.loading) {
        val a = rows.firstOrNull { it.title == FOR_YOU }?.items.orEmpty(); val b = rows.filter { it.title.startsWith("Popular") || it.title.startsWith("New") }.flatMap { it.items.take(3) }
        (if (rows.none { it.title != "Your watchlist" } && h.loading) emptyList() else festive.firstOrNull()?.second.orEmpty().take(2).map { it.title } + a.take(3) + b).distinctBy { it.id }.filter { it.background != null }.take(6)
    }
    val pager = rememberPagerState { featured.size }
    val mood = ArtColor.from(featured.getOrNull(pager.currentPage)?.poster)
    LaunchedEffect(featured) {
        if (featured.size < 2) return@LaunchedEffect
        while (true) {
            kotlinx.coroutines.delay(8_000)
            if (!pager.isScrollInProgress && listState.firstVisibleItemIndex == 0) pager.animateScrollToPage((pager.currentPage + 1) % featured.size, animationSpec = tween(650))
        }
    }
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxWidth().height(760.dp).graphicsLayer { alpha = if (listState.firstVisibleItemIndex == 0) 1f - (listState.firstVisibleItemScrollOffset / 1800f).coerceIn(0f, 0.8f) else 0.2f }
            .background(Brush.verticalGradient(0f to mood, 1f to Palette.Ink)))
        LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(bottom = BarSpace)) {
            item(key = "top") {
                Row(Modifier.fillMaxWidth().statusBarsPadding().padding(start = 20.dp, end = 16.dp, top = 10.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("zapline", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall, color = Color.White)
                    listOf("all" to "All", "movie" to "Films", "series" to "Series").forEach { (v, l) ->
                        Text(l, Modifier.clip(RoundedCornerShape(16.dp)).background(if (kind == v) Color(0x33FFFFFF) else Color.Transparent).clickable { kind = v }.padding(horizontal = 13.dp, vertical = 7.dp),
                            style = MaterialTheme.typography.labelLarge, color = if (kind == v) Color.White else Color(0xB3FFFFFF))
                    }
                }
            }
            item(key = "hero") {
                if (featured.isEmpty()) { if (h.loading) HeroSkeleton() }
                else Column {
                    HorizontalPager(pager, contentPadding = PaddingValues(horizontal = 26.dp), pageSpacing = 12.dp, // While the page loads the list grows, and the pager can ask about a new card a moment before this has the new list.
                        key = { featured.getOrNull(it)?.id ?: "card$it" }) { i ->
                        val t = featured.getOrNull(i) ?: return@HorizontalPager
                        val off = (pager.currentPage - i + pager.currentPageOffsetFraction)
                        HeroCard(vm, t, Modifier.graphicsLayer { val s = 1f - 0.06f * kotlin.math.abs(off).coerceIn(0f, 1f); scaleY = s; alpha = 1f - 0.45f * kotlin.math.abs(off).coerceIn(0f, 1f) }, off)
                    }
                    Row(Modifier.fillMaxWidth().padding(top = 14.dp), horizontalArrangement = Arrangement.Center) {
                        featured.indices.forEach { i -> Box(Modifier.padding(horizontal = 3.dp).height(5.dp).width(if (i == pager.currentPage) 18.dp else 5.dp).clip(CircleShape).background(if (i == pager.currentPage) Color.White else Color(0x55FFFFFF))) }
                    }
                }
            }
            val up = h.upNext.filter { ok(it.title) }
            if (up.isNotEmpty()) item(key = "upnext") {
                RowHeader("Continue watching")
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(up, key = { it.title.id }) { u -> UpNextCard(u, onInfo = { vm.open(u.title.type, u.title.id, u.season, u.episode) }, onRemove = { vm.removeFromContinue(u.title.id) }) { vm.playUpNext(u) { q -> nav.play(q, 0) } } }
                }
            }
            festive.forEach { (s, l) -> item(key = "season:${s.id}") { SeasonSection(vm, s, l) } }
            if (h.loading && rows.isEmpty()) items(3) { RowSkeleton() }
            h.error?.let { e -> item { Notice(e, "Try again") { vm.loadHome() } } }
            rows.forEach { row ->
                item(key = "row:${row.title}") {
                    val top = row.title == "Popular films" || row.title == "Popular series"
                    RowHeader(if (top) row.title.replace("Popular", "Top 10") else row.title) {
                        Row(Modifier.clip(RoundedCornerShape(14.dp)).clickable { nav.playRow(row.items, 0) }.padding(horizontal = 10.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.SwapVert, "Play ${row.title} as a feed", Modifier.size(16.dp), tint = Palette.Muted)
                            Text("Feed", Modifier.padding(start = 4.dp), style = MaterialTheme.typography.labelMedium, color = Palette.Muted)
                        }
                    }
                    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(if (top) 4.dp else 10.dp)) {
                        if (top) itemsIndexed(row.items.take(10), key = { _, t -> t.id }) { i, t -> Ranked(i + 1, t) { vm.open(t) } }
                        else if (row.title == FOR_YOU || row.title.startsWith("New ")) itemsIndexed(row.items, key = { _, t -> t.id }) { i, t -> WideCard(t, onLong = { nav.playRow(row.items, i) }) { vm.open(t) } }
                        else itemsIndexed(row.items, key = { _, t -> t.id }) { i, t -> Poster(t, Modifier.width(122.dp), caption = false, onLong = { nav.playRow(row.items, i) }) { vm.open(t) } }
                    }
                }
            }
            if (rows.isNotEmpty()) item(key = "genres") {
                RowHeader("Browse")
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(Cinemeta.genres) { g -> Chip(g, false) { vm.openBrowse(if (kind == "series") "series" else "movie", g) } }
                }
            }
        }
    }
}

@Composable
private fun HeroCard(vm: StreamViewModel, t: Title, modifier: Modifier, offset: Float) {
    var inList by remember(t.id) { mutableStateOf(vm.library.inWatchlist(t.id)) }
    Box(modifier.fillMaxWidth().aspectRatio(0.76f).clip(RoundedCornerShape(26.dp)).background(Palette.Dusk).border(1.dp, Color(0x22FFFFFF), RoundedCornerShape(26.dp)).clickable { vm.open(t) }) {
        AsyncImage(t.background, null, Modifier.fillMaxSize().graphicsLayer { translationX = offset * 90f; scaleX = 1.12f; scaleY = 1.12f }, contentScale = ContentScale.Crop)
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.35f to Color.Transparent, 0.72f to Color(0xB3000000), 1f to Color(0xF2000000))))
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            if (t.logo != null) AsyncImage(t.logo, t.name, Modifier.fillMaxWidth(0.78f).height(92.dp), contentScale = ContentScale.Fit, alignment = Alignment.BottomCenter)
            else Text(t.name, style = MaterialTheme.typography.headlineMedium, color = Color.White, textAlign = TextAlign.Center, maxLines = 2)
            Text(listOfNotNull(t.year, t.rating?.let { "★ $it" }, t.genres.take(2).joinToString(", ").ifEmpty { null }).joinToString("   "), Modifier.padding(top = 12.dp),
                style = MaterialTheme.typography.labelLarge, color = Color(0xCCFFFFFF), maxLines = 1)
            Row(Modifier.padding(top = 14.dp).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.weight(1f).height(48.dp).clip(RoundedCornerShape(24.dp)).background(Color.White).clickable { vm.open(t) }, horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.PlayArrow, null, tint = Color.Black); Text("Watch", Modifier.padding(start = 6.dp), color = Color.Black, style = MaterialTheme.typography.titleSmall)
                }
                Row(Modifier.weight(1f).height(48.dp).clip(RoundedCornerShape(24.dp)).background(Color(0x40FFFFFF)).clickable { inList = vm.toggleWatchlist(t) }, horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                    Icon(if (inList) Icons.Default.Check else Icons.Default.Add, null, tint = Color.White); Text(if (inList) "Saved" else "My list", Modifier.padding(start = 6.dp), color = Color.White, style = MaterialTheme.typography.titleSmall)
                }
            }
        }
    }
}

@Composable
private fun pulse(): Float {
    val t = rememberInfiniteTransition(label = "loading")
    val a by t.animateFloat(0.35f, 0.75f, infiniteRepeatable(tween(850), RepeatMode.Reverse), label = "loading")
    return a
}

@Composable private fun HeroSkeleton() { val a = pulse(); Box(Modifier.padding(horizontal = 26.dp).fillMaxWidth().aspectRatio(0.76f).clip(RoundedCornerShape(26.dp)).background(Palette.Dusk.copy(alpha = a))) }

@Composable private fun RowSkeleton() {
    val a = pulse()
    Column(Modifier.padding(start = 16.dp, top = 26.dp)) {
        Box(Modifier.width(150.dp).height(18.dp).clip(RoundedCornerShape(6.dp)).background(Palette.Dusk.copy(alpha = a)))
        Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) { repeat(3) { Box(Modifier.width(122.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(14.dp)).background(Palette.Dusk.copy(alpha = a))) } }
    }
}

@Composable
internal fun RowHeader(text: String, trailing: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 28.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
        trailing()
    }
}

/** The place in the chart, as a big outlined numeral tucked behind the poster. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Ranked(n: Int, t: Title, onClick: () -> Unit) {
    val num = if (n < 10) 56.dp else 88.dp
    Box(Modifier.width(num + 112.dp).height(168.dp).clip(RoundedCornerShape(14.dp)).clickable(onClick = onClick).semantics { contentDescription = "Number $n: ${t.name}" }) {
        val st = TextStyle(fontFamily = com.zapline.iptv.ui.Display, fontWeight = FontWeight.ExtraBold, fontSize = 128.sp, lineHeight = 128.sp, letterSpacing = (-10).sp)
        Text("$n", Modifier.align(Alignment.BottomStart).padding(start = 2.dp), style = st.copy(drawStyle = Stroke(5f)), color = Palette.Muted, softWrap = false)
        Box(Modifier.align(Alignment.CenterEnd).width(112.dp).fillMaxHeight().clip(RoundedCornerShape(14.dp)).background(Palette.Dusk)) {
            Text(t.name, Modifier.align(Alignment.Center).padding(8.dp), style = MaterialTheme.typography.labelLarge, color = Palette.Muted, textAlign = TextAlign.Center)
            AsyncImage(t.poster, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun WideCard(t: Title, onLong: () -> Unit, onClick: () -> Unit) {
    Box(Modifier.width(252.dp).aspectRatio(16f / 9.6f).clip(RoundedCornerShape(16.dp)).background(Palette.Dusk).combinedClickable(onClick = onClick, onLongClick = onLong).semantics { contentDescription = t.name }) {
        AsyncImage(t.background ?: t.poster, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.3f to Color.Transparent, 1f to Color(0xD9000000))))
        Column(Modifier.align(Alignment.BottomStart).padding(12.dp)) {
            if (t.logo != null) AsyncImage(t.logo, t.name, Modifier.width(130.dp).height(44.dp), contentScale = ContentScale.Fit, alignment = Alignment.BottomStart)
            else Text(t.name, style = MaterialTheme.typography.titleMedium, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        t.rating?.let { Text("★ $it", Modifier.align(Alignment.BottomEnd).padding(12.dp), style = MaterialTheme.typography.labelMedium, color = Color(0xCCFFFFFF)) }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun Poster(t: Title, modifier: Modifier = Modifier, caption: Boolean = true, onLong: (() -> Unit)? = null, onClick: () -> Unit) {
    Column(modifier.clip(RoundedCornerShape(14.dp)).combinedClickable(onClick = onClick, onLongClick = onLong).semantics { if (!caption) contentDescription = t.name }) {
        Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(RoundedCornerShape(14.dp)).background(Palette.Dusk)) {
            Text(t.name, Modifier.align(Alignment.Center).padding(10.dp), style = MaterialTheme.typography.labelLarge, color = Palette.Muted, textAlign = TextAlign.Center)
            AsyncImage(t.poster, if (caption) t.name else null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
        if (caption) {
            Text(t.name, Modifier.padding(top = 6.dp, start = 2.dp), style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(listOfNotNull(t.year, if (t.isSeries) "Series" else null).joinToString(" · "), Modifier.padding(start = 2.dp), style = MaterialTheme.typography.labelSmall, color = Palette.Faint, maxLines = 1)
        }
    }
}

/** Tap plays it from where you stopped; the corner button opens the page; hold to take it off the row. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun UpNextCard(u: UpNext, onInfo: () -> Unit, onRemove: () -> Unit, onPlay: () -> Unit) {
    var asking by remember(u.title.id) { mutableStateOf(false) }
    Column(Modifier.width(272.dp).clip(RoundedCornerShape(18.dp)).background(Palette.Night.copy(alpha = 0.92f)).combinedClickable(onClick = { if (asking) asking = false else onPlay() }, onLongClick = { asking = true })) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Palette.Dusk)) {
            AsyncImage(if (u.season != null) "https://episodes.metahub.space/${u.title.id}/${u.season}/${u.episode}/w780.jpg" else u.title.background ?: u.title.poster,
                null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, Color(0x99000000)))))
            Icon(Icons.Default.PlayArrow, "Play ${u.title.name}", Modifier.align(Alignment.Center).size(48.dp).clip(CircleShape).background(Color(0xE6FFFFFF)).padding(9.dp), tint = Color.Black)
            Icon(Icons.Outlined.Info, "About ${u.title.name}", Modifier.align(Alignment.TopEnd).padding(6.dp).clip(CircleShape).clickable(onClick = onInfo).background(Color(0x80000000)).padding(8.dp).size(18.dp), tint = Color.White)
            if (u.fraction > 0f) Box(Modifier.align(Alignment.BottomStart).padding(horizontal = 12.dp, vertical = 10.dp).fillMaxWidth().height(4.dp).clip(CircleShape).background(Color(0x55FFFFFF))) {
                Box(Modifier.fillMaxWidth(u.fraction).fillMaxHeight().clip(CircleShape).background(Palette.Tally))
            }
        }
        if (asking) Text("Remove from this row", Modifier.fillMaxWidth().clickable(onClick = onRemove).padding(horizontal = 14.dp, vertical = 21.dp), style = MaterialTheme.typography.titleSmall, color = Palette.Alert)
        else Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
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
    val mins = ((u.resumeMs / u.fraction - u.resumeMs) / 60_000).toInt()
    return if (mins >= 60) "${mins / 60} h ${mins % 60} min" else "$mins min"
}

// ================================================================== search

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SearchScreen(vm: StreamViewModel) {
    val q by vm.searchQuery.collectAsState()
    val st by vm.search.collectAsState()
    var kind by rememberSaveable { mutableStateOf("all") }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Text("Search", Modifier.padding(start = 20.dp, top = 16.dp), style = MaterialTheme.typography.headlineMedium)
        Row(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Field(q, { vm.search(it) }, "Films, series or people", Modifier.weight(1f), onSubmit = { vm.search(q, submit = true) })
            if (q.isNotEmpty()) Icon(Icons.Default.Close, "Clear search", Modifier.padding(start = 6.dp).clip(CircleShape).clickable { vm.search("") }.padding(10.dp), tint = Palette.Muted)
        }
        Box(Modifier.weight(1f)) {
            val results = st.results?.filter { kind == "all" || it.type == kind }
            when {
                q.isBlank() -> Discover(vm)
                !st.results.isNullOrEmpty() -> Column {
                    Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { listOf("all" to "All", "movie" to "Films", "series" to "Series").forEach { (v, l) -> Chip(l, kind == v) { kind = v } } }
                    PosterGrid(results.orEmpty()) { vm.hideSuggestions(); vm.rememberSearch(q.trim()); vm.open(it) }
                }
                st.loading || (!st.done && !st.failed) -> Box(Modifier.fillMaxWidth().padding(40.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Palette.Tally) }
                st.failed -> Notice("Couldn't search right now. Check your connection.", "Try again") { vm.search(q, submit = true) }
                else -> Notice("Nothing found for \"$q\"", null)
            }
            // Suggestions as you type, over the results.
            if (st.showSuggestions && st.suggestions.isNotEmpty() && q.isNotBlank()) {
                Column(Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Palette.Dusk)
                    .border(1.dp, Color(0x14FFFFFF), RoundedCornerShape(20.dp)).padding(vertical = 6.dp)) {
                    st.suggestions.forEach { t ->
                        Row(Modifier.fillMaxWidth().clickable { vm.hideSuggestions(); vm.rememberSearch(t.name); vm.open(t) }.padding(horizontal = 12.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.width(36.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(6.dp)).background(Palette.Haze)) {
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

private val genreTints = listOf(0xFF7A3B3B, 0xFF3B5F7A, 0xFF7A5F3B, 0xFF7A713B, 0xFF4A4A5E, 0xFF3B7A6B, 0xFF5E3B7A, 0xFF3B7A4C, 0xFF56407F, 0xFF75583F, 0xFF6B2F3E, 0xFF3F4F75, 0xFF7F3F63, 0xFF2F6B73, 0xFF5B5B33, 0xFF59503F, 0xFF7F5B2F).map { Color(it) }

/** Before typing: what you searched for lately, and every genre. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Discover(vm: StreamViewModel) {
    var tick by remember { mutableIntStateOf(0) }
    val recent = remember(tick) { vm.settings.recentSearches }
    val home by vm.home.collectAsState()
    val every by vm.allSeasons.collectAsState(); val now by vm.seasonsNow.collectAsState()
    val seasons = remember(every, now) { now + every.filter { it !in now } }
    val art = remember(home.rows) { val all = home.rows.flatMap { it.items }.distinctBy { it.id }; Cinemeta.genres.associateWith { g -> all.firstOrNull { it.genres.firstOrNull() == g } ?: all.firstOrNull { g in it.genres } } }
    LazyVerticalGrid(GridCells.Fixed(2), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = BarSpace), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (recent.isNotEmpty()) item(span = { GridItemSpan(2) }) {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Recent", Modifier.weight(1f).padding(start = 4.dp), style = MaterialTheme.typography.titleMedium)
                    Text("Clear", Modifier.clip(RoundedCornerShape(10.dp)).clickable { vm.settings.recentSearches = emptyList(); tick++ }.padding(8.dp), style = MaterialTheme.typography.labelLarge, color = Palette.Muted)
                }
                FlowRow(Modifier.padding(top = 4.dp, bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { recent.take(8).forEach { r -> Chip(r, false) { vm.search(r, submit = true) } } }
            }
        }
        if (seasons.isNotEmpty()) {
            item(span = { GridItemSpan(2) }) { Text("Seasons", Modifier.padding(start = 4.dp, top = 4.dp), style = MaterialTheme.typography.titleMedium) }
            items(seasons.size) { i -> SeasonTile(seasons[i]) { vm.openSeason(seasons[i]) } }
        }
        item(span = { GridItemSpan(2) }) { Text("Browse", Modifier.padding(start = 4.dp, top = 4.dp), style = MaterialTheme.typography.titleMedium) }
        itemsIndexedGrid(Cinemeta.genres) { i, g ->
            Box(Modifier.fillMaxWidth().height(92.dp).clip(RoundedCornerShape(18.dp)).background(genreTints[i % genreTints.size]).clickable { vm.openBrowse("movie", g) }) {
                art[g]?.let { AsyncImage(it.poster, null, Modifier.align(Alignment.CenterEnd).padding(end = 6.dp).width(46.dp).height(69.dp).graphicsLayer { rotationZ = 12f; translationY = 34f }.clip(RoundedCornerShape(8.dp)), contentScale = ContentScale.Crop) }
                Text(g, Modifier.padding(14.dp), style = MaterialTheme.typography.titleMedium.copy(fontSize = 16.sp), color = Color.White, maxLines = 1, softWrap = false)
            }
        }
    }
}

private fun <T> androidx.compose.foundation.lazy.grid.LazyGridScope.itemsIndexedGrid(l: List<T>, content: @Composable (Int, T) -> Unit) = items(l.size) { content(it, l[it]) }

@Composable
private fun PosterGrid(items: List<Title>, state: androidx.compose.foundation.lazy.grid.LazyGridState = rememberLazyGridState(), onClick: (Title) -> Unit) {
    LazyVerticalGrid(GridCells.Adaptive(100.dp), state = state, contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = BarSpace), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        items(items, key = { it.id }) { t -> Poster(t) { onClick(t) } }
    }
}

@Composable
private fun BrowseScreen(vm: StreamViewModel, b: BrowseState) {
    val grid = rememberLazyGridState()
    val nearEnd by remember { derivedStateOf { val l = grid.layoutInfo; l.totalItemsCount > 0 && (l.visibleItemsInfo.lastOrNull()?.index ?: 0) > l.totalItemsCount - 9 } }
    LaunchedEffect(nearEnd, b.items.size) { if (nearEnd) vm.moreBrowse() }
    Column(Modifier.fillMaxSize().background(Palette.Ink).statusBarsPadding()) {
        Row(Modifier.padding(start = 8.dp, top = 8.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", Modifier.clip(CircleShape).clickable { vm.browse.value = null }.padding(12.dp))
            Text(b.genre ?: "Popular", Modifier.weight(1f).padding(start = 4.dp), style = MaterialTheme.typography.headlineSmall)
        }
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item { Chip("Films", b.type == "movie") { vm.openBrowse("movie", b.genre, b.list) } }
            item { Chip("Series", b.type == "series") { vm.openBrowse("series", b.genre, b.list) } }
            item { Spacer(Modifier.width(6.dp)) }
            item { Chip("Popular", b.list == "top") { vm.openBrowse(b.type, b.genre, "top") } }
            item { Chip("Best rated", b.list == "imdbRating") { vm.openBrowse(b.type, b.genre, "imdbRating") } }
        }
        if (b.items.isEmpty()) { if (b.failed) Notice("Couldn't load this list.", "Try again") { vm.openBrowse(b.type, b.genre, b.list) } else if (b.loading) Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Palette.Tally) } else Notice("Nothing here", null) }
        else PosterGrid(b.items, grid) { vm.open(it) }
    }
}

// ================================================================== library

@Composable
private fun LibraryScreen(vm: StreamViewModel, nav: StreamNav) {
    var which by rememberSaveable { mutableIntStateOf(0) }
    val h by vm.home.collectAsState()
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Text("Library", Modifier.padding(start = 20.dp, top = 16.dp), style = MaterialTheme.typography.headlineMedium)
        LazyRow(Modifier.padding(vertical = 14.dp), contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            itemsIndexed(listOf("Watchlist", "TorBox", "Coming up", "Downloads", "History")) { i, l -> Chip(l, which == i) { which = i } }
        }
        if (which == 1) { OwnLibrary(vm, nav); return@Column }
        if (which == 2) { ComingUp(vm); return@Column }
        if (which == 3) { DownloadsList(vm, nav); return@Column }
        @Suppress("UNUSED_EXPRESSION") h
        val items = if (which == 0) vm.library.watchlist() else vm.library.history().map { it.title }.distinctBy { it.id }
        if (items.isEmpty()) Notice(if (which == 0) "Nothing saved yet. Tap My list on anything that looks good." else "Nothing watched yet", null)
        else PosterGrid(items) { vm.open(it) }
    }
}

/** When the next episodes of your series air. */
@Composable
private fun ComingUp(vm: StreamViewModel) {
    val l by vm.upcoming.collectAsState()
    LaunchedEffect(Unit) { vm.loadUpcoming() }
    val list = l
    when {
        list == null -> Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Palette.Tally) }
        list.isEmpty() -> Notice("No dated episodes for the series you follow", null)
        else -> LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = BarSpace), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(list, key = { it.title.id }) { u ->
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Palette.Night).clickable { vm.open(u.title) }.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    AsyncImage(u.title.poster, null, Modifier.width(48.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(8.dp)).background(Palette.Dusk), contentScale = ContentScale.Crop)
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text(u.title.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${u.episode.code} · ${u.episode.name}", style = MaterialTheme.typography.bodySmall, color = Palette.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Text(whenAirs(u.episode.released), Modifier.padding(start = 10.dp), style = MaterialTheme.typography.labelLarge, color = Palette.TallyText)
                }
            }
        }
    }
}

internal fun whenAirs(t: Long): String {
    val z = java.time.ZoneId.systemDefault()
    val d = java.time.Instant.ofEpochMilli(t).atZone(z).toLocalDate(); val days = java.time.temporal.ChronoUnit.DAYS.between(java.time.LocalDate.now(z), d)
    return when { days <= 0L -> "Today"; days == 1L -> "Tomorrow"; days < 7 -> d.format(java.time.format.DateTimeFormatter.ofPattern("EEEE", java.util.Locale.UK)); days < 300 -> d.format(java.time.format.DateTimeFormatter.ofPattern("d MMM", java.util.Locale.UK)); else -> d.format(java.time.format.DateTimeFormatter.ofPattern("MMM yyyy", java.util.Locale.UK)) }
}

@Composable
private fun DownloadsList(vm: StreamViewModel, nav: StreamNav) {
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { kotlinx.coroutines.delay(2000); tick++ } }
    @Suppress("UNUSED_EXPRESSION") tick
    val items = vm.downloads.all()
    if (items.isEmpty()) { Notice("No downloads", null); Hint("Open a film or episode and tap Download to watch it offline."); return }
    LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = BarSpace)) {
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


// ================================================================== first run

/** One step: an addon link. A TorBox key is only for addons that send plain torrents, so it stays out of the way. */
@Composable
private fun SetupScreen(vm: StreamViewModel, onSkip: () -> Unit) {
    val home by vm.home.collectAsState()
    val art = remember(home.rows) { home.rows.firstOrNull()?.items?.firstOrNull { it.background != null } }
    val mood = ArtColor.from(art?.poster)
    Box(Modifier.fillMaxSize().background(Palette.Ink)) {
        AsyncImage(art?.background, null, Modifier.fillMaxWidth().height(420.dp), contentScale = ContentScale.Crop)
        Box(Modifier.fillMaxWidth().height(420.dp).background(Brush.verticalGradient(0f to mood.copy(alpha = 0.55f), 1f to Palette.Ink)))
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).statusBarsPadding().navigationBarsPadding().padding(24.dp)) {
            Spacer(Modifier.height(150.dp))
            Text("Zapline Stream", style = MaterialTheme.typography.displaySmall, color = Color.White)
            Text("Paste your addon link and press play on anything.", Modifier.padding(top = 8.dp, bottom = 26.dp), style = MaterialTheme.typography.bodyLarge, color = Color(0xCCFFFFFF))
            SourcesEditor(vm, "Connect")
            Text("Look around first", Modifier.fillMaxWidth().padding(top = 10.dp).clip(RoundedCornerShape(20.dp)).clickable(onClick = onSkip).padding(16.dp), textAlign = TextAlign.Center, color = Palette.Muted, style = MaterialTheme.typography.labelLarge)
        }
    }
}

/** Where sources come from: Stremio addon links, already set up with the viewer's debrid service. */
@Composable
internal fun SourcesEditor(vm: StreamViewModel, button: String = "Check and save", onSaved: () -> Unit = {}) {
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val clip = androidx.compose.ui.platform.LocalClipboardManager.current
    var text by remember { mutableStateOf(vm.settings.addons.joinToString("\n")) }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    var names by remember { mutableStateOf<List<String>>(emptyList()) }
    var showKey by remember { mutableStateOf(vm.settings.torboxKey.isNotBlank()) }
    val incoming by vm.incomingAddon.collectAsState()
    LaunchedEffect(Unit) { names = vm.addonNames() }
    // Tapped "Install" on an addon's own page: its link lands here.
    LaunchedEffect(incoming) { incoming?.let { l -> if (l !in text) text = (text.trim() + "\n" + l).trim(); vm.incomingAddon.value = null } }
    fun save() {
        if (busy) return
        busy = true; problem = null
        scope.launch { problem = vm.saveAddons(text); names = vm.addonNames(); busy = false; if (problem == null && names.isNotEmpty()) onSaved() }
    }
    if (names.isNotEmpty()) Row(Modifier.padding(bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Default.Check, null, Modifier.size(18.dp), tint = Palette.Tally)
        Text("Using ${names.joinToString(", ")}", Modifier.padding(start = 6.dp), style = MaterialTheme.typography.bodySmall, color = Palette.TallyText)
    }
    Field(text, { text = it }, "https://…/manifest.json", singleLine = false)
    Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        PrimaryButton(if (busy) "Checking…" else button, ::save, Modifier.weight(1f), enabled = text.isNotBlank() && !busy)
        Row(Modifier.height(52.dp).clip(RoundedCornerShape(26.dp)).background(Palette.Dusk).clickable { clip.getText()?.text?.trim()?.let { t -> if (t.isNotEmpty() && t !in text) text = (text.trim() + "\n" + t).trim() } }.padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.ContentPaste, null, Modifier.size(18.dp)); Text("Paste", Modifier.padding(start = 8.dp), style = MaterialTheme.typography.titleSmall)
        }
    }
    problem?.let { Text(it, Modifier.padding(top = 10.dp), style = MaterialTheme.typography.bodySmall, color = Palette.Alert) }
    Hint("MediaFusion, Torrentio, Comet, AIOStreams or any other Stremio addon, set up with your debrid service on its own page. Pressing Install there opens it here. Several links can go one per line.")
    if (!showKey) Text("Add my TorBox key", Modifier.padding(top = 8.dp).clip(RoundedCornerShape(10.dp)).clickable { showKey = true }.padding(vertical = 8.dp), style = MaterialTheme.typography.labelLarge, color = Palette.TallyText)
    else TorBoxKey(vm)
}

@Composable
internal fun TorBoxKey(vm: StreamViewModel) {
    var key by remember { mutableStateOf(vm.settings.torboxKey) }
    val acc by vm.account.collectAsState()
    val err by vm.accountError.collectAsState()
    Label("TorBox API key (optional)")
    Row(verticalAlignment = Alignment.CenterVertically) {
        Field(key, { key = it }, "From torbox.app → Settings", Modifier.weight(1f), secret = true)
        Text("Save", Modifier.padding(start = 8.dp).clip(RoundedCornerShape(16.dp)).background(Palette.Dusk).clickable { vm.saveKey(key) }.padding(horizontal = 16.dp, vertical = 13.dp), style = MaterialTheme.typography.labelLarge)
    }
    acc?.let { Text(it, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = Palette.TallyText) }
    err?.let { Text(it, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = Palette.Alert) }
    Hint("With it, Zapline plays what you put in your own TorBox, and opens torrents from addons that don't send ready links. It's on torbox.app under Settings, and stays on this phone.")
}
