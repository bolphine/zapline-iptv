package com.zapline.books

import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.imageLoader
import coil.request.ImageRequest
import java.util.concurrent.ConcurrentHashMap

/** A reading lamp in a dark room: green-black surfaces, warm lamplight for whatever's playing, and each cover's own colour. */
object Ink {
    val Page = Color(0xFF0E1416)
    val Raised = Color(0xFF172023)
    val High = Color(0xFF222D31)
    val Line = Color(0xFF2C393E)
    val Text = Color(0xFFEFF3F0)
    val Soft = Color(0xFFA6B4B2)
    val Faint = Color(0xFF72817F)
    val Lamp = Color(0xFFFFC24B)
    val OnLamp = Color(0xFF241800)
    val LampDim = Color(0xFF3A3018)
    val Warn = Color(0xFFFF9A82)
}

val Serif = FontFamily(Font(R.font.young_serif))
val Sans = FontFamily(Font(R.font.manrope_regular), Font(R.font.manrope_medium, FontWeight.Medium), Font(R.font.manrope_semibold, FontWeight.SemiBold), Font(R.font.manrope_bold, FontWeight.Bold))

private val type = Typography(
    displaySmall = TextStyle(fontFamily = Serif, fontSize = 34.sp, lineHeight = 40.sp),
    headlineMedium = TextStyle(fontFamily = Serif, fontSize = 27.sp, lineHeight = 33.sp),
    headlineSmall = TextStyle(fontFamily = Serif, fontSize = 22.sp, lineHeight = 28.sp),
    titleLarge = TextStyle(fontFamily = Serif, fontSize = 19.sp, lineHeight = 25.sp),
    titleMedium = TextStyle(fontFamily = Sans, fontWeight = FontWeight.Bold, fontSize = 16.sp, lineHeight = 21.sp),
    titleSmall = TextStyle(fontFamily = Sans, fontWeight = FontWeight.SemiBold, fontSize = 14.5.sp, lineHeight = 19.sp),
    bodyLarge = TextStyle(fontFamily = Sans, fontSize = 16.sp, lineHeight = 25.sp),
    bodyMedium = TextStyle(fontFamily = Sans, fontSize = 14.5.sp, lineHeight = 21.sp),
    bodySmall = TextStyle(fontFamily = Sans, fontWeight = FontWeight.Medium, fontSize = 13.sp, lineHeight = 18.sp),
    labelLarge = TextStyle(fontFamily = Sans, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 18.sp),
    labelMedium = TextStyle(fontFamily = Sans, fontWeight = FontWeight.SemiBold, fontSize = 12.sp, lineHeight = 16.sp, fontFeatureSettings = "tnum"),
    labelSmall = TextStyle(fontFamily = Sans, fontWeight = FontWeight.Medium, fontSize = 11.sp, lineHeight = 14.sp),
)

@Composable
fun BooksTheme(content: @Composable () -> Unit) = MaterialTheme(darkColorScheme(primary = Ink.Lamp, onPrimary = Ink.OnLamp, background = Ink.Page, onBackground = Ink.Text, surface = Ink.Raised, onSurface = Ink.Text, surfaceVariant = Ink.High, onSurfaceVariant = Ink.Soft), typography = type) {
    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides Ink.Text, content = content)
}

/** The leading colour of a cover, dark enough for text to sit on. */
object Mood {
    private val known = ConcurrentHashMap<String, Color>()
    fun of(b: Bitmap): Color {
        val w = FloatArray(24); val r = FloatArray(24); val g = FloatArray(24); val l = FloatArray(24); val hsv = FloatArray(3)
        val step = maxOf(1, minOf(b.width, b.height) / 40)
        for (y in 0 until b.height step step) for (x in 0 until b.width step step) {
            val p = b.getPixel(x, y); android.graphics.Color.colorToHSV(p, hsv)
            val k = hsv[1] * hsv[1] * (if (hsv[2] in 0.15f..0.97f) hsv[2] else 0.05f); val i = (hsv[0] / 15f).toInt().coerceIn(0, 23)
            w[i] += k; r[i] += k * android.graphics.Color.red(p); g[i] += k * android.graphics.Color.green(p); l[i] += k * android.graphics.Color.blue(p)
        }
        val i = w.indices.maxByOrNull { w[it] } ?: return Ink.High
        if (w[i] < 0.5f) return Ink.High
        android.graphics.Color.RGBToHSV((r[i] / w[i]).toInt(), (g[i] / w[i]).toInt(), (l[i] / w[i]).toInt(), hsv)
        hsv[1] = hsv[1].coerceIn(0.28f, 0.66f); hsv[2] = 0.38f
        return Color(android.graphics.Color.HSVToColor(hsv))
    }
    @Composable fun from(url: String?): Color {
        val ctx = LocalContext.current
        val c by produceState(url?.let { known[it] } ?: Ink.High, url) {
            if (url == null) return@produceState
            known[url]?.let { value = it; return@produceState }
            val d = try { ctx.imageLoader.execute(ImageRequest.Builder(ctx).data(url).size(96).allowHardware(false).build()).drawable } catch (_: Exception) { null }
            (d as? BitmapDrawable)?.bitmap?.let { val m = of(it); known[url] = m; value = m }
        }
        val shown by animateColorAsState(c, tween(600), label = "mood"); return shown
    }
}

// ------------------------------------------------------------------------------------------ small parts

@Composable
fun Cover(b: Book, modifier: Modifier, corner: Dp = 10.dp, big: Boolean = false) {
    Box(modifier.aspectRatio(1f).clip(RoundedCornerShape(corner)).background(Ink.High).semantics { contentDescription = b.title }) {
        Text(b.title, Modifier.align(Alignment.Center).padding(8.dp), style = MaterialTheme.typography.labelLarge, color = Ink.Soft, textAlign = TextAlign.Center, maxLines = 4, overflow = TextOverflow.Ellipsis)
        AsyncImage(if (big) b.cover ?: b.coverSmall else b.coverSmall ?: b.cover, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    }
}

@Composable
fun Bar(fraction: Float, modifier: Modifier = Modifier, height: Dp = 4.dp, color: Color = Ink.Lamp) = Box(modifier.fillMaxWidth().height(height).clip(CircleShape).background(Color(0x2EFFFFFF))) { Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).fillMaxHeight().clip(CircleShape).background(color)) }

@Composable
fun Pick(text: String, on: Boolean = false, icon: ImageVector? = null, onClick: () -> Unit) {
    Row(Modifier.clip(RoundedCornerShape(20.dp)).background(if (on) Ink.Lamp else Color(0x1CFFFFFF)).clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
        icon?.let { Icon(it, null, Modifier.padding(end = 6.dp).size(16.dp), tint = if (on) Ink.OnLamp else Ink.Text) }
        Text(text, style = MaterialTheme.typography.labelLarge, color = if (on) Ink.OnLamp else Ink.Text, maxLines = 1, softWrap = false)
    }
}

@Composable
fun BigButton(text: String, icon: ImageVector? = null, modifier: Modifier = Modifier, enabled: Boolean = true, quiet: Boolean = false, onClick: () -> Unit) {
    Row(modifier.height(52.dp).clip(RoundedCornerShape(26.dp)).background(if (!enabled) Ink.High else if (quiet) Color(0x24FFFFFF) else Ink.Lamp).clickable(enabled = enabled, onClick = onClick).padding(horizontal = 22.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        val c = if (!enabled) Ink.Faint else if (quiet) Ink.Text else Ink.OnLamp
        icon?.let { Icon(it, null, tint = c) }
        Text(text, Modifier.padding(start = if (icon != null) 8.dp else 0.dp), style = MaterialTheme.typography.titleMedium, color = c, maxLines = 1)
    }
}

@Composable
fun Entry(value: String, onChange: (String) -> Unit, hint: String, modifier: Modifier = Modifier, secret: Boolean = false, lines: Int = 1, search: Boolean = false, onDone: () -> Unit = {}) {
    Box(modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Ink.High).padding(horizontal = 16.dp, vertical = 14.dp)) {
        if (value.isEmpty()) Text(hint, color = Ink.Faint, style = MaterialTheme.typography.bodyMedium)
        BasicTextField(value, onChange, Modifier.fillMaxWidth(), singleLine = lines == 1, minLines = lines, textStyle = MaterialTheme.typography.bodyMedium.copy(color = Ink.Text), cursorBrush = SolidColor(Ink.Lamp),
            visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None, keyboardOptions = KeyboardOptions(imeAction = if (search) ImeAction.Search else ImeAction.Done), keyboardActions = KeyboardActions(onSearch = { onDone() }, onDone = { onDone() }))
    }
}

@Composable
fun Choice(title: String, body: String?, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!on) }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            body?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Ink.Soft) }
        }
        Switch(on, onChange, colors = SwitchDefaults.colors(checkedTrackColor = Ink.Lamp, checkedThumbColor = Ink.OnLamp))
    }
}

@Composable fun Note(t: String, modifier: Modifier = Modifier, warn: Boolean = false) = Text(t, modifier, style = MaterialTheme.typography.bodySmall, color = if (warn) Ink.Warn else Ink.Faint)

fun hours(ms: Long): String { val m = (ms / 60_000).toInt(); return if (m >= 60) "${m / 60} h ${m % 60} min" else "$m min" }
fun tidySpeed(v: Float) = "%.2f".format(v).trimEnd('0').trimEnd('.') + "×"
