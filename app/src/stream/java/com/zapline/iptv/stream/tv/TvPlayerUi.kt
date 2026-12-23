package com.zapline.iptv.stream.tv

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.ui.PlayerView
import com.zapline.iptv.player.AspectModes
import com.zapline.iptv.player.AudioSync
import com.zapline.iptv.player.Pane
import com.zapline.iptv.player.PlaybackHooks
import com.zapline.iptv.player.VideoSurface
import com.zapline.iptv.ui.Palette
import kotlinx.coroutines.delay

@Composable
fun TvPlayerScreen(ui: TvPlayerState, onView: (PlayerView) -> Unit, onExit: () -> Unit) {
    val host = ui.host
    val pane = host.main
    val playFocus = remember { FocusRequester() }
    val barFocus = remember { FocusRequester() }
    // Controls fade after a few seconds without a key press while playing.
    LaunchedEffect(ui.controls, ui.lastKey, pane.playing, ui.panel) {
        if (ui.controls && pane.playing && ui.panel == TvPanel.NONE && ui.scrubTo == null) { delay(5_000); ui.controls = false }
    }
    // Controls open on the progress bar for films and episodes, so left/right scrub straight away.
    // (Re-checked once the video has loaded: until then there is no bar, and focus starts on Play.)
    val seekable by produceState(false, pane.player) {
        while (true) { value = pane.isVod && (pane.player?.duration ?: 0L) > 0; delay(400) }
    }
    LaunchedEffect(ui.controls, seekable) {
        if (!ui.controls) { ui.barFocused = false; return@LaunchedEffect }
        if (seekable) barFocus.focusSoon() else playFocus.focusSoon()
    }
    LaunchedEffect(ui.seekHint, ui.scrubTo) { if (ui.seekHint != null && ui.scrubTo == null) { delay(1_500); ui.seekHint = null } }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        VideoSurface(pane, host, Modifier.fillMaxSize(), onView = onView, ambient = false)
        TvExtras(ui)

        AnimatedVisibility(ui.controls, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color(0xB0000000), 0.3f to Color.Transparent, 0.6f to Color.Transparent, 1f to Color(0xD0000000)))) {
                Column(Modifier.align(Alignment.TopStart).padding(48.dp)) {
                    Text(pane.entry?.name ?: "", style = MaterialTheme.typography.headlineMedium, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    pane.resolved?.channel?.name?.let { Text(it, style = MaterialTheme.typography.titleSmall, color = Palette.TallyText, maxLines = 1) }
                }
                Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(horizontal = 48.dp, vertical = 36.dp)) {
                    TvProgress(pane, ui, barFocus)
                    Row(Modifier.padding(top = 18.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        TvRound(if (pane.playing) Icons.Default.Pause else Icons.Default.PlayArrow, if (pane.playing) "Pause" else "Play", playFocus) { pane.togglePlay() }
                        if (pane.isVod) {
                            TvRound(Icons.Default.Replay10, "Back 10 seconds") { pane.player?.seekBack() }
                            TvRound(Icons.Default.Forward10, "Forward 10 seconds") { pane.player?.seekForward() }
                        }
                        if (pane.index + 1 < pane.items.size) TvRound(Icons.Default.SkipNext, "Next") { pane.step(1) }
                        Spacer(Modifier.width(18.dp))
                        TvPill("Audio", Icons.Default.Audiotrack) { ui.panel = TvPanel.AUDIO }
                        TvPill("Subtitles", Icons.Default.ClosedCaption) { ui.panel = TvPanel.SUBTITLES }
                        if (pane.hooked) TvPill("Source", Icons.Default.Tune) { ui.panel = TvPanel.SOURCE }
                        TvPill(AspectModes.firstOrNull { it.first == host.resizeMode }?.second ?: "Fit", Icons.Default.AspectRatio) { ui.panel = TvPanel.PICTURE }
                        Spacer(Modifier.weight(1f))
                        TvRound(Icons.AutoMirrored.Filled.ArrowBack, "Back", onClick = onExit)
                    }
                }
            }
        }
        ui.seekHint?.let {
            Text(it, Modifier.align(Alignment.TopCenter).padding(top = 48.dp).clip(RoundedCornerShape(24.dp)).background(Color(0xCC000000))
                .padding(horizontal = 22.dp, vertical = 12.dp), color = Color.White, style = MaterialTheme.typography.titleLarge)
        }
        if (ui.panel != TvPanel.NONE) TvPlayerPanel(ui)
    }
}

@Composable
private fun TvProgress(pane: Pane, ui: TvPlayerState, focus: FocusRequester) {
    val pos by produceState(0L to 0L, pane.player, ui.controls) {
        while (true) { val p = pane.player; value = (p?.currentPosition ?: 0L) to (p?.duration?.takeIf { it > 0 } ?: 0L); delay(250) }
    }
    if (!pane.isVod || pos.second <= 0) return
    val target = ui.scrubTo
    val shown = target ?: pos.first
    val f = ui.barFocused
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(Pane.formatTime(shown), color = if (target != null) Palette.Tally else Color.White, style = MaterialTheme.typography.titleSmall)
        BoxWithConstraints(
            Modifier.weight(1f).padding(horizontal = 16.dp).height(28.dp)
                .onFocusChanged { ui.barFocused = it.isFocused }
                .focusRequester(focus)
                .focusable(),
            contentAlignment = Alignment.CenterStart,
        ) {
            val w = maxWidth
            val played = (pos.first.toFloat() / pos.second).coerceIn(0f, 1f)
            val at = (shown.toFloat() / pos.second).coerceIn(0f, 1f)
            Box(Modifier.fillMaxWidth().height(if (f) 10.dp else 6.dp).clip(RoundedCornerShape(5.dp)).background(Color(0x44FFFFFF))) {
                Box(Modifier.fillMaxWidth(played).fillMaxHeight().background(if (target != null) Color(0x99FFFFFF) else Palette.Tally))
                if (target != null) Box(Modifier.fillMaxWidth(at).fillMaxHeight().background(Palette.Tally.copy(alpha = 0.85f)))
            }
            if (f) Box(Modifier.offset(x = (w * at - 11.dp).coerceAtLeast(0.dp)).size(22.dp).clip(CircleShape).background(Color.White))
        }
        Text(Pane.formatTime(pos.second), color = Color.White, style = MaterialTheme.typography.titleSmall)
    }
    if (f) Text(if (target != null) "OK to jump now  ·  Back to cancel" else "◀ ▶ to scrub  ·  hold to go faster  ·  OK to pause",
        Modifier.padding(top = 6.dp), color = Palette.Muted, style = MaterialTheme.typography.labelMedium)
}

@Composable
private fun TvRound(icon: ImageVector, label: String, fr: FocusRequester? = null, onClick: () -> Unit) {
    TvFocusable(onClick, shape = CircleShape, scale = 1.12f, focusRequester = fr) { f ->
        Box(Modifier.size(56.dp).background(if (f) Color.White else Color(0x33FFFFFF)), contentAlignment = Alignment.Center) {
            Icon(icon, label, tint = if (f) Color.Black else Color.White, modifier = Modifier.size(30.dp))
        }
    }
}

@Composable
private fun TvPill(text: String, icon: ImageVector, onClick: () -> Unit) {
    TvFocusable(onClick, shape = RoundedCornerShape(24.dp), scale = 1.06f) { f ->
        Row(Modifier.background(if (f) Color.White else Color(0x33FFFFFF)).padding(horizontal = 18.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, Modifier.size(20.dp), tint = if (f) Color.Black else Color.White)
            Text(text, Modifier.padding(start = 8.dp), color = if (f) Color.Black else Color.White, style = MaterialTheme.typography.titleSmall, maxLines = 1)
        }
    }
}

/** Right-hand list for audio, subtitles, source or picture shape. */
@Composable
private fun TvPlayerPanel(ui: TvPlayerState) {
    val host = ui.host
    val pane = host.main
    val ctx = LocalContext.current
    val first = remember { FocusRequester() }
    @Suppress("UNUSED_EXPRESSION") pane.tracksTick
    LaunchedEffect(ui.panel) { first.focusSoon() }
    data class Opt(val label: String, val on: Boolean, val act: () -> Unit)
    val (title, opts, note) = when (ui.panel) {
        TvPanel.AUDIO -> Triple("Audio", pane.audioTracks().map { t -> Opt(t.label, t.selected) { pane.selectAudio(t) } } +
            listOf(0 to "Sound as recorded", 1 to "Clearer voices", 2 to "Night: even out loud and quiet").map { (m, l) -> Opt(l, pane.voiceMode == m) { pane.chooseVoiceMode(m) } } +
            listOf(Opt("Audio sync: sound earlier (−50 ms)", false) { AudioSync.set(ctx, AudioSync.delayMs - 50) },
                Opt("Audio sync: sound later (+50 ms)", false) { AudioSync.set(ctx, AudioSync.delayMs + 50) }) +
            (if (AudioSync.delayMs != 0) listOf(Opt("Audio sync: reset", false) { AudioSync.set(ctx, 0) }) else emptyList()),
            "Sync now ${AudioSync.delayMs} ms on ${AudioSync.routeName} (saved for it). Tunnelled video ignores sync adjustments: turn it off in Settings if you need them.")
        TvPanel.SUBTITLES -> Triple("Subtitles", listOf(Opt("Off", !pane.subtitlesOn) { pane.selectText(null) }) +
            pane.textTracks().map { t -> Opt("${t.label} · in the file", pane.extSel < 0 && pane.subtitlesOn && t.selected) { pane.selectText(t) } } +
            pane.extSubs.mapIndexed { i, x -> Opt(x.label + (if (x.note.isNotEmpty()) " · ${x.note.lowercase()}" else ""), i == pane.extSel) { pane.selectExternal(i) } } +
            (if (pane.extSel >= 0) listOf(Opt("Earlier (−0.25 s)", false) { pane.subDelayMs -= 250 }, Opt("Later (+0.25 s)", false) { pane.subDelayMs += 250 }) else emptyList()) +
            listOf(1f to "Normal size", 1.3f to "Large").map { (v, l) -> Opt(l, host.subtitleScale == v) { host.setSubtitleSize(v) } },
            if (pane.subDelayMs != 0L) "Shifted by ${pane.subDelayMs} ms" else null)
        TvPanel.SOURCE -> {
            val e = pane.entry
            val ex = PlaybackHooks.extras
            Triple("Source", e?.variants?.mapIndexed { i, c ->
                Opt(ex?.versionLabel(e, c) ?: "Source ${i + 1}", i == pane.variantIndex) { if (!pane.fetchingLink && i != pane.variantIndex) { pane.pickVersion(i); ui.panel = TvPanel.NONE } }
            }.orEmpty(), if (pane.fetchingLink) "Getting the source ready… choose another once it's playing." else "Best first. Your place is kept when switching.")
        }
        TvPanel.PICTURE -> Triple("Picture", AspectModes.map { (m, l) -> Opt(l, host.resizeMode == m) { host.setResize(m) } }, null)
        TvPanel.NONE -> return
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.CenterEnd) {
        Column(Modifier.width(460.dp).fillMaxHeight().background(Color(0xF0151320)).padding(28.dp)) {
            Text(title, style = MaterialTheme.typography.headlineSmall, color = Color.White)
            note?.let { Text(it, Modifier.padding(top = 6.dp, bottom = 10.dp), style = MaterialTheme.typography.bodySmall, color = Palette.Muted) }
            if (opts.isEmpty()) Text("Nothing to choose for this stream.", color = Palette.Muted)
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                itemsIndexed(opts) { i, o ->
                    TvFocusable(o.act, Modifier.fillMaxWidth(), scale = 1.02f, focusRequester = if (i == 0) first else null) { f ->
                        Row(Modifier.fillMaxWidth().background(if (f) Color.White else if (o.on) Palette.TallyDim else Color(0x22FFFFFF)).padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text(o.label, Modifier.weight(1f), color = if (f) Color.Black else Color.White, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            if (o.on) Text("✓", color = if (f) Color.Black else Palette.Tally, style = MaterialTheme.typography.titleMedium)
                        }
                    }
                }
            }
        }
    }
}

/**
 * Skip intro / recap / credits (a focused button, so OK presses it), the next episode offered when the credits
 * start, and the next one fetched ahead. Same timings as the phone.
 */
@Composable
private fun TvExtras(ui: TvPlayerState) {
    val host = ui.host
    val pane = host.main
    val ex = PlaybackHooks.extras
    val entry = pane.entry
    var pos by remember { mutableStateOf(0L to 0L) }
    LaunchedEffect(entry?.key) {
        if (ex == null || entry == null) return@LaunchedEffect
        var offered = false; var prepared = false
        val autoSkipped = HashSet<Long>()
        while (true) {
            val p = pane.player
            if (p != null && p.duration > 0) {
                val now = p.currentPosition; val dur = p.duration
                pos = now to dur
                val next = pane.items.getOrNull(pane.index + 1)
                if (!prepared && next != null && now > dur * 0.75) { prepared = true; PlaybackHooks.resolver?.prepare(next) }
                val upAt = ex.upNextAt(entry, dur)
                if (!offered && next != null && upAt != null && now >= upAt && now < dur - 1500 && host.upNextAt == 0L) { offered = true; host.startUpNext() }
                if (ex.autoSkip) ex.skipAt(entry, now, dur)?.let { s ->
                    if (!s.label.contains("credits", true) && autoSkipped.add(s.startMs) && p.isPlaying) { p.seekTo(s.endMs); pane.status = "Skipped ${s.label.removePrefix("Skip ").lowercase()}" }
                }
            }
            delay(500)
        }
    }
    val skip = if (ex != null && entry != null && !ui.controls && ui.panel == TvPanel.NONE && host.upNextAt == 0L) ex.skipAt(entry, pos.first, pos.second)
        ?.takeIf { !(ex.autoSkip && !it.label.contains("credits", true)) } else null
    TvSkip.visible = skip != null || host.upNextAt != 0L
    val fr = remember { FocusRequester() }
    if (skip != null) {
        LaunchedEffect(skip.startMs) { fr.focusSoon() }
        Box(Modifier.fillMaxSize().padding(48.dp), contentAlignment = Alignment.BottomEnd) {
            TvFocusable({ pane.player?.seekTo(skip.endMs.coerceAtMost((pane.player?.duration ?: skip.endMs) - 500)) }, shape = RoundedCornerShape(14.dp), focusRequester = fr) { f ->
                Row(Modifier.background(if (f) Color.White else Color(0xDDFFFFFF)).padding(horizontal = 22.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.SkipNext, null, tint = Color.Black)
                    Text(skip.label, Modifier.padding(start = 8.dp), color = Color.Black, style = MaterialTheme.typography.titleMedium)
                }
            }
        }
    }
    if (host.upNextAt != 0L) {
        val next = pane.items.getOrNull(pane.index + 1)
        val left by produceState(10L, host.upNextAt) {
            while (host.upNextAt > 0) { value = ((host.upNextAt - android.os.SystemClock.elapsedRealtime() + 999) / 1000).coerceAtLeast(0); delay(200) }
        }
        LaunchedEffect(host.upNextAt) { fr.focusSoon() }
        Box(Modifier.fillMaxSize().padding(48.dp), contentAlignment = Alignment.BottomEnd) {
            Column(Modifier.width(420.dp).clip(RoundedCornerShape(18.dp)).background(Color(0xEE151320)).padding(20.dp)) {
                Text("Up next in ${left}s", color = Palette.Tally, style = MaterialTheme.typography.titleSmall)
                Text(next?.name ?: "", Modifier.padding(top = 4.dp), color = Color.White, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Row(Modifier.padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    TvFocusable({ host.playNextNow() }, shape = RoundedCornerShape(22.dp), focusRequester = fr) { f ->
                        Text("Play now", Modifier.background(if (f) Color.White else Palette.Tally).padding(horizontal = 18.dp, vertical = 10.dp),
                            color = if (f) Color.Black else Palette.OnTally, style = MaterialTheme.typography.titleSmall)
                    }
                    TvFocusable({ host.cancelUpNext() }, shape = RoundedCornerShape(22.dp)) { f ->
                        Text("Cancel", Modifier.background(if (f) Color.White else Color(0x33FFFFFF)).padding(horizontal = 18.dp, vertical = 10.dp),
                            color = if (f) Color.Black else Color.White, style = MaterialTheme.typography.titleSmall)
                    }
                }
            }
        }
    }
}
