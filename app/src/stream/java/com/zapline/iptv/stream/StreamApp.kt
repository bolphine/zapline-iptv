package com.zapline.iptv.stream

import android.app.Application
import android.app.UiModeManager
import android.content.Context
import android.content.res.Configuration
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.memory.MemoryCache

/** App-wide setup: image loading tuned for the device (TV boxes have little memory). */
class StreamApp : Application(), ImageLoaderFactory {
    override fun newImageLoader(): ImageLoader {
        val tv = isTv(this)
        return ImageLoader.Builder(this)
            // Posters are decoded at the size they're shown (Compose gives Coil the size); on a TV box keep the
            // in-memory cache small and use 16-bit colour, which halves the memory per image with no visible loss.
            .memoryCache { MemoryCache.Builder(this).maxSizePercent(if (tv) 0.12 else 0.2).build() }
            .allowRgb565(tv)
            // Pictures of downloads are kept with them, so they show without a connection.
            .components { val kept = Downloads.of(this@StreamApp).extras; add(coil.map.Mapper<String, java.io.File> { data, _ -> kept.picture(data) }) }
            .build()
    }

    companion object {
        fun isTv(ctx: Context): Boolean =
            (ctx.getSystemService(Context.UI_MODE_SERVICE) as UiModeManager).currentModeType == Configuration.UI_MODE_TYPE_TELEVISION ||
                ctx.packageManager.hasSystemFeature("android.software.leanback") ||
                ctx.packageManager.hasSystemFeature("android.hardware.type.television")
    }
}
