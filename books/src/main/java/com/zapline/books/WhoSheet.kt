package com.zapline.books

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.launch

/** "Who's that?": the words just read with every name in them, and what you've been told about each. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WhoSheet(vm: BooksVm, a: Asked) = Sheet({ vm.g.who.close() }) {
    val who = vm.g.who; val model by vm.g.ear.model.collectAsState(); val scope = rememberCoroutineScope()
    var all by remember { mutableStateOf(false) }; var find by remember { mutableStateOf("") }
    val scroll = rememberScrollState()
    LaunchedEffect(a.name) { scroll.animateScrollTo(0) }
    Column(Modifier.fillMaxWidth().heightIn(min = 320.dp).verticalScroll(scroll).animateContentSize()) {
        val p = a.passage
        if (a.working != null) { Column(Modifier.fillMaxWidth().padding(vertical = 50.dp), horizontalAlignment = Alignment.CenterHorizontally) { CircularProgressIndicator(color = Ink.Lamp, strokeWidth = 3.dp); Text(a.working, Modifier.padding(top = 18.dp), style = MaterialTheme.typography.titleLarge) }; return@Column }
        if (!vm.g.ear.ready && a.name == null) ModelCard(vm, model) { scope.launch { vm.g.ear.fetch(); if (vm.g.ear.ready && who.asked.value != null) who.ask() } }
        a.problem?.let { Note(it, Modifier.padding(bottom = 10.dp), warn = true) }
        val smart = vm.g.settings.ai != null

        // One person, or the scene they're in.
        if (a.name != null) { PersonCard(vm, a); if (a.scene?.empty == false) Row(Modifier.padding(top = 14.dp)) { Pick(if (a.catchUp) "Back to the story so far" else "Back to the scene", icon = Icons.AutoMirrored.Filled.ArrowBack) { who.scene() } } }
        else if (a.scene != null || a.thinking) SceneCard(a) { who.pick(it) }
        else if (p != null && a.talk.isEmpty()) Text(if (p.names.isEmpty()) "No name just then" else "Who did you mean?", Modifier.padding(bottom = 6.dp), style = MaterialTheme.typography.headlineSmall)

        // Other names just heard.
        val shown = a.scene?.people.orEmpty().map { it.name }
        val others = if (a.scene != null && a.name == null) emptyList() else p?.names?.map { it.first }?.distinct()?.filter { n -> n != a.name && n !in shown && a.known?.let { n != it.name && n !in it.aliases } != false }.orEmpty()
        if (others.isNotEmpty() && a.talk.isEmpty()) { Text(if (a.name != null) "Also just mentioned" else "Just mentioned", Modifier.padding(top = 18.dp, bottom = 8.dp), style = MaterialTheme.typography.titleSmall, color = Ink.Soft)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { others.take(10).forEach { n -> Pick(n) { who.pick(n) } } } }

        a.talk.forEach { r ->
            Text(r.q, Modifier.padding(top = 18.dp).fillMaxWidth(), style = MaterialTheme.typography.titleSmall, color = Ink.Lamp)
            if (r.a.isEmpty()) Working("Thinking…") else Text(r.a, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodyLarge, color = Ink.Text)
        }
        if (smart && !a.thinking && a.talk.none { it.busy }) {
            var q by remember(a.talk.size) { mutableStateOf("") }
            FlowRow(Modifier.padding(top = 18.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val done = a.talk.map { it.q }
                (if (a.name != null) listOf("Which side are they on?", "When did we last see them?") else if (a.catchUp) listOf("Who matters right now?", "What are they trying to do?") else listOf("How did we get here?", "Why does this matter?", "Who are the sides here?")).filter { it !in done }.forEach { x -> Pick(x) { who.reply(x) } }
            }
            Entry(q, { q = it }, if (a.name != null) "Ask about ${a.name}, or anything" else "Ask anything: a name, a word, what's going on", Modifier.padding(top = 10.dp), search = true) { who.reply(q); q = "" }
        }

        if (p != null) {
            // The words themselves are only worth showing first when they're the book's own, or there's nothing better.
            var words by remember(a.atMs) { mutableStateOf(!smart && (p.exact || p.names.isNotEmpty())) }
            Row(Modifier.padding(top = 18.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable { words = !words }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) { Text(if (p.exact) "Just read out" else "What it heard", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = Ink.Soft); Icon(if (words) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null, tint = Ink.Soft) }
            if (words) Text(marked(p) { who.pick(it) }, Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Ink.High).padding(16.dp), style = MaterialTheme.typography.bodyLarge.copy(fontFamily = Serif), color = Ink.Text)
            Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { Pick("Listen further back", icon = Icons.Default.FastRewind) { who.further() } }
        }

        // Anyone else in the book so far.
        if (a.everyone.isNotEmpty()) {
            // With no name to go on and no assistant, the people met so far are the best help there is.
            val open = a.name == null && a.scene == null && a.talk.isEmpty() && (p == null || p.names.isEmpty())
            if (!open) Row(Modifier.padding(top = 20.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable { all = !all }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) { Text("Someone else", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall); Icon(if (all) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null, tint = Ink.Soft) }
            else Text("Who's who so far", Modifier.padding(top = if (p != null) 18.dp else 0.dp), style = if (p != null) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineSmall)
            if (all || open) {
                Entry(find, { find = it }, "Find a name", Modifier.padding(vertical = 8.dp))
                val top = a.everyone.maxOf { it.second }
                a.everyone.filter { (n, _) -> find.isBlank() || n.contains(find, true) || find.length > 2 && Names.likeness(n, find) > 0.6 }.take(if (find.isBlank()) 40 else 15).forEach { (n, c) ->
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { all = false; find = ""; who.pick(n) }.padding(horizontal = 4.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(n, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Bar(c.toFloat() / top, Modifier.width(80.dp)); Text("$c", Modifier.width(40.dp), style = MaterialTheme.typography.labelMedium, color = Ink.Faint, textAlign = androidx.compose.ui.text.style.TextAlign.End)
                    }
                }
            }
        } else if (p == null && vm.g.ear.ready && a.problem == null && a.scene == null && a.name == null && a.talk.isEmpty()) Empty("Nobody yet", "Names appear here as you listen. Add the book's text for the full list straight away.")
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun Working(t: String) = Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) { CircularProgressIndicator(Modifier.size(16.dp), color = Ink.Lamp, strokeWidth = 2.dp); Text(t, Modifier.padding(start = 10.dp), style = MaterialTheme.typography.bodyMedium, color = Ink.Soft) }

/** Where the listener is: what's going on, who's there, and what the odd words mean. */
@Composable
private fun SceneCard(a: Asked, onName: (String) -> Unit) {
    val x = a.scene ?: Guide.Scene(); val s = a.book
    Text(listOfNotNull(s.chapterAt(a.atMs)?.title, if (s.durationMs > 0) "${a.atMs * 100 / s.durationMs}%" else null).joinToString("  ·  "), style = MaterialTheme.typography.labelMedium, color = Ink.Faint)
    Text(if (a.catchUp) "The story so far" else "Where you are", Modifier.padding(top = 2.dp), style = MaterialTheme.typography.headlineSmall)
    if (x.now.isBlank()) Working("Working out the scene…") else Text(x.now, Modifier.padding(top = 10.dp).fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Ink.LampDim).padding(16.dp), style = MaterialTheme.typography.bodyLarge)
    x.talking?.let { t -> Text("Speaking: $t", Modifier.padding(top = 10.dp), style = MaterialTheme.typography.bodyMedium, color = Ink.Soft) }
    if (x.people.isNotEmpty()) Text("Who's in it", Modifier.padding(top = 18.dp, bottom = 4.dp), style = MaterialTheme.typography.titleSmall, color = Ink.Soft)
    x.people.forEach { p -> Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable { onName(p.name) }.padding(horizontal = 4.dp, vertical = 9.dp)) {
        Text(p.name, style = MaterialTheme.typography.titleMedium, color = Ink.Lamp)
        Text(p.who, Modifier.padding(top = 1.dp), style = MaterialTheme.typography.bodyMedium, color = Ink.Text)
        if (p.here.isNotBlank()) Text("Here: ${p.here.replaceFirstChar { it.lowercase() }}", Modifier.padding(top = 1.dp), style = MaterialTheme.typography.bodySmall, color = Ink.Soft)
    } }
    if (x.words.isNotEmpty()) Text("Words", Modifier.padding(top = 14.dp, bottom = 4.dp), style = MaterialTheme.typography.titleSmall, color = Ink.Soft)
    x.words.forEach { (w, m) -> Text(buildAnnotatedString { pushStyle(SpanStyle(fontWeight = FontWeight.Bold)); append(w); pop(); append("  $m") }, Modifier.padding(horizontal = 4.dp, vertical = 5.dp), style = MaterialTheme.typography.bodyMedium) }
    if (x.unsure && !a.thinking) Note("Not certain this is the right spot. Listening further back can pin it down.", Modifier.padding(top = 10.dp), warn = true)
}

private fun marked(p: Memory.Passage, onName: (String) -> Unit): AnnotatedString = buildAnnotatedString {
    append(p.text)
    val style = TextLinkStyles(SpanStyle(color = Ink.Lamp, fontWeight = FontWeight.Bold))
    p.names.forEach { (n, r) -> if (r.first >= 0 && r.last < p.text.length) addLink(LinkAnnotation.Clickable(n, style) { onName(n) }, r.first, r.last + 1) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PersonCard(vm: BooksVm, a: Asked) {
    val who = vm.g.who; val k = a.known; var finding by remember(a.name) { mutableStateOf<String?>(null) }; val ctx = LocalContext.current
    Text(a.name ?: "", style = MaterialTheme.typography.displaySmall)
    if (a.answering && a.answer.isNullOrEmpty()) Working(if (a.spoiled) "Looking at the whole story…" else "Putting it together…")
    a.answer?.takeIf { it.isNotEmpty() }?.let { Text(it, Modifier.padding(top = 14.dp).fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Ink.LampDim).padding(16.dp), style = MaterialTheme.typography.bodyLarge) }
    if (a.spoiled && !a.answering) Note("That was the whole story, spoilers included.", Modifier.padding(top = 6.dp), warn = true)
    if (vm.g.settings.ai != null && !a.answering && !a.spoiled) Row(Modifier.padding(top = 10.dp)) { Pick("Tell me everything, spoilers too", icon = Icons.Default.Visibility) { who.everything() } }
    if (k == null) {
        if (vm.g.settings.ai == null) Text("This is the first time this name has come up, or it wasn't heard clearly.", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium, color = Ink.Soft)
    } else {
        if (k.aliases.isNotEmpty()) Text("Also ${k.aliases.take(4).joinToString(", ")}", Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall, color = Ink.Soft)
        Text((if (k.timesNamed == 1) "Named once so far" else "Named ${k.timesNamed} times so far") + (k.first.chapter?.let { " · first in $it" } ?: ""), Modifier.padding(top = 4.dp), style = MaterialTheme.typography.labelMedium, color = Ink.Faint)
        Said("How you met", k.first, a.firstAt, finding) { who.playQuote(k.first) { finding = it } }
        k.facts.filter { it.at != k.first.at }.forEachIndexed { i, q -> Said(if (i == 0) "What you've been told" else null, q, null, null) { who.playQuote(q) { finding = it } } }
        if (k.latest.at != k.first.at && k.facts.none { it.at == k.latest.at }) Said("Last mentioned", k.latest, null, null) { who.playQuote(k.latest) { finding = it } }
        if (k.perChapter.size > 2) {
            Text("Through the book so far", Modifier.padding(top = 18.dp, bottom = 8.dp), style = MaterialTheme.typography.titleSmall, color = Ink.Soft)
            val l = k.perChapter.takeLast(40); val top = l.maxOf { it.second }
            Row(Modifier.fillMaxWidth().height(44.dp), horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.Bottom) { l.forEach { (_, n) -> Box(Modifier.weight(1f).widthIn(max = 14.dp).height((44f * n / top).coerceAtLeast(3f).dp).clip(RoundedCornerShape(3.dp)).background(Ink.Lamp)) } }
        }
        if (k.with.isNotEmpty()) { Text("Often with", Modifier.padding(top = 18.dp, bottom = 8.dp), style = MaterialTheme.typography.titleSmall, color = Ink.Soft); FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { k.with.forEach { n -> Pick(n) { who.pick(n) } } } }
    }
    // Pages elsewhere know how the story ends, so they wait to be asked.
    val w = a.wiki
    if (w == null) Row(Modifier.padding(top = 18.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Ink.High).clickable { who.lookUp() }.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Default.Public, null, tint = Ink.Warn); Column(Modifier.padding(start = 12.dp)) { Text(a.wikiState ?: "Look ${a.name} up online", style = MaterialTheme.typography.titleSmall); Text("Fan wikis and Wikipedia. These can give the story away.", style = MaterialTheme.typography.bodySmall, color = Ink.Warn) }
    } else Column(Modifier.padding(top = 18.dp).fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Ink.High).padding(16.dp)) {
        Row { Column(Modifier.weight(1f)) { Text(w.title, style = MaterialTheme.typography.titleLarge); Note("From ${w.site} · may contain spoilers", warn = true) }
            w.image?.let { AsyncImage(it, w.title, Modifier.padding(start = 12.dp).size(84.dp).clip(RoundedCornerShape(14.dp)), contentScale = ContentScale.Crop) } }
        w.facts.forEach { (x, y) -> Row(Modifier.padding(top = 6.dp)) { Text(x, Modifier.width(110.dp), style = MaterialTheme.typography.bodySmall, color = Ink.Soft); Text(y, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall) } }
        Text(w.intro, Modifier.padding(top = 10.dp), style = MaterialTheme.typography.bodyMedium)
        Text("Open the page", Modifier.padding(top = 8.dp).clickable { runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(w.url))) } }.padding(vertical = 6.dp), style = MaterialTheme.typography.labelLarge, color = Ink.Lamp)
    }
}

@Composable
private fun Said(title: String?, q: Quote, at: Long?, finding: String?, onPlay: () -> Unit) {
    title?.let { Text(it, Modifier.padding(top = 18.dp, bottom = 4.dp), style = MaterialTheme.typography.titleSmall, color = Ink.Soft) }
    Row(Modifier.padding(top = 6.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable(onClick = onPlay), verticalAlignment = Alignment.Top) {
        Box(Modifier.padding(top = 3.dp).size(34.dp).clip(CircleShape).background(Ink.High), contentAlignment = Alignment.Center) { Icon(Icons.Default.PlayArrow, "Hear this moment", Modifier.size(20.dp), tint = Ink.Lamp) }
        Column(Modifier.weight(1f).padding(start = 12.dp)) { Text(q.text, style = MaterialTheme.typography.bodyLarge.copy(fontFamily = Serif)); Note(finding ?: listOfNotNull(q.chapter, at?.let { "about " + clock(it) }).joinToString("  ·  "), Modifier.padding(top = 2.dp)) }
    }
}

@Composable
fun ModelCard(vm: BooksVm, m: Ear.Model, onFetch: () -> Unit) = Column(Modifier.padding(bottom = 16.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Ink.LampDim).padding(18.dp)) {
    Text("Teach it to listen", style = MaterialTheme.typography.titleLarge)
    Text("To catch the name you just heard, the app listens back to the last half minute. That happens on your phone, nothing is sent anywhere. It needs a one-off ${vm.g.ear.megabytes} MB download.", Modifier.padding(top = 6.dp, bottom = 14.dp), style = MaterialTheme.typography.bodyMedium)
    when (m) {
        is Ear.Model.Fetching -> { Bar(m.part, height = 7.dp); Text("${(m.part * 100).toInt()}%", Modifier.padding(top = 6.dp), style = MaterialTheme.typography.labelMedium) }
        else -> { if (m is Ear.Model.Failed) Note(m.why, Modifier.padding(bottom = 10.dp), warn = true); BigButton("Download", Icons.Default.Download, Modifier.fillMaxWidth(), onClick = onFetch) }
    }
}
