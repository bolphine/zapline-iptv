package com.zapline.iptv.stream

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.zapline.iptv.player.PlayQueue
import com.zapline.iptv.player.PlaybackHooks
import com.zapline.iptv.player.PlayerActivity
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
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
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Walks through Zapline Stream against a fake TorBox (and the real public catalogue, so it only runs with
 * ZAPLINE_LIVE=1), saving screenshots to app/build/streamshots.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h780dp-xxhdpi")
class StreamUiTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()
    private lateinit var server: MockWebServer
    private val paths = CopyOnWriteArrayList<String>()
    private lateinit var scenario: ActivityScenario<StreamActivity>

    private fun ok(data: Any?) = MockResponse().setBody(JSONObject().put("success", true).put("error", JSONObject.NULL).put("detail", "ok").put("data", data ?: JSONObject.NULL).toString())

    /** A stream as a Torrentio-style addon lists it. */
    private fun torrent(hash: String, title: String, gb: Double, seeds: Int) =
        JSONObject().put("name", "Torrentio").put("title", "$title\n👤 $seeds 💾 $gb GB ⚙️ Tracker").put("infoHash", hash)

    @Before fun setUp() {
        assumeTrue(System.getenv("ZAPLINE_LIVE") == "1")
        ctx.getSharedPreferences("stream", Context.MODE_PRIVATE).edit().clear().commit()
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val p = request.path!!
                paths += p
                return when {
                    p.startsWith("/v1/api/user/me") -> ok(JSONObject().put("email", "aaron@example.com").put("plan", 2).put("premium_expires_at", "2027-03-01T00:00:00Z"))
                    p.startsWith("/addon/manifest.json") -> MockResponse().setBody("""{"id":"t","name":"Torrentio","version":"1","resources":["stream"],"types":["movie","series"]}""")
                    p.startsWith("/addon/stream/") -> MockResponse().setBody(JSONObject().put("streams", JSONArray()
                        .put(torrent("a1", "Breaking.Bad.S01.2160p.WEB-DL.HDR.DDP5.1.HEVC-GRP", 40.0, 120))
                        .put(torrent("a2", "Breaking.Bad.S01E01.1080p.BluRay.DTS-HD.MA.5.1.x264-DON", 4.4, 300))
                        .put(torrent("a3", "Breaking.Bad.S01E01.720p.HDTV.x264", 0.7, 900))
                        .put(torrent("a4", "Breaking.Bad.S01E01.1080p.iTA.WEB-DL", 2.0, 15))
                        .put(torrent("a5", "Breaking.Bad.S01E02.1080p.WEB-DL", 2.0, 15))).toString())
                    p.startsWith("/v1/api/torrents/checkcached") -> ok(JSONArray().put(JSONObject().put("hash", "a1")).put(JSONObject().put("hash", "a2"))
                        .put(JSONObject().put("hash", "a4")).put(JSONObject().put("hash", "a5")))
                    p.startsWith("/v1/api/torrents/createtorrent") -> ok(JSONObject().put("torrent_id", 5).put("hash", "a1"))
                    p.startsWith("/v1/api/torrents/mylist") -> ok(JSONObject().put("id", 5).put("download_present", true).put("files", JSONArray()
                        .put(JSONObject().put("id", 0).put("name", "BB.S01/Breaking.Bad.S01E01.2160p.mkv").put("size", 4_000_000_000L))
                        .put(JSONObject().put("id", 1).put("name", "BB.S01/Breaking.Bad.S01E02.2160p.mkv").put("size", 4_100_000_000L))))
                    p.startsWith("/v1/api/torrents/requestdl") -> ok("https://cdn.example/play/${Regex("file_id=(\\d+)").find(p)!!.groupValues[1]}.mkv")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        val base = server.url("/").toString().removeSuffix("/")
        System.setProperty("zapline.torbox.api", "$base/v1/api")
    }

    @After fun tearDown() { if (::server.isInitialized) server.shutdown() }

    private fun waitFor(what: String, timeout: Long = 30_000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + timeout
        while (true) {
            ShadowLooper.idleMainLooper(100, java.util.concurrent.TimeUnit.MILLISECONDS); Thread.sleep(20); ShadowLooper.idleMainLooper()
            if (try { cond() } catch (_: Throwable) { false }) return
            if (System.currentTimeMillis() > end) throw AssertionError("Timed out waiting for $what")
            Thread.sleep(80)
        }
    }

    private fun has(text: String, substring: Boolean = false) = compose.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isNotEmpty()

    private fun shot(name: String, settleMs: Long = 1500) {
        val end = System.currentTimeMillis() + settleMs
        while (System.currentTimeMillis() < end) { ShadowLooper.idleMainLooper(100, java.util.concurrent.TimeUnit.MILLISECONDS); Thread.sleep(100) }
        val dir = File("build/streamshots").apply { mkdirs() }
        scenario.onActivity { a ->
            val v = a.window.decorView
            val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
            v.draw(android.graphics.Canvas(b))
            File(dir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    @Test fun walkthrough() {
        System.setProperty("zapline.today", "2027-01-20")   // no season on: the home screen as it usually is
        scenario = ActivityScenario.launch(StreamActivity::class.java)
        waitFor("setup") { has("Zapline Stream") }
        shot("01-setup", 300)
        // One step: an addon link. No TorBox key is asked for unless the addon needs it.
        compose.onAllNodes(hasSetTextAction()).onFirst().performTextInput(server.url("/addon/manifest.json").toString())
        compose.onNodeWithText("My addon needs a TorBox key").performClick()
        compose.waitForIdle()
        compose.onAllNodes(hasSetTextAction())[1].performTextInput("k".repeat(32))
        compose.onNodeWithText("Save").performClick()
        waitFor("key checked") { has("aaron@example.com", substring = true) }
        shot("01b-sources", 1500)
        compose.onNodeWithText("Connect").performClick()
        waitFor("home rows", 60_000) { has("Top 10 films") }
        shot("02-home", 6000)

        compose.onNodeWithContentDescription("Settings").performClick()
        waitFor("account") { has("aaron@example.com", substring = true) }
        shot("03-settings", 500)

        compose.onNodeWithContentDescription("Search").performClick()
        waitFor("genres") { has("Browse") }
        shot("03b-discover", 3000)
        compose.onAllNodes(hasSetTextAction()).onFirst().performTextInput("Breaking Bad")
        // Suggestions as you type (from real titles), then the full results underneath.
        waitFor("suggestions") { has("Bryan Cranston", substring = true) }
        shot("04-suggest", 3000)
        compose.onNodeWithText("Show all results").performClick()
        waitFor("search results") { has("2008 · Series") }
        shot("04-search", 3000)
        compose.onNodeWithText("2008 · Series").performClick()
        waitFor("title page") { has("Play S01E01") || has("Resume S01E01") }
        waitFor("best pick") { has("ready", substring = true) || has("instant", substring = true) }
        shot("05-title", 5000)

        compose.onNodeWithText("Sources").performClick()
        waitFor("sources sheet") { has("Best pick") }
        shot("06-sources", 800)
        // Cam/other-episode/dub results are left out, with the reason.
        assertTrue(has("left out", substring = true))
        // Picking a source plays it (the others stay as fallbacks).
        compose.onNodeWithText("Best pick").performClick()
        val started = shadowOf(ctx as android.app.Application).nextStartedActivity
        assertEquals(PlayerActivity::class.java.name, started.component?.className)
        // The queue is this episode and the ones after it; slot 0 resolves to the best instant source, episode 1's file.
        assertTrue(PlayQueue.items.size > 5)
        val e = PlayQueue.items[0]
        val r = runBlocking { PlaybackHooks.resolver!!.resolve(e, e.variants[0]) {} }
        assertEquals("https://cdn.example/play/0.mkv", r.channel.url)
        // The test "phone" has no HEVC decoder, so the 4K HEVC pack drops below the 1080p Blu-ray.
        assertTrue(r.channel.name, r.channel.name.startsWith("1080p"))
        assertTrue(paths.any { it.startsWith("/addon/stream/series/tt0903747:1:1.json") })
        // Next episode: same pack, file 1.
        val e2 = PlayQueue.items[1]
        val r2 = runBlocking { PlaybackHooks.resolver!!.resolve(e2, e2.variants[0]) {} }
        assertEquals("https://cdn.example/play/1.mkv", r2.channel.url)
        assertTrue("subtitles found", runBlocking { r.subtitles!!() }.isNotEmpty())

        // The shared player opens it: version list shows readable source labels, audio sync is there.
        val player = ActivityScenario.launch(PlayerActivity::class.java)
        waitFor("player") { has("Breaking Bad", substring = true) }
        Thread.sleep(1500)
        player.onActivity { a ->
            val v = a.window.decorView
            val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888); v.draw(android.graphics.Canvas(b))
            File("build/streamshots/07-player.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        // VLC-style: slide up on the right of the picture raises the volume.
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
        am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, 2, 0)
        val before = am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)
        // Close the browsing screen so the player is the only window.
        scenario.close()
        compose.waitForIdle()
        compose.onRoot().performTouchInput {
            swipe(androidx.compose.ui.geometry.Offset(width * 0.85f, 600f), androidx.compose.ui.geometry.Offset(width * 0.85f, 120f), 400)
        }
        compose.waitForIdle()
        assertTrue("volume went up", am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC) > before)

        // Leaving the app pauses and keeps the player; coming back carries on with the same one.
        fun pane(a: PlayerActivity): com.zapline.iptv.player.Pane {
            val f = PlayerActivity::class.java.getDeclaredField("host").apply { isAccessible = true }
            return (f.get(a) as com.zapline.iptv.player.PlayerHost).main
        }
        var exo: Any? = null
        player.onActivity { exo = pane(it).player }
        player.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        player.onActivity { a -> assertTrue("parked", pane(a).parked); assertTrue(pane(a).player === exo) }
        player.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        player.onActivity { a -> assertTrue("unparked", !pane(a).parked); assertTrue("same player kept", pane(a).player === exo) }

        // Downloaded subtitles and chapters, as they look over the picture and in the upright view.
        fun put(a: PlayerActivity, field: String, v: Any?) {
            val f = com.zapline.iptv.player.Pane::class.java.getDeclaredField("$field\$delegate").apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST") (f.get(pane(a)) as androidx.compose.runtime.MutableState<Any?>).value = v
        }
        fun playerShot(name: String) {
            val end = System.currentTimeMillis() + 1500
            while (System.currentTimeMillis() < end) { compose.mainClock.advanceTimeBy(100); ShadowLooper.idleMainLooper(100, java.util.concurrent.TimeUnit.MILLISECONDS); Thread.sleep(60) }
            player.onActivity { a ->
                val v = a.window.decorView
                val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888); v.draw(android.graphics.Canvas(b))
                File("build/streamshots/$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
        }
        player.onActivity { a ->
            put(a, "extSubs", listOf(PlaybackHooks.Subtitle("x", "eng", "English", "Made for this version"), PlaybackHooks.Subtitle("y", "eng", "English 2")))
            put(a, "extText", SubtitleText(listOf(Cue(0, 9_999_999, "- My name is Walter Hartwell White.\n- I live at 308 Negra Arroyo Lane."))))
            put(a, "chapters", listOf(PlaybackHooks.Mark("Cold open", 0, 230_000), PlaybackHooks.Mark("Opening", 230_000, 260_000), PlaybackHooks.Mark("Breakfast", 260_000, 900_000)))
        }
        playerShot("08-player-subs")

        // Vertical (upright full-screen) view has the same gestures.
        player.onActivity { a ->
            val f = PlayerActivity::class.java.getDeclaredField("host").apply { isAccessible = true }
            (f.get(a) as com.zapline.iptv.player.PlayerHost).surf = true
        }
        compose.waitForIdle()
        waitFor("vertical view") { has("Leave vertical view", substring = false) || compose.onAllNodes(androidx.compose.ui.test.hasContentDescription("Leave vertical view")).fetchSemanticsNodes().isNotEmpty() }
        am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, 2, 0)
        compose.onRoot().performTouchInput {
            swipe(androidx.compose.ui.geometry.Offset(width * 0.8f, height * 0.7f), androidx.compose.ui.geometry.Offset(width * 0.8f, height * 0.3f), 400)
        }
        compose.waitForIdle()
        // (No screenshot here: this view draws the picture on a hardware layer the test renderer doesn't have.)
        assertTrue("volume went up in vertical view", am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC) > 2)
        player.close()
    }
}
