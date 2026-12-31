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

/** Every source, best first, in plain words. Picking one plays it (the rest stay as fallbacks). */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun SourcesSheet(vm: StreamViewModel, st: TitleState, nav: StreamNav, onClose: () -> Unit) {
    val d = st.detail ?: return
    var filter by remember { mutableStateOf("All") }
    var showHidden by remember { mutableStateOf(false) }
    var page by remember { mutableStateOf<OwnPage?>(null) }
    ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Palette.Night) {
        page?.let { p -> OwnPages(vm, st, p) { page = it }; return@ModalBottomSheet }
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Sources" + (st.episode?.let { " · ${it.code}" } ?: ""), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                Box(Modifier.clip(CircleShape).clickable { vm.loadSources(refresh = true) }.padding(8.dp)) { Icon(Icons.Default.Refresh, "Search again", tint = Palette.Muted) }
            }
            FlowRow(Modifier.padding(vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("All", "Instant", "4K", "1080p").forEach { f -> Chip(f, filter == f) { filter = f } }
            }
            OwnLinked(vm, st) { page = it }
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
                    LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false)) {
                        itemsIndexed(ok, key = { _, s -> s.key }) { i, s ->
                            SourceRow(s, i == 0 && filter == "All") {
                                onClose()
                                nav.play(vm.queueFor(d, st.episode, start = s), 0)
                            }
                        }
                        if (ok.isEmpty()) item { Text(noneOf(filter, hidden), Modifier.padding(16.dp), color = Palette.Muted) }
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

/** Why a filter shows nothing: whether the addon sent none, or some were left out. */
internal fun noneOf(filter: String, hidden: List<Picker.Ranked>): String {
    val n = hidden.count { val h = it.source.release.height; if (filter == "4K") h >= 2000 else h in 1000..1999 }
    return when {
        filter != "4K" && filter != "1080p" -> "Nothing matches this filter."
        n > 0 -> "Your addon sent $n in $filter, but ${if (n == 1) "it was" else "they were"} left out. Below you can see why."
        else -> "Your addon hasn't sent a $filter version of this. New releases can take a while to reach it, and some addons limit the qualities or how many they send: that's set on the addon's own page."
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
        Text(listOfNotNull(s.availability(), s.release.codec, s.origin.takeIf { s.own?.linked != false }).joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = if (instant) Palette.TallyText else Palette.Muted)
        Text(s.title, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.labelSmall, color = Palette.Faint, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** The download of what the title page's Play button plays. */
@Composable
private fun kept(vm: StreamViewModel, st: TitleState): Pair<String, Kept?>? {
    val d = st.detail ?: return null
    if (d.title.isSeries && st.episode == null) return null
    val key = Target(d, st.episode).key; val all by vm.downloads.items.collectAsState()
    return key to all.firstOrNull { it.key == key }
}

@Composable
internal fun RowScope.DownloadButton(vm: StreamViewModel, st: TitleState, nav: StreamNav) {
    val (key, k) = kept(vm, st) ?: return; val live by vm.downloads.live.collectAsState(); var open by remember { mutableStateOf(false) }
    when (vm.downloads.state(k)) {
        Downloads.State.DONE -> IconAction(Icons.Default.DownloadDone, "Downloaded", lit = true) { open = true }
        Downloads.State.RUNNING -> IconAction(Icons.Default.Download, live[key]?.let { "${(it.part * 100).toInt()}%" } ?: "Waiting", lit = true) { open = true }
        Downloads.State.PAUSED -> IconAction(Icons.Default.Download, "Paused") { open = true }
        Downloads.State.FAILED -> IconAction(Icons.Default.Download, "Failed") { open = true }
        else -> IconAction(Icons.Default.Download, "Download") { nav.askNotifications(); vm.download() }
    }
    if (open && k != null) KeptSheet(vm, nav, k, onPage = false) { open = false }
}

@Composable
internal fun RowScope.IconAction(icon: ImageVector, label: String, lit: Boolean = false, onClick: () -> Unit) {
    Column(Modifier.weight(1f).clip(RoundedCornerShape(14.dp)).clickable(onClick = onClick).padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(icon, label, Modifier.size(26.dp), tint = if (lit) Palette.Tally else Palette.Text)
        Text(label, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.labelMedium, color = if (lit) Palette.TallyText else Palette.Muted,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun DownloadNote(vm: StreamViewModel, st: TitleState) {
    val (_, k) = kept(vm, st) ?: return; val live by vm.downloads.live.collectAsState(); val note by vm.downloadNote.collectAsState()
    val text = when (vm.downloads.state(k)) {
        Downloads.State.DONE -> "On your phone. It's under Downloads, and plays without a connection."
        Downloads.State.NONE -> note
        Downloads.State.FAILED -> k?.failed
        Downloads.State.RUNNING -> live[k?.key]?.note
        else -> null
    } ?: return
    Text(text, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = Palette.Muted, maxLines = 3)
}
