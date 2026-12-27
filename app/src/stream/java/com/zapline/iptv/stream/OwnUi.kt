package com.zapline.iptv.stream

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.zapline.iptv.ui.Palette
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What the sources sheet shows instead of the sources. */
internal sealed interface OwnPage { data object Pick : OwnPage; data class File(val item: TorBox.Item) : OwnPage }

/** "312 GB · 86 videos · Ready", or what's wrong with it. */
internal fun describe(i: TorBox.Item): String {
    val n = FilePicker.videos(i.files).size
    return when {
        i.zipped -> "TorBox zipped this one, so it can't be streamed. Delete it there, then add its magnet link here instead."
        i.failed -> "TorBox couldn't download it"
        !i.ready -> "Downloading on TorBox · ${i.progress}%"
        n == 0 -> "No video in it"
        else -> listOfNotNull(Source.sizeLabel(i.size), if (n == 1) null else "$n videos", "Ready").joinToString(" · ")
    }
}
private fun search(l: List<TorBox.Item>, q: String): List<TorBox.Item> { val w = q.lowercase().split(' ').filter { it.isNotBlank() }; return l.filter { i -> val n = i.name.lowercase().replace('.', ' '); w.all { it in n } } }
private fun usable(i: TorBox.Item) = !i.zipped && !i.failed && (!i.ready || FilePicker.videos(i.files).isNotEmpty())

@Composable
private fun ItemRow(title: String, body: String, good: Boolean, enabled: Boolean = true, badge: String? = null, busy: Boolean = false, trailing: @Composable () -> Unit = {}, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(RoundedCornerShape(14.dp)).background(Palette.Dusk).clickable(enabled = enabled, onClick = onClick).padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            badge?.let { Text(it, Modifier.padding(bottom = 3.dp), style = MaterialTheme.typography.labelSmall, color = Palette.Tally) }
            Text(title, style = MaterialTheme.typography.titleSmall, color = if (enabled) Palette.Text else Palette.Muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(body, Modifier.padding(top = 3.dp), style = MaterialTheme.typography.bodySmall, color = if (good) Palette.TallyText else Palette.Muted)
        }
        if (busy) CircularProgressIndicator(Modifier.padding(start = 10.dp).size(18.dp), color = Palette.Tally, strokeWidth = 2.dp) else trailing()
    }
}

/** On the sources sheet: the downloads chosen for this title, and the way to add one. */
@Composable
internal fun OwnLinked(vm: StreamViewModel, st: TitleState, go: (OwnPage) -> Unit) {
    val d = st.detail ?: return
    if (Shelf.isLoose(d.title.id)) return
    val own by vm.own.collectAsState()
    val links = remember(st, own) { vm.shelf.links(d.title.id) }
    val t = Target(d, st.episode)
    if (links.isNotEmpty()) {
        LaunchedEffect(d.title.id) { if (vm.own.value.items == null) vm.loadShelf(refresh = false) }
        // Something still downloading: follow it, and bring it in when it's done.
        val waiting = own.items?.filter { i -> !i.ready && !i.failed && links.any { it.isFor(i) } }.orEmpty()
        LaunchedEffect(waiting.map { it.id }) { while (waiting.isNotEmpty()) { delay(6000); vm.loadShelf().join(); if (vm.own.value.items.orEmpty().any { i -> i.ready && waiting.any { it.id == i.id && it.type == i.type } }) { vm.ownChanged(); break } } }
    }
    links.take(3).forEach { l ->
        val i = own.items?.firstOrNull { l.isFor(it) }
        val file = remember(i, l, st.episode) { i?.takeIf { it.ready }?.let { vm.shelf.fileFor(it, l, t) } }
        val code = st.episode?.code ?: "the film"
        ItemRow(i?.name ?: l.name.ifEmpty { "Added by you" }, when {
            own.items == null -> own.error ?: "Looking in your TorBox…"
            i == null -> "Not in your TorBox any more"
            !i.ready || !usable(i) -> describe(i)
            file == null -> "Which file is $code? Tap to choose it."
            else -> "Plays ${file.name.substringAfterLast('/')}"
        }, good = file != null, enabled = i?.ready == true && usable(i), badge = "Added by you", trailing = {
            Text("Remove", Modifier.padding(start = 6.dp).clip(RoundedCornerShape(12.dp)).clickable { vm.unlinkOwn(l) }.padding(8.dp), style = MaterialTheme.typography.labelLarge, color = Palette.Muted)
        }) { i?.let { go(OwnPage.File(it)) } }
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(RoundedCornerShape(14.dp)).background(Color(0x14FFFFFF)).clickable { go(OwnPage.Pick) }.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Default.Add, null, Modifier.size(20.dp), tint = Palette.Tally)
        Text("Add from your TorBox", Modifier.padding(start = 10.dp), style = MaterialTheme.typography.titleSmall)
    }
}

@Composable
internal fun OwnPages(vm: StreamViewModel, st: TitleState, page: OwnPage, go: (OwnPage?) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Row(Modifier.padding(bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.clip(CircleShape).clickable { go(null) }.padding(8.dp)) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to sources") }
            Text(if (page is OwnPage.File) st.episode?.let { "Which file is ${it.code}?" } ?: "Which file is the film?" else "Your TorBox", Modifier.weight(1f).padding(start = 8.dp), style = MaterialTheme.typography.titleLarge)
            if (page is OwnPage.Pick) Box(Modifier.clip(CircleShape).clickable { vm.loadShelf() }.padding(8.dp)) { Icon(Icons.Default.Refresh, "Look again", tint = Palette.Muted) }
        }
        when (page) { is OwnPage.Pick -> PickItem(vm, st, go); is OwnPage.File -> PickFile(vm, st, page.item, go) }
        Spacer(Modifier.navigationBarsPadding().height(12.dp))
    }
}

@Composable
private fun androidx.compose.foundation.layout.ColumnScope.PickItem(vm: StreamViewModel, st: TitleState, go: (OwnPage?) -> Unit) {
    val d = st.detail ?: return
    val hasKey by vm.hasKey.collectAsState()
    if (!hasKey) { Text("Zapline needs your TorBox API key to see what's in your account. An addon's link can't show it.", style = MaterialTheme.typography.bodyMedium, color = Palette.Muted); TorBoxKey(vm); return }
    val own by vm.own.collectAsState()
    val scope = rememberCoroutineScope(); val clip = LocalClipboardManager.current
    var magnet by remember { mutableStateOf("") }; var busy by remember { mutableStateOf(false) }; var problem by remember { mutableStateOf<String?>(null) }; var q by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { vm.loadShelf() }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Field(magnet, { magnet = it; problem = null }, "Paste a magnet link", Modifier.weight(1f))
        val paste = magnet.isBlank()
        Text(if (busy) "Adding…" else if (paste) "Paste" else "Add", Modifier.padding(start = 8.dp).clip(RoundedCornerShape(16.dp)).background(if (paste) Palette.Dusk else Palette.Tally).clickable(enabled = !busy) {
            if (paste) clip.getText()?.text?.trim()?.let { magnet = it }
            else { busy = true; scope.launch { problem = vm.addMagnet(magnet); busy = false; if (problem == null) go(null) } }
        }.padding(horizontal = 16.dp, vertical = 13.dp), style = MaterialTheme.typography.labelLarge, color = if (paste) Palette.Text else Palette.OnTally)
    }
    problem?.let { Text(it, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = Palette.Alert) }
    val all = own.items
    if ((all?.size ?: 0) > 8) Field(q, { q = it }, "Search your downloads", Modifier.padding(top = 10.dp))
    when {
        all == null && own.error != null -> Notice(own.error!!, "Try again") { vm.loadShelf() }
        all == null -> Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Palette.Tally) }
        all.isEmpty() -> Notice("Your TorBox is empty. Add something on torbox.app or paste a magnet link.", null)
        else -> {
            val shown = remember(all, q) { search(all, q).sortedBy { if (Shelf.matches(it.name, d.title)) 0 else 1 } }
            LazyColumn(Modifier.fillMaxWidth().padding(top = 8.dp).weight(1f, fill = false)) {
                items(shown, key = { it.type + it.id }) { i ->
                    ItemRow(i.name, describe(i), good = i.ready && usable(i), enabled = usable(i), badge = if (Shelf.matches(i.name, d.title)) "Looks like ${d.title.name}" else null) { go(if (vm.linkOwn(i)) null else OwnPage.File(i)) }
                }
                if (shown.isEmpty()) item { Notice("Nothing called that", null) }
            }
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.ColumnScope.PickFile(vm: StreamViewModel, st: TitleState, i: TorBox.Item, go: (OwnPage?) -> Unit) {
    val files = remember(i) { FilePicker.videos(i.files).sortedWith(FilePicker.natural) }
    val now = remember(i, st) { st.detail?.let { d -> vm.shelf.links(d.title.id).firstOrNull { it.isFor(i) }?.let { vm.shelf.fileFor(i, it, Target(d, st.episode)) } } }
    if (st.episode != null) Text("If the names don't say which episode is which, the ones around it are worked out from your choice.", Modifier.padding(bottom = 8.dp), style = MaterialTheme.typography.bodySmall, color = Palette.Muted)
    LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false)) { items(files, key = { it.id }) { f -> FileRow(i, f, f == now) { vm.pinOwn(i, f.id); go(null) } } }
}

@Composable
private fun FileRow(i: TorBox.Item, f: FilePicker.File, on: Boolean = false, play: Boolean = false, onClick: () -> Unit) =
    ItemRow(f.name.substringAfterLast('/'), listOfNotNull(f.name.removePrefix(i.name + "/").substringBeforeLast('/', "").ifEmpty { null }, Source.sizeLabel(f.size)).joinToString(" · "), good = false, badge = if (on) "Plays now" else null,
        trailing = { if (play) Icon(Icons.Default.PlayArrow, "Play", tint = Palette.Tally) }, onClick = onClick)

// ================================================================== library

/** Everything in the account. Tapping one opens the film or show it is, set to play from it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun OwnLibrary(vm: StreamViewModel, nav: StreamNav) {
    val hasKey by vm.hasKey.collectAsState(); val own by vm.own.collectAsState(); val opening by vm.opening.collectAsState(); val unknown by vm.unknown.collectAsState()
    if (!hasKey) { Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) { Text("Play what you put in your own TorBox. Zapline needs your API key to see it.", style = MaterialTheme.typography.bodyMedium, color = Palette.Muted); TorBoxKey(vm) }; return }
    LaunchedEffect(Unit) { vm.loadShelf() }
    var q by remember { mutableStateOf("") }
    val waiting = own.items?.any { !it.ready && !it.failed } == true
    LaunchedEffect(waiting) { while (waiting) { delay(10_000); vm.loadShelf().join() } }
    val list = own.items
    when {
        list == null && own.error != null -> Notice(own.error!!, "Try again") { vm.loadShelf() }
        list == null -> Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Palette.Tally) }
        list.isEmpty() -> Notice("Your TorBox is empty", "Look again") { vm.loadShelf() }
        else -> LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = BarSpace)) {
            if (list.size > 8) item(key = "search") { Field(q, { q = it }, "Search your downloads", Modifier.padding(bottom = 6.dp)) }
            items(search(list, q), key = { it.type + it.id }) { i -> ItemRow(i.name, describe(i), good = i.ready && usable(i), enabled = i.ready && usable(i), busy = opening == i) { vm.openOwn(i) } }
        }
    }
    unknown?.let { i ->
        ModalBottomSheet(onDismissRequest = { vm.unknown.value = null }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Palette.Night) {
            var q by remember(i) { mutableStateOf(Shelf.nameOf(i.name)) }; var found by remember(i) { mutableStateOf<List<Title>>(emptyList()) }
            LaunchedEffect(q) { delay(250); found = vm.titlesFor(q).take(6) }
            val files = remember(i) { FilePicker.videos(i.files).sortedWith(FilePicker.natural) }
            LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp)) {
                item { Text("Which film or show is this?", style = MaterialTheme.typography.titleLarge); Text(i.name, Modifier.padding(top = 4.dp, bottom = 12.dp), style = MaterialTheme.typography.bodySmall, color = Palette.Muted, maxLines = 2, overflow = TextOverflow.Ellipsis); Field(q, { q = it }, "Its name"); Spacer(Modifier.height(8.dp)) }
                items(found, key = { it.id }) { t ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(RoundedCornerShape(14.dp)).background(Palette.Dusk).clickable { vm.assign(i, t) }.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        AsyncImage(t.poster, null, Modifier.width(38.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(6.dp)).background(Palette.Night), contentScale = ContentScale.Crop)
                        Column(Modifier.padding(start = 12.dp)) { Text(t.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis); Text(listOfNotNull(t.year, if (t.isSeries) "Series" else "Film").joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = Palette.Muted) }
                    }
                }
                item { Label("Or just play it") }
                items(files, key = { "f" + it.id }) { f -> FileRow(i, f, play = true) { vm.unknown.value = null; nav.play(vm.queueLoose(i, f), 0) } }
            }
        }
    }
}
