package com.zapline.iptv.stream

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.zapline.iptv.ui.Palette
import kotlin.math.PI
import kotlin.math.sin

/** How a season looks: its colours, and what drifts about. */
internal class Look(val top: Color, val bottom: Color, val accent: Color, val bits: Color, val falls: Boolean, val hearts: Boolean = false)

internal fun look(id: String) = when (id) {
    "christmas" -> Look(Color(0xFF14563F), Color(0xFF0A221C), Color(0xFFF2C879), Color(0xF2FFFFFF), falls = true)
    "newyear" -> Look(Color(0xFF2B2A5C), Color(0xFF0F0F24), Color(0xFFFFD98A), Color(0xFFFFD98A), falls = false)
    "valentines" -> Look(Color(0xFF7A2140), Color(0xFF2A0D19), Color(0xFFFFB3C4), Color(0xFFFF8FAA), falls = false, hearts = true)
    "easter" -> Look(Color(0xFF4F6B34), Color(0xFF1A2414), Color(0xFFF6E58D), Color(0xFFFFD6E8), falls = true)
    "summer" -> Look(Color(0xFF0E6A7C), Color(0xFF08252D), Color(0xFFFFD166), Color(0xFFFFE9A8), falls = false)
    else -> Look(Color(0xFF6B2E0B), Color(0xFF1C0D08), Color(0xFFFFA24A), Color(0xFFFFA24A), falls = false)
}

/** Snow, petals, sparks or hearts, drifting slowly. */
@Composable
internal fun Drift(id: String, modifier: Modifier, count: Int = 34) {
    val l = look(id); val bits = remember(id) { val r = kotlin.random.Random(7); List(count) { FloatArray(5) { r.nextFloat() } } }
    val t by rememberInfiniteTransition(label = "drift").animateFloat(0f, 1f, infiniteRepeatable(tween(24_000, easing = LinearEasing)), label = "drift")
    val heart = remember { Path().apply { moveTo(0f, 0.35f); cubicTo(-0.9f, -0.35f, -0.35f, -0.95f, 0f, -0.4f); cubicTo(0.35f, -0.95f, 0.9f, -0.35f, 0f, 0.35f); close() } }
    Canvas(modifier) {
        for (b in bits) {
            // Whole turns per cycle, so nothing jumps when it starts over.
            val turns = 1 + (b[2] * 2.99f).toInt(); val p = (b[1] + t * turns) % 1f; val y = (if (l.falls) p else 1f - p) * 1.1f - 0.05f
            val x = b[0] + 0.03f * sin(2 * PI * (t * (1 + (b[3] * 2.99f).toInt()) + b[4])).toFloat(); val r = (1.1f + b[2] * 2.1f).dp.toPx(); val a = (0.25f + 0.6f * b[3]) * (if (l.falls) 1f else sin(PI * p).toFloat())
            val at = Offset(x * size.width, y * size.height)
            if (l.hearts) drawContext.canvas.let { drawContext.transform.translate(at.x, at.y); drawContext.transform.scale(r * 3, r * 3, Offset.Zero); drawPath(heart, l.bits, alpha = a * 0.8f); drawContext.transform.scale(1 / (r * 3), 1 / (r * 3), Offset.Zero); drawContext.transform.translate(-at.x, -at.y) }
            else drawCircle(l.bits, r, at, alpha = a)
        }
    }
}

/** On the home screen while it lasts. */
@Composable
internal fun SeasonSection(vm: StreamViewModel, s: Season, picks: List<Pick>) {
    val l = look(s.id); val d = remember { vm.today() }
    Box(Modifier.padding(start = 12.dp, end = 12.dp, top = 28.dp).fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(Brush.verticalGradient(listOf(l.top, l.bottom))).border(1.dp, Color(0x1FFFFFFF), RoundedCornerShape(28.dp))) {
        Drift(s.id, Modifier.matchParentSize())
        Column(Modifier.padding(top = 18.dp, bottom = 18.dp)) {
            Row(Modifier.fillMaxWidth().clickable { vm.openSeason(s) }.padding(start = 18.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(s.line(d), style = MaterialTheme.typography.labelLarge, color = l.accent)
                    Text(s.name, style = MaterialTheme.typography.headlineMedium.copy(fontSize = 30.sp), color = Color.White)
                }
                Text("See all", style = MaterialTheme.typography.labelLarge, color = Color.White); Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Color.White)
            }
            LazyRow(Modifier.padding(top = 14.dp), contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(picks, key = { it.key }) { p -> Poster(p.title, Modifier.width(112.dp), caption = false) { vm.openPick(p) } }
            }
        }
    }
}

/** Everything for one season, in rows by mood. */
@Composable
internal fun SeasonScreen(vm: StreamViewModel, nav: StreamNav, s: Season) {
    val l = look(s.id); val d = remember { vm.today() }; val fresh by vm.fresh.collectAsState()
    LaunchedEffect(s.id) { vm.loadFresh(s) }
    LazyColumn(Modifier.fillMaxSize().background(Palette.Ink), contentPadding = PaddingValues(bottom = 90.dp)) {
        item(key = "head") {
            Box(Modifier.fillMaxWidth().height(286.dp)) {
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to l.top, 0.62f to l.bottom, 1f to Palette.Ink)))
                Drift(s.id, Modifier.fillMaxSize(), 54)
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", Modifier.statusBarsPadding().padding(8.dp).clip(CircleShape).clickable { vm.season.value = null }.padding(12.dp), tint = Color.White)
                Column(Modifier.align(Alignment.BottomStart).padding(start = 20.dp, end = 20.dp, bottom = 12.dp)) {
                    Text(s.line(d), style = MaterialTheme.typography.titleMedium, color = l.accent)
                    Text(s.name, style = MaterialTheme.typography.displaySmall.copy(fontSize = 46.sp, lineHeight = 52.sp), color = Color.White)
                    Row(Modifier.padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(Modifier.height(46.dp).clip(RoundedCornerShape(23.dp)).background(Color.White).clickable { vm.surprise(s) }.padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Shuffle, null, Modifier.size(20.dp), tint = Color.Black); Text("Pick one for me", Modifier.padding(start = 8.dp), color = Color.Black, style = MaterialTheme.typography.titleSmall) }
                        Row(Modifier.height(46.dp).clip(RoundedCornerShape(23.dp)).background(Color(0x33FFFFFF)).clickable { nav.playRow(s.today(d).map { it.title }, 0) }.padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.SwapVert, null, Modifier.size(20.dp), tint = Color.White); Text("Feed", Modifier.padding(start = 8.dp), color = Color.White, style = MaterialTheme.typography.titleSmall) }
                    }
                }
            }
        }
        s.groups.forEachIndexed { i, g ->
            item(key = "g:${g.name}") {
                RowHeader(g.name)
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(g.picks, key = { it.key }) { p -> if (p.season != null) EpisodeCard(p) { vm.openPick(p) } else Poster(p.title, Modifier.width(118.dp)) { vm.openPick(p) } }
                }
            }
            if (i == 0) fresh[s.id]?.takeIf { it.isNotEmpty() }?.let { n ->
                item(key = "fresh") {
                    RowHeader(s.freshName)
                    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) { items(n, key = { it.id }) { t -> Poster(t, Modifier.width(118.dp)) { vm.open(t) } } }
                }
            }
        }
    }
}

@Composable
private fun EpisodeCard(p: Pick, onClick: () -> Unit) {
    Column(Modifier.width(214.dp).clip(RoundedCornerShape(16.dp)).clickable(onClick = onClick)) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(16.dp)).background(Palette.Dusk)) {
            // The still from the episode, over the show's own picture for the few that have none.
            AsyncImage(p.title.background, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            AsyncImage("https://episodes.metahub.space/${p.title.id}/${p.season}/${p.episode}/w780.jpg", null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
        Text(p.episodeName ?: "", Modifier.padding(top = 6.dp, start = 2.dp), style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(p.title.name + if (p.season == 0) " · Special" else " · S%02dE%02d".format(p.season, p.episode), Modifier.padding(start = 2.dp), style = MaterialTheme.typography.labelSmall, color = Palette.Faint, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** For the Search tab, where every season can be opened all year round. */
@Composable
internal fun SeasonTile(s: Season, onClick: () -> Unit) {
    val l = look(s.id); val art = remember(s.id) { s.groups.first().picks.first() }
    Box(Modifier.fillMaxWidth().height(92.dp).clip(RoundedCornerShape(18.dp)).background(Brush.linearGradient(listOf(l.top, l.bottom))).clickable(onClick = onClick).semantics { contentDescription = "${s.name} films and series" }) {
        AsyncImage(art.title.poster, null, Modifier.align(Alignment.CenterEnd).padding(end = 6.dp).width(46.dp).height(69.dp).graphicsLayer { rotationZ = 12f; translationY = 34f }.clip(RoundedCornerShape(8.dp)), contentScale = ContentScale.Crop)
        Text(s.name, Modifier.padding(14.dp), style = MaterialTheme.typography.titleMedium.copy(fontSize = 16.sp), color = Color.White, maxLines = 1, softWrap = false)
    }
}
