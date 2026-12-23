package com.zapline.iptv.stream

import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.zapline.iptv.cast.Dlna
import com.zapline.iptv.cast.FakeTv
import com.zapline.iptv.cast.TvSession
import com.zapline.iptv.model.Channel
import com.zapline.iptv.player.CastProxy
import com.zapline.iptv.player.Caster
import com.zapline.iptv.player.PlayEntry
import com.zapline.iptv.player.PlayQueue
import com.zapline.iptv.player.PlaybackHooks
import com.zapline.iptv.player.PlayerActivity
import com.zapline.iptv.player.PlayerHost
import com.zapline.iptv.player.TvLink
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/** A film sent to a stand-in LG TV from the real player screen: what's on follows the TV, whatever happens to the phone. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h780dp-xxhdpi")
class TvCastTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val live = System.getenv("ZAPLINE_LIVE") == "1"
    private val internet = MockWebServer()
    private var plays = 0
    private val tv = FakeTv(lengthMs = 100_000, cant = { plays++ == 0 })   // the first version is one it can't play
    private var oldResolver: PlaybackHooks.Resolver? = null; private var oldExtras: PlaybackHooks.Extras? = null
    private val resolved = CopyOnWriteArrayList<String>(); private val places = CopyOnWriteArrayList<Triple<String, Long, Long>>()

    private fun episode(n: Int) = PlayEntry("vod|show:$n", "Show S01E0$n", listOf(0, 1, 2).map { Channel(name = "v$it", group = "Show", url = "fake:$n#$it") })

    @Before fun setUp() {
        val me = if (live) java.net.NetworkInterface.getNetworkInterfaces().toList().filter { !it.isLoopback }.flatMap { it.inetAddresses.toList() }.first { it.address.size == 4 } else InetAddress.getByName("127.0.0.1")
        CastProxy.lan = me.hostAddress; tv.start(me, answerSearches = live)
        val film = ByteArray(300_000).also { byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte()).copyInto(it) }
        internet.dispatcher = object : Dispatcher() { override fun dispatch(request: RecordedRequest): MockResponse { val r = request.getHeader("Range")?.substringAfter("bytes=") ?: "0-"; val a = r.substringBefore('-').toInt(); val z = r.substringAfter('-').toIntOrNull() ?: (film.size - 1)
            return MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes $a-$z/${film.size}").setBody(Buffer().write(film, a, z - a + 1)) } }
        internet.start()
        ApplicationProvider.getApplicationContext<android.app.Application>()
        oldResolver = PlaybackHooks.resolver; oldExtras = PlaybackHooks.extras
        PlaybackHooks.resolver = object : PlaybackHooks.Resolver {
            override fun handles(url: String) = url.startsWith("fake:")
            override suspend fun resolve(entry: PlayEntry, ch: Channel, status: (String) -> Unit): PlaybackHooks.Resolved { resolved += ch.url
                return PlaybackHooks.Resolved(Channel(name = ch.name, group = "Show", url = internet.url("/" + ch.url.substringAfter(':').replace('#', '/')).toString()), if (entry.key.endsWith("1")) 30_000 else 0, { listOf(PlaybackHooks.Subtitle("s", "eng", "English")) }) }
        }
        PlaybackHooks.extras = object : PlaybackHooks.Extras {
            private var t = PlaybackHooks.Tracks(subtitles = true)
            override fun progress(entry: PlayEntry, ch: Channel, posMs: Long, durMs: Long) { places += Triple(entry.key, posMs, durMs) }
            override suspend fun subtitleText(s: PlaybackHooks.Subtitle) = SubtitleText(listOf(Cue(1_000, 2_000, "Hello")))
            override fun tracks(entry: PlayEntry) = t
            override fun rememberTracks(entry: PlayEntry, t: PlaybackHooks.Tracks) { this.t = t }
            override fun about(entry: PlayEntry) = PlaybackHooks.About("Part ${entry.key.last()}", "Show · S01E0${entry.key.last()}", "What happens in it.", null, "Season 1")
            override fun versionLabel(entry: PlayEntry, ch: Channel) = "1080p · ${ch.name}"
        }
        PlayQueue.set(listOf(episode(1), episode(2)), 0)
    }

    @After fun tearDown() { TvLink.disconnect(); PlaybackHooks.resolver = oldResolver; PlaybackHooks.extras = oldExtras; CastProxy.lan = null; tv.close(); internet.shutdown() }

    private fun waitFor(what: String, timeout: Long = 25_000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + timeout
        while (true) {
            ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS); Thread.sleep(30)
            if (try { cond() } catch (_: Throwable) { false }) return
            if (System.currentTimeMillis() > end) throw AssertionError("Timed out waiting for $what; tv ${tv.doing} ${tv.positionMs} ${tv.asked}; link ${TvLink.key} v${TvLink.variant} ${TvLink.status}")
        }
    }
    private fun has(text: String) = compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    private fun shot(sc: ActivityScenario<*>, name: String) {
        repeat(12) { ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS); Thread.sleep(20) }
        val dir = File("build/streamshots").apply { mkdirs() }
        sc.onActivity { a -> val v = a.window.decorView; val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888); v.draw(android.graphics.Canvas(b)); File(dir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } }
    }
    private fun host(a: PlayerActivity) = PlayerActivity::class.java.getDeclaredField("host").apply { isAccessible = true }.get(a) as PlayerHost
    private fun opens() = tv.asked.count { it == "SetAVTransportURI" }

    @Test fun filmGoesToTheTvAndCarriesOnWithoutThePhone() {
        val ctx = ApplicationProvider.getApplicationContext<android.app.Application>()
        var sc = ActivityScenario.launch(PlayerActivity::class.java)
        waitFor("player page") { has("Play on TV") }; shot(sc, "20-player-page")
        if (live) {
            compose.onAllNodesWithText("Play on TV").onFirst().performClick()
            waitFor("the TV to be found") { has("LG webOS TV") }; shot(sc, "21-tv-list")
            resolved.clear(); compose.onNodeWithText("LG webOS TV").performClick()
        } else sc.onActivity { resolved.clear(); host(it).caster!!.connect(Caster.Device("tv:x", "LG webOS TV", null, false, false, Dlna.describe(tv.url))) }
        // The first version won't play there, so it tries the next by itself, at the same place, with subtitles.
        waitFor("the film on the TV") { TvLink.status.state == TvSession.State.PLAYING && tv.positionMs >= 30_000 }
        assertEquals(1, TvLink.variant); assertEquals(listOf("fake:1#0", "fake:1#1"), resolved.toList())
        assertTrue(tv.about, "Show S01E01" in tv.about && ".srt</sec:CaptionInfo>" in tv.about); assertTrue(tv.fetched.any { it.first.endsWith(".srt") && it.second == 200 && it.third > 10 })
        waitFor("remote control") { has("Playing on LG webOS TV") }; shot(sc, "22-remote")
        sc.onActivity { a -> val h = host(a); assertEquals(1, h.main.variantIndex); assertTrue(!h.main.playing); assertEquals(0, a.window.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        compose.onNodeWithContentDescription("Pause on TV").performClick(); waitFor("pause") { tv.doing == "PAUSED_PLAYBACK" }
        compose.onNodeWithContentDescription("Play on TV").performClick(); waitFor("play") { tv.doing == "PLAYING" && has("Playing on") }
        // Going back to the app and in again doesn't start it over.
        val n = opens(); sc.moveToState(Lifecycle.State.CREATED); sc.moveToState(Lifecycle.State.RESUMED); waitFor("back") { has("Playing on") }; assertEquals(n, opens())

        // Closed altogether: the place is still saved, and the next episode follows.
        sc.close(); places.clear()
        waitFor("place saved") { places.any { it.first == "vod|show:1" && it.second >= 30_000 && it.third == 100_000L } }
        val notes = shadowOf(ctx.getSystemService(android.app.NotificationManager::class.java)); assertTrue("the phone is kept awake for it", shadowOf(ctx).peekNextStartedService()?.component?.className.orEmpty().endsWith("CastService") || notes.size() > 0)
        TvLink.seekTo(94_000); waitFor("next episode") { TvLink.key == "vod|show:2" && TvLink.status.state == TvSession.State.PLAYING && tv.doing == "PLAYING" }
        assertTrue(places.any { it.first == "vod|show:1" && it.second == 100_000L }); assertTrue("Show S01E02" in tv.about); assertTrue(places.none { it.first == "vod|show:2" && it.second > 20_000 })

        // The bar in the app leads back to the remote control, now on episode 2.
        val hooks = PlaybackHooks.resolver to PlaybackHooks.extras
        val home = ActivityScenario.launch(StreamActivity::class.java); waitFor("setup") { has("Zapline Stream") }
        PlaybackHooks.resolver = hooks.first; PlaybackHooks.extras = hooks.second   // opening the app puts its own in
        compose.onAllNodes(androidx.compose.ui.test.hasText("Look around first", substring = true)).let { if (it.fetchSemanticsNodes().isNotEmpty()) it.onFirst().performClick() }
        waitFor("bar") { has("Playing on LG webOS TV") }; shot(home, "23-bar")
        compose.onNodeWithText("Playing on LG webOS TV").performClick()
        val i = shadowOf(ctx).let { s -> generateSequence { s.nextStartedActivity }.last() }; assertEquals(PlayerActivity::class.java.name, i.component?.className); assertTrue(i.getBooleanExtra(PlayerActivity.EXTRA_TV, false)); home.close()
        val m = opens(); PlayQueue.index = 0
        sc = ActivityScenario.launch<PlayerActivity>(Intent(ctx, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_TV, true))
        waitFor("remote again") { has("Playing on LG webOS TV") && has("Show S01E02") }; assertEquals(m, opens()); sc.onActivity { assertEquals(1, host(it).main.index) }

        // Turned off with the TV's own remote, then opened again on the phone: the TV stays off until asked.
        waitFor("a little way in") { TvLink.status.positionMs > 2_000 }; tv.remoteStop(); waitFor("stopped") { has("Stopped on LG webOS TV") }
        sc.moveToState(Lifecycle.State.CREATED); sc.moveToState(Lifecycle.State.RESUMED); repeat(20) { ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS); Thread.sleep(20) }; assertEquals(m, opens())
        compose.onNodeWithContentDescription("Play on TV").performClick(); waitFor("on again") { tv.doing == "PLAYING" && has("Playing on") }
        // Subtitles off: the film is opened again without them, at the same place.
        compose.onNode(hasContentDescription("Turn subtitles off on the TV")).performClick(); waitFor("without subtitles") { ".srt" !in tv.about && tv.doing == "PLAYING" && TvLink.status.state == TvSession.State.PLAYING }
        // Stop: the TV goes quiet and the phone takes over.
        val before = resolved.size; compose.onNodeWithText("Stop casting").performClick()
        waitFor("TV off") { tv.doing == "STOPPED" }; waitFor("phone takes over") { resolved.size > before && !has("on LG webOS TV") }; assertNull(TvLink.session); assertNull(TvLink.key)
        sc.close()
    }
}
