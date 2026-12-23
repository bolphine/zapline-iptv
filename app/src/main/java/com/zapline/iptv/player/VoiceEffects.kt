package com.zapline.iptv.player

import android.media.audiofx.DynamicsProcessing
import androidx.annotation.RequiresApi

/** Clearer voices, and even loudness for watching at night: done by the phone's own audio effects. */
@RequiresApi(28)
internal object VoiceEffects {
    fun attach(session: Int, mode: Int): DynamicsProcessing {
        val channels = 2
        val night = mode == 2
        // Three bands: rumble and explosions, voices, hiss and effects.
        val bands = 3
        val edges = floatArrayOf(180f, 4200f, 20000f)
        val cfg = DynamicsProcessing.Config.Builder(DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION, channels, true, bands, true, bands, false, 0, true).build()
        val fx = DynamicsProcessing(0, session, cfg)
        val pre = floatArrayOf(if (night) -7f else -4f, if (night) 2f else 4f, if (night) -3f else -1f)
        for (i in 0 until bands) {
            fx.setPreEqBandAllChannelsTo(i, DynamicsProcessing.EqBand(true, edges[i], pre[i]))
            fx.setMbcBandAllChannelsTo(i, DynamicsProcessing.MbcBand(true, edges[i], 8f, 160f, if (night) 4f else 2.2f, if (night) -34f else -26f, 8f, -80f, 1f, 0f, if (night) 9f else 4f))
        }
        fx.setLimiterAllChannelsTo(DynamicsProcessing.Limiter(true, true, 0, 1f, 60f, 10f, -1.5f, 0f))
        fx.enabled = true
        return fx
    }
}
