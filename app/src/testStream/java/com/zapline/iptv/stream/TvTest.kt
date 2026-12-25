package com.zapline.iptv.stream

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.speech.RecognizerIntent
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.printToString
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.zapline.iptv.player.PlayQueue
import com.zapline.iptv.stream.tv.PhoneSetup
import com.zapline.iptv.stream.tv.TvActivity
import com.zapline.iptv.stream.tv.TvPlayerActivity
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.util.concurrent.TimeUnit

/** Setting up from a phone: the TV's little web page receives the key and addon links. */
class PhoneSetupTest {
    @Test fun phonePageSendsKeyAndAddons() {
        var got: Pair<String, String>? = null
        val ps = PhoneSetup(null, { "" to "" }, address = "127.0.0.1") { k, a -> got = k to a }
        val url = ps.start()!!
        val http = OkHttpClient.Builder().proxy(java.net.Proxy.NO_PROXY).build()
        val page = http.newCall(Request.Builder().url(url).build()).execute().use { it.body!!.string() }
        assertTrue(page.contains("TorBox API key"))
        // Other paths (without the one-time token) are refused.
        val bad = http.newCall(Request.Builder().url(url.substringBeforeLast('/') + "/nope").build()).execute().use { it.code }
        assertEquals(404, bad)
        val ok = http.newCall(Request.Builder().url(url).post(FormBody.Builder().add("key", " KEY123 ").add("addons", "https://mf.example/manifest.json").build()).build())
            .execute().use { it.body!!.string() }
        assertTrue(ok.contains("Sent to your TV"))
        assertEquals("KEY123" to "https://mf.example/manifest.json", got)
        ps.stop()
    }
}

/** The TV interface at 1080p with D-pad and voice, against a fake TorBox/addon and the real catalogue (ZAPLINE_LIVE=1). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-television-xhdpi-notouch-dpad")
class TvUiTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()

    private fun waitFor(what: String, timeout: Long = 40_000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + timeout
        while (true) {
            ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS); Thread.sleep(20)
            if (try { cond() } catch (_: Throwable) { false }) return
            if (System.currentTimeMillis() > end) throw AssertionError("Timed out waiting for $what")
            Thread.sleep(60)
        }
    }
    private fun has(t: String, sub: Boolean = false) = compose.onAllNodesWithText(t, substring = sub).fetchSemanticsNodes().isNotEmpty()
    private fun settle(ms: Long) { val e = System.currentTimeMillis() + ms; while (System.currentTimeMillis() < e) { ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS); Thread.sleep(80) } }
    private fun <A : Activity> shot(s: ActivityScenario<A>, name: String, settleMs: Long = 1500) {
        settle(settleMs)
        val dir = File("build/streamshots").apply { mkdirs() }
        s.onActivity { a ->
            val v = a.window.decorView
            val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888); v.draw(android.graphics.Canvas(b))
            File(dir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
    @OptIn(ExperimentalTestApi::class)
    private fun press(k: Key, times: Int = 1) { repeat(times) { compose.onRoot().performKeyInput { pressKey(k) }; settle(250) } }

    @OptIn(ExperimentalTestApi::class)
    @Test fun tvWalkthrough() {
        assumeTrue(System.getenv("ZAPLINE_LIVE") == "1")
        val server = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(r: RecordedRequest): MockResponse {
                    val p = r.path!!
                    fun ok(d: Any) = MockResponse().setBody(JSONObject().put("success", true).put("data", d).toString())
                    return when {
                        p.startsWith("/v1/api/user/me") -> ok(JSONObject().put("email", "a@b.c").put("plan", 2))
                        p.startsWith("/addon/manifest.json") -> MockResponse().setBody("""{"id":"m","name":"MediaFusion","resources":["stream"]}""")
                        p.startsWith("/addon/stream/") -> MockResponse().setBody(JSONObject().put("streams", JSONArray()
                            .put(JSONObject().put("name", "MediaFusion TB ⚡️ 4K").put("description", "📂 Film.2024.2160p.WEB-DL.HDR.DDP5.1.Atmos.HEVC-GRP\n💾 18 GB 👤 300").put("url", "${url("/cdn/a.mkv")}"))
                            .put(JSONObject().put("name", "MediaFusion TB ⚡️ 1080p").put("description", "📂 Film.2024.1080p.BluRay.x264-GRP\n💾 9 GB 👤 120").put("url", "${url("/cdn/b.mkv")}"))).toString())
                        p.startsWith("/cdn/") -> MockResponse().setResponseCode(206).setHeader("Content-Type", "video/x-matroska").setHeader("Content-Range", "bytes 0-0/1000").setBody("x")
                        else -> MockResponse().setResponseCode(404)
                    }
                }
            }
            start()
        }
        System.setProperty("zapline.torbox.api", server.url("/v1/api").toString())
        // First run: the setup screen offers setting up from a phone.
        ctx.getSharedPreferences("stream", Context.MODE_PRIVATE).edit().clear().commit()
        val setup = ActivityScenario.launch(TvActivity::class.java)
        waitFor("setup") { has("Set up with your phone", sub = true) }
        shot(setup, "tv-00-setup", 1000)
        setup.close()
        ctx.getSharedPreferences("stream", Context.MODE_PRIVATE).edit().clear()
            .putString("torboxKey", "k".repeat(32)).putString("addons", server.url("/addon/manifest.json").toString()).commit()

        System.setProperty("zapline.today", "2026-12-25")
        val s = ActivityScenario.launch(TvActivity::class.java)
        try { waitFor("home rows", 60_000) { has("Popular films") } } catch (e: AssertionError) {
            shot(s, "tv-debug", 100)
            println(compose.onRoot(useUnmergedTree = true).printToString(15).take(3000))
            throw e
        }
        shot(s, "tv-01-home", 6000)
        System.getProperty("zapline.today")?.let { waitFor("the season") { has("Merry Christmas!") } }

        // D-pad: the first poster has focus; OK opens its page; Play is focused there.
        press(Key.DirectionRight); press(Key.DirectionLeft)
        press(Key.Enter)
        waitFor("title page") { has("Play") && has("Sources") }
        waitFor("best pick") { has("ready", sub = true) || has("instant", sub = true) }
        shot(s, "tv-02-title", 3000)
        press(Key.DirectionRight)          // to Sources
        press(Key.Enter)
        waitFor("sources panel") { has("Best pick") }
        shot(s, "tv-03-sources", 800)
        s.onActivity { it.onBackPressedDispatcher.onBackPressed() }     // the remote's Back key
        waitFor("sources closed") { !has("Best pick") }
        press(Key.Enter)                   // focus went back to Play
        val started = shadowOf(ctx as android.app.Application).nextStartedActivity
        assertEquals(TvPlayerActivity::class.java.name, started?.component?.className)
        assertTrue(PlayQueue.items.isNotEmpty())

        // Voice search: the remote's search key opens the recogniser; its answer becomes a search.
        s.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        s.onActivity { it.onKeyDown(android.view.KeyEvent.KEYCODE_SEARCH, android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_SEARCH)) }
        var voice: Intent? = null
        s.onActivity { voice = shadowOf(it).nextStartedActivityForResult?.intent }
        assertEquals(RecognizerIntent.ACTION_RECOGNIZE_SPEECH, voice?.action)
        s.onActivity { a ->
            shadowOf(a).receiveResult(voice!!, Activity.RESULT_OK, Intent().putStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS, arrayListOf("breaking bad")))
        }
        waitFor("voice results") { has("breaking bad") && has("Breaking Bad") }
        shot(s, "tv-04-search", 4000)
        s.close()

        // The TV player with its remote controls.
        val p = ActivityScenario.launch(TvPlayerActivity::class.java)
        waitFor("player controls") { has("Audio") && has("Subtitles") }
        shot(p, "tv-05-player", 2500)
        // Remote keys on the player don't crash it, whether or not anything is playing yet.
        p.onActivity { a ->
            for (k in listOf(android.view.KeyEvent.KEYCODE_DPAD_RIGHT, android.view.KeyEvent.KEYCODE_DPAD_RIGHT, android.view.KeyEvent.KEYCODE_DPAD_LEFT,
                android.view.KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, android.view.KeyEvent.KEYCODE_DPAD_DOWN, android.view.KeyEvent.KEYCODE_BACK)) {
                a.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, k))
                a.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, k))
            }
        }
        shot(p, "tv-06-player-keys", 1500)
        p.close()
        server.shutdown()
    }


}
