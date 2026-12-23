package com.zapline.books

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.format.TextStyle as DayStyle

/** Room under every list for the mini player and the tabs. */
val Under = 190.dp

@Composable
fun Head(text: String, modifier: Modifier = Modifier, onMore: (() -> Unit)? = null) {
    Row(modifier.fillMaxWidth().then(if (onMore != null) Modifier.clickable(onClick = onMore) else Modifier).padding(start = 20.dp, end = 16.dp, top = 26.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
        if (onMore != null) Icon(Icons.Default.ChevronRight, "All of $text", tint = Ink.Faint)
    }
}

@Composable
fun Busy(modifier: Modifier = Modifier) = Box(modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Ink.Lamp, strokeWidth = 3.dp) }

@Composable
fun Empty(title: String, body: String? = null, action: String? = null, onAction: () -> Unit = {}) = Column(Modifier.fillMaxWidth().padding(36.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
    body?.let { Text(it, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium, color = Ink.Soft, textAlign = TextAlign.Center) }
    action?.let { Box(Modifier.padding(top = 16.dp)) { Pick(it, onClick = onAction) } }
}

// ================================================================== home

@Composable
fun HomeScreen(vm: BooksVm, onPlayer: () -> Unit) {
    val rows by vm.home.collectAsState(); val state by vm.homeState.collectAsState(); val now by vm.g.deck.now.collectAsState()
    val tick by vm.g.shelf.changes.collectAsState(); val picks by vm.picks.collectAsState()
    val listening = remember(tick) { vm.g.shelf.listening() }
    val first = now.book?.takeIf { !it.finished }?.let { vm.g.shelf.get(it.book.id) ?: it } ?: listening.firstOrNull()
    val mood = Mood.from(first?.book?.coverSmall ?: rows.firstOrNull()?.books?.firstOrNull()?.coverSmall)
    LazyColumn(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to lerp(mood, Ink.Page, 0.25f), 0.5f to Ink.Page)), contentPadding = PaddingValues(bottom = Under)) {
        item(key = "top") {
            Row(Modifier.statusBarsPadding().padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 6.dp), verticalAlignment = Alignment.Bottom) {
                Text("zapline ", style = MaterialTheme.typography.headlineSmall, color = Ink.Text); Text("books", style = MaterialTheme.typography.headlineSmall, color = Ink.Lamp)
            }
        }
        if (first != null) item(key = "now") { NowCard(vm, first, now, onPlayer) }
        val rest = listening.filter { it.book.id != first?.book?.id }
        if (rest.isNotEmpty()) item(key = "others") {
            Head("Also on the go")
            LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) { items(rest, key = { it.book.id }) { s -> Shelfie(s) { vm.open(s.book) } } }
        }
        if (listening.isNotEmpty()) item(key = "week") { Week(vm, tick) }
        if (vm.g.settings.ai != null && (picks.list.isNotEmpty() || picks.busy || first != null)) item(key = "picks") {
            Head("Picked for you", onMore = { vm.wishing.value = true })
            if (picks.list.isEmpty()) Note(if (picks.busy) "Thinking about what you'd like…" else picks.problem ?: "Tap for suggestions.", Modifier.padding(horizontal = 20.dp), warn = picks.problem != null && !picks.busy)
            else LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) { items(picks.list, key = { it.book.id }) { p -> PickCard(p) { vm.open(p.book) } } }
            Row(Modifier.padding(start = 20.dp, top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { Pick("Ask for something", icon = Icons.Default.AutoAwesome) { vm.wishing.value = true } }
        }
        if (first == null) item(key = "hello") { Text("What shall we listen to?", Modifier.padding(start = 20.dp, end = 20.dp, top = 22.dp), style = MaterialTheme.typography.displaySmall) }
        rows.forEach { r ->
            item(key = r.title) {
                Head(r.title, onMore = r.more?.let { m -> { vm.open(m) } })
                LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    itemsIndexed(r.books, key = { _, b -> b.id }) { i, b -> BookTile(b, if (r.numbered) i + 1 else null) { vm.open(b) } }
                }
            }
        }
        if (state == "loading" && rows.isEmpty()) item { Busy() }
        if (state == "failed") item { Empty("Couldn't load the catalogue", "Check your connection.", "Try again") { vm.load() } }
        if (rows.isNotEmpty()) item(key = "genres") {
            Head("Genres")
            LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { items((Audible.genres[vm.g.settings.region] ?: Audible.genres.getValue("co.uk")).filter { it.second.isNotEmpty() }) { (n, id) -> Pick(n) { vm.open(ListOf(n, "genre", id)) } } }
        }
    }
}

@Composable
private fun PickCard(p: Taste.Picked, onClick: () -> Unit) = Row(Modifier.width(300.dp).height(140.dp).clip(RoundedCornerShape(20.dp)).background(Color(0x1FFFFFFF)).clickable(onClick = onClick).padding(12.dp)) {
    Cover(p.book, Modifier.size(92.dp), 12.dp)
    Column(Modifier.weight(1f).padding(start = 12.dp)) {
        Text(p.book.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(p.book.edition.label ?: p.book.author, style = MaterialTheme.typography.labelMedium, color = if (p.book.edition.label != null) Ink.Lamp else Ink.Soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(p.why, Modifier.padding(top = 5.dp), style = MaterialTheme.typography.bodySmall, color = Color(0xD9FFFFFF), maxLines = 5, overflow = TextOverflow.Ellipsis)
    }
}

/** Books for a mood, a length, or "like that one but funnier", chosen by the assistant from what this listener likes. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WishScreen(vm: BooksVm) {
    val w by vm.wished.collectAsState(); val home by vm.picks.collectAsState(); var q by rememberSaveable { mutableStateOf(w.wish.orEmpty()) }
    val tick by vm.g.shelf.changes.collectAsState(); val last = remember(tick) { (vm.g.shelf.listening() + vm.g.shelf.finished()).firstOrNull()?.book?.name }
    val show = if (w.wish != null) w else home
    Column(Modifier.fillMaxSize().background(Ink.Page).statusBarsPadding()) {
        Row(Modifier.padding(start = 8.dp, top = 8.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", Modifier.clip(CircleShape).clickable { vm.wishing.value = false }.padding(12.dp))
            Text("What are you in the mood for?", Modifier.padding(start = 4.dp), style = MaterialTheme.typography.headlineSmall, maxLines = 2)
        }
        LazyColumn(contentPadding = PaddingValues(bottom = Under)) {
            item(key = "ask") {
                Entry(q, { q = it }, "Like Iron Gold, but funnier", Modifier.padding(horizontal = 16.dp, vertical = 12.dp), search = true) { vm.wish(q) }
                FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOfNotNull(last?.let { "More like $it" }, "Full cast, dramatised", "Something funny", "Under 8 hours", "Nothing like my usual").forEach { x -> Pick(x, w.wish == x) { q = x; vm.wish(x) } }
                    if (w.wish != null) Pick("Clear") { q = ""; vm.wished.value = BooksVm.Picks() }
                }
            }
            if (show.busy) item(key = "busy") { Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) { CircularProgressIndicator(Modifier.size(18.dp), color = Ink.Lamp, strokeWidth = 2.dp); Text(if (show.list.isEmpty()) "Thinking about what you'd like…" else "Still looking…", Modifier.padding(start = 12.dp), style = MaterialTheme.typography.bodyMedium, color = Ink.Soft) } }
            show.problem?.let { t -> item(key = "problem") { Note(t, Modifier.padding(20.dp), warn = true) } }
            items(show.list, key = { it.book.id }) { p ->
                val saved = remember(tick, p.book.id) { vm.g.shelf.get(p.book.id)?.wanted == true }
                Column(Modifier.fillMaxWidth().clickable { vm.open(p.book) }.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Row { Cover(p.book, Modifier.size(92.dp), 13.dp)
                        Column(Modifier.weight(1f).padding(start = 14.dp)) {
                            Text(p.book.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(listOfNotNull(p.book.edition.label, p.book.author, p.book.length.ifEmpty { null }).joinToString("  ·  "), Modifier.padding(top = 2.dp), style = MaterialTheme.typography.labelMedium, color = Ink.Soft, maxLines = 2)
                            Text(p.why, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodyMedium)
                            if (p.alsoDramatised) Text("There's a dramatised version too", Modifier.padding(top = 4.dp), style = MaterialTheme.typography.labelMedium, color = Ink.Lamp)
                        } }
                    Row(Modifier.padding(start = 106.dp, top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { Pick(if (saved) "Saved" else "Save", saved, Icons.Default.Bookmark) { vm.want(p.book) }; Pick("Not for me") { vm.notForMe(p.book) } }
                }
            }
            if (w.wish == null && !home.busy && home.list.isNotEmpty()) item(key = "again") { Box(Modifier.fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) { Pick("Different ones", icon = Icons.Default.Refresh) { vm.refreshPicks(true) } } }
        }
    }
}

@Composable
private fun NowCard(vm: BooksVm, s: Shelved, now: Now, onPlayer: () -> Unit) {
    val live = now.book?.book?.id == s.book.id; val pos = if (live) now.posMs else s.positionMs
    val ch = s.chapterAt(pos)
    Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp).fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(Color(0x1FFFFFFF)).clickable { if (live) onPlayer() else vm.open(s.book) }.padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Cover(s.book, Modifier.size(118.dp), 18.dp)
            Column(Modifier.weight(1f).padding(start = 16.dp)) {
                Text(s.book.name, style = MaterialTheme.typography.headlineSmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
                s.book.edition.label?.let { Text(it, Modifier.padding(top = 2.dp), style = MaterialTheme.typography.labelMedium, color = Ink.Lamp) }
                Text(ch?.title ?: s.book.author, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall, color = Color(0xCCFFFFFF), maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        Row(Modifier.padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 16.dp)) {
                Bar(if (s.durationMs > 0) pos.toFloat() / s.durationMs else 0f, height = 6.dp)
                Text("${hours(((s.durationMs - pos) / s.speed).toLong())} left" + if (s.speed != 1f) " at ${tidySpeed(s.speed)}" else "", Modifier.padding(top = 7.dp), style = MaterialTheme.typography.labelMedium, color = Color(0xB3FFFFFF))
            }
            Box(Modifier.size(56.dp).clip(CircleShape).background(Ink.Lamp).clickable { if (live) vm.g.deck.toggle() else { vm.g.deck.play(s.book) } }, contentAlignment = Alignment.Center) {
                if (live && now.loading) CircularProgressIndicator(Modifier.size(24.dp), color = Ink.OnLamp, strokeWidth = 3.dp)
                else Icon(if (live && now.playing) Icons.Default.Pause else Icons.Default.PlayArrow, if (live && now.playing) "Pause book" else "Carry on listening", Modifier.size(30.dp), tint = Ink.OnLamp)
            }
        }
        // Coming back to a book is when the thread has been lost.
        if (vm.g.settings.ai != null && pos > 120_000 && !(live && now.playing)) Row(Modifier.padding(top = 12.dp)) { Pick("Where was I?", icon = Icons.Default.History) { vm.g.who.ask(catchUp = true, of = s) } }
    }
}

@Composable
private fun Week(vm: BooksVm, tick: Int) {
    val days = remember(tick) { vm.g.settings.week() }; val streak = remember(tick) { vm.g.settings.streak() }
    val total = days.sumOf { it.second }; if (total < 60_000) return
    val top = days.maxOf { it.second }.coerceAtLeast(1)
    Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp).fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(Ink.Raised).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(hours(total), style = MaterialTheme.typography.headlineSmall)
            Text("this week" + if (streak > 1) " · $streak days in a row" else "", style = MaterialTheme.typography.bodySmall, color = Ink.Soft)
        }
        Row(Modifier.height(54.dp), horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.Bottom) {
            days.forEachIndexed { i, (d, ms) -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.width(12.dp).height((36f * ms / top).coerceAtLeast(3f).dp).clip(RoundedCornerShape(4.dp)).background(if (i == 6) Ink.Lamp else Ink.Line).semantics { contentDescription = "${d.dayOfWeek}: ${hours(ms)}" })
                Text(d.dayOfWeek.getDisplayName(DayStyle.NARROW, java.util.Locale.UK), Modifier.padding(top = 3.dp), style = MaterialTheme.typography.labelSmall, color = Ink.Faint)
            } }
        }
    }
}

@Composable
fun BookTile(b: Book, number: Int? = null, width: androidx.compose.ui.unit.Dp = 138.dp, note: String? = null, onClick: () -> Unit) {
    Column(Modifier.width(width).clickable(onClick = onClick)) {
        Box {
            Cover(b, Modifier.fillMaxWidth(), 16.dp)
            if (number != null) Text("$number", Modifier.align(Alignment.BottomStart).padding(8.dp).clip(CircleShape).background(Color(0xE60E1416)).padding(horizontal = 10.dp, vertical = 3.dp), style = MaterialTheme.typography.titleLarge, color = Ink.Lamp)
        }
        val e = b.edition.label
        Text(b.name, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(e ?: note ?: b.author, style = MaterialTheme.typography.bodySmall, color = if (e != null) Ink.Lamp else Ink.Soft, maxLines = if (e != null || note != null) 2 else 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun Shelfie(s: Shelved, onClick: () -> Unit) {
    Column(Modifier.width(120.dp).clickable(onClick = onClick)) {
        Cover(s.book, Modifier.fillMaxWidth(), 14.dp); Bar(s.fraction, Modifier.padding(top = 8.dp))
        Text(s.book.title, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text("${hours(s.leftMs)} left", style = MaterialTheme.typography.labelMedium, color = Ink.Soft)
    }
}

// ================================================================== search

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SearchScreen(vm: BooksVm) {
    val st by vm.search.collectAsState()
    var q by remember { mutableStateOf(st.q) }
    // Only words that came from somewhere else are put in the box: following the search itself would undo fast typing.
    val put by vm.put.collectAsState(); var had by rememberSaveable { mutableIntStateOf(put.first) }
    LaunchedEffect(put) { if (put.first != had) { had = put.first; q = put.second } }
    LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = PaddingValues(bottom = Under)) {
        item(key = "field") {
            Text("Search", Modifier.padding(start = 20.dp, top = 14.dp, bottom = 14.dp), style = MaterialTheme.typography.headlineMedium)
            Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Entry(q, { q = it; vm.find(it) }, "Title, author, narrator or series", Modifier.weight(1f), search = true) { vm.find(q, true) }
                if (q.isNotEmpty()) Icon(Icons.Default.Close, "Clear search", Modifier.padding(start = 4.dp).clip(CircleShape).clickable { q = ""; vm.find("") }.padding(10.dp), tint = Ink.Soft)
            }
        }
        val books = st.books; val looking = vm.g.finder.canLook && q.trim().length > 3
        if (q.isNotBlank()) item(key = "tabs") { LazyRow(Modifier.padding(top = 12.dp, bottom = 4.dp), contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item { Pick("All", st.tab == "All") { vm.tab("All") } }; item { Pick("Dramatised", st.tab == "Dramatised") { vm.tab("Dramatised") } }
            if (looking) item { Pick("Your sources" + (st.mine?.copies?.size?.takeIf { it > 0 }?.let { " · $it" } ?: ""), st.tab == "Your sources") { vm.tab("Your sources") } }
        } }
        fun mine(l: List<Copy>, most: Int) {
            if (l.isEmpty() && st.mine?.waiting.isNullOrEmpty()) return
            item(key = "minehead") { Head("In your sources", onMore = if (l.size > most) ({ vm.tab("Your sources") }) else null) }
            items(l.take(most), key = { "c" + it.key }) { c -> CopyRow(c) { vm.take(c) } }
            st.mine?.waiting?.firstOrNull()?.let { w -> item(key = "minewait") { Note("Asking $w…", Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) } }
        }
        when {
            q.isBlank() -> item(key = "blank") {
                val recent = vm.g.settings.recent
                if (recent.isNotEmpty()) { Head("Recent"); FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { recent.forEach { r -> Pick(r) { q = r; vm.find(r, true) } } } }
                Head("Browse")
                FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Pick("Free classics") { vm.open(ListOf("Free classics", "free", "")) }; Pick("New releases") { vm.open(ListOf("New releases", "new", "")) }
                    (Audible.genres[vm.g.settings.region] ?: Audible.genres.getValue("co.uk")).filter { it.second.isNotEmpty() }.forEach { (n, id) -> Pick(n) { vm.open(ListOf(n, "genre", id)) } }
                }
            }
            st.tab == "Your sources" && looking -> {
                val m = st.mine
                if (m == null) item { Busy() }
                else {
                    m.waiting.firstOrNull()?.let { w -> item(key = "wait") { Note("Asking $w…", Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) } }
                    items(m.copies, key = { "c" + it.key }) { c -> CopyRow(c) { vm.take(c) } }
                    if (m.copies.size >= 9 * st.minePages && m.waiting.isEmpty()) item(key = "moremine") { Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) { Pick("Show more") { vm.moreMine() } } }
                    if (m.copies.isEmpty() && m.waiting.isEmpty()) item { Empty("Nothing in your sources for “${q.trim()}”", m.notes.firstOrNull() ?: "Try fewer words, or just the title.") }
                }
            }
            st.tab == "Dramatised" -> {
                val d = st.drama
                if (d == null) item { Busy() }
                else { items(d, key = { it.id }) { b -> BookLine(b) { vm.open(b) } }; if (d.isEmpty()) item { Empty("No dramatised version in the shops", "Your sources may still have one.") } }
                mine(st.mine?.copies.orEmpty().filter { Edition.of(it.name).dramatised }, 12)
            }
            books == null && !st.failed -> item { Busy() }
            st.failed && books.isNullOrEmpty() -> item { Empty("Couldn't search right now", "Check your connection.", "Try again") { vm.find(q, true) } }
            else -> {
                val l = books.orEmpty()
                if (l.isEmpty() && st.free.isEmpty() && st.mine?.copies.isNullOrEmpty() && !st.loading) item { Empty("The shops don't list “${q.trim()}”", if (looking) "Your sources are searched too, under the tab above." else null) }
                items(l.take(6), key = { it.id }) { b -> BookLine(b) { vm.open(b) } }
                mine(st.mine?.copies.orEmpty(), 4)
                if (l.size > 6) { item(key = "morehead") { Head("More books") }; items(l.drop(6), key = { it.id }) { b -> BookLine(b) { vm.open(b) } } }
                if (st.free.isNotEmpty()) { item(key = "freehead") { Head("Free recordings") }; items(st.free, key = { it.id }) { b -> BookLine(b) { vm.open(b) } } }
            }
        }
    }
}

/** One thing the listener's own places have, as they name it. */
@Composable
fun CopyRow(c: Copy, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Cover(Book(c.key, c.name, cover = c.cover, coverSmall = c.cover), Modifier.size(56.dp), 10.dp)
        Column(Modifier.weight(1f).padding(start = 14.dp)) {
            Text(c.name, style = MaterialTheme.typography.titleSmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
            Edition.of(c.name).label?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = Ink.Lamp, maxLines = 1) }
            Text(listOfNotNull(if (c.ready == true) "Ready" else "Needs fetching", c.format, com.zapline.iptv.stream.Source.sizeLabel(c.size), c.origin).joinToString("  ·  "), Modifier.padding(top = 2.dp), style = MaterialTheme.typography.labelMedium, color = Ink.Faint, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
fun Tag(text: String, modifier: Modifier = Modifier) = Text(text, modifier.clip(RoundedCornerShape(10.dp)).background(Ink.LampDim).padding(horizontal = 10.dp, vertical = 5.dp), style = MaterialTheme.typography.labelLarge, color = Ink.Lamp)

@Composable
fun BookLine(b: Book, note: String? = null, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Cover(b, Modifier.size(72.dp), 12.dp)
        Column(Modifier.weight(1f).padding(start = 14.dp)) {
            Text(b.name, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            b.edition.label?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = Ink.Lamp, maxLines = 1) }
            Text(b.author + (b.narrators.firstOrNull()?.let { " · read by $it" } ?: ""), style = MaterialTheme.typography.bodySmall, color = Ink.Soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(note ?: listOfNotNull(b.mainSeries?.let { s -> s.name + (s.number?.let { " $it" } ?: "") }, b.length.ifEmpty { null }, b.rating?.let { "★ %.1f".format(it) }).joinToString("  ·  "), Modifier.padding(top = 2.dp), style = MaterialTheme.typography.labelMedium, color = Ink.Faint, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

// ================================================================== a full list

@Composable
fun ListScreen(vm: BooksVm, p: ListPage) {
    val grid = rememberLazyGridState()
    val end by remember { derivedStateOf { val l = grid.layoutInfo; l.totalItemsCount > 0 && (l.visibleItemsInfo.lastOrNull()?.index ?: 0) > l.totalItemsCount - 7 } }
    LaunchedEffect(end, p.books.size) { if (end) vm.more() }
    Column(Modifier.fillMaxSize().background(Ink.Page).statusBarsPadding()) {
        Row(Modifier.padding(start = 8.dp, top = 8.dp, end = 16.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", Modifier.clip(CircleShape).clickable { vm.list.value = null }.padding(12.dp))
            Text(p.of.title, Modifier.padding(start = 4.dp), style = MaterialTheme.typography.headlineSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (p.of.kind == "genre") Row(Modifier.padding(horizontal = 16.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { listOf("BestSellers" to "Popular", "AvgRating" to "Best rated", "new" to "Newest").forEach { (s, l) -> Pick(l, p.sort == s) { vm.open(p.of, s) } } }
        if (p.books.isEmpty()) { if (p.loading) Busy() else Empty(if (p.failed) "Couldn't load this list" else "Nothing here", action = "Try again") { vm.open(p.of, p.sort) } }
        else if (p.of.kind == "series") LazyColumn(contentPadding = PaddingValues(bottom = Under)) { items(p.books, key = { it.id }) { b -> val s = vm.g.shelf.get(b.id); BookLine(b, "Book ${b.series.firstOrNull { it.id == p.of.id }?.number ?: "–"}  ·  ${b.length}" + (if (s?.finished == true) "  ·  finished" else if (s?.started == true) "  ·  ${(s.fraction * 100).toInt()}%" else if (b.upcoming()) "  ·  out ${b.released}" else "")) { vm.open(b) } } }
        else LazyVerticalGrid(GridCells.Adaptive(140.dp), state = grid, contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = Under), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) { items(p.books, key = { it.id }) { b -> BookTile(b, width = 400.dp) { vm.open(b) } } }
    }
}

// ================================================================== library

/** Audiobooks already in the TorBox account. Tapping one asks which book it is, then plays it. */
@Composable
private fun OwnList(vm: BooksVm) {
    val l by vm.own.collectAsState(); val problem by vm.ownProblem.collectAsState()
    LaunchedEffect(Unit) { vm.loadOwn() }
    val list = l
    if (problem != null) Empty("Couldn't read your TorBox", problem, "Try again") { vm.loadOwn() }
    else if (list == null) Busy()
    else if (list.isEmpty()) Empty("No audiobooks in your TorBox yet", "Add one there, or open a magnet link with Zapline Books.")
    else LazyColumn(contentPadding = PaddingValues(bottom = Under)) { items(list, key = { it.key }) { c ->
        val mine = remember(c.key) { vm.g.shelf.all().firstOrNull { it.copyKey == c.key } }
        if (mine != null) BookLine(mine.book) { vm.open(mine.book) }
        else Column(Modifier.fillMaxWidth().clickable { vm.match(c) }.padding(horizontal = 20.dp, vertical = 12.dp)) { Text(c.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis); Note(listOfNotNull(if (c.ready == true) "Ready" else "Still downloading", c.format, com.zapline.iptv.stream.Source.sizeLabel(c.size)).joinToString(" · "), Modifier.padding(top = 3.dp)) }
    } }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LibraryScreen(vm: BooksVm) {
    val tick by vm.g.shelf.changes.collectAsState(); val active by vm.g.downloads.active.collectAsState()
    var which by rememberSaveable { mutableStateOf("Listening") }
    var adding by remember { mutableStateOf(false) }
    val items = remember(tick, which, active) { when (which) { "Listening" -> vm.g.shelf.listening(); "Want to listen" -> vm.g.shelf.wanted(); "On this phone" -> vm.g.shelf.all().filter { vm.g.downloads.done(it) || it.book.id in active }; else -> vm.g.shelf.finished() } }
    val tabs = listOfNotNull("Listening", "My TorBox".takeIf { vm.g.settings.torboxKey.isNotBlank() }, "Want to listen", "On this phone", "Finished")
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(Modifier.padding(start = 20.dp, top = 14.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Library", Modifier.weight(1f), style = MaterialTheme.typography.headlineMedium)
            Icon(Icons.Default.AddLink, "Add a magnet link", Modifier.clip(CircleShape).clickable { adding = true }.padding(10.dp), tint = Ink.Soft)
        }
        LazyRow(Modifier.padding(vertical = 14.dp), contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { items(tabs) { l -> Pick(l, which == l) { which = l } } }
        if (which == "My TorBox") OwnList(vm)
        else if (items.isEmpty()) when (which) { "Listening" -> Empty("Nothing started yet", "Open any book and press play."); "Want to listen" -> Empty("Nothing saved yet", "Tap Save on a book's page to keep it for later."); "On this phone" -> Empty("No downloads", "Download a book from its page to listen without a connection."); else -> Empty("Nothing finished yet") }
        else LazyColumn(contentPadding = PaddingValues(bottom = Under)) {
            items(items, key = { it.book.id }) { s ->
                var asking by remember { mutableStateOf(false) }
                Row(Modifier.fillMaxWidth().combinedClickable(onClick = { if (asking) asking = false else vm.open(s.book) }, onLongClick = { asking = true }).padding(horizontal = 16.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                    Cover(s.book, Modifier.size(76.dp), 13.dp)
                    if (asking) Row(Modifier.weight(1f).padding(start = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (vm.g.downloads.size(s) > 0) Pick("Delete download") { vm.g.downloads.delete(s.book.id); asking = false }
                        else Pick("Remove") { vm.g.deck.stopAndForget(s.book.id); vm.g.shelf.remove(s.book.id) }
                        Pick(if (s.finished) "Not finished" else "Finished") { vm.g.shelf.update(s.book.id) { it.copy(finished = !it.finished, played = System.currentTimeMillis()) }; asking = false }
                    } else Column(Modifier.weight(1f).padding(start = 14.dp)) {
                        Text(s.book.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(s.book.author, style = MaterialTheme.typography.bodySmall, color = Ink.Soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val d = active[s.book.id]
                        if (d != null) { Bar(d.part, Modifier.padding(top = 8.dp)); Note("${(d.part * 100).toInt()}%" + (d.note?.let { " · $it" } ?: ""), Modifier.padding(top = 4.dp)) }
                        else if (s.started) { Bar(s.fraction, Modifier.padding(top = 8.dp)); Note("${hours(s.leftMs)} left" + if (vm.g.downloads.done(s)) " · on this phone" else "", Modifier.padding(top = 4.dp)) }
                        else Note(s.book.length + if (vm.g.downloads.done(s)) " · on this phone" else "", Modifier.padding(top = 4.dp))
                    }
                }
            }
            item { Note("Hold a book for more options.", Modifier.padding(20.dp)) }
        }
    }
    if (adding) Sheet({ adding = false }) {
        var t by remember { mutableStateOf("") }
        Text("Add a magnet link", style = MaterialTheme.typography.headlineSmall)
        Text("It goes to your TorBox account and onto your shelf. Tapping a magnet link in your browser and choosing Zapline Books does the same.", Modifier.padding(top = 6.dp, bottom = 14.dp), style = MaterialTheme.typography.bodyMedium, color = Ink.Soft)
        Entry(t, { t = it }, "magnet:?xt=…", lines = 3)
        BigButton("Next", Icons.Default.ArrowForward, Modifier.padding(top = 14.dp).fillMaxWidth(), enabled = t.contains("magnet:")) { adding = false; vm.arrived(t) }
    }
}
