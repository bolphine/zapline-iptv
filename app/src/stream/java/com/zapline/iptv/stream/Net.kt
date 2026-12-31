package com.zapline.iptv.stream

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Whether the internet can really be reached. A plane's or hotel's Wi-Fi counts as connected with nothing behind it, so
 * when Android hasn't confirmed a network, the catalogue itself is asked.
 */
class Net private constructor(ctx: Context) {
    companion object { private var one: Pair<Context, Net>? = null
        @Synchronized fun of(ctx: Context): Net { val a = ctx.applicationContext; one?.takeIf { it.first === a }?.let { return it.second }; return Net(a).also { one = a to it } } }

    private val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    /** Tests decide. */
    private val told: Boolean? get() = when (System.getProperty("zapline.net")) { "up" -> true; "down" -> false; else -> null }

    val down = MutableStateFlow(told?.not() ?: (network() == false))

    /** true: confirmed; false: none; null: connected to something, not confirmed. */
    private fun network(): Boolean? = try {
        val n = cm.activeNetwork
        if (n == null) false else cm.getNetworkCapabilities(n)?.let { if (it.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) true else null }
    } catch (_: Exception) { null }
    fun connected(): Boolean = told ?: (network() != false)

    init {
        if (told == null) try {
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(network: Network, c: NetworkCapabilities) = check(0)
                // Moving from Wi-Fi to mobile data loses the network for a moment.
                override fun onLost(network: Network) = check(4_000)
            })
        } catch (_: Exception) {}
        check(0)
    }

    @Synchronized fun check(after: Long = 0) {
        job?.cancel()
        job = scope.launch {
            delay(after)
            val v = told ?: network() ?: reaches()
            down.value = !v
            // Not confirmed: keep an eye on it, nothing tells us when a captive Wi-Fi opens up.
            if (told == null && !v && network() != false) { delay(20_000); check(0) }
        }
    }

    private suspend fun reaches(): Boolean = withTimeoutOrNull(6_000) {
        kotlinx.coroutines.runInterruptible { try { probe.newCall(Request.Builder().url("https://v3-cinemeta.strem.io/manifest.json").build()).execute().use { it.isSuccessful && it.body?.string()?.contains("cinemeta", true) == true } } catch (_: Exception) { false } }
    } ?: false
    private val probe by lazy { OkHttpClient.Builder().connectTimeout(4, TimeUnit.SECONDS).readTimeout(4, TimeUnit.SECONDS).callTimeout(5, TimeUnit.SECONDS).build() }
}
