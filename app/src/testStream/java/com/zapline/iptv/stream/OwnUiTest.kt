package com.zapline.iptv.stream

import android.content.Context
import android.graphics.Bitmap
import android.view.View
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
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
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.util.concurrent.TimeUnit

/** Playing from your own TorBox, on the phone's screens. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h780dp-xxhdpi")
class OwnUiTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val server = MockWebServer(); private lateinit var sc: ActivityScenario<StreamActivity>; private lateinit var vm: StreamViewModel
    @Volatile private var progress = 0.34

    private fun ok(d: Any) = MockResponse().setBody(JSONObject().put("success", true).put("data", d).toString())
    private fun item(id: Int, name: String, files: List<Pair<String, Double>>, ready: Boolean = true) = JSONObject().put("id", id).put("name", name).put("hash", "%040x".format(id)).put("size", (files.sumOf { it.second } * (1L shl 30)).toLong())
        .put("download_present", ready).put("progress", if (ready) 1.0 else progress).put("download_state", if (ready) "cached" else "downloading").put("created_at", "2026-12-%02d".format(id))
        .put("files", JSONArray(files.mapIndexed { i, (n, gb) -> JSONObject().put("id", i).put("name", "$name/$n").put("size", (gb * (1L shl 30)).toLong()) }))

    @Before fun setUp() {
        System.setProperty("zapline.today", "2027-01-20")
        ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("stream", Context.MODE_PRIVATE).edit().clear().putString("torboxKey", "k").commit()
        server.dispatcher = object : Dispatcher() { override fun dispatch(r: RecordedRequest): MockResponse { val p = r.path!!; return when {
            "/user/me" in p -> ok(JSONObject().put("email", "me@example.com").put("plan", 2))
            "/torrents/mylist" in p -> ok(JSONArray()
                .put(item(3, "The.Sample.Show.1999.S01-S06.2160p.WEB-DL.DDP5.1.H.265-ME", (1..6).flatMap { s -> (1..13).map { "Season $s/%02d - Name.mkv".format(it) to 4.0 } }))
                .put(item(9, "disc rips", listOf("title 1.mkv" to 20.0, "title 2.mkv" to 21.0, "title 3.mkv" to 19.0).map { (n, g) -> n.replace(Regex("\\d"), { m -> listOf("one", "three", "two")[m.value.toInt() - 1] }) to g }))
                .put(item(5, "Some.Other.Film.2024.1080p.BluRay.x264", listOf("Some.Other.Film.2024.mkv" to 9.0))).put(item(6, "Still.Coming.2025.2160p", emptyList(), ready = false)).put(item(7, "Zipped.Show.S01.1080p", listOf("Zipped.Show.S01.zip" to 60.0))))
            "/mylist" in p -> ok(JSONArray()); "/requestdl" in p -> ok("https://cdn.example/" + Regex("torrent_id=(\\d+)&file_id=(\\d+)").find(p)!!.let { it.groupValues[1] + "/" + it.groupValues[2] })
            else -> MockResponse().setResponseCode(404) } } }
        server.start(); System.setProperty("zapline.torbox.api", server.url("/v1/api").toString())
        sc = ActivityScenario.launch(StreamActivity::class.java); sc.onActivity { vm = ViewModelProvider(it)[StreamViewModel::class.java] }
    }
    @After fun tearDown() { sc.close(); System.clearProperty("zapline.torbox.api"); System.clearProperty("zapline.today"); server.shutdown() }

    private fun idle() { ShadowLooper.idleMainLooper(60, TimeUnit.MILLISECONDS); Thread.sleep(25) }
    private fun waitFor(what: String, timeout: Long = 25_000, cond: () -> Boolean) { val end = System.currentTimeMillis() + timeout
        while (true) { idle(); if (try { cond() } catch (_: Throwable) { false }) return; if (System.currentTimeMillis() > end) { shot("9x-failed"); throw AssertionError("Timed out waiting for $what") } } }
    private fun has(t: String) = compose.onAllNodesWithText(t, substring = true).fetchSemanticsNodes().isNotEmpty()
    private fun tap(t: String) { compose.onAllNodesWithText(t, substring = true).onFirst().performClick(); repeat(4) { idle() } }
    /** The topmost window: a sheet is a window of its own. */
    private fun shot(name: String) { repeat(25) { idle() }; val dir = File("build/streamshots").apply { mkdirs() }
        sc.onActivity { a -> val g = Class.forName("android.view.WindowManagerGlobal"); val inst = g.getMethod("getInstance").invoke(null); val f = g.getDeclaredField("mViews").apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST") val views = (f.get(inst) as List<View>).filter { it.width > 0 }.ifEmpty { listOf(a.window.decorView) }
            val b = Bitmap.createBitmap(views[0].width, views[0].height, Bitmap.Config.ARGB_8888); val c = android.graphics.Canvas(b); views.forEach { it.draw(c) }; File(dir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } } }

    private val show = TitleDetail(Title("tt7770001", "series", "The Sample Show", year = "1999–2007", genres = listOf("Drama")), 55, emptyList(), emptyList(), (1..6).flatMap { s -> (1..13).map { Episode(s, it, "Episode name", null, null, 0) } }, null, null, null)

    @Test fun pickingADownloadForAnEpisode() {
        val ep = show.episodes.first { it.season == 3 && it.episode == 4 }
        sc.onActivity { vm.title.value = TitleState("series", show.title.id, show, season = 3, episode = ep); vm.loadSources() }
        // The box set is found by its name, and the right file in it.
        waitFor("the box set") { vm.title.value?.sources?.best?.own?.id == 3L }; assertEquals("https://cdn.example/3/${2 * 13 + 3}", link(ep))
        tap("Sources"); waitFor("the sheet") { has("Add from your TorBox") && has("In your TorBox") }; shot("40-own-sources")
        tap("Add from your TorBox"); waitFor("the account") { has("disc rips") && has("Looks like The Sample Show") && has("Downloading on TorBox · 34%") && has("zipped this one") }; shot("41-own-pick")
        // Nothing in this one's names says which episode is which, so it asks.
        tap("disc rips"); waitFor("the files") { has("Which file is S03E04?") && has("three.mkv") }; shot("42-own-file")
        tap("title one.mkv"); waitFor("linked") { has("Plays title one.mkv") && vm.title.value?.sources?.best?.own?.let { it.id == 9L && it.linked } == true }; shot("43-own-linked"); assertEquals("https://cdn.example/9/0", link(ep))
        val next = show.episodes.first { it.season == 3 && it.episode == 5 }; assertEquals("https://cdn.example/9/1", link(next))
        tap("Remove"); waitFor("back to the box set") { vm.title.value?.sources?.best?.own?.id == 3L }
    }
    private fun link(e: Episode) = runBlocking { val t = Target(show, e); vm.engine.link(vm.engine.sources(t).best!!, t).url }

    @Test fun theLibraryListsTheAccount() {
        waitFor("home") { has("zapline") }; compose.onAllNodesWithContentDescription("Library").onFirst().performClick(); waitFor("library") { has("Watchlist") }; compose.onNodeWithText("TorBox").performClick()
        waitFor("the account") { has("The.Sample.Show") && has("78 videos") }; shot("44-own-library")
        // Not a known title: it asks what it is, and can simply play it.
        sc.onActivity { vm.openOwn(vm.own.value.items!!.first { it.id == 9L }) }; waitFor("the question") { has("Which film or show is this?") && has("Or just play it") }; shot("45-own-unknown")
        val i = vm.own.value.items!!.first { it.id == 9L }; val q = vm.queueLoose(i, FilePicker.videos(i.files).sortedWith(FilePicker.natural)[1]); assertEquals(listOf("title three", "title two"), q.map { it.name })
        assertTrue(runBlocking { vm.playback.resolve(q[0], q[0].variants[0]) {} }.channel.url.startsWith("https://cdn.example/9/"))
    }
}
