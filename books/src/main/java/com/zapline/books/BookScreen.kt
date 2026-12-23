package com.zapline.books

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.zapline.iptv.stream.Source
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Sheet(onClose: () -> Unit, content: @Composable ColumnScope.() -> Unit) = ModalBottomSheet(onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Ink.Raised, contentColor = Ink.Text) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 20.dp).navigationBarsPadding(), content = content)
}

@Composable
fun BookScreen(vm: BooksVm, p: PageState, onPlayer: () -> Unit) {
    val b = p.book
    val tick by vm.g.shelf.changes.collectAsState(); val now by vm.g.deck.now.collectAsState(); val active by vm.g.downloads.active.collectAsState()
    val s = remember(tick, b.id) { vm.g.shelf.get(b.id) }
    val live = now.book?.book?.id == b.id
    val mood = Mood.from(b.coverSmall)
    var copies by remember { mutableStateOf(false) }; var text by remember { mutableStateOf(false) }; var more by remember(b.id) { mutableStateOf(false) }
    Box(Modifier.fillMaxSize().background(Ink.Page)) {
        LazyColumn(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to mood, 0.62f to Ink.Page)), contentPadding = PaddingValues(bottom = 130.dp)) {
            item(key = "top") {
                Column(Modifier.fillMaxWidth().statusBarsPadding().padding(start = 24.dp, end = 24.dp, top = 60.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Cover(b, Modifier.fillMaxWidth(0.62f).shadow(28.dp, RoundedCornerShape(22.dp)), 22.dp, big = true)
                    Text(b.name, Modifier.padding(top = 22.dp), style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
                    b.edition.label?.let { Tag(it, Modifier.padding(top = 8.dp)) }
                    b.mainSeries?.let { x -> Text(x.name + (x.number?.let { " · Book $it" } ?: ""), Modifier.padding(top = 4.dp).clip(RoundedCornerShape(10.dp)).clickable { vm.page.value = null; vm.open(ListOf(x.name, "series", x.id)) }.padding(horizontal = 8.dp, vertical = 4.dp), style = MaterialTheme.typography.titleSmall, color = Ink.Lamp, textAlign = TextAlign.Center) }
                    Text(buildString { append(b.author) }, Modifier.padding(top = 4.dp).clickable(enabled = !b.id.contains(':')) { b.authors.firstOrNull()?.let { a -> vm.page.value = null; vm.open(ListOf(a, "author", a)) } }.padding(4.dp), style = MaterialTheme.typography.titleSmall, color = Color.White, textAlign = TextAlign.Center)
                    if (b.narrators.isNotEmpty()) Text("Read by ${b.narrators.take(3).joinToString(", ")}", Modifier.clickable(enabled = !b.id.contains(':')) { b.narrators.first().let { a -> vm.page.value = null; vm.open(ListOf(a, "narrator", a)) } }.padding(2.dp), style = MaterialTheme.typography.bodySmall, color = Color(0xB3FFFFFF), textAlign = TextAlign.Center)
                    Text(listOfNotNull(b.length.ifEmpty { null }, b.rating?.let { "★ %.1f".format(it) + if (b.ratings > 0) " (${"%,d".format(b.ratings)})" else "" }, b.released?.take(4)).joinToString("   ·   "), Modifier.padding(top = 10.dp), style = MaterialTheme.typography.labelMedium, color = Color(0xCCFFFFFF))
                }
            }
            item(key = "play") {
                Column(Modifier.padding(horizontal = 20.dp, vertical = 18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    val started = s?.started == true
                    BigButton(when { b.upcoming() -> "Out ${b.released}"; live && now.playing -> "Playing"; started -> "Carry on · ${hours((s!!.leftMs / s.speed).toLong())} left"; else -> "Listen" }, Icons.Default.PlayArrow, Modifier.fillMaxWidth(), enabled = !b.upcoming()) { if (!(live && now.playing)) vm.play(b); onPlayer() }
                    if (started) Bar(s!!.fraction, Modifier.padding(top = 12.dp))
                    CopyLine(p, s, if (live) now.error ?: now.status else null) { copies = true }
                    Row(Modifier.padding(top = 10.dp).fillMaxWidth()) {
                        val d = active[b.id]; val have = s != null && remember(tick, active) { vm.g.downloads.done(s) }
                        Act(if (s?.wanted == true) Icons.Default.Bookmark else Icons.Outlined.BookmarkBorder, if (s?.wanted == true) "Saved" else "Save", s?.wanted == true) { vm.want(b) }
                        Act(if (have) Icons.Default.DownloadDone else Icons.Default.Download, if (d != null) "${(d.part * 100).toInt()}% · stop" else if (have) "On phone" else "Download", d != null || have) { if (d != null) vm.g.downloads.cancel(b.id) else if (!have) vm.download(b) }
                        Act(Icons.Default.Tune, "Copies") { copies = true; vm.findCopies(b, again = p.found == null) }
                        Act(Icons.Default.MenuBook, if (s?.textFile != null) "Text ✓" else "Text", s?.textFile != null) { text = true }
                    }
                }
            }
            if (s != null && (s.started || live) && (s.textFile != null || vm.g.ear.ready)) item(key = "cast") {
                Row(Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Color(0x1FFFFFFF)).clickable { vm.g.who.openCast(s) }.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Groups, null, tint = Ink.Lamp)
                    Column(Modifier.weight(1f).padding(start = 14.dp)) { Text("Who's who so far", style = MaterialTheme.typography.titleSmall); Text("Everyone you've met, up to where you are. No spoilers.", style = MaterialTheme.typography.bodySmall, color = Color(0xB3FFFFFF)) }
                    Icon(Icons.Default.ChevronRight, null, tint = Ink.Soft)
                }
            }
            if (s != null && (s.started || s.finished)) item(key = "taste") {
                val v = remember(tick, b.id) { vm.g.settings.taste(b.id) }
                Row(Modifier.padding(horizontal = 20.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) { listOf("loved" to "Loving it", "fine" to "It's fine", "no" to "Not for me").forEach { (k, n) -> Pick(n, v == k) { vm.rate(b, if (v == k) null else k) } } }
            }
            b.summary?.let { t -> item(key = "about") { Text(t, Modifier.padding(horizontal = 20.dp, vertical = 14.dp).clickable { more = !more }, style = MaterialTheme.typography.bodyMedium, color = Color(0xD9FFFFFF), maxLines = if (more) 200 else 6, overflow = TextOverflow.Ellipsis) } }
            if (s != null && s.bookmarks.isNotEmpty()) { item(key = "bmh") { Head("Bookmarks") }; items(s.bookmarks, key = { "bm${it.made}" }) { m -> MarkLine(s, m, { vm.g.deck.play(b, m.atMs); onPlayer() }) { vm.g.shelf.update(b.id) { x -> x.copy(bookmarks = x.bookmarks - m) }; vm.g.deck.refresh() } } }
            if (p.editions.isNotEmpty()) item(key = "editions") { Head("Other versions"); LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) { items(p.editions, key = { it.id }) { x -> BookTile(x, width = 124.dp, note = if (x.edition.label == null) x.narrators.firstOrNull()?.let { "Read by $it" } else null) { vm.open(x) } } } }
            if (p.series.size > 1) item(key = "series") { Head("In ${b.mainSeries?.name ?: "this series"}", onMore = { b.mainSeries?.let { x -> vm.page.value = null; vm.open(ListOf(x.name, "series", x.id)) } }); LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) { items(p.series, key = { it.id }) { x -> BookTile(x, width = 124.dp) { vm.open(x) } } } }
            if (p.similar.isNotEmpty()) item(key = "similar") { Head("Listeners also liked"); LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) { items(p.similar, key = { it.id }) { x -> BookTile(x, width = 124.dp) { vm.open(x) } } } }
        }
        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", Modifier.statusBarsPadding().padding(12.dp).clip(CircleShape).background(Color(0x66000000)).clickable { vm.page.value = null }.padding(11.dp))
    }
    if (copies) CopiesSheet(vm, p, s, { copies = false }, { copies = false; onPlayer() }) { c -> copies = false; vm.g.deck.play(b, copy = c); onPlayer() }
    if (text) TextSheet(vm, b, s) { text = false }
}

@Composable
private fun CopyLine(p: PageState, s: Shelved?, live: String?, onClick: () -> Unit) {
    val best = p.found?.best
    Row(Modifier.padding(top = 10.dp).clip(RoundedCornerShape(10.dp)).clickable(onClick = onClick).padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
        val (t, c) = when {
            live != null -> live to Ink.Soft
            s != null && s.tracks.isNotEmpty() -> "${s.tracks.size.let { if (it == 1) "One file" else "$it parts" }} · ${s.copyName.orEmpty()}" to Color(0xB3FFFFFF)
            best != null && (best.ready == true || !p.finding) -> (if (best.ready == true) "Ready · " else "Needs fetching first · ") + listOfNotNull(best.origin, best.format, Source.sizeLabel(best.size)).joinToString(" · ") to if (best.ready == true) Ink.Lamp else Ink.Soft
            p.finding -> (p.found?.waiting?.firstOrNull()?.let { "Asking $it…" } ?: "Looking for a copy…") to Color(0xB3FFFFFF)
            p.found != null -> (p.found.problem ?: "No copy found yet") to Ink.Warn
            else -> "" to Ink.Soft
        }
        if (p.finding && best?.ready != true && live == null && s?.tracks.isNullOrEmpty()) CircularProgressIndicator(Modifier.padding(end = 8.dp).size(13.dp), color = Ink.Lamp, strokeWidth = 2.dp)
        Text(t, style = MaterialTheme.typography.bodySmall, color = c, maxLines = 4, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
    }
}

@Composable
private fun RowScope.Act(icon: ImageVector, label: String, lit: Boolean = false, onClick: () -> Unit) = Column(Modifier.weight(1f).clip(RoundedCornerShape(16.dp)).clickable(onClick = onClick).padding(vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    Icon(icon, null, Modifier.size(25.dp), tint = if (lit) Ink.Lamp else Ink.Text); Text(label, Modifier.padding(top = 5.dp), style = MaterialTheme.typography.labelMedium, color = if (lit) Ink.Lamp else Ink.Soft, maxLines = 1)
}

@Composable
fun MarkLine(s: Shelved, m: Bookmark, onPlay: () -> Unit, onDelete: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onPlay).padding(horizontal = 20.dp, vertical = 10.dp), verticalAlignment = Alignment.Top) {
        Column(Modifier.weight(1f)) {
            if (m.note.isNotBlank()) Text(m.note, style = MaterialTheme.typography.titleSmall)
            if (m.quote.isNotBlank()) Text("“${m.quote.trim('“', '”', '"')}”", style = MaterialTheme.typography.bodyMedium.copy(fontFamily = Serif), color = Ink.Text, maxLines = 6, overflow = TextOverflow.Ellipsis)
            Note(clock(m.atMs) + (s.chapterAt(m.atMs)?.let { "  ·  ${it.title}" } ?: ""), Modifier.padding(top = 3.dp))
        }
        Icon(Icons.Default.Close, "Delete bookmark", Modifier.clip(CircleShape).clickable(onClick = onDelete).padding(8.dp).size(18.dp), tint = Ink.Faint)
    }
}

/** Every copy found, best first, with why the others were left out. */
@Composable
private fun CopiesSheet(vm: BooksVm, p: PageState, s: Shelved?, onClose: () -> Unit, onLink: () -> Unit, onPick: (Copy) -> Unit) = Sheet(onClose) {
    var hidden by remember { mutableStateOf(false) }; var link by remember { mutableStateOf("") }; var wrong by remember { mutableStateOf<String?>(null) }
    Row(verticalAlignment = Alignment.CenterVertically) { Text("Copies", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall); Icon(Icons.Default.Refresh, "Look again", Modifier.clip(CircleShape).clickable { vm.findCopies(p.book, true) }.padding(10.dp), tint = Ink.Soft) }
    val f = p.found
    if (p.finding && f?.copies.isNullOrEmpty()) Busy()
    else if (f == null) Note("Press the arrow to look for other copies.")
    else {
        val ok = f.copies.filter { it.reason == null }; val no = f.copies.filter { it.reason != null }
        LazyColumn(Modifier.heightIn(max = 420.dp)) {
            if (p.finding) item { Note(f.waiting.firstOrNull()?.let { "Still asking $it…" } ?: "Still looking…", Modifier.padding(vertical = 6.dp)) }
            if (ok.isEmpty() && !p.finding) item { Text(f.problem ?: "Nothing usable was found.", Modifier.padding(vertical = 14.dp), color = Ink.Soft) }
            items(ok, key = { it.copy.key }) { r -> val c = r.copy
                Column(Modifier.padding(vertical = 4.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(if (c.key == s?.copyKey) Ink.LampDim else Ink.High).clickable { onPick(c) }.padding(14.dp)) {
                    Text((if (c.ready == true) "Ready" else if (c.seeders >= 0) "Needs fetching · ${c.seeders} seeds" else "Needs fetching") + (if (c.key == s?.copyKey) " · playing this one" else ""), style = MaterialTheme.typography.labelLarge, color = if (c.ready == true) Ink.Lamp else Ink.Soft)
                    Text(c.title, Modifier.padding(top = 2.dp), style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    Note(listOfNotNull(c.origin, c.format, c.kbps?.let { "$it kbps" }, Source.sizeLabel(c.size)).joinToString(" · "), Modifier.padding(top = 2.dp))
                }
            }
            if (no.isNotEmpty()) item { Text(if (hidden) "Hide the ${no.size} left out" else "Show ${no.size} left out", Modifier.fillMaxWidth().clickable { hidden = !hidden }.padding(12.dp), style = MaterialTheme.typography.labelLarge, color = Ink.Soft) }
            if (hidden) items(no, key = { "x" + it.copy.key }) { r -> Column(Modifier.fillMaxWidth().clickable { onPick(r.copy) }.padding(12.dp)) { Text(r.copy.title, style = MaterialTheme.typography.bodySmall, color = Ink.Soft, maxLines = 2, overflow = TextOverflow.Ellipsis); Note(r.reason!!, warn = true) } }
            items(f.notes.filter { it != f.problem }) { Note(it, Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) }
        }
    }
    if (vm.g.finder.canLook) {
        val look by vm.typed.collectAsState(); var words by remember { mutableStateOf("") }
        DisposableEffect(Unit) { onDispose { vm.lookFor("") } }
        Text("Search your sources yourself", Modifier.padding(top = 16.dp, bottom = 8.dp), style = MaterialTheme.typography.titleSmall)
        Row(verticalAlignment = Alignment.CenterVertically) { Entry(words, { words = it }, Matcher.tidy(p.book.name) + " …", Modifier.weight(1f), search = true) { vm.lookFor(words) }; Text("Search", Modifier.padding(start = 8.dp).clip(RoundedCornerShape(16.dp)).background(Ink.High).clickable { vm.lookFor(words.ifBlank { p.book.name }) }.padding(horizontal = 16.dp, vertical = 14.dp), style = MaterialTheme.typography.labelLarge, color = Ink.Lamp) }
        look?.let { l -> LazyColumn(Modifier.heightIn(max = 260.dp)) { if (l.waiting.isNotEmpty()) item { Note("Asking ${l.waiting.first()}…", Modifier.padding(vertical = 8.dp)) } else if (l.copies.isEmpty()) item { Note(l.notes.firstOrNull() ?: "Nothing found for those words.", Modifier.padding(vertical = 8.dp), warn = true) }; items(l.copies, key = { it.key }) { c -> CopyRow(c) { onPick(c) } } } }
    }
    Text("Have a magnet link for this book?", Modifier.padding(top = 16.dp, bottom = 8.dp), style = MaterialTheme.typography.titleSmall)
    Row(verticalAlignment = Alignment.CenterVertically) { Entry(link, { link = it; wrong = null }, "magnet:?xt=…", Modifier.weight(1f)); Text("Use it", Modifier.padding(start = 8.dp).clip(RoundedCornerShape(16.dp)).background(Ink.High).clickable { wrong = vm.useLink(p.book, link); if (wrong == null) onLink() }.padding(horizontal = 16.dp, vertical = 14.dp), style = MaterialTheme.typography.labelLarge, color = Ink.Lamp) }
    wrong?.let { Note(it, Modifier.padding(top = 6.dp), warn = true) }
}

/** The book's text makes "Who's that?" exact. */
@Composable
private fun TextSheet(vm: BooksVm, b: Book, s: Shelved?, onClose: () -> Unit) = Sheet(onClose) {
    val scope = rememberCoroutineScope(); val ctx = LocalContext.current
    var problem by remember { mutableStateOf<String?>(null) }; var busy by remember { mutableStateOf(false) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        if (u != null) { busy = true; problem = null; scope.launch {
            if (vm.g.shelf.get(b.id) == null) vm.g.shelf.save(vm.g.shelf.orNew(b))
            val bytes = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { ctx.contentResolver.openInputStream(u)!!.use { it.readBytes() } }.getOrNull() }
            problem = if (bytes == null) "Couldn't open that file." else vm.g.who.saveText(b.id, if (bytes.size > 1 && bytes[0] == 'P'.code.toByte()) "epub" else "txt", bytes)
            busy = false; if (problem == null) onClose()
        } }
    }
    var wiki by remember { mutableStateOf(s?.wiki.orEmpty()) }
    Text("The book's text", style = MaterialTheme.typography.headlineSmall)
    Text(if (s?.textFile != null) "Added. “Who's that?” finds your exact place in it, spells every name properly, and only ever uses the part you've heard."
        else "Add the e-book (EPUB or text file) and “Who's that?” becomes exact: right spellings, first appearances, and who's who from page one. Without it, the app works from what it hears.", Modifier.padding(top = 8.dp, bottom = 16.dp), style = MaterialTheme.typography.bodyMedium, color = Ink.Soft)
    BigButton(if (busy) "Reading…" else if (s?.textFile != null) "Choose a different file" else "Choose a file", Icons.Default.MenuBook, Modifier.fillMaxWidth(), enabled = !busy) { pick.launch(arrayOf("application/epub+zip", "text/plain", "application/octet-stream")) }
    if (s?.textFile != null) Text("Remove the text", Modifier.padding(top = 6.dp).clickable { vm.g.who.dropText(b.id); onClose() }.padding(10.dp), style = MaterialTheme.typography.labelLarge, color = Ink.Soft)
    problem?.let { Note(it, Modifier.padding(top = 10.dp), warn = true) }
    Note("It's added by itself when the download includes an e-book, and for free classics.", Modifier.padding(top = 10.dp))
    Text("Fan wiki", Modifier.padding(top = 20.dp, bottom = 8.dp), style = MaterialTheme.typography.titleSmall)
    Entry(wiki, { wiki = it; vm.g.shelf.update(b.id) { x -> x.copy(wiki = it.ifBlank { null }) } }, "Found by itself, or paste its address")
}

/** A magnet link arrived: which book is it? */
@Composable
fun IncomingSheet(vm: BooksVm, i: Incoming) = Sheet({ vm.incoming.value = null }) {
    Text("Which book is this?", style = MaterialTheme.typography.headlineSmall)
    Text(i.name, Modifier.padding(top = 6.dp, bottom = 10.dp), style = MaterialTheme.typography.bodySmall, color = Ink.Soft, maxLines = 3, overflow = TextOverflow.Ellipsis)
    i.status?.let { Note(it, Modifier.padding(bottom = 8.dp), warn = true) }
    if (i.guesses == null) Busy() else Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
        i.guesses.forEach { b -> BookLine(b) { vm.attach(b) } }
        Text("None of these: use the name as it is", Modifier.fillMaxWidth().clickable { vm.attach(Book("own:" + (i.copy.hash ?: i.name.hashCode().toString()), i.name.take(80))) }.padding(16.dp), style = MaterialTheme.typography.labelLarge, color = Ink.Lamp)
    }
}
