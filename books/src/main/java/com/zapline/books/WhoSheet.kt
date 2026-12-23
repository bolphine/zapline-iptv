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
        if (!vm.g.ear.ready) ModelCard(vm, model) { scope.launch { vm.g.ear.fetch(); if (vm.g.ear.ready && who.asked.value != null) who.ask() } }
        a.problem?.let { Note(it, Modifier.padding(bottom = 10.dp), warn = true) }

        // The person picked.
        if (a.name != null) PersonCard(vm, a) else if (p != null) Text(if (p.names.isEmpty()) "No names in the last minute" else "Who did you mean?", Modifier.padding(bottom = 6.dp), style = MaterialTheme.typography.headlineSmall)

        // Other names just heard.
        val others = p?.names?.map { it.first }?.distinct()?.filter { n -> n != a.name && a.known?.let { n != it.name && n !in it.aliases } != false }.orEmpty()
        if (others.isNotEmpty()) { Text(if (a.name != null) "Also just mentioned" else "Just mentioned", Modifier.padding(top = 18.dp, bottom = 8.dp), style = MaterialTheme.typography.titleSmall, color = Ink.Soft)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { others.take(10).forEach { n -> Pick(n) { who.pick(n) } } } }

        if (p != null) {
            Text(if (p.exact) "Just read out" else "Just heard", Modifier.padding(top = 20.dp, bottom = 8.dp), style = MaterialTheme.typography.titleSmall, color = Ink.Soft)
            Text(marked(p) { who.pick(it) }, Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Ink.High).padding(16.dp), style = MaterialTheme.typography.bodyLarge.copy(fontFamily = Serif), color = Ink.Text)
            Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { Pick("Go further back", icon = Icons.Default.FastRewind) { who.further() } }
        }

        // Anyone else in the book so far.
        if (a.everyone.isNotEmpty()) {
            if (a.name != null || p != null) Row(Modifier.padding(top = 20.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable { all = !all }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) { Text("Someone else", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall); Icon(if (all) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null, tint = Ink.Soft) }
            else Text("Who's who so far", style = MaterialTheme.typography.headlineSmall)
            if (all || a.name == null && p == null) {
                Entry(find, { find = it }, "Find a name", Modifier.padding(vertical = 8.dp))
                val top = a.everyone.maxOf { it.second }
                a.everyone.filter { (n, _) -> find.isBlank() || n.contains(find, true) || find.length > 2 && Names.likeness(n, find) > 0.6 }.take(if (find.isBlank()) 40 else 15).forEach { (n, c) ->
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { all = false; find = ""; who.pick(n) }.padding(horizontal = 4.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(n, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Bar(c.toFloat() / top, Modifier.width(80.dp)); Text("$c", Modifier.width(40.dp), style = MaterialTheme.typography.labelMedium, color = Ink.Faint, textAlign = androidx.compose.ui.text.style.TextAlign.End)
                    }
                }
            }
        } else if (p == null && vm.g.ear.ready && a.problem == null) Empty("Nobody yet", "Names appear here as you listen. Add the book's text for the full list straight away.")
        Spacer(Modifier.height(12.dp))
    }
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
    if (k == null) {
        Text("This is the first time this name has come up, or it wasn't heard clearly.", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium, color = Ink.Soft)
    } else {
        if (k.aliases.isNotEmpty()) Text("Also ${k.aliases.take(4).joinToString(", ")}", Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall, color = Ink.Soft)
        Text((if (k.timesNamed == 1) "Named once so far" else "Named ${k.timesNamed} times so far") + (k.first.chapter?.let { " · first in $it" } ?: ""), Modifier.padding(top = 4.dp), style = MaterialTheme.typography.labelMedium, color = Ink.Faint)
        if (a.answering) Row(Modifier.padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) { CircularProgressIndicator(Modifier.size(16.dp), color = Ink.Lamp, strokeWidth = 2.dp); Text("Putting it together…", Modifier.padding(start = 10.dp), style = MaterialTheme.typography.bodyMedium, color = Ink.Soft) }
        a.answer?.let { Text(it, Modifier.padding(top = 14.dp).fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Ink.LampDim).padding(16.dp), style = MaterialTheme.typography.bodyLarge) }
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
