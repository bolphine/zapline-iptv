package com.zapline.books

import android.app.SearchManager
import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.automirrored.filled.LibraryBooks
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay30
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture

class MainActivity : ComponentActivity() {
    private val vm: BooksVm by viewModels()
    private var controller: ListenableFuture<MediaController>? = null
    private val showPlayer = mutableStateOf(false)

    override fun onCreate(state: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(android.graphics.Color.TRANSPARENT), SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        super.onCreate(state)
        if (state == null) handle(intent)
        setContent { BooksTheme { Root(vm, showPlayer) } }
    }

    override fun onStart() {
        super.onStart()
        // Being connected is what lets the player service take over when the app is left.
        controller = MediaController.Builder(this, SessionToken(this, ComponentName(this, PlaybackService::class.java))).buildAsync()
    }
    override fun onStop() { super.onStop(); controller?.let { MediaController.releaseFuture(it) }; controller = null }

    override fun onNewIntent(i: Intent) { super.onNewIntent(i); handle(i) }

    private fun handle(i: Intent?) {
        if (i == null) return
        if (i.getBooleanExtra("player", false)) showPlayer.value = Graph.deck.now.value.book != null
        when (i.action) {
            Intent.ACTION_VIEW -> i.dataString?.let(vm::arrived)
            Intent.ACTION_SEND -> i.getStringExtra(Intent.EXTRA_TEXT)?.let(vm::arrived)
            "android.media.action.MEDIA_PLAY_FROM_SEARCH" -> i.getStringExtra(SearchManager.QUERY).let { q -> if (q.isNullOrBlank()) Graph.deck.resumeLast() else vm.arrived(q) }
        }
    }

    fun askNotifications() { if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1) }
}

enum class Tab(val label: String, val icon: ImageVector) { HOME("Home", Icons.Default.Home), SEARCH("Search", Icons.Default.Search), LIBRARY("Library", Icons.AutoMirrored.Filled.LibraryBooks), SETTINGS("Settings", Icons.Default.Settings) }

@Composable
fun Root(vm: BooksVm, showPlayer: androidx.compose.runtime.MutableState<Boolean>) {
    var welcomed by remember { mutableStateOf(vm.g.settings.welcomed) }
    if (!welcomed) { Welcome(vm) { vm.g.settings.welcomed = true; welcomed = true }; return }
    var tab by rememberSaveable { mutableStateOf(Tab.HOME) }
    val page by vm.page.collectAsState(); val list by vm.list.collectAsState(); val now by vm.g.deck.now.collectAsState()
    val asked by vm.g.who.asked.collectAsState(); val incoming by vm.incoming.collectAsState(); val toast by vm.toast.collectAsState()
    val search by vm.search.collectAsState(); val wishing by vm.wishing.collectAsState()
    var player by showPlayer
    val ctx = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(now.playing) { if (now.playing) (ctx as? MainActivity)?.askNotifications() }
    LaunchedEffect(toast) { toast?.let { android.widget.Toast.makeText(ctx, it, android.widget.Toast.LENGTH_LONG).show(); vm.toast.value = null } }
    LaunchedEffect(search.q) { if (search.q.isNotBlank() && tab == Tab.HOME && page == null) tab = Tab.SEARCH }
    BackHandler(tab != Tab.HOME) { tab = Tab.HOME }

    Box(Modifier.fillMaxSize().background(Ink.Page)) {
        AnimatedContent(tab, transitionSpec = { fadeIn(tween(160)) togetherWith fadeOut(tween(100)) }, label = "tab") { t ->
            when (t) { Tab.HOME -> HomeScreen(vm) { player = true }; Tab.SEARCH -> SearchScreen(vm); Tab.LIBRARY -> LibraryScreen(vm); Tab.SETTINGS -> SettingsScreen(vm) }
        }
        AnimatedContent(wishing, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "wish") { on -> if (on) { BackHandler(page == null && list == null && !player) { vm.wishing.value = false }; WishScreen(vm) } }
        AnimatedContent(list != null, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "list") { on -> if (on) list?.let { BackHandler(page == null && !player) { vm.list.value = null }; ListScreen(vm, it) } }
        AnimatedContent(page, transitionSpec = { fadeIn() togetherWith fadeOut() }, contentKey = { it?.book?.id }, label = "page") { p -> if (p != null) { BackHandler(!player) { vm.page.value = null }; BookScreen(vm, p) { player = true } } }
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Ink.Page.copy(alpha = 0.96f)))).navigationBarsPadding().padding(start = 12.dp, end = 12.dp, top = 24.dp, bottom = 10.dp)) {
            if (now.book != null) MiniPlayer(vm, now) { player = true }
            if (page == null) Row(Modifier.padding(top = 8.dp).fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(Ink.Raised).padding(5.dp)) {
                Tab.entries.forEach { t ->
                    val on = t == tab
                    Column(Modifier.weight(1f).clip(RoundedCornerShape(24.dp)).background(if (on) Ink.High else Color.Transparent).clickable { vm.list.value = null; vm.wishing.value = false; tab = t }.padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(t.icon, null, Modifier.size(22.dp), tint = if (on) Ink.Lamp else Ink.Soft)
                        Text(t.label, Modifier.padding(top = 2.dp), style = MaterialTheme.typography.labelSmall, color = if (on) Ink.Text else Ink.Soft)
                    }
                }
            }
        }
        AnimatedVisibility(player && now.book != null, enter = slideInVertically(tween(280)) { it } + fadeIn(), exit = slideOutVertically(tween(240)) { it } + fadeOut()) {
            BackHandler { player = false }
            PlayerScreen(vm, now, onOpenBook = { player = false; now.book?.let { vm.open(it.book) } }) { player = false }
        }
        asked?.let { WhoSheet(vm, it) }
        incoming?.let { IncomingSheet(vm, it) }
    }
}

@Composable
private fun MiniPlayer(vm: BooksVm, now: Now, onOpen: () -> Unit) {
    val s = now.book ?: return
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(androidx.compose.ui.graphics.lerp(Mood.from(s.book.coverSmall), Ink.Raised, 0.45f)).clickable(onClick = onOpen)) {
        Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Cover(s.book, Modifier.size(46.dp), 12.dp)
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(s.book.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(now.error ?: now.status ?: now.chapterInfo?.let { "${it.title} · ${hours(((s.durationMs - now.posMs) / now.speed).toLong())} left" } ?: s.book.author, style = MaterialTheme.typography.bodySmall, color = if (now.error != null) Ink.Warn else Color(0xCCFFFFFF), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Icon(Icons.Default.Replay30, "Back ${vm.g.settings.back} seconds", Modifier.clip(CircleShape).clickable { vm.g.deck.skip(-vm.g.settings.back * 1000L) }.padding(9.dp).size(24.dp))
            Box(Modifier.size(44.dp).clip(CircleShape).background(Ink.Lamp).clickable { vm.g.deck.toggle() }, contentAlignment = Alignment.Center) {
                if (now.loading) CircularProgressIndicator(Modifier.size(20.dp), color = Ink.OnLamp, strokeWidth = 2.5.dp)
                else Icon(if (now.playing) Icons.Default.Pause else Icons.Default.PlayArrow, if (now.playing) "Pause" else "Play", tint = Ink.OnLamp)
            }
        }
        Bar(if (now.durMs > 0) now.posMs.toFloat() / now.durMs else 0f, height = 3.dp)
    }
}
