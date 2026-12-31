package com.zapline.iptv.stream

import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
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
    private var refuse = 0
    private val tv = FakeTv(lengthMs = 100_000, cant = { refuse-- > 0 })
    private var dead = ""
    /** What an addon answers when something is wrong: a few seconds of video. */
    private var clip = ""
    /** Until then the phone gets rubbish: two seconds of film would be over before the TV is found. */
    @Volatile private var casting = false
    private var oldResolver: PlaybackHooks.Resolver? = null; private var oldExtras: PlaybackHooks.Extras? = null
    private val resolved = CopyOnWriteArrayList<String>(); private val places = CopyOnWriteArrayList<Triple<String, Long, Long>>()

    private fun episode(n: Int) = PlayEntry("vod|show:$n", "Show S01E0$n", listOf(0, 1, 2).map { Channel(name = "v$it", group = "Show", url = "fake:$n#$it") })

    @Before fun setUp() {
        val me = if (live) java.net.NetworkInterface.getNetworkInterfaces().toList().filter { !it.isLoopback }.flatMap { it.inetAddresses.toList() }.first { it.address.size == 4 } else InetAddress.getByName("127.0.0.1")
        CastProxy.lan = me.hostAddress; tv.start(me, answerSearches = live)
        val real = javaClass.getResourceAsStream("/tracks/mkvmerge.mkv")!!.readBytes()   // Italian and English sound, a commentary, English and German subtitles
        internet.dispatcher = object : Dispatcher() { override fun dispatch(request: RecordedRequest): MockResponse { val film = if (casting) real else ByteArray(300_000); val r = request.getHeader("Range")?.substringAfter("bytes=") ?: "0-"; val a = r.substringBefore('-').toInt(); val z = minOf(r.substringAfter('-').toIntOrNull() ?: (film.size - 1), film.size - 1)
            return MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes $a-$z/${film.size}").setBody(Buffer().write(film, a, z - a + 1)) } }
        internet.start()
        ApplicationProvider.getApplicationContext<android.app.Application>()
        oldResolver = PlaybackHooks.resolver; oldExtras = PlaybackHooks.extras
        PlaybackHooks.resolver = object : PlaybackHooks.Resolver {
            override fun handles(url: String) = url.startsWith("fake:")
            override suspend fun resolve(entry: PlayEntry, ch: Channel, status: (String) -> Unit): PlaybackHooks.Resolved { resolved += ch.url; if (ch.url == dead) throw IllegalStateException("The link is dead.")
                return PlaybackHooks.Resolved(Channel(name = ch.name, group = "Show", url = internet.url("/" + ch.url.substringAfter(':').replace('#', '/')).toString()), if (entry.key.endsWith("1")) 30_000 else 0, { listOf(PlaybackHooks.Subtitle("s", "eng", "English", "Made for this version"), PlaybackHooks.Subtitle("f", "fre", "French")) }) }
        }
        PlaybackHooks.extras = object : PlaybackHooks.Extras {
            private var t = PlaybackHooks.Tracks(subtitles = true)
            override fun notReal(entry: PlayEntry, ch: Channel, durMs: Long) = if (durMs > 0 && ch.url == clip) Clip.say(5_000) else null
            override fun progress(entry: PlayEntry, ch: Channel, posMs: Long, durMs: Long) { places += Triple(entry.key, posMs, durMs) }
            override suspend fun subtitleText(s: PlaybackHooks.Subtitle) = SubtitleText(listOf(Cue(1_000, 2_000, if (s.url == "f") "Bonjour" else "Hello")))
            override fun tracks(entry: PlayEntry) = t
            override fun rememberTracks(entry: PlayEntry, t: PlaybackHooks.Tracks) { this.t = t }
            override fun about(entry: PlayEntry) = PlaybackHooks.About("Part ${entry.key.last()}", "Show · S01E0${entry.key.last()}", "What happens in it.", null, "Season 1")
            override fun versionLabel(entry: PlayEntry, ch: Channel) = "1080p · HDR10 · Dolby Digital+ 5.1 · ${ch.name}  ·  Instant"
            override fun versionDetail(entry: PlayEntry, ch: Channel) = "Show.S01E01.1080p.WEB-DL.DDP5.1.H.264-GROUP${ch.name}"
            override fun tvNote(entry: PlayEntry, ch: Channel) = if (ch.name == "v2") "The sound may not play on some TVs" else null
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

    /** The row on the remote control, not the button of the same name on the page underneath. */
    private fun row(what: String) = compose.onAllNodesWithText(what).onLast()
    private fun choose(what: String, which: String) { row(what).performScrollTo().performClick(); waitFor("the list") { has(which) }; compose.onAllNodesWithText(which).onLast().performScrollTo().performClick() }
    private fun sound() = tv.tracks!!.audio.map { com.zapline.iptv.media.Languages3.two(it.lang) }
    private fun words() = tv.tracks!!.subtitles.map { com.zapline.iptv.media.Languages3.two(it.lang) }
    private fun settled(what: String, cond: () -> Boolean) = waitFor(what) { TvLink.status.state == TvSession.State.PLAYING && tv.doing == "PLAYING" && tv.positionMs >= 30_000 && cond() }

    @Test fun soundSubtitlesAndVersionAreChosenFromLists() {
        val sc = ActivityScenario.launch(PlayerActivity::class.java); waitFor("player page") { has("Play on TV") }
        sc.onActivity { resolved.clear(); casting = true; host(it).caster!!.connect(Caster.Device("tv:x", "LG webOS TV", null, false, false, Dlna.describe(tv.url))) }
        // The file opens in Italian; English is what's wanted. Downloaded subtitles go along, so its own are hidden.
        settled("the film on the TV") { has("English · Dolby Digital+ mono") }; assertEquals(listOf("en"), sound()); assertEquals("Dolby Digital+", tv.tracks!!.audio[0].codec); assertEquals(emptyList<String>(), words())
        waitFor("subtitles") { has("English · downloaded") }; shot(sc, "24-remote")
        row("Audio").performScrollTo().performClick(); waitFor("audio list") { has("Audio on the TV") }; shot(sc, "25-audio")
        assertTrue(has("English · Director's commentary · AAC mono")); compose.onNodeWithText("Italian · Dolby Digital 5.1").performClick()
        settled("Italian") { sound() == listOf("it") && has("Italian · Dolby Digital 5.1") }; assertTrue(".srt" in tv.about)

        row("Subtitles").performScrollTo().performClick(); waitFor("subtitle list") { has("Subtitles on the TV") && has("French") }; shot(sc, "26-subtitles")
        compose.onNodeWithText("German").performClick(); settled("the file's German") { words() == listOf("de") && ".srt" !in tv.about && has("German · in the file") }; assertEquals(listOf("it"), sound()); assertTrue(tv.tracks!!.subtitles[0].forced)
        choose("Subtitles", "Off"); settled("no subtitles") { words().isEmpty() && ".srt" !in tv.about }
        choose("Subtitles", "French"); settled("French") { words().isEmpty() && ".srt</sec:CaptionInfo>" in tv.about && has("French · downloaded") }; assertTrue(tv.fetched.last { it.first.endsWith(".srt") }.second == 200)

        row("Version").performScrollTo().performClick(); waitFor("version list") { has("Version on the TV") }; shot(sc, "27-versions")
        compose.onNodeWithText("GROUPv2", substring = true).performClick(); settled("version 3") { TvLink.variant == 2 && resolved.last() == "fake:1#2" && has("v2") }
        // What was chosen for this show goes for the other version too.
        assertEquals(listOf("it"), sound()); waitFor("French again") { has("French · downloaded") }; sc.onActivity { assertEquals(2, host(it).main.variantIndex) }

        // A version that can't be fetched: the film that's on just carries on.
        dead = "fake:1#1"; val n = opens(); row("Version").performScrollTo().performClick(); waitFor("version list") { has("GROUPv1") }; compose.onNodeWithText("GROUPv1", substring = true).performClick()
        waitFor("told so") { has("The link is dead.") }; settled("the film from before") { TvLink.variant == 2 && has("Italian · Dolby Digital 5.1") }; assertEquals(n, opens()); sc.onActivity { assertEquals(2, host(it).main.variantIndex) }

        // A TV that won't take the changed file gets it as it is, and says so.
        refuse = 1; choose("Audio", "English · Dolby Digital+ mono"); settled("as it is") { sound().size == 3 && TvLink.notice != null && TvLink.variant == 2 }; waitFor("the note") { has("choosing by itself") }
        sc.close()
    }

    @Test fun anErrorClipOnTheTvIsFollowedByAnotherVersionNotTheNextEpisode() {
        clip = "fake:1#0"; val sc = ActivityScenario.launch(PlayerActivity::class.java); waitFor("player page") { has("Play on TV") }
        sc.onActivity { resolved.clear(); places.clear(); casting = true; host(it).caster!!.connect(Caster.Device("tv:x", "LG webOS TV", null, false, false, Dlna.describe(tv.url))) }
        settled("another version of the same episode") { TvLink.variant == 1 && TvLink.key == "vod|show:1" }; assertEquals(listOf("fake:1#0", "fake:1#1"), resolved.toList()); assertTrue("$places", places.none { it.first == "vod|show:1" && it.second < 30_000 })
        sc.close()
    }

    @Test fun filmGoesToTheTvAndCarriesOnWithoutThePhone() {
        val ctx = ApplicationProvider.getApplicationContext<android.app.Application>()
        refuse = 2   // the first version is one it can't play, however it's offered
        var sc = ActivityScenario.launch(PlayerActivity::class.java)
        waitFor("player page") { has("Play on TV") }; shot(sc, "20-player-page")
        if (live) {
            compose.onAllNodesWithText("Play on TV").onFirst().performClick()
            waitFor("the TV to be found") { has("LG webOS TV") }; shot(sc, "21-tv-list")
            resolved.clear(); casting = true; compose.onNodeWithText("LG webOS TV").performClick()
        } else sc.onActivity { resolved.clear(); casting = true; host(it).caster!!.connect(Caster.Device("tv:x", "LG webOS TV", null, false, false, Dlna.describe(tv.url))) }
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
        choose("Subtitles", "Off"); waitFor("without subtitles") { ".srt" !in tv.about && tv.doing == "PLAYING" && TvLink.status.state == TvSession.State.PLAYING }
        // Stop: the TV goes quiet and the phone takes over.
        val before = resolved.size; compose.onNodeWithText("Stop casting").performClick()
        waitFor("TV off") { tv.doing == "STOPPED" }; waitFor("phone takes over") { resolved.size > before && !has("on LG webOS TV") }; assertNull(TvLink.session); assertNull(TvLink.key)
        sc.close()
    }
}
