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

/** A film or series: its artwork sets the colour of the whole page. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TitleScreen(vm: StreamViewModel, st: TitleState, nav: StreamNav, onPerson: (String) -> Unit) {
    var showSources by remember { mutableStateOf(false) }
    val d = st.detail
    Box(Modifier.fillMaxSize().background(Palette.Ink)) {
        if (d == null) {
            if (st.error != null) Notice(st.error, "Back") { vm.title.value = null }
            else Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Palette.Tally) }
        } else {
            val t = d.title
            val mood = ArtColor.from(t.poster)
            var inList by remember(t.id) { mutableStateOf(vm.library.inWatchlist(t.id)) }
            var more by remember(t.id) { mutableStateOf(false) }
            LazyColumn(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to mood, 0.75f to Palette.Ink)), contentPadding = PaddingValues(bottom = 40.dp)) {
                item(key = "art") {
                    Box(Modifier.fillMaxWidth().aspectRatio(0.92f)) {
                        AsyncImage(t.background ?: t.poster, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color(0x66000000), 0.25f to Color.Transparent, 0.55f to Color.Transparent, 1f to androidx.compose.ui.graphics.lerp(mood, Palette.Ink, 0.42f))))
                        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            if (t.logo != null) AsyncImage(t.logo, t.name, Modifier.fillMaxWidth(0.76f).height(104.dp), contentScale = ContentScale.Fit, alignment = Alignment.BottomCenter)
                            else Text(t.name, style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                        }
                    }
                }
                item(key = "main") {
                    Column(Modifier.background(Brush.verticalGradient(listOf(androidx.compose.ui.graphics.lerp(mood, Palette.Ink, 0.42f), Color.Transparent))).padding(horizontal = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(listOfNotNull(t.year, d.runtimeMin?.let { if (it >= 60) "${it / 60}h ${it % 60}m" else "$it min" }, t.rating?.let { "★ $it" }).joinToString("   ·   "),
                            Modifier.padding(top = 14.dp), style = MaterialTheme.typography.labelLarge, color = Color.White)
                        Text(t.genres.take(4).joinToString(", "), Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall, color = Color(0xB3FFFFFF), maxLines = 1)
                        PlayArea(vm, st, nav, onSources = { showSources = true })
                        Row(Modifier.padding(top = 12.dp).fillMaxWidth()) {
                            IconAction(if (inList) Icons.Default.Check else Icons.Default.Add, if (inList) "Saved" else "My list", lit = inList) { inList = vm.toggleWatchlist(t) }
                            IconAction(Icons.Default.Tune, "Sources") { showSources = true }
                            DownloadButton(vm, st, nav)
                            d.trailerYoutube?.let { yt -> IconAction(Icons.Outlined.Movie, "Trailer") { nav.openUrl("https://www.youtube.com/watch?v=$yt") } }
                        }
                        DownloadNote(vm, st)
                        t.description?.let { Text(it, Modifier.padding(top = 14.dp).fillMaxWidth().clickable { more = !more }, style = MaterialTheme.typography.bodyMedium, color = Color(0xD9FFFFFF), maxLines = if (more) 40 else 4, overflow = TextOverflow.Ellipsis) }
                    }
                }
                if (d.cast.isNotEmpty() || d.director.isNotEmpty()) item(key = "people") {
                    LazyRow(Modifier.padding(top = 16.dp), contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(d.director.take(2).map { it to "Director" } + d.cast.take(10).map { it to "Cast" }) { (name, role) ->
                            Column(Modifier.clip(RoundedCornerShape(14.dp)).background(Color(0x1FFFFFFF)).clickable { onPerson(name) }.padding(horizontal = 14.dp, vertical = 9.dp)) {
                                Text(name, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                                Text(role, style = MaterialTheme.typography.labelSmall, color = Color(0x99FFFFFF))
                            }
                        }
                    }
                }
                if (t.isSeries) {
                    val eps = d.episodes.filter { it.season == st.season }
                    item(key = "seasons") {
                        Column(Modifier.padding(top = 26.dp)) {
                            d.episodes.filter { it.season > 0 && it.released > System.currentTimeMillis() }.minByOrNull { it.released }?.let { n ->
                                Text("${n.code} airs ${whenAirs(n.released).replaceFirstChar { c -> if (c == 'T') c.lowercaseChar() else c }}", Modifier.padding(start = 20.dp, bottom = 12.dp), style = MaterialTheme.typography.labelLarge, color = Palette.TallyText)
                            }
                            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(d.seasons) { s -> Chip(if (s == 0) "Specials" else "Season $s", st.season == s) { vm.pickSeason(s) } }
                            }
                            Spacer(Modifier.height(8.dp))
                        }
                    }
                    items(eps, key = { it.code }) { e -> EpisodeRow(vm, d, e, e == st.episode) {
                        vm.pickEpisode(e)
                        nav.play(vm.queueFor(d, e), 0)
                    } }
                }
                if (st.moreLike.isNotEmpty()) item(key = "morelike") {
                    RowHeader("More like this")
                    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(st.moreLike, key = { it.id }) { m -> Poster(m, Modifier.width(118.dp), caption = false) { vm.open(m) } }
                    }
                }
            }
            Box(Modifier.statusBarsPadding().padding(12.dp).clip(CircleShape).background(Color(0x80000000)).clickable { vm.title.value = null }.padding(11.dp)) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White)
            }
            if (showSources) SourcesSheet(vm, st, nav) { showSources = false }
        }
    }
}

/** The big Play button, how far you got, and which version it will play. */
@Composable
private fun PlayArea(vm: StreamViewModel, st: TitleState, nav: StreamNav, onSources: () -> Unit) {
    val d = st.detail ?: return
    val best = st.sources?.best
    val prog = vm.library.progress(d.title.id, st.episode?.season, st.episode?.episode)
    val resume = prog != null && !prog.finished && prog.positionMs > 60_000
    val enabled = st.episode != null || !d.title.isSeries
    val label = (if (resume) "Resume" else "Play") + (st.episode?.let { " ${it.code}" } ?: "")
    Column(Modifier.padding(top = 18.dp)) {
        Box(Modifier.fillMaxWidth().height(56.dp).clip(RoundedCornerShape(28.dp)).background(if (enabled) Color.White else Color(0x33FFFFFF)).clickable(enabled = enabled) { nav.play(vm.queueFor(d, st.episode), 0) }) {
            if (resume) Box(Modifier.fillMaxWidth(prog!!.fraction).fillMaxHeight().background(androidx.compose.ui.graphics.lerp(Color.White, Palette.Tally, 0.55f)))
            Row(Modifier.align(Alignment.Center), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.PlayArrow, null, tint = Color.Black)
                Text(label, Modifier.padding(start = 6.dp), style = MaterialTheme.typography.titleMedium, color = Color.Black)
                if (resume) Text("  ${((prog!!.durationMs - prog.positionMs) / 60_000)} min left", style = MaterialTheme.typography.labelLarge, color = Color(0x99000000))
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 10.dp).clip(RoundedCornerShape(10.dp)).clickable(onClick = onSources).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
            when {
                st.sourcesLoading -> { CircularProgressIndicator(Modifier.size(14.dp), color = Palette.Tally, strokeWidth = 2.dp); Text("  Finding the best version…", style = MaterialTheme.typography.bodySmall, color = Color(0xB3FFFFFF)) }
                st.sourcesError != null -> Text(st.sourcesError, style = MaterialTheme.typography.bodySmall, color = Palette.Alert, textAlign = TextAlign.Center)
                best != null -> {
                    if (best.instant) Icon(Icons.Default.Bolt, null, Modifier.size(16.dp), tint = Palette.Tally)
                    Text(" ${best.label()}", style = MaterialTheme.typography.bodySmall, color = Palette.TallyText, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    Text(if (st.ready) "  · ready" else "  · ${best.availability().lowercase()}", style = MaterialTheme.typography.bodySmall, color = Color(0xB3FFFFFF), maxLines = 1)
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
            .background(if (selected) Color(0x24FFFFFF) else Color.Transparent).clickable(enabled = !upcoming, onClick = onClick).padding(8.dp),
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


