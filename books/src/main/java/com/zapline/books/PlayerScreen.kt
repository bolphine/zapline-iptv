package com.zapline.books

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

private enum class Panel { NONE, CHAPTERS, SPEED, SLEEP, MARKS, MORE }

@Composable
fun PlayerScreen(vm: BooksVm, now: Now, onOpenBook: () -> Unit, onClose: () -> Unit) {
    val s = now.book ?: return; val deck = vm.g.deck; val set = vm.g.settings
    val mood = Mood.from(s.book.coverSmall)
    var panel by remember { mutableStateOf(Panel.NONE) }
    var pulled by remember { mutableFloatStateOf(0f) }
    val buzz = LocalHapticFeedback.current
    val ch = now.chapterInfo
    Box(Modifier.fillMaxSize().graphicsLayer { translationY = pulled }.background(Ink.Page).background(Brush.verticalGradient(0f to mood, 1f to lerp(mood, Ink.Page, 0.82f)))
        .pointerInput(Unit) { detectVerticalDragGestures(onDragEnd = { if (pulled > 260f) onClose(); pulled = 0f }, onDragCancel = { pulled = 0f }) { c, d -> c.consume(); pulled = (pulled + d).coerceAtLeast(0f) } }) {
        BoxWithConstraints(Modifier.fillMaxSize().systemBarsPadding()) {
            val short = maxHeight < 700.dp
            Column(Modifier.fillMaxSize().padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.KeyboardArrowDown, "Close player", Modifier.offset(x = (-10).dp).clip(CircleShape).clickable(onClick = onClose).padding(10.dp).size(28.dp))
                    Column(Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).clickable(onClick = onOpenBook).padding(4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(s.book.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(s.book.author, style = MaterialTheme.typography.labelMedium, color = Color(0xB3FFFFFF), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Icon(Icons.Default.MoreHoriz, "More", Modifier.offset(x = 10.dp).clip(CircleShape).clickable { panel = Panel.MORE }.padding(10.dp).size(28.dp))
                }
                Box(Modifier.weight(1f).fillMaxWidth().padding(vertical = if (short) 10.dp else 18.dp), contentAlignment = Alignment.Center) { Cover(s.book, Modifier.fillMaxHeight().widthIn(max = 340.dp).shadow(34.dp, RoundedCornerShape(26.dp)), 26.dp, big = true) }
                Text(ch?.title ?: s.book.title, Modifier.fillMaxWidth().clickable { panel = Panel.CHAPTERS }, style = MaterialTheme.typography.headlineSmall, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                Text(now.error ?: now.status ?: (if (s.chapters.size > 1) "Chapter ${now.chapter + 1} of ${s.chapters.size}" else " "), Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall, color = if (now.error != null) Ink.Warn else Color(0xB3FFFFFF), textAlign = TextAlign.Center, maxLines = 2)
                Scrub(now, Modifier.padding(top = if (short) 6.dp else 14.dp)) { deck.seekTo(it) }
                Row(Modifier.fillMaxWidth().padding(top = if (short) 4.dp else 10.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Round(Icons.Default.SkipPrevious, "Previous chapter", 46) { deck.chapter(-1) }
                    Skip(set.back, false) { buzz.performHapticFeedback(HapticFeedbackType.TextHandleMove); deck.skip(-set.back * 1000L) }
                    Box(Modifier.size(78.dp).clip(CircleShape).background(Ink.Lamp).clickable { buzz.performHapticFeedback(HapticFeedbackType.LongPress); deck.toggle() }, contentAlignment = Alignment.Center) {
                        if (now.loading) CircularProgressIndicator(Modifier.size(32.dp), color = Ink.OnLamp, strokeWidth = 3.5.dp) else Icon(if (now.playing) Icons.Default.Pause else Icons.Default.PlayArrow, if (now.playing) "Pause" else "Play", Modifier.size(42.dp), tint = Ink.OnLamp)
                    }
                    Skip(set.forward, true) { buzz.performHapticFeedback(HapticFeedbackType.TextHandleMove); deck.skip(set.forward * 1000L) }
                    Round(Icons.Default.SkipNext, "Next chapter", 46) { deck.chapter(1) }
                }
                Row(Modifier.padding(top = if (short) 12.dp else 20.dp).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    @Composable fun ask(icon: ImageVector, t: String, w: Float, f: () -> Unit) = Row(Modifier.weight(w).height(54.dp).clip(RoundedCornerShape(27.dp)).background(Color(0x2EFFFFFF)).clickable(onClick = f), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) { Icon(icon, null, tint = Ink.Lamp); Text(t, Modifier.padding(start = 9.dp), style = MaterialTheme.typography.titleMedium, maxLines = 1, softWrap = false) }
                    ask(Icons.Default.PersonSearch, "Who's that?", 1f) { vm.g.who.ask() }
                    if (vm.g.settings.ai != null) ask(Icons.Default.History, "Catch me up", 1f) { vm.g.who.ask(catchUp = true) }
                }
                Row(Modifier.padding(top = 8.dp, bottom = 6.dp).fillMaxWidth()) {
                    Tool(Icons.Default.Speed, tidySpeed(now.speed), now.speed != 1f) { panel = Panel.SPEED }
                    Tool(Icons.Default.Bedtime, if (now.sleepAtChapterEnd) "Chapter" else if (now.sleepLeftMs > 0) clock(now.sleepLeftMs) else "Sleep", now.sleepLeftMs > 0 || now.sleepAtChapterEnd) { panel = Panel.SLEEP }
                    Tool(Icons.Default.BookmarkAdd, "Bookmark") { vm.g.who.quoteMark(); vm.toast.value = "Bookmarked" }
                    Tool(Icons.Default.FormatListBulleted, "Chapters") { panel = Panel.CHAPTERS }
                }
            }
        }
    }
    when (panel) {
        Panel.CHAPTERS -> Chapters(s, now, { panel = Panel.MARKS }, { panel = Panel.NONE }) { deck.seekTo(it); deck.resume(); panel = Panel.NONE }
        Panel.MARKS -> Sheet({ panel = Panel.NONE }) { Text("Bookmarks", style = MaterialTheme.typography.headlineSmall); if (s.bookmarks.isEmpty()) Note("Tap Bookmark while listening: it saves your place and the words being read.", Modifier.padding(vertical = 16.dp))
            LazyColumn(Modifier.heightIn(max = 520.dp)) { items(s.bookmarks, key = { it.made }) { m -> MarkLine(s, m, { deck.seekTo(m.atMs); deck.resume(); panel = Panel.NONE }) { vm.g.shelf.update(s.book.id) { x -> x.copy(bookmarks = x.bookmarks - m) }; deck.refresh() } } } }
        Panel.SPEED -> SpeedSheet(vm, now) { panel = Panel.NONE }
        Panel.SLEEP -> SleepSheet(vm, now) { panel = Panel.NONE }
        Panel.MORE -> MoreSheet(vm, s) { panel = Panel.NONE }
        Panel.NONE -> {}
    }
}

@Composable private fun Round(icon: ImageVector, label: String, size: Int, onClick: () -> Unit) = Icon(icon, label, Modifier.clip(CircleShape).clickable(onClick = onClick).padding(8.dp).size((size - 16).dp), tint = Color.White)

@Composable private fun Skip(sec: Int, ahead: Boolean, onClick: () -> Unit) = Box(Modifier.size(62.dp).clip(CircleShape).clickable(onClick = onClick).semantics { contentDescription = if (ahead) "Forward $sec seconds" else "Back $sec seconds" }, contentAlignment = Alignment.Center) {
    Icon(Icons.Default.Replay, null, Modifier.size(46.dp).graphicsLayer { if (ahead) scaleX = -1f }); Text("$sec", Modifier.padding(top = 5.dp), style = MaterialTheme.typography.labelSmall.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Bold))
}

@Composable private fun RowScope.Tool(icon: ImageVector, label: String, lit: Boolean = false, onClick: () -> Unit) = Column(Modifier.weight(1f).clip(RoundedCornerShape(16.dp)).clickable(onClick = onClick).padding(vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    Icon(icon, null, Modifier.size(24.dp), tint = if (lit) Ink.Lamp else Color.White); Text(label, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.labelMedium, color = if (lit) Ink.Lamp else Color(0xCCFFFFFF), maxLines = 1)
}

/** Drags within the chapter, which is fine enough to be useful; the whole book is the thin line under it. */
@Composable
private fun Scrub(now: Now, modifier: Modifier, onSeek: (Long) -> Unit) {
    val s = now.book ?: return
    val c = now.chapterInfo; val from = c?.startMs ?: 0L; val len = ((c?.endMs?.takeIf { it > from } ?: now.durMs) - from).coerceAtLeast(1)
    var drag by remember { mutableStateOf<Float?>(null) }
    val at = drag?.let { from + (it * len).toLong() } ?: now.posMs
    val f = drag ?: ((now.posMs - from).toFloat() / len).coerceIn(0f, 1f)
    val curFrom by rememberUpdatedState(from); val curLen by rememberUpdatedState(len)
    Column(modifier.fillMaxWidth()) {
        BoxWithConstraints(Modifier.fillMaxWidth().height(34.dp).semantics { contentDescription = "Position in chapter" }.pointerInput(s.book.id) {
            awaitEachGesture {
                val d = awaitFirstDown(); d.consume(); var x = (d.position.x / size.width).coerceIn(0f, 1f); drag = x
                while (true) { val ch = awaitPointerEvent().changes.firstOrNull { it.id == d.id } ?: break; if (!ch.pressed) break
                    // Sliding the finger away from the line makes it finer.
                    val away = kotlin.math.abs(ch.position.y - d.position.y); val k = if (away > 360) 0.12f else if (away > 160) 0.35f else 1f
                    x = (x + ch.positionChange().x * k / size.width).coerceIn(0f, 1f); drag = x; ch.consume() }
                onSeek(curFrom + (x * curLen).toLong()); drag = null
            }
        }, contentAlignment = Alignment.CenterStart) {
            Bar(f, height = if (drag != null) 12.dp else 7.dp, color = Ink.Lamp)
            Box(Modifier.offset(x = (maxWidth * f - 9.dp).coerceAtLeast(0.dp)).size(if (drag != null) 24.dp else 18.dp).clip(CircleShape).background(Color.White))
        }
        Row(Modifier.fillMaxWidth()) { Text(clock((at - from).coerceAtLeast(0)), Modifier.weight(1f), style = MaterialTheme.typography.labelMedium); Text("−" + clock((from + len - at).coerceAtLeast(0)), style = MaterialTheme.typography.labelMedium) }
        Bar(if (now.durMs > 0) at.toFloat() / now.durMs else 0f, Modifier.padding(top = 10.dp), height = 3.dp, color = Color(0x99FFFFFF))
        Text("${if (now.durMs > 0) (at * 100 / now.durMs) else 0}%  ·  ${hours(((now.durMs - at) / now.speed).toLong())} left" + (if (now.speed != 1f) " at ${tidySpeed(now.speed)}" else ""), Modifier.fillMaxWidth().padding(top = 5.dp), style = MaterialTheme.typography.labelMedium, color = Color(0xB3FFFFFF), textAlign = TextAlign.Center)
    }
}

@Composable
private fun Chapters(s: Shelved, now: Now, onMarks: () -> Unit, onClose: () -> Unit, onGo: (Long) -> Unit) = Sheet(onClose) {
    Row(Modifier.padding(bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) { Text("Chapters", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall); if (s.bookmarks.isNotEmpty()) Pick("Bookmarks (${s.bookmarks.size})", onClick = onMarks) }
    if (s.chapters.isEmpty()) Note("Reading the chapters from the file…", Modifier.padding(vertical = 16.dp))
    val st = rememberLazyListState((now.chapter - 3).coerceAtLeast(0))
    LazyColumn(Modifier.heightIn(max = 560.dp), state = st) {
        itemsIndexed(s.chapters) { i, c ->
            val on = i == now.chapter
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(if (on) Ink.LampDim else Color.Transparent).clickable { onGo(c.startMs) }.padding(horizontal = 12.dp, vertical = 13.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(c.title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = if (on) Ink.Lamp else if (c.endMs in 1..now.posMs) Ink.Faint else Ink.Text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(clock((c.endMs - c.startMs).coerceAtLeast(0)), Modifier.padding(start = 12.dp), style = MaterialTheme.typography.labelMedium, color = Ink.Faint)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SpeedSheet(vm: BooksVm, now: Now, onClose: () -> Unit) = Sheet(onClose) {
    val set = vm.g.settings; var tick by remember { mutableIntStateOf(0) }; tick
    Text("Speed", style = MaterialTheme.typography.headlineSmall)
    Row(Modifier.padding(vertical = 14.dp).fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Default.Remove, "Slower", Modifier.clip(CircleShape).background(Ink.High).clickable { vm.g.deck.speed(now.speed - 0.05f) }.padding(14.dp))
        Text(tidySpeed(now.speed), Modifier.width(140.dp), style = MaterialTheme.typography.displaySmall, textAlign = TextAlign.Center)
        Icon(Icons.Default.Add, "Faster", Modifier.clip(CircleShape).background(Ink.High).clickable { vm.g.deck.speed(now.speed + 0.05f) }.padding(14.dp))
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { listOf(0.8f, 1f, 1.1f, 1.2f, 1.3f, 1.5f, 1.75f, 2f, 2.5f, 3f).forEach { v -> Pick(tidySpeed(v), kotlin.math.abs(now.speed - v) < 0.01f) { vm.g.deck.speed(v) } } }
    Note("Remembered for each book.", Modifier.padding(top = 10.dp, bottom = 8.dp))
    Choice("Skip silences", "Shortens long pauses between sentences.", set.skipSilence) { vm.g.deck.silence(it); tick++ }
    Choice("Stronger voice", "Evens out quiet narrators; good on trains and in the car.", set.boost) { set.boost = it; vm.g.deck.voice(); tick++ }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SleepSheet(vm: BooksVm, now: Now, onClose: () -> Unit) = Sheet(onClose) {
    val set = vm.g.settings; var shake by remember { mutableStateOf(set.shakeExtends) }
    Text("Sleep timer", style = MaterialTheme.typography.headlineSmall)
    if (now.sleepLeftMs > 0) Text("${clock(now.sleepLeftMs)} left", Modifier.padding(top = 6.dp), style = MaterialTheme.typography.titleMedium, color = Ink.Lamp)
    FlowRow(Modifier.padding(vertical = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(5, 10, 15, 20, 30, 45, 60, 90).forEach { m -> Pick("$m min") { vm.g.deck.sleep(m); onClose() } }
        Pick("End of chapter", now.sleepAtChapterEnd) { vm.g.deck.sleepAtChapterEnd(); onClose() }
        if (now.sleepLeftMs > 0 || now.sleepAtChapterEnd) Pick("Turn off") { vm.g.deck.sleep(0); onClose() }
    }
    Note("The sound fades out over the last half minute.")
    Choice("Shake for more time", "Shake the phone to start the timer again, even just after it stops.", shake) { shake = it; set.shakeExtends = it }
}

@Composable
private fun MoreSheet(vm: BooksVm, s: Shelved, onClose: () -> Unit) = Sheet(onClose) {
    val said by vm.g.who.said.collectAsState(); var q by remember { mutableStateOf("") }; val ai = vm.g.settings.ai != null
    @Composable fun line(icon: ImageVector, t: String, sub: String, f: () -> Unit) = Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable(onClick = f).padding(vertical = 12.dp, horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) { Icon(icon, null, tint = Ink.Lamp); Column(Modifier.padding(start = 16.dp)) { Text(t, style = MaterialTheme.typography.titleSmall); Text(sub, style = MaterialTheme.typography.bodySmall, color = Ink.Soft) } }
    Column(Modifier.verticalScroll(rememberScrollState()).animateContentSize()) {
        val x = said
        if (x != null) {
            Text(x.first, style = MaterialTheme.typography.headlineSmall)
            if (x.second == null) Busy() else Text(x.second!!, Modifier.padding(vertical = 14.dp), style = MaterialTheme.typography.bodyLarge.copy(fontFamily = Serif))
            Pick("Back") { vm.g.who.said.value = null }
        } else {
            line(Icons.Default.Groups, "Who's who so far", "Everyone you've met, up to here") { onClose(); vm.g.who.openCast(s) }
            line(Icons.Default.History, if (ai) "Catch me up" else "Remind me", if (ai) "The story so far, and where things stand" else "The last page or so, to read") { if (ai) { onClose(); vm.g.who.ask(catchUp = true) } else vm.g.who.recap() }
            line(Icons.Default.Download, if (vm.g.downloads.done(s)) "On this phone" else "Download", "Listen without a connection") { if (!vm.g.downloads.done(s)) { vm.download(s.book); vm.toast.value = "Downloading" }; onClose() }
            if (ai) { Text("Ask about the story", Modifier.padding(top = 14.dp, bottom = 8.dp), style = MaterialTheme.typography.titleSmall); Entry(q, { q = it }, "Why did they leave the city?", search = true) { if (q.isNotBlank()) { onClose(); vm.g.who.ask(question = q) } } }
        }
        Spacer(Modifier.height(8.dp))
    }
    DisposableEffect(Unit) { onDispose { vm.g.who.said.value = null } }
}
