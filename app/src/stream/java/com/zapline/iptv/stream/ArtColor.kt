package com.zapline.iptv.stream

import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import coil.imageLoader
import coil.request.ImageRequest
import com.zapline.iptv.ui.Palette
import java.util.concurrent.ConcurrentHashMap

/** The leading colour of a picture, darkened enough to sit behind white text. Screens take their mood from the artwork. */
object ArtColor {
    private val known = ConcurrentHashMap<String, Color>()

    fun of(b: Bitmap): Color {
        // Average per hue, weighted towards saturated, mid-bright pixels: finds "the orange one" rather than muddy brown.
        val weight = FloatArray(24); val r = FloatArray(24); val g = FloatArray(24); val bl = FloatArray(24)
        val hsv = FloatArray(3)
        val step = maxOf(1, minOf(b.width, b.height) / 40)
        var y = 0
        while (y < b.height) {
            var x = 0
            while (x < b.width) {
                val p = b.getPixel(x, y)
                android.graphics.Color.colorToHSV(p, hsv)
                val w = hsv[1] * hsv[1] * (if (hsv[2] in 0.15f..0.95f) hsv[2] else 0.05f)
                val i = (hsv[0] / 15f).toInt().coerceIn(0, 23)
                weight[i] += w; r[i] += w * android.graphics.Color.red(p); g[i] += w * android.graphics.Color.green(p); bl[i] += w * android.graphics.Color.blue(p)
                x += step
            }
            y += step
        }
        val i = weight.indices.maxByOrNull { weight[it] } ?: return Palette.Dusk
        if (weight[i] < 0.5f) return Palette.Dusk
        android.graphics.Color.RGBToHSV((r[i] / weight[i]).toInt().coerceIn(0, 255), (g[i] / weight[i]).toInt().coerceIn(0, 255), (bl[i] / weight[i]).toInt().coerceIn(0, 255), hsv)
        hsv[1] = hsv[1].coerceIn(0.25f, 0.68f); hsv[2] = 0.36f
        return Color(android.graphics.Color.HSVToColor(hsv))
    }

    @Composable
    fun from(url: String?, fallback: Color = Palette.Dusk): Color {
        val ctx = LocalContext.current
        val c by produceState(url?.let { known[it] } ?: fallback, url) {
            if (url == null) { value = fallback; return@produceState }
            known[url]?.let { value = it; return@produceState }
            val res = try { ctx.imageLoader.execute(ImageRequest.Builder(ctx).data(url).size(96).allowHardware(false).build()) } catch (_: Exception) { null }
            (res?.drawable as? BitmapDrawable)?.bitmap?.let { b -> val col = of(b); known[url] = col; value = col }
        }
        val shown by animateColorAsState(c, tween(700), label = "art")
        return shown
    }
}
