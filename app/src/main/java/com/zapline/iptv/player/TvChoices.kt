package com.zapline.iptv.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.zapline.iptv.media.FileTrack
import com.zapline.iptv.lang.ChannelNames
import com.zapline.iptv.ui.Palette

/** On the remote control: the sound, subtitles and version that are on, each opening a list to choose from. */
@Composable
internal fun TvChoices(host: PlayerHost, pane: Pane, onTv: Boolean) {
    val versions = tvVersions(pane)
    Column(Modifier.padding(top = 20.dp).widthIn(max = 520.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Color(0x14FFFFFF))) {
        if (onTv) {
            val f = TvLink.tracks
            ChoiceRow(Icons.Default.Audiotrack, "Audio", f?.audio?.firstOrNull { it.id == TvLink.audio }?.label ?: if (TvLink.read) "Chosen by the TV" else "Reading the file…") { host.panel = Panel.TV_AUDIO }
            Line()
            ChoiceRow(Icons.Default.ClosedCaption, "Subtitles", when (val s = TvLink.sub) {
                TvLink.Sub.Off -> "Off"
                is TvLink.Sub.InFile -> f?.subtitles?.firstOrNull { it.id == s.id }?.let { it.label + " · in the file" } ?: "In the file"
                is TvLink.Sub.Found -> s.s.label + " · downloaded"
            }) { host.panel = Panel.TV_SUBTITLES }
        }
        if (versions.size > 1) { if (onTv) Line(); ChoiceRow(Icons.Default.HighQuality, "Version", versions.firstOrNull { it.on }?.title ?: "Choose") { host.panel = Panel.TV_VERSION } }
    }
}

@Composable
private fun Line() = Box(Modifier.padding(start = 54.dp).fillMaxWidth().height(1.dp).background(Color(0x14FFFFFF)))

@Composable
private fun ChoiceRow(icon: ImageVector, what: String, value: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).padding(horizontal = 16.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(22.dp), tint = Palette.Tally)
        Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
            Text(what, style = MaterialTheme.typography.labelMedium, color = Color(0xB3FFFFFF))
            Text(value, style = MaterialTheme.typography.bodyMedium, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Color(0x80FFFFFF))
    }
}

private class Version(val at: Int, val title: String, val detail: String?, val note: String?, val on: Boolean)

private fun tvVersions(pane: Pane): List<Version> {
    val e = pane.entry ?: return emptyList(); val x = PlaybackHooks.extras?.takeIf { pane.hooked }
    val names = e.variants.map { c -> x?.versionLabel(e, c) ?: if (x == null) ChannelNames.versionLabel(c.name) else null }
    // Once the real list is known, places with nothing in them aren't shown.
    val known = names.any { it != null }
    return e.variants.mapIndexedNotNull { i, c -> val n = names[i] ?: if (known) return@mapIndexedNotNull null else "Version ${i + 1}"; Version(i, n, x?.versionDetail(e, c), x?.tvNote(e, c), i == pane.variantIndex) }
}

/** The lists themselves. What's on has the tick. */
@Composable
internal fun TvPanel(host: PlayerHost, which: Panel) {
    val pane = host.main; val onTv = host.caster?.onTv == true; val close = { host.panel = Panel.NONE }
    PanelTitle(when (which) { Panel.TV_AUDIO -> "Audio on the TV"; Panel.TV_SUBTITLES -> "Subtitles on the TV"; else -> "Version on the TV" }, close)
    Column(Modifier.verticalScroll(rememberScrollState()).padding(start = 10.dp, end = 10.dp, bottom = 24.dp)) {
        when (which) {
            Panel.TV_AUDIO -> {
                val l = TvLink.tracks?.audio.orEmpty()
                l.forEach { t -> Choice(t.label, null, when (t.trouble) { 0 -> null; 1 -> "Some TVs can't play ${t.codec}"; 2 -> "Many TVs can't play ${t.codec}"; else -> "Most TVs can't play ${t.codec}" }, t.id == TvLink.audio) { TvLink.pickAudio(t); close() } }
                Say(when { l.isEmpty() && !TvLink.read -> "Reading the file…"; l.isEmpty() -> "This file's tracks can't be read, so the TV chooses. Pick another version, or use the TV's own remote."
                    l.size == 1 -> "This version only has this one. Another version may have more."; else -> "The film stops for a few seconds and carries on from the same place." })
            }
            Panel.TV_SUBTITLES -> {
                val own = TvLink.tracks?.subtitles.orEmpty(); val found = TvLink.found
                Choice("Off", null, null, TvLink.sub == TvLink.Sub.Off) { TvLink.pickSubtitle(TvLink.Sub.Off); close() }
                if (own.isNotEmpty()) Head("In the file")
                own.forEach { t: FileTrack -> Choice(t.label, null, if (t.trouble > 0) "Made of pictures: many TVs can't show these" else null, TvLink.sub == TvLink.Sub.InFile(t.id)) { TvLink.pickSubtitle(TvLink.Sub.InFile(t.id)); close() } }
                if (found == null || found.isNotEmpty()) Head("Downloaded")
                found?.forEach { s -> Choice(s.label, s.note.ifEmpty { null }, null, TvLink.sub == TvLink.Sub.Found(s)) { TvLink.pickSubtitle(TvLink.Sub.Found(s)); close() } }
                if (found == null) Say("Looking for more…")
                Say(if (own.isEmpty() && found?.isEmpty() == true) "No subtitles found for this one." else "If one doesn't show up on the TV, try one from the other group. The film stops for a few seconds and carries on from the same place.")
            }
            else -> {
                tvVersions(pane).forEach { v -> Choice(v.title, v.detail, v.note, v.on) { if (onTv) TvLink.pickVersion(v.at) else pane.pickVersion(v.at); close() } }
                Say("Best first. Changing takes a few seconds and keeps your place.")
            }
        }
    }
}

@Composable
private fun Head(t: String) = Text(t, Modifier.padding(start = 12.dp, top = 14.dp, bottom = 4.dp), style = MaterialTheme.typography.titleSmall, color = Palette.Tally)

@Composable
private fun Say(t: String) = Text(t, Modifier.padding(horizontal = 12.dp, vertical = 10.dp), style = MaterialTheme.typography.bodySmall, color = Palette.Muted)

@Composable
private fun Choice(title: String, detail: String?, note: String?, on: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(if (on) Palette.TallyDim else Color.Transparent).clickable(role = Role.RadioButton, onClick = onClick).semantics { selected = on }.padding(horizontal = 12.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = if (on) Palette.TallyText else Palette.Text)
            detail?.let { Text(it, Modifier.padding(top = 2.dp), style = MaterialTheme.typography.bodySmall, color = Palette.Muted, maxLines = 2, overflow = TextOverflow.Ellipsis) }
            note?.let { Text(it, Modifier.padding(top = 2.dp), style = MaterialTheme.typography.bodySmall, color = Palette.Tally) }
        }
        Box(Modifier.padding(start = 12.dp).size(24.dp)) { if (on) Icon(Icons.Default.Check, "On now", tint = Palette.Tally) }
    }
}
