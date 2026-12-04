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
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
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
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class StreamUiTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()
    private lateinit var server: MockWebServer
    private val paths = CopyOnWriteArrayList<String>()
    private lateinit var scenario: ActivityScenario<StreamActivity>

    private fun ok(data: Any?) = MockResponse().setBody(JSONObject().put("success", true).put("error", JSONObject.NULL).put("detail", "ok").put("data", data ?: JSONObject.NULL).toString())

    private fun torrent(hash: String, title: String, gb: Double, seeds: Int, cached: Boolean) =
        JSONObject().put("hash", hash).put("raw_title", title).put("size", (gb * (1L shl 30)).toLong()).put("last_known_seeders", seeds).put("cached", cached).put("magnet", "magnet:?xt=urn:btih:$hash")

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
                    p.startsWith("/torrents/imdb:") -> ok(JSONObject().put("torrents", JSONArray()
                        .put(torrent("a1", "Breaking.Bad.S01.2160p.WEB-DL.HDR.DDP5.1.HEVC-GRP", 40.0, 120, true))
                        .put(torrent("a2", "Breaking.Bad.S01E01.1080p.BluRay.DTS-HD.MA.5.1.x264-DON", 4.4, 300, true))
                        .put(torrent("a3", "Breaking.Bad.S01E01.720p.HDTV.x264", 0.7, 900, false))
                        .put(torrent("a4", "Breaking.Bad.S01E01.1080p.iTA.ENG.WEB-DL", 2.0, 15, true))
                        .put(torrent("a5", "Breaking.Bad.S01E02.1080p.WEB-DL", 2.0, 15, true))))
                    p.startsWith("/usenet/imdb:") -> ok(JSONObject().put("nzbs", JSONArray()))
                    p.startsWith("/v1/api/torrents/checkcached") -> ok(JSONArray())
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
        System.setProperty("zapline.torbox.search", base)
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
        scenario = ActivityScenario.launch(StreamActivity::class.java)
        waitFor("setup") { has("Zapline Stream") }
        shot("01-setup", 300)
        compose.onAllNodes(hasSetTextAction()).onFirst().performTextInput("k".repeat(32))
        compose.onNodeWithText("Continue").performClick()
        waitFor("home rows", 60_000) { has("Popular films") }
        shot("02-home", 6000)

        compose.onNodeWithText("Settings").performClick()
        waitFor("account") { has("aaron@example.com", substring = true) }
        shot("03-settings", 500)

        compose.onNodeWithText("Search").performClick()
        compose.onAllNodes(hasSetTextAction()).onFirst().performTextInput("Breaking Bad")
        waitFor("search results") { has("2008 · Series") }
        shot("04-search", 4000)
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
        assertTrue(paths.any { it.contains("season=1") && it.contains("episode=1") })
        // Next episode: same pack, file 1.
        val e2 = PlayQueue.items[1]
        val r2 = runBlocking { PlaybackHooks.resolver!!.resolve(e2, e2.variants[0]) {} }
        assertEquals("https://cdn.example/play/1.mkv", r2.channel.url)
        assertTrue("subtitles found", r.subtitles.isNotEmpty())

        // The shared player opens it: version list shows readable source labels, audio sync is there.
        val player = ActivityScenario.launch(PlayerActivity::class.java)
        waitFor("player") { has("Breaking Bad", substring = true) }
        Thread.sleep(1500)
        player.onActivity { a ->
            val v = a.window.decorView
            val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888); v.draw(android.graphics.Canvas(b))
            File("build/streamshots/07-player.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        player.close()
    }
}
