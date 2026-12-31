package com.zapline.iptv.stream

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AirplanemodeActive
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.zapline.iptv.ui.Palette
import java.io.File

/** The episode's own picture, else the film's. */
internal fun keptPicture(k: Kept) = if (k.season != null) "https://episodes.metahub.space/${k.title.id}/${k.season}/${k.episode}/w780.jpg" else k.title.background ?: k.title.poster

private fun size(b: Long) = Source.sizeLabel(b) ?: "0 GB"

// ================================================================== the tab and the offline screen

@Composable
internal fun DownloadsScreen(vm: StreamViewModel, nav: StreamNav) {
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Text("Downloads", Modifier.padding(start = 20.dp, top = 16.dp, bottom = 12.dp), style = MaterialTheme.typography.headlineMedium)
        KeptList(vm, nav, Modifier.weight(1f), offline = false)
    }
}

/** Only what's on the phone. Comes up by itself without a connection, or when it's switched on. */
@Composable
internal fun OfflineScreen(vm: StreamViewModel, nav: StreamNav, why: StreamViewModel.Offline) {
    Column(Modifier.fillMaxSize().background(Palette.Ink).statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("zapline", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall, color = Color.White)
            Row(Modifier.clip(RoundedCornerShape(16.dp)).background(Palette.Dusk).padding(horizontal = 12.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.AirplanemodeActive, null, Modifier.size(16.dp), tint = Palette.Tally); Text("Offline", Modifier.padding(start = 6.dp), style = MaterialTheme.typography.labelLarge)
            }
        }
        val back = why == StreamViewModel.Offline.BACK
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).clip(RoundedCornerShape(16.dp)).background(if (back) Palette.Tally.copy(alpha = 0.18f) else Palette.Night).padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(when (why) { StreamViewModel.Offline.CHOSEN -> "Offline mode is on. Everything here is on your phone."; StreamViewModel.Offline.BACK -> "You're connected again."; else -> "No connection. Everything here is on your phone." }, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = Palette.Text)
            Text(when (why) { StreamViewModel.Offline.CHOSEN -> "Turn off"; else -> "Open everything" }, Modifier.clip(RoundedCornerShape(14.dp)).clickable { vm.leaveOffline() }.padding(horizontal = 12.dp, vertical = 9.dp), style = MaterialTheme.typography.labelLarge, color = Palette.TallyText)
        }
        KeptList(vm, nav, Modifier.weight(1f), offline = true)
    }
}

@Composable
private fun KeptList(vm: StreamViewModel, nav: StreamNav, modifier: Modifier, offline: Boolean) {
    val all by vm.downloads.items.collectAsState(); val live by vm.downloads.live.collectAsState(); val home by vm.home.collectAsState()
    var sheet by remember { mutableStateOf<String?>(null) }; var storage by remember { mutableStateOf(false) }; var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(all.any { it.dm >= 0 && !it.done }) { while (vm.downloads.items.value.any { it.dm >= 0 && !it.done && it.failed == null }) { vm.downloads.settle(); kotlinx.coroutines.delay(2_000) } }
    val play: (Kept) -> Unit = { k -> vm.playKept(k) { nav.play(it, 0) } }
    // Read again whenever something was watched.
    val carry = remember(all, home.upNext, tick) { Kept.carryOn(all.filter { vm.downloads.state(it) == Downloads.State.DONE }, vm::progressOf) }
    val coming = all.filter { !it.done }.sortedBy { it.added }; val here = all.filter { it.done }.sortedWith(Kept.order)
    LazyColumn(modifier.fillMaxWidth(), contentPadding = PaddingValues(bottom = if (offline) 40.dp else BarSpace)) {
        // Always the first one, so a row that turns up after watching something comes into view under it, not out of sight above.
        item(key = "top") { if (offline) Spacer(Modifier.height(1.dp)) else Column { StorageRow(vm, all) { storage = true }
            Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 6.dp)) { Toggle("Offline mode", "Show only what's on this phone, and use no internet.", false) { vm.setOfflineMode(true) } } } }
        if (carry.isNotEmpty()) item(key = "carry") {
            RowHeader("Continue watching")
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                items(carry, key = { it.key }) { k -> val w = vm.progressOf(k); UpNextCard(UpNext(k.title, k.season, k.episode, k.episodeName, w?.positionMs ?: 0, w?.fraction ?: 0f, w == null || w.finished), onInfo = { sheet = k.key }, onRemove = { vm.removeFromContinue(k.title.id); tick++ }) { play(k) } }
            }
        }
        if (coming.isNotEmpty()) { item(key = "h:coming") { RowHeader("Downloading") }; items(coming, key = { it.key }) { k -> ComingRow(vm, k, live[k.key]) { sheet = k.key } } }
        here.filter { it.season != null }.groupBy { it.title.id }.forEach { (id, eps) ->
            item(key = "h:$id") { RowHeader(eps[0].title.name) { Text(listOf(if (eps.size == 1) "1 episode" else "${eps.size} episodes", size(eps.sumOf { it.size })).joinToString(" · "), Modifier.padding(end = 8.dp), style = MaterialTheme.typography.labelMedium, color = Palette.Muted) } }
            items(eps, key = { it.key }) { k -> KeptRow(vm, k, home.upNext, tick, { sheet = k.key }) { play(k) } }
        }
        val films = here.filter { it.season == null }
        if (films.isNotEmpty()) { item(key = "h:films") { RowHeader("Films") }; items(films, key = { it.key }) { k -> KeptRow(vm, k, home.upNext, tick, { sheet = k.key }) { play(k) } } }
        if (all.isEmpty()) item(key = "none") { Notice(if (offline) "Nothing is downloaded yet. When you're connected, open a film or episode and tap Download." else "Nothing downloaded yet. Open a film or episode and tap Download to watch it without a connection.", null) }
        if (offline) item(key = "storage") { RowHeader("Storage"); StorageRow(vm, all) { storage = true } }
    }
    sheet?.let { key -> all.firstOrNull { it.key == key }?.let { k -> KeptSheet(vm, nav, k, onPage = !offline) { sheet = null; tick++ } } ?: run { sheet = null } }
    if (storage) StorageSheet(vm) { storage = false }
}

// ================================================================== rows

@Composable
private fun Bar(part: Float, modifier: Modifier = Modifier) = Box(modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(Color(0x33FFFFFF))) { Box(Modifier.fillMaxWidth(part.coerceIn(0f, 1f)).fillMaxHeight().background(Palette.Tally)) }

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Shell(k: Kept, onClick: () -> Unit, onLong: () -> Unit, overlay: @Composable () -> Unit = {}, trailing: @Composable () -> Unit, text: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).clip(RoundedCornerShape(16.dp)).background(Palette.Night).combinedClickable(onClick = onClick, onLongClick = onLong).padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(112.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(10.dp)).background(Palette.Dusk), contentAlignment = Alignment.Center) {
            Icon(Icons.Default.Movie, null, Modifier.size(22.dp), tint = Palette.Faint)
            AsyncImage(keptPicture(k), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop); overlay()
        }
        Column(Modifier.weight(1f).padding(start = 12.dp)) { text() }
        trailing()
    }
}

@Composable
private fun name(k: Kept) = Text(if (k.season != null) "${k.episode}. ${k.episodeName ?: "Episode ${k.episode}"}" else k.title.name, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)

@Composable
private fun RoundButton(icon: ImageVector, label: String, onClick: () -> Unit) = Box(Modifier.padding(start = 4.dp).clip(CircleShape).clickable(onClick = onClick).padding(10.dp)) { Icon(icon, label, Modifier.size(22.dp), tint = Palette.Muted) }

@Composable
private fun KeptRow(vm: StreamViewModel, k: Kept, watched: Any?, tick: Int, onMore: () -> Unit, onPlay: () -> Unit) {
    val w = remember(k.key, watched, tick) { vm.progressOf(k) }; val gone = vm.downloads.state(k) == Downloads.State.MISSING; val part = w != null && !w.finished && w.positionMs > 60_000
    Shell(k, if (gone) onMore else onPlay, onMore, overlay = {
        if (!gone) Icon(Icons.Default.PlayArrow, "Play ${k.title.name}${k.code?.let { " $it" } ?: ""}", Modifier.size(32.dp).clip(CircleShape).background(Color(0xE6FFFFFF)).padding(6.dp), tint = Color.Black)
    }, trailing = { RoundButton(Icons.Default.MoreVert, "More about ${k.title.name}${k.code?.let { " $it" } ?: ""}", onMore) }) {
        name(k)
        Text(listOfNotNull(k.code, when { gone -> "The file isn't there any more"; w?.finished == true -> "Watched"; part -> "${((w!!.durationMs - w.positionMs) / 60_000).coerceAtLeast(1)} min left"; else -> null }, size(k.size)).joinToString(" · "), Modifier.padding(top = 3.dp), style = MaterialTheme.typography.bodySmall, color = if (gone) Palette.Alert else Palette.Muted, maxLines = 2)
        if (part) Bar(w!!.fraction, Modifier.padding(top = 7.dp))
    }
}

@Composable
private fun ComingRow(vm: StreamViewModel, k: Kept, l: Downloads.Live?, onMore: () -> Unit) {
    val st = vm.downloads.state(k); val part = l?.part ?: if (k.size > 0) k.part.length().toFloat() / k.size else 0f
    Shell(k, onMore, onMore, trailing = { when { k.dm >= 0 -> {}; st == Downloads.State.RUNNING -> RoundButton(Icons.Default.Pause, "Pause") { vm.downloads.pause(k.key) }; else -> RoundButton(if (st == Downloads.State.FAILED) Icons.Default.Refresh else Icons.Default.PlayArrow, "Carry on") { vm.downloads.resume(k.key) } } }) {
        name(k); if (k.season != null) Text("${k.title.name} · ${k.code}", style = MaterialTheme.typography.bodySmall, color = Palette.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(when (st) {
            Downloads.State.FAILED -> k.failed!!; Downloads.State.PAUSED -> "Paused · ${(part * 100).toInt()}%"
            else -> l?.let { x -> x.note ?: listOfNotNull("${(x.part * 100).toInt()}% of ${size(x.total)}", x.perSecond.takeIf { it > 0 }?.let { "%.0f Mbps".format(it * 8 / 1e6) }, x.perSecond.takeIf { it > 0 && x.total > 0 }?.let { left((x.total - x.bytes) / it) }).joinToString(" · ") } ?: "Waiting for its turn"
        }, Modifier.padding(top = 3.dp), style = MaterialTheme.typography.bodySmall, color = if (st == Downloads.State.FAILED) Palette.Alert else Palette.Muted, maxLines = 3)
        if (part > 0f) Bar(part, Modifier.padding(top = 7.dp))
    }
}
private fun left(s: Long) = if (s < 60) "under a minute" else if (s < 3600) "${s / 60} min left" else "${s / 3600}h ${s % 3600 / 60}m left"

// ================================================================== one download

@Composable
private fun Line(icon: ImageVector, title: String, body: String? = null, onClick: () -> Unit) = Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable(onClick = onClick).padding(horizontal = 8.dp, vertical = 13.dp), verticalAlignment = Alignment.CenterVertically) {
    Icon(icon, null, Modifier.size(22.dp), tint = Palette.Muted)
    Column(Modifier.padding(start = 16.dp)) { Text(title, style = MaterialTheme.typography.titleSmall); body?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Palette.Muted) } }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun KeptSheet(vm: StreamViewModel, nav: StreamNav, k: Kept, onPage: Boolean, onClose: () -> Unit) {
    val d = vm.downloads; val st = d.state(k); val w = vm.progressOf(k); val at = w?.takeIf { !it.finished && it.positionMs > 60_000 }?.positionMs; var sure by remember { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Palette.Night) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).navigationBarsPadding().padding(bottom = 16.dp)) {
            Text(k.title.name + (k.code?.let { " · $it" } ?: ""), Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.titleLarge)
            Text(listOfNotNull(k.episodeName, k.label.ifEmpty { null }).joinToString("\n"), Modifier.padding(start = 8.dp, end = 8.dp, top = 4.dp, bottom = 10.dp), style = MaterialTheme.typography.bodySmall, color = Palette.Muted)
            fun go(fromStart: Boolean) { onClose(); vm.playKept(k, fromStart) { nav.play(it, 0) } }
            when (st) {
                Downloads.State.DONE -> {
                    Line(Icons.Default.PlayArrow, if (at != null) "Carry on from ${at / 60_000} min" else "Play") { go(false) }
                    if (at != null) Line(Icons.Default.Replay, "Play from the start") { go(true) }
                    Line(Icons.AutoMirrored.Filled.OpenInNew, "Play with another app") { nav.openFile(File(k.file)) }
                }
                Downloads.State.RUNNING -> if (k.dm < 0) Line(Icons.Default.Pause, "Pause") { d.pause(k.key) }
                Downloads.State.PAUSED -> Line(Icons.Default.PlayArrow, "Carry on downloading") { d.resume(k.key) }
                Downloads.State.FAILED -> Line(Icons.Default.Refresh, "Try again", k.failed) { d.resume(k.key) }
                else -> Line(Icons.Default.Refresh, "Download it again", "The file isn't there any more.") { d.resume(k.key); vm.fillIn() }
            }
            if (onPage && !Shelf.isLoose(k.title.id)) Line(Icons.Default.Movie, "Open its page") { onClose(); vm.open(k.title.type, k.title.id, k.season, k.episode) }
            Line(Icons.Default.DeleteOutline, if (sure) "Tap again to delete it" else if (k.done) "Delete" else "Cancel and delete", size(if (k.done) k.size else k.part.length()) + if (k.done) " will be freed" else " so far") { if (sure) { d.remove(k.key); onClose() } else sure = true }
            Row(Modifier.padding(start = 8.dp, end = 8.dp, top = 10.dp)) { Icon(Icons.Default.Folder, null, Modifier.size(18.dp), tint = Palette.Faint)
                Text("${d.placeOf(k)?.where ?: File(k.file).parent}/${File(k.file).name}", Modifier.padding(start = 10.dp), style = MaterialTheme.typography.bodySmall, color = Palette.Faint) }
        }
    }
}

// ================================================================== storage

@Composable
private fun StorageRow(vm: StreamViewModel, all: List<Kept>, onClick: () -> Unit) {
    val used = remember(all) { vm.downloads.used() }; val free = remember(all) { vm.downloads.free() }; val p = remember(all) { vm.downloads.place() }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).clip(RoundedCornerShape(16.dp)).background(Palette.Night).clickable(onClick = onClick).padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) { Icon(Icons.Default.Folder, null, Modifier.size(22.dp), tint = Palette.Tally)
            Column(Modifier.weight(1f).padding(horizontal = 14.dp)) { Text("${size(used)} used · ${size(free)} free", style = MaterialTheme.typography.titleSmall); Text(p.where, style = MaterialTheme.typography.bodySmall, color = Palette.Muted) }
            Text("Change", style = MaterialTheme.typography.labelLarge, color = Palette.TallyText) }
        Bar(if (used + free > 0) used.toFloat() / (used + free) else 0f, Modifier.padding(top = 12.dp))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun StorageSheet(vm: StreamViewModel, onClose: () -> Unit) {
    var now by remember { mutableStateOf(vm.downloads.place().id) }; val places = remember { vm.downloads.places() }; val all by vm.downloads.items.collectAsState()
    ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Palette.Night) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).navigationBarsPadding().padding(bottom = 20.dp)) {
            Text("Where downloads are kept", style = MaterialTheme.typography.titleLarge)
            Text("For new downloads. The ones you have stay where they are.", Modifier.padding(top = 4.dp, bottom = 12.dp), style = MaterialTheme.typography.bodySmall, color = Palette.Muted)
            places.forEach { p -> val on = p.id == now; val n = all.count { it.file.startsWith(p.dir.path + "/") }
                Row(Modifier.fillMaxWidth().padding(vertical = 5.dp).clip(RoundedCornerShape(16.dp)).background(Palette.Dusk).border(2.dp, if (on) Palette.Tally else Color.Transparent, RoundedCornerShape(16.dp)).clickable { vm.settings.place = p.id; now = p.id }.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(p.name + if (n > 0) " · $n here" else "", style = MaterialTheme.typography.titleSmall)
                        Text(p.where, Modifier.padding(top = 3.dp), style = MaterialTheme.typography.bodySmall, color = Palette.TallyText)
                        Text(p.note, Modifier.padding(top = 3.dp), style = MaterialTheme.typography.bodySmall, color = Palette.Muted)
                    }
                    if (on) Icon(Icons.Default.Check, "Chosen", Modifier.padding(start = 10.dp), tint = Palette.Tally) else Spacer(Modifier.width(34.dp))
                }
            }
        }
    }
}
