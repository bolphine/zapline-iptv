package com.zapline.books

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

@Composable
private fun Block(title: String, content: @Composable ColumnScope.() -> Unit) = Column(Modifier.padding(horizontal = 16.dp, vertical = 7.dp).fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(Ink.Raised).padding(18.dp)) { Text(title, Modifier.padding(bottom = 8.dp), style = MaterialTheme.typography.titleLarge); content() }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> Choices(title: String, l: List<Pair<T, String>>, cur: T, on: (T) -> Unit) { Text(title, Modifier.padding(top = 12.dp, bottom = 8.dp), style = MaterialTheme.typography.titleSmall); FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { l.forEach { (v, t) -> Pick(t, v == cur) { on(v) } } } }

/** Shown once: everything here is optional, because free classics play straight away. */
@Composable
fun Welcome(vm: BooksVm, onDone: () -> Unit) {
    Column(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Ink.LampDim, 0.4f to Ink.Page)).verticalScroll(rememberScrollState()).systemBarsPadding().padding(24.dp)) {
        Spacer(Modifier.height(48.dp))
        Row { Text("zapline ", style = MaterialTheme.typography.displaySmall); Text("books", style = MaterialTheme.typography.displaySmall, color = Ink.Lamp) }
        Text("Audiobooks from your debrid service, thousands of free classics, and an answer to “wait, who's that again?”", Modifier.padding(top = 12.dp, bottom = 26.dp), style = MaterialTheme.typography.bodyLarge, color = Ink.Soft)
        Places(vm)
        BigButton("Start listening", modifier = Modifier.padding(top = 26.dp).fillMaxWidth(), onClick = onDone)
        Text("You can skip all of this: free classics work without any of it.", Modifier.fillMaxWidth().padding(top = 12.dp), style = MaterialTheme.typography.bodySmall, color = Ink.Faint, textAlign = TextAlign.Center)
    }
}

/** Where books come from. Any one of these is enough. */
@Composable
fun Places(vm: BooksVm) {
    val set = vm.g.settings; val scope = rememberCoroutineScope(); val clip = LocalClipboardManager.current
    var tick by remember { mutableIntStateOf(0) }; tick
    var key by remember { mutableStateOf(set.torboxKey) }; var addon by remember { mutableStateOf("") }; var index by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }; var problem by remember { mutableStateOf<String?>(null) }; val acc by vm.account.collectAsState()
    Text("Audiobook addon", style = MaterialTheme.typography.titleSmall)
    Note("The link of a Stremio addon that offers audiobooks (BusTAudioBooks, for example), set up with your debrid service. No other key needed.", Modifier.padding(top = 2.dp, bottom = 8.dp))
    val tests by vm.tests.collectAsState()
    set.addons.forEach { a -> val t = tests[a]; Row(Modifier.padding(bottom = 6.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Ink.LampDim).padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(vertical = 10.dp)) { Text((if (t == null || t.ok || t.busy) "✓  " else "!  ") + a.substringAfter("://").substringBefore('/'), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis); t?.let { Note(it.says, Modifier.padding(top = 3.dp), warn = !it.ok && !it.busy) } }
        Text(if (t?.busy == true) "…" else "Test", Modifier.clip(RoundedCornerShape(12.dp)).clickable { if (t?.busy != true) vm.testAddon(a) }.padding(12.dp), style = MaterialTheme.typography.labelLarge, color = Ink.Lamp); Icon(Icons.Default.Close, "Remove addon", Modifier.clip(CircleShape).clickable { vm.dropAddon(a); tick++ }.padding(12.dp).size(16.dp)) } }
    Row(verticalAlignment = Alignment.CenterVertically) { Entry(addon, { addon = it }, "https://…/manifest.json", Modifier.weight(1f))
        Text(if (busy) "…" else if (addon.isBlank()) "Paste" else "Add", Modifier.padding(start = 8.dp).clip(RoundedCornerShape(16.dp)).background(Ink.High).clickable { if (addon.isBlank()) addon = clip.getText()?.text?.trim().orEmpty() else if (!busy) { busy = true; scope.launch { problem = vm.addAddon(addon); if (problem == null) addon = ""; busy = false; tick++ } } }.padding(horizontal = 16.dp, vertical = 14.dp), style = MaterialTheme.typography.labelLarge, color = Ink.Lamp) }
    problem?.let { Note(it, Modifier.padding(top = 6.dp), warn = true) }

    Text("TorBox key", Modifier.padding(top = 20.dp), style = MaterialTheme.typography.titleSmall)
    Note("Plays audiobooks already in your TorBox account, and magnet links you open with the app. From torbox.app → Settings.", Modifier.padding(top = 2.dp, bottom = 8.dp))
    Row(verticalAlignment = Alignment.CenterVertically) { Entry(key, { key = it }, "Optional", Modifier.weight(1f), secret = true); Text("Save", Modifier.padding(start = 8.dp).clip(RoundedCornerShape(16.dp)).background(Ink.High).clickable { vm.saveKey(key) }.padding(horizontal = 16.dp, vertical = 14.dp), style = MaterialTheme.typography.labelLarge, color = Ink.Lamp) }
    acc?.let { Note(it, Modifier.padding(top = 6.dp)) }

    if (set.torboxKey.isNotBlank()) {
        Text("Your indexer", Modifier.padding(top = 20.dp), style = MaterialTheme.typography.titleSmall)
        Note("If you run Prowlarr or Jackett: its Torznab address with the API key in it. Results play through TorBox.", Modifier.padding(top = 2.dp, bottom = 8.dp))
        set.indexers.forEach { a -> Row(Modifier.padding(bottom = 6.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Ink.LampDim).padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) { Text("✓  " + a.substringAfter("://").substringBefore('?').take(40), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, maxLines = 1); Icon(Icons.Default.Close, "Remove indexer", Modifier.clip(CircleShape).clickable { set.indexers -= a; tick++ }.padding(12.dp).size(16.dp)) } }
        Row(verticalAlignment = Alignment.CenterVertically) { Entry(index, { index = it }, "http://…/api?apikey=…", Modifier.weight(1f)); Text("Add", Modifier.padding(start = 8.dp).clip(RoundedCornerShape(16.dp)).background(Ink.High).clickable { if (index.isNotBlank()) scope.launch { problem = vm.addIndexer(index); if (problem == null) index = ""; tick++ } }.padding(horizontal = 16.dp, vertical = 14.dp), style = MaterialTheme.typography.labelLarge, color = Ink.Lamp) }
    }
}

@Composable
fun SettingsScreen(vm: BooksVm) {
    val set = vm.g.settings; var tick by remember { mutableIntStateOf(0) }; tick; fun ch() { tick++ }
    val scope = rememberCoroutineScope(); val model by vm.g.ear.model.collectAsState()
    Column(Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState())) {
        Text("Settings", Modifier.padding(start = 20.dp, top = 14.dp, bottom = 10.dp), style = MaterialTheme.typography.headlineMedium)
        Block("Where books come from") { Places(vm) }
        Block("Who's that?") {
            if (vm.g.ear.ready) Row(verticalAlignment = Alignment.CenterVertically) { Text("Listening model installed", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = Ink.Lamp); Text("Remove", Modifier.clickable { vm.g.ear.delete(); ch() }.padding(8.dp), style = MaterialTheme.typography.labelLarge, color = Ink.Soft) }
            else ModelCard(vm, model) { scope.launch { vm.g.ear.fetch(); ch() } }
            Choices("Follow along while playing", listOf(0 to "Off", 1 to "When charging", 2 to "Always"), set.follow) { set.follow = it; ch() }
            Note("Builds the cast list as you listen, so answers go right back to the start. It uses some battery; plugged in or in the car it doesn't matter.", Modifier.padding(top = 8.dp))
            Choice("Pause while I look", "Carries on when you close the answer.", set.pauseToAsk) { set.pauseToAsk = it; ch() }
            AiBlock(vm)
        }
        Block("Listening") {
            Choices("Skip back", listOf(10, 15, 30, 45, 60).map { it to "$it s" }, set.back) { set.back = it; ch() }
            Choices("Skip forward", listOf(10, 15, 30, 45, 60).map { it to "$it s" }, set.forward) { set.forward = it; ch() }
            Choices("Headphone and car next / previous buttons", listOf(false to "Skip seconds", true to "Skip chapters"), set.buttonsSkipChapters) { set.buttonsSkipChapters = it; ch() }
            Choice("Rewind a little after a pause", "A few seconds after a short break, more after a long one.", set.smartRewind) { set.smartRewind = it; ch() }
            Choice("Carry on with the next in the series", "When a book finishes.", set.autoNext) { set.autoNext = it; ch() }
            Choice("Download on Wi-Fi only", null, set.wifiOnly) { set.wifiOnly = it; ch() }
        }
        Block("Catalogue") { Choices("Audible shop to list books from", listOf("co.uk" to "UK", "com" to "US", "com.au" to "Australia", "ca" to "Canada"), set.region) { set.region = it; vm.g.audible.region = it; vm.load(); ch() }; Note("Only used for titles, covers and series. Nothing plays from there and no account is needed.", Modifier.padding(top = 8.dp)) }
        Block("Android Auto") { Text("Zapline Books shows up in the car once Android Auto is allowed to use apps from outside the Play Store: open Android Auto's settings on your phone, tap Version several times, then in the three-dot menu choose Developer settings and switch on Unknown sources.", style = MaterialTheme.typography.bodyMedium, color = Ink.Soft) }
        Note("Zapline Books · free software (GPL v3) · github.com/bolphine/zapline-iptv", Modifier.padding(20.dp))
        Spacer(Modifier.height(Under))
    }
}

@Composable
private fun AiBlock(vm: BooksVm) {
    val set = vm.g.settings; var open by remember { mutableStateOf(set.aiKey.isNotBlank()) }; val scope = rememberCoroutineScope()
    var base by remember { mutableStateOf(set.aiBase) }; var key by remember { mutableStateOf(set.aiKey) }; var model by remember { mutableStateOf(set.aiModel) }
    var models by remember { mutableStateOf<List<String>>(emptyList()) }; var note by remember { mutableStateOf<String?>(null) }
    if (!open) { Text("Answers in full sentences (optional AI key)", Modifier.padding(top = 10.dp).clickable { open = true }.padding(vertical = 8.dp), style = MaterialTheme.typography.labelLarge, color = Ink.Lamp); return }
    val kinds = listOf("" to "Claude", "https://generativelanguage.googleapis.com/v1beta/openai" to "Gemini", "https://api.openai.com/v1" to "OpenAI", "https://openrouter.ai/api/v1" to "OpenRouter", "http://" to "Other")
    Choices("AI answers (optional)", kinds, kinds.firstOrNull { it.first == base }?.first ?: "http://") { base = it; set.aiBase = it; models = emptyList(); model = ""; set.aiModel = "" }
    Note("With your own key, “Who's that?” tells you what's going on and who's in the scene, catches you up after a break, answers questions and recommends books. The book's name, your place and the words just heard are sent to the service you choose.", Modifier.padding(top = 8.dp, bottom = 8.dp))
    if (kinds.none { it.first == base && it.first != "http://" }) Entry(base, { base = it; set.aiBase = it }, "http://192.168.1.10:11434/v1", Modifier.padding(bottom = 8.dp))
    Entry(key, { key = it; set.aiKey = it }, "API key", secret = true)
    Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Pick(if (model.isBlank()) "Choose a model" else model) { note = "Loading…"; scope.launch { runCatching { Assistant().models(Assistant.Setup(base, key, "")) }.fold({ models = it; note = if (it.isEmpty()) "No models listed." else null }, { note = it.message }) } }
        if (key.isNotBlank()) Pick("Remove key") { key = ""; set.aiKey = ""; open = false }
    }
    if (base.isBlank() && key.isNotBlank()) Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { listOf("claude-sonnet-5-6" to "Sonnet 5.6 · better", "claude-haiku-5-5" to "Haiku 5.5 · cheapest").forEach { (id, n) -> Pick(n, model == id) { model = id; set.aiModel = id; models = emptyList(); note = null } } }
    if (set.ai != null) Row(Modifier.padding(top = 8.dp)) { Pick("Test it") { note = "Asking…"; scope.launch { val t = System.currentTimeMillis(); note = runCatching { Assistant().ask(set.ai!!, "Reply in one short sentence.", "Say hello to someone who loves audiobooks.") }.fold({ "It works (%.1f s): ".format((System.currentTimeMillis() - t) / 1000.0) + it }, { it.message ?: "No answer." }) } } }
    note?.let { Note(it, Modifier.padding(top = 6.dp)) }
    if (set.ai != null) { var knows by remember { mutableStateOf(set.aiKnows) }; Choice("Let it use the whole book", "It knows the story and reads the series' fan wiki, so it can place you and recognise obscure or misheard names. It's told not to give away what's ahead, but it could slip. Off: it only gets what you've heard.", knows) { knows = it; set.aiKnows = it } }
    Column(Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState())) { models.forEach { m -> Text(m, Modifier.fillMaxWidth().clickable { model = m; set.aiModel = m; models = emptyList() }.padding(10.dp), style = MaterialTheme.typography.bodyMedium) } }
}
