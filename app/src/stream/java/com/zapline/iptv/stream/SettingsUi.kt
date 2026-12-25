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

// ================================================================== setup & settings

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StreamSettingsScreen(vm: StreamViewModel) {
    val s = vm.settings
    var tick by remember { mutableIntStateOf(0) }
    fun ch() { tick++ }
    @Suppress("UNUSED_EXPRESSION") tick
    var block by remember { mutableStateOf(s.blockWords) }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    Column(Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text("Settings", Modifier.padding(start = 4.dp, bottom = 12.dp), style = MaterialTheme.typography.headlineMedium)
        Card("Sources") { SourcesEditor(vm) }
        Card("Picking a version") {
            Label("Highest resolution")
            Chips(listOf(2160 to "4K", 1080 to "1080p", 720 to "720p"), s.maxHeight) { s.maxHeight = it; ch() }
            Label("Your connection")
            Chips(listOf(-1 to "Automatic", 25 to "Slow", 50 to "Good", 80 to "Fast", 0 to "No limit"), s.maxMbps) { s.maxMbps = it; vm.engine.forgetAll(); ch() }
            if (s.maxMbps < 0) Hint(if (s.measuredMbps > 0) "Measured while you watched: about ${s.measuredMbps.toInt()} Mbps, so it picks files up to ${s.effectiveMbps} Mbps." else "Learns your speed from the first thing you play.")
            Hint("Very large files (remuxes) stutter on slower connections. Zapline avoids files heavier than this unless nothing else is available.")
            Label("Language")
            Chips(listOf("en" to "English", "es" to "Spanish", "fr" to "French", "de" to "German", "it" to "Italian"), s.language) { s.language = it; vm.engine.forgetAll(); ch() }
            Hint("Versions in another language only come up when there is nothing in this one. The film starts in it too, on the phone and on a TV, and if the file doesn't have it, subtitles come on.")
            Toggle("Switch to a lighter version by itself", "When a film keeps stopping to load, it swaps to a smaller file at the same place.", s.autoLighter) { s.autoLighter = it; ch() }
            Toggle("Allow sources that need downloading", "Only when nothing instant is available in your language. Your debrid service downloads them first, which can take minutes.", s.allowUncached) { s.allowUncached = it; ch() }
            Toggle("Seasonal sections", "Christmas, Halloween, Easter and others appear on the home screen while they last. They're under Search all year.", s.seasonal) { s.seasonal = it; vm.loadSeasons(); ch() }
            Toggle("Get the best version ready ahead", "Fetches the top instant pick's link when you open a title, so Play starts at once.", s.prepareAhead) { s.prepareAhead = it; ch() }
            Field(block, { block = it; s.blockWords = it }, "Words to avoid, comma separated (e.g. a release group)", Modifier.padding(top = 10.dp))
            Hint("This phone: ${vm.device.summary}. Dolby Vision-only files are avoided on phones that can't show them (wrong colours).")
        }
        Card("Watching") {
            Toggle("Skip intros and recaps automatically", "Otherwise a Skip button appears. Times come from TheIntroDB and IntroDB.", s.autoSkip) { s.autoSkip = it; ch() }
            Toggle("Find subtitles", "Looks on OpenSubtitles for every film and episode, best match for the version first. Turn them on in the player; each show remembers.", s.subtitles) { s.subtitles = it; ch() }
            Hint("Audio out of sync? Open the player's settings: Audio sync is saved for each speaker and Bluetooth device.")
        }
        Card("Colour") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                (listOf(com.zapline.iptv.ui.Accent("Stream", Color(0xFF7FD1C7))) + Accents).forEach { a ->
                    Box(Modifier.size(36.dp).clip(CircleShape).background(a.color)
                        .border(3.dp, if (a.color == Palette.Tally) Color.White else Color.Transparent, CircleShape)
                        .clickable { Palette.setAccent(a.color); s.accent = a.color.toArgb(); com.zapline.iptv.data.Prefs(ctx).accent = a.color.toArgb() })
                }
            }
        }
        Text("Zapline Stream · free software (GPL v3) · github.com/bolphine/zapline-iptv", Modifier.padding(12.dp), style = MaterialTheme.typography.labelSmall, color = Palette.Faint)
        Spacer(Modifier.height(110.dp))
    }
}

// ================================================================== small parts

@Composable
internal fun Card(title: String, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp).clip(RoundedCornerShape(22.dp)).background(Palette.Night).padding(18.dp)) {
        Text(title, Modifier.padding(bottom = 8.dp), style = MaterialTheme.typography.titleMedium)
        content()
    }
}

@Composable internal fun Label(t: String) = Text(t, Modifier.padding(top = 12.dp, bottom = 6.dp), style = MaterialTheme.typography.labelLarge, color = Palette.Muted)
@Composable internal fun Hint(t: String) = Text(t, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = Palette.Faint)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun <T> Chips(opts: List<Pair<T, String>>, cur: T, onPick: (T) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        opts.forEach { (v, l) -> Chip(l, v == cur) { onPick(v) } }
    }
}

@Composable
internal fun Chip(text: String, on: Boolean, onClick: () -> Unit) {
    Text(text, Modifier.clip(RoundedCornerShape(18.dp)).background(if (on) Palette.Tally else Color(0x1AFFFFFF))
        .clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 8.dp),
        style = MaterialTheme.typography.labelLarge, color = if (on) Palette.OnTally else Palette.Text, maxLines = 1, softWrap = false)
}

@Composable
internal fun Toggle(title: String, body: String?, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!on) }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            body?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Palette.Muted) }
        }
        Switch(on, onChange, colors = SwitchDefaults.colors(checkedTrackColor = Palette.Tally, checkedThumbColor = Palette.OnTally))
    }
}

@Composable
internal fun ActionButton(text: String, icon: ImageVector, accent: Boolean = false, onClick: () -> Unit) {
    Row(Modifier.clip(RoundedCornerShape(22.dp)).background(if (accent) Palette.Tally else Palette.Dusk).clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(18.dp), tint = if (accent) Palette.OnTally else Palette.Text)
        Text(text, Modifier.padding(start = 6.dp), style = MaterialTheme.typography.labelLarge, color = if (accent) Palette.OnTally else Palette.Text,
            maxLines = 1, softWrap = false)
    }
}

@Composable
internal fun Field(value: String, onChange: (String) -> Unit, placeholder: String, modifier: Modifier = Modifier, secret: Boolean = false, singleLine: Boolean = true,
                  onSubmit: (() -> Unit)? = null) {
    Box(modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Palette.Dusk).padding(horizontal = 14.dp, vertical = 13.dp)) {
        if (value.isEmpty()) Text(placeholder, color = Palette.Faint, style = MaterialTheme.typography.bodyMedium)
        BasicTextField(value, onChange, singleLine = singleLine, minLines = if (singleLine) 1 else 3,
            textStyle = MaterialTheme.typography.bodyMedium.copy(color = Palette.Text), cursorBrush = SolidColor(Palette.Tally),
            visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None, modifier = Modifier.fillMaxWidth(),
            keyboardOptions = if (onSubmit != null) androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search) else androidx.compose.foundation.text.KeyboardOptions.Default,
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { onSubmit?.invoke() }))
    }
}

@Composable
internal fun Notice(title: String, action: String?, onAction: () -> Unit = {}) {
    Column(Modifier.fillMaxWidth().padding(36.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center, color = Palette.Muted)
        action?.let { Text(it, Modifier.padding(top = 12.dp).clip(RoundedCornerShape(18.dp)).background(Palette.Dusk).clickable(onClick = onAction).padding(horizontal = 16.dp, vertical = 8.dp), color = Palette.Text) }
    }
}
