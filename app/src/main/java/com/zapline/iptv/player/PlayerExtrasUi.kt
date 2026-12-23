package com.zapline.iptv.player

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.Equalizer
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.zapline.iptv.ui.Palette
import kotlinx.coroutines.delay
import kotlin.math.abs

/**
 * The film's timeline: what's played, what's already loaded, chapter gaps, and intro / credits shaded.
 * Drag anywhere on it; slide your finger away from the bar while dragging for finer steps.
 */
@Composable
internal fun Timeline(pane: Pane, active: Boolean, onTouch: () -> Unit, modifier: Modifier = Modifier, live: Boolean = true) {
    var pos by remember { mutableStateOf(0L) }
    var dur by remember { mutableStateOf(0L) }
    var loaded by remember { mutableStateOf(0L) }
    var drag by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(pane.player, active) {
        while (true) {
            pane.player?.let { p -> pos = p.currentPosition.coerceAtLeast(0); dur = p.duration.coerceAtLeast(0); loaded = p.bufferedPosition }
            if (!active) break
            delay(250)
        }
    }
    val segs = remember(pane.entry?.key, dur, pane.chapters, pos / 20_000) { pane.entry?.let { PlaybackHooks.extras?.takeIf { _ -> pane.hooked }?.segments(it, dur) }.orEmpty() }
    val marks = pane.chapters
    val curDur by rememberUpdatedState(dur)
    val touch by rememberUpdatedState(onTouch)
    val h by animateDpAsState(if (drag != null) 10.dp else 5.dp, label = "bar")
    val accent = Palette.Tally
    val at = drag?.let { (it * dur).toLong() } ?: pos
    Column(modifier.fillMaxWidth()) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val wPx = constraints.maxWidth.toFloat()
            Canvas(
                Modifier.fillMaxWidth().height(36.dp).semantics { contentDescription = "Timeline" }.pointerInput(pane) {
                    awaitEachGesture {
                        val d = awaitFirstDown()
                        if (curDur <= 0) return@awaitEachGesture
                        d.consume()
                        var f = (d.position.x / size.width).coerceIn(0f, 1f)
                        drag = f; touch()
                        while (true) {
                            val e = awaitPointerEvent()
                            val c = e.changes.firstOrNull { it.id == d.id } ?: break
                            if (!c.pressed) break
                            val away = abs(c.position.y - d.position.y)
                            val fine = when { away > 420 -> 0.1f; away > 240 -> 0.25f; away > 120 -> 0.5f; else -> 1f }
                            f = if (fine == 1f && abs(c.position.x / size.width - f) < 0.2f) (c.position.x / size.width).coerceIn(0f, 1f) else (f + c.positionChange().x * fine / size.width).coerceIn(0f, 1f)
                            drag = f; c.consume(); touch()
                        }
                        drag?.let { pane.player?.seekTo((it * curDur).toLong()) }
                        pos = ((drag ?: 0f) * curDur).toLong(); drag = null
                    }
                },
            ) {
                val hp = h.toPx(); val y = (size.height - hp) / 2
                fun bar(from: Float, to: Float, c: Color) { if (to > from) drawRoundRect(c, Offset(from * size.width, y), Size((to - from) * size.width, hp), CornerRadius(hp / 2)) }
                bar(0f, 1f, Color(0x40FFFFFF))
                if (dur > 0) {
                    bar(0f, (loaded.toFloat() / dur).coerceIn(0f, 1f), Color(0x55FFFFFF))
                    segs.forEach { s -> bar((s.startMs.toFloat() / dur).coerceIn(0f, 1f), (s.endMs.toFloat() / dur).coerceIn(0f, 1f), Color(0x66FFFFFF)) }
                    bar(0f, (at.toFloat() / dur).coerceIn(0f, 1f), accent)
                    marks.drop(1).forEach { m -> val x = m.startMs.toFloat() / dur * size.width; drawRect(Color(0xCC000000), Offset(x - 1.dp.toPx(), y), Size(2.dp.toPx(), hp)) }
                    drawCircle(if (drag != null) Color.White else accent, (if (drag != null) 11.dp else 7.dp).toPx(), Offset((at.toFloat() / dur).coerceIn(0f, 1f) * size.width, size.height / 2))
                }
            }
            // While dragging: where it'll land, right above the finger.
            if (drag != null && dur > 0) {
                val d = LocalDensity.current
                val x = with(d) { (drag!! * wPx).toDp() }; val w = with(d) { wPx.toDp() }
                Column(Modifier.offset(x = (x - 70.dp).coerceIn(0.dp, (w - 140.dp).coerceAtLeast(0.dp)), y = (-46).dp).width(140.dp).clip(RoundedCornerShape(12.dp)).background(Color(0xF2100E18)).padding(horizontal = 8.dp, vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(Pane.formatTime(at), color = Color.White, style = MaterialTheme.typography.titleSmall)
                    (pane.chapterAt(at)?.title ?: segs.firstOrNull { at in it.startMs..it.endMs }?.label)?.let { Text(it, color = Color(0xCCFFFFFF), style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
            }
        }
        Row(Modifier.fillMaxWidth().offset(y = (-4).dp), verticalAlignment = Alignment.CenterVertically) {
            Text(Pane.formatTime(at), color = Color.White, style = MaterialTheme.typography.labelMedium)
            Text(pane.chapterAt(at)?.title?.let { "  ·  $it" } ?: "", Modifier.weight(1f), color = Color(0xB3FFFFFF), style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (dur > 0) "−" + Pane.formatTime((dur - at).coerceAtLeast(0)) + endsAt(dur - at, pane) else "--:--", color = Color.White, style = MaterialTheme.typography.labelMedium)
        }
    }
}

/** "· ends 22:41" */
private fun endsAt(leftMs: Long, pane: Pane): String {
    val t = System.currentTimeMillis() + (leftMs / pane.speed.coerceAtLeast(0.25f)).toLong()
    return "  ·  ends " + java.text.SimpleDateFormat("HH:mm", java.util.Locale.UK).format(java.util.Date(t))
}

/** Downloaded subtitles, drawn over the picture (or under it, when the picture doesn't fill an upright screen). */
@Composable
internal fun SubtitleOverlay(pane: Pane, host: PlayerHost, below: Boolean, modifier: Modifier = Modifier) {
    val text = pane.extText ?: return
    var lines by remember { mutableStateOf<List<com.zapline.iptv.stream.Cue>>(emptyList()) }
    LaunchedEffect(text, pane.player) {
        while (true) {
            pane.player?.let { p -> val now = text.at(p.currentPosition - pane.subDelayMs); if (now != lines) lines = now }
            delay(60)
        }
    }
    BoxWithConstraints(modifier.fillMaxSize()) {
        // In the small upright player the buttons cover the whole picture: subtitles step aside until they're gone.
        if (lines.isEmpty() || (host.controls && maxHeight < 300.dp)) return@BoxWithConstraints
        val size = pane.player?.videoSize
        val ratio = size?.takeIf { it.height > 0 }?.let { it.width * it.pixelWidthHeightRatio / it.height } ?: (16f / 9f)
        val upright = maxHeight > maxWidth
        val pictureBottom = maxHeight / 2 + maxWidth / ratio / 2
        val under = below && upright && pictureBottom < maxHeight * 0.72f
        val base = if (upright) 18f else (maxHeight.value * 0.056f).coerceIn(12f, 34f)
        val align = if (under) Modifier.align(Alignment.TopCenter).padding(top = pictureBottom + 14.dp)
            else Modifier.align(Alignment.BottomCenter).padding(bottom = maxHeight * host.subtitleLift)
        val lift = if (host.controls && !under && !host.pip) 74.dp else 0.dp
        Text(
            lines.joinToString("\n") { it.text },
            align.padding(horizontal = 24.dp).offset(y = -lift).clip(RoundedCornerShape(8.dp))
                .background(if (host.subtitleStyle == 1) Color(0xB3000000) else Color.Transparent).padding(horizontal = 10.dp, vertical = 4.dp),
            color = if (host.subtitleStyle == 2) Color(0xFFFFE36B) else Color.White, textAlign = TextAlign.Center,
            fontStyle = if (lines.all { it.italic }) FontStyle.Italic else FontStyle.Normal,
            style = MaterialTheme.typography.titleMedium.copy(fontSize = (base * host.subtitleScale).sp, lineHeight = (base * host.subtitleScale * 1.28f).sp, fontWeight = FontWeight.SemiBold,
                fontFamily = com.zapline.iptv.ui.Body, shadow = if (host.subtitleStyle == 1) null else Shadow(Color.Black, Offset(0f, 2f), 9f)),
        )
    }
}

/** Offered when a version keeps stopping to load (unless swapping by itself is on). */
@Composable
internal fun LighterCard(pane: Pane, modifier: Modifier = Modifier) {
    val to = pane.lighterOffer ?: return
    val label = pane.entry?.let { e -> e.variants.getOrNull(to)?.let { PlaybackHooks.extras?.versionLabel(e, it) } }?.substringBefore("  ·  ")
    Row(modifier.widthIn(max = 460.dp).padding(16.dp).clip(RoundedCornerShape(18.dp)).background(Color(0xF2100E18)).padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("This version is heavy for your connection", color = Color.White, style = MaterialTheme.typography.titleSmall)
            label?.let { Text("Lighter: $it", color = Color(0xB3FFFFFF), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        Text("Keep", Modifier.clickable { pane.lighterOffer = null }.padding(10.dp), color = Color(0xB3FFFFFF), style = MaterialTheme.typography.labelLarge)
        Text("Switch", Modifier.clip(RoundedCornerShape(16.dp)).background(Palette.Tally).clickable { pane.lighterOffer = null; pane.pickVersion(to) }.padding(horizontal = 14.dp, vertical = 9.dp),
            color = Palette.OnTally, style = MaterialTheme.typography.labelLarge)
    }
}

/** Subtitle choices: the file's own, downloaded ones, timing, and how they look. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SubtitleChoices(host: PlayerHost, pane: Pane, option: @Composable (String, Boolean, () -> Unit) -> Unit, hint: @Composable (String) -> Unit) {
    @Suppress("UNUSED_EXPRESSION") pane.tracksTick
    val own = pane.textTracks()
    option("Off", !pane.subtitlesOn) { pane.selectText(null) }
    own.forEach { t -> option("${t.label}  ·  in the file", pane.extSel < 0 && pane.subtitlesOn && t.selected) { pane.selectText(t) } }
    pane.extSubs.forEachIndexed { i, s ->
        option(s.label + (if (s.note.isNotEmpty()) "  ·  ${s.note.lowercase()}" else "") + (if (i == pane.extSel && pane.extLoading) "  ·  loading…" else ""), i == pane.extSel) { pane.selectExternal(i) }
    }
    if (own.isEmpty() && pane.extSubs.isEmpty()) hint(if (pane.isVod) "No subtitles found for this one yet." else "This stream doesn't carry subtitles or captions.")
    if (pane.extSel >= 0) {
        Row(Modifier.fillMaxWidth().padding(top = 10.dp).clip(RoundedCornerShape(16.dp)).background(Palette.Dusk).padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Step(Icons.Default.Remove, "Subtitles 0.25 seconds earlier") { pane.subDelayMs -= 250 }
            Column(Modifier.weight(1f).clickable { pane.subDelayMs = 0 }, horizontalAlignment = Alignment.CenterHorizontally) {
                Text(when { pane.subDelayMs == 0L -> "In time"; pane.subDelayMs > 0 -> "%.2f s later".format(pane.subDelayMs / 1000f); else -> "%.2f s earlier".format(-pane.subDelayMs / 1000f) }, style = MaterialTheme.typography.titleSmall)
                Text(if (pane.subDelayMs == 0L) "Move them if they're early or late" else "Tap to reset", style = MaterialTheme.typography.labelSmall, color = Palette.Muted)
            }
            Step(Icons.Default.Add, "Subtitles 0.25 seconds later") { pane.subDelayMs += 250 }
        }
    }
    FlowRow(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(0.8f to "Small", 1f to "Normal", 1.3f to "Large", 1.6f to "Huge").forEach { (v, l) -> SmallChip(l, host.subtitleScale == v) { host.setSubtitleSize(v) } }
        listOf(0 to "Shadow", 1 to "Box", 2 to "Yellow").forEach { (v, l) -> SmallChip(l, host.subtitleStyle == v) { host.chooseSubtitleStyle(v) } }
        listOf(0.05f to "Low", 0.14f to "Higher").forEach { (v, l) -> SmallChip(l, host.subtitleLift == v) { host.chooseSubtitleLift(v) } }
    }
}

@Composable
private fun Step(icon: ImageVector, label: String, onClick: () -> Unit) {
    Box(Modifier.size(44.dp).clip(CircleShape).background(Palette.Haze).clickable(onClick = onClick).semantics { contentDescription = label }, contentAlignment = Alignment.Center) { Icon(icon, null, tint = Palette.Text) }
}

@Composable
internal fun SmallChip(text: String, on: Boolean, onClick: () -> Unit) {
    Text(text, Modifier.clip(RoundedCornerShape(16.dp)).background(if (on) Palette.Tally else Palette.Dusk).clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 9.dp),
        style = MaterialTheme.typography.labelLarge, color = if (on) Palette.OnTally else Palette.Text, maxLines = 1, softWrap = false)
}

/**
 * Under the picture when the phone is upright: what this is, quick controls, chapters, and the episodes that follow.
 */
internal fun LazyListScope.vodDetails(host: PlayerHost, actions: PlayerActions, pane: Pane) {
    item(key = "about") {
        val e = pane.entry ?: return@item
        val about = remember(e.key) { PlaybackHooks.extras?.about(e) }
        var more by remember(e.key) { mutableStateOf(false) }
        Column(Modifier.padding(horizontal = 20.dp, vertical = 16.dp)) {
            Text(about?.title ?: e.name, style = MaterialTheme.typography.headlineSmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
            (about?.line ?: pane.channel?.group)?.let { Text(it, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall, color = Palette.Muted) }
            pane.entry?.let { en -> pane.channel?.let { ch -> PlaybackHooks.extras?.takeIf { pane.hooked }?.versionLabel(en, ch) } }?.let { v ->
                Row(Modifier.padding(top = 10.dp).clip(RoundedCornerShape(10.dp)).clickable { host.panel = Panel.SETTINGS }, verticalAlignment = Alignment.CenterVertically) {
                    Text(v, style = MaterialTheme.typography.labelMedium, color = Palette.TallyText, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Row(Modifier.padding(top = 16.dp).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Quick(Icons.Default.SwapVert, "Upright", Modifier.weight(1f)) { host.surf = true }
                Quick(Icons.Default.ClosedCaption, "Subtitles", Modifier.weight(1f), pane.subtitlesOn) { pane.subtitlesDefault(!pane.subtitlesOn) }
                Quick(Icons.Default.Equalizer, listOf("Sound", "Voices", "Night")[pane.voiceMode.coerceIn(0, 2)], Modifier.weight(1f), pane.voiceMode > 0) {
                    pane.chooseVoiceMode((pane.voiceMode + 1) % 3)
                    pane.status = listOf("Sound as recorded", "Clearer voices", "Night: quiet parts louder, loud parts softer")[pane.voiceMode]
                }
                Quick(Icons.Default.PictureInPictureAlt, "Mini", Modifier.weight(1f)) { actions.enterPip() }
                Quick(Icons.Default.Tune, "More", Modifier.weight(1f)) { host.panel = Panel.SETTINGS }
            }
            if (host.caster != null) Row(Modifier.padding(top = 8.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Palette.Night).clickable { host.panel = Panel.CAST }.padding(vertical = 13.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Cast, null, Modifier.size(20.dp), tint = Palette.Text); Text("Play on TV", Modifier.padding(start = 10.dp), style = MaterialTheme.typography.labelLarge)
            }
            about?.text?.let { Text(it, Modifier.padding(top = 16.dp).clickable { more = !more }, style = MaterialTheme.typography.bodyMedium, color = Palette.Muted, maxLines = if (more) 30 else 4, overflow = TextOverflow.Ellipsis) }
        }
    }
    if (pane.chapters.size > 1) {
        item(key = "chapters-h") { Text("Chapters", Modifier.padding(start = 20.dp, top = 8.dp, bottom = 6.dp), style = MaterialTheme.typography.titleMedium) }
        item(key = "chapters") {
            androidx.compose.foundation.lazy.LazyRow(contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                itemsIndexed(pane.chapters) { _, c ->
                    Column(Modifier.width(150.dp).clip(RoundedCornerShape(14.dp)).background(Palette.Night).clickable { pane.player?.seekTo(c.startMs) }.padding(12.dp)) {
                        Text(c.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(Pane.formatTime(c.startMs), style = MaterialTheme.typography.labelMedium, color = Palette.Muted)
                    }
                }
            }
        }
    }
    if (pane.items.size > 1) {
        item(key = "next-h") { Text(if (host.feed) "In this feed" else "Episodes", Modifier.padding(start = 20.dp, top = 20.dp, bottom = 6.dp), style = MaterialTheme.typography.titleMedium) }
        itemsIndexed(pane.items, key = { i, it -> "$i|${it.key}" }) { i, it -> VodRow(it, i == pane.index) { if (i != pane.index) pane.play(i) } }
    }
}

@Composable
private fun Quick(icon: ImageVector, label: String, modifier: Modifier, lit: Boolean = false, onClick: () -> Unit) {
    Column(modifier.clip(RoundedCornerShape(16.dp)).background(if (lit) Palette.TallyDim else Palette.Night).clickable(onClick = onClick).padding(vertical = 11.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(icon, label, Modifier.size(22.dp), tint = if (lit) Palette.Tally else Palette.Text)
        Text(label, Modifier.padding(top = 5.dp), style = MaterialTheme.typography.labelSmall, color = if (lit) Palette.TallyText else Palette.Muted, maxLines = 1)
    }
}

@Composable
private fun VodRow(e: PlayEntry, current: Boolean, onClick: () -> Unit) {
    val a = remember(e.key) { PlaybackHooks.extras?.about(e) }
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 3.dp).clip(RoundedCornerShape(14.dp)).background(if (current) Palette.TallyDim else Color.Transparent).clickable(onClick = onClick).padding(8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(118.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(10.dp)).background(Palette.Dusk)) {
            AsyncImage(a?.art, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            if (current) Icon(Icons.Default.Equalizer, "Playing", Modifier.align(Alignment.Center).clip(CircleShape).background(Color(0x99000000)).padding(6.dp).size(20.dp), tint = Palette.Tally)
        }
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(a?.title ?: e.name, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            a?.line?.let { Text(it.substringAfter(" · "), style = MaterialTheme.typography.bodySmall, color = Palette.Muted, maxLines = 1) }
        }
    }
}
