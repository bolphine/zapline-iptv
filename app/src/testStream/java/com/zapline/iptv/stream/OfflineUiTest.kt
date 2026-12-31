package com.zapline.iptv.stream

import android.content.Context
import android.graphics.Bitmap
import android.view.View
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.zapline.iptv.player.PlaybackHooks
import com.zapline.iptv.player.PlayQueue
import com.zapline.iptv.player.PlayerActivity
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

/** On a plane: no connection at all, from opening the app to the next episode. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h780dp-xxhdpi")
class OfflineUiTest {
    @get:Rule val compose = createEmptyComposeRule()
    private lateinit var sc: ActivityScenario<StreamActivity>; private lateinit var vm: StreamViewModel; private val server = MockWebServer()
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()
    private val prefs get() = ctx.getSharedPreferences("stream", Context.MODE_PRIVATE)
    private val movies get() = ctx.getExternalFilesDir("Movies")!!

    @After fun tearDown() { runCatching { sc.close() }; System.clearProperty("zapline.today"); System.setProperty("zapline.net", "up"); runCatching { server.shutdown() } }

    private fun kept(id: String, name: String, s: Int?, e: Int?, ep: String?, gb: Double = 1.4, done: Boolean = true): Kept {
        val f = File(movies, "$name${if (s != null) " S%02dE%02d".format(s, e) else ""}.mkv"); if (done) f.writeBytes(ByteArray(2000))
        return Kept(Library.key(id, s, e), Title(id, if (s == null) "movie" else "series", name, year = "2020"), s, e, ep, "1080p · WEB-DL · DD+ 5.1", "$name.1080p.WEB-DL", f.path, (gb * (1L shl 30)).toLong(), done, 5L + (e ?: 0), runtimeMin = 50)
    }
    private fun launch(l: List<Kept>, net: String, more: android.content.SharedPreferences.Editor.() -> Unit = {}) {
        System.setProperty("zapline.today", "2027-01-20"); System.setProperty("zapline.net", net)
        // One of each for the whole app: a test starts with its own. The clock starts at zero, and the first tap mustn't look like a second one.
        for (c in listOf(Downloads::class.java, Net::class.java)) c.getDeclaredField("one").apply { isAccessible = true }.set(null, null)
        // This one remembers the first test's app for every test after it.
        ViewModelProvider.AndroidViewModelFactory::class.java.let { c -> c.declaredFields.filter { it.type == c }.forEach { it.isAccessible = true; it.set(null, null) } }
        android.os.SystemClock.setCurrentTimeMillis(System.currentTimeMillis()); ShadowLooper.idleMainLooper(5, TimeUnit.SECONDS); PlayQueue.items = emptyList()
        prefs.edit().clear().putString("addons", "https://127.0.0.1:1/manifest.json").putString("downloads", JSONArray(l.map { it.json() }).toString()).apply { more() }.commit()
        sc = ActivityScenario.launch(StreamActivity::class.java); sc.onActivity { vm = ViewModelProvider(it)[StreamViewModel::class.java] }
    }
    private fun idle() { ShadowLooper.idleMainLooper(60, TimeUnit.MILLISECONDS); Thread.sleep(25) }
    private fun waitFor(what: String, timeout: Long = 25_000, cond: () -> Boolean) { val end = System.currentTimeMillis() + timeout
        while (true) { idle(); if (try { cond() } catch (_: Throwable) { false }) return; if (System.currentTimeMillis() > end) { shot("5x-failed"); throw AssertionError("Timed out waiting for $what") } } }
    private fun has(t: String) = compose.onAllNodesWithText(t, substring = true).fetchSemanticsNodes().isNotEmpty()
    private fun tap(t: String) { compose.onAllNodesWithText(t, substring = true).onFirst().performClick(); repeat(6) { idle() } }
    private fun press(t: String) { compose.onAllNodesWithContentDescription(t).onFirst().performClick(); repeat(6) { idle() } }
    private fun shot(name: String) { repeat(25) { idle() }; val dir = File("build/streamshots").apply { mkdirs() }
        sc.onActivity { a -> val g = Class.forName("android.view.WindowManagerGlobal"); val inst = g.getMethod("getInstance").invoke(null); val f = g.getDeclaredField("mViews").apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST") val views = (f.get(inst) as List<View>).filter { it.width > 0 }.ifEmpty { listOf(a.window.decorView) }
            val b = Bitmap.createBitmap(views[0].width, views[0].height, Bitmap.Config.ARGB_8888); val c = android.graphics.Canvas(b); views.forEach { it.draw(c) }; File(dir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } } }
    private fun opened() = shadowOf(ApplicationProvider.getApplicationContext<android.app.Application>()).nextStartedActivity?.component?.className

    private val show = listOf(kept("tt7770001", "The Sample Show", 1, 2, "The Second One"), kept("tt7770001", "The Sample Show", 1, 1, "Pilot"), kept("tt7770001", "The Sample Show", 1, 4, "The Fourth"))
    private val film = kept("tt7770002", "Some Film", null, null, null, 4.2)

    @Test fun onAPlane() {
        launch(show + film, "down")
        // What's on the phone, by itself, without waiting for anything.
        waitFor("the offline screen", 6_000) { has("No connection. Everything here is on your phone.") && has("1. Pilot") && has("3 episodes") }; assertFalse(has("Continue watching"))
        press("Play The Sample Show S01E01"); waitFor("the player") { PlayQueue.items.isNotEmpty() && opened() == PlayerActivity::class.java.name }
        // Only the episodes that are here come after it.
        assertEquals(listOf("The Sample Show · S01E01 · Pilot", "The Sample Show · S01E02 · The Second One", "The Sample Show · S01E04 · The Fourth"), PlayQueue.items.map { it.name })
        val e = PlayQueue.items[0]; val r = runBlocking { PlaybackHooks.resolver!!.resolve(e, e.variants[0]) {} }; assertEquals("file://" + File(movies, "The Sample Show S01E01.mkv").path.replace(" ", "%20"), r.channel.url); assertEquals(0L, r.resumeMs)
        // Twenty minutes in, the place is kept, also for the app opened again from nothing.
        PlaybackHooks.extras!!.progress(e, e.variants[0], 20 * 60_000L, 50 * 60_000L); assertEquals(20 * 60_000L - 3_000, runBlocking { PlaybackHooks.resolver!!.resolve(e, e.variants[0]) {} }.resumeMs)
        assertEquals(20 * 60_000L, Library(StreamSettings(ctx).store).progress("tt7770001", 1, 1)!!.positionMs)
        sc.onActivity { it.onResumeForTest() }; waitFor("where it was") { has("Continue watching") && has("30 min left") }; shot("50-offline")
        press("More about The Sample Show S01E01"); waitFor("its sheet") { has("Carry on from 20 min") && has("Play with another app") && has("Internal storage/Android/data/com.zapline.stream/files/Movies/The Sample Show S01E01.mkv") }; shot("51-offline-one")
    }

    @Test fun withNothingDownloadedAndWhenItComesBack() {
        launch(emptyList(), "down"); waitFor("the offline screen") { has("Nothing is downloaded yet") }
        System.setProperty("zapline.net", "up"); vm.net.check(); waitFor("it says so") { has("You're connected again.") }; tap("Open everything"); waitFor("home") { vm.offline.value == StreamViewModel.Offline.NO && compose.onAllNodesWithContentDescription("Library").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun offlineModeCanBeChosenAndStaysOn() {
        launch(show + film + kept("tt7770003", "Coming Film", null, null, null, 2.0, done = false).copy(paused = true), "up")
        waitFor("home") { compose.onAllNodesWithContentDescription("Downloads").fetchSemanticsNodes().isNotEmpty() }; press("Downloads"); waitFor("the tab") { has("1. Pilot") && has("Paused · 0%") && has("Offline mode") && has("Internal storage/Android/data/com.zapline.stream/files/Movies") }; shot("52-downloads")
        tap("Change"); waitFor("places") { has("Inside Zapline") && has("Internal storage/Movies/Zapline") }; shot("54-storage"); tap("Movies folder"); assertEquals("movies", vm.settings.place)
        sc.onActivity { vm.setOfflineMode(true) }; waitFor("offline by choice") { has("Offline mode is on.") }; assertTrue(StreamSettings(ctx).offlineMode); assertTrue(vm.isOffline())
        sc.recreate(); waitFor("still on") { has("Offline mode is on.") }; tap("Turn off"); waitFor("off") { !vm.isOffline() && vm.offline.value == StreamViewModel.Offline.NO }
    }

    @Test fun aDownloadFinishesWithEverythingItNeeds() {
        val bytes = ByteArray(40_000_000) { (it % 251).toByte() }; var first = true
        server.dispatcher = object : Dispatcher() { override fun dispatch(r: RecordedRequest): MockResponse = when {
            r.path == "/clip.mkv" -> MockResponse().setBody(Buffer().write(ByteArray(900_000))).setHeader("Content-Type", "video/mp4")
            r.path == "/old.mkv" -> MockResponse().setResponseCode(410)
            else -> { val at = r.getHeader("Range")?.removePrefix("bytes=")?.removeSuffix("-")?.toInt() ?: 0; val m = MockResponse().setHeader("Content-Type", "video/x-matroska").setBody(Buffer().write(bytes, at, bytes.size - at)); if (at > 0) m.setResponseCode(206).setHeader("Content-Range", "bytes $at-${bytes.size - 1}/${bytes.size}")
                if (first) { first = false; m.setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY) }; m } } }; server.start()
        launch(emptyList(), "up"); val d = vm.downloads; val detail = TitleDetail(Title("tt7770009", "series", "Show: One/Two"), 50, emptyList(), emptyList(), listOf(Episode(1, 1, "Pilot", null, null, 0), Episode(1, 2, "Two", null, null, 0)), null, null, null)
        val src = Source("Show.S01E01.1080p.WEB-DL", kind = Source.Kind.DIRECT, url = "x", cached = true); fun link(p: String) = Playable(server.url(p).toString(), "x.mkv", 0)
        val renewed = ArrayList<String>(); d.renew = { k, clip -> renewed += "${k.key} $clip"; Triple(link("/good.mkv"), src, k.episode == 1) }
        d.add(Target(detail, detail.episodes[0]), link("/good.mkv"), src); d.add(Target(detail, detail.episodes[1]), link("/clip.mkv"), src)
        assertEquals(DownloadService::class.java.name, shadowOf(ApplicationProvider.getApplicationContext<android.app.Application>()).nextStartedService?.component?.className)
        runBlocking { d.work { true } }
        val (a, b) = d.items.value; assertTrue("$a", a.done); assertEquals("Show OneTwo S01E01.mkv", File(a.file).name); assertEquals(bytes.size.toLong(), File(a.file).length()); assertFalse(a.part.exists()); assertNotNull(d.localFile(a.key))
        // The second one's link gave an error clip: it isn't kept as the episode, another link is fetched.
        assertEquals(listOf("${b.key} true"), renewed); assertTrue("$b", b.done); assertEquals(bytes.size.toLong(), File(b.file).length())
        d.remove(a.key); assertNull(d.find(a.key)); waitFor("the file is gone") { !File(a.file).exists() }
    }

    @Test fun yourOwnFilePlaysWhateverTheListingSays() {
        launch(listOf(film.copy(runtimeMin = 180)), "down"); val t = Target(TitleDetail(film.title, 180, emptyList(), emptyList(), emptyList(), null, null, null), null); val e = vm.playback.entry(t); val x = PlaybackHooks.extras!!
        assertNull(x.notReal(e, e.variants[0], 10 * 60_000L)); x.progress(e, e.variants[0], 5 * 60_000L, 10 * 60_000L); assertEquals(5 * 60_000L, vm.library.progress("tt7770002")!!.positionMs)
        assertNotNull("an error clip saved by an older version", x.notReal(e, e.variants[0], 5_000))
    }

    /** Downloads made with 2.5 and older, by Android's own download manager. */
    @Test fun olderDownloadsCarryOver() {
        val f = File(movies, "Old Show S01E02.mkv").apply { writeBytes(ByteArray(3000)) }
        launch(emptyList(), "down") { putString("downloads", """[{"key":"tt9:1:2","t":{"id":"tt9","type":"series","name":"Old Show"},"s":1,"e":2,"label":"1080p","id":5,"file":"${f.path}"},{"key":"tt8","t":{"id":"tt8","type":"movie","name":"Never Came"},"s":-1,"e":-1,"label":"1080p","id":6,"file":"${movies.path}/no.mkv"}]""") }
        waitFor("the old one") { has("2. Episode 2") && has("Never Came") && has("It never finished.") }; assertEquals(3000L, vm.downloads.find("tt9:1:2")!!.size)
        press("Play Old Show S01E02"); waitFor("the player") { PlayQueue.items.size == 1 && opened() == PlayerActivity::class.java.name }; val e = PlayQueue.items[0]; assertTrue(runBlocking { PlaybackHooks.resolver!!.resolve(e, e.variants[0]) {} }.channel.url.endsWith("S01E02.mkv"))
        assertEquals("You're offline, and this isn't on your phone.", runCatching { runBlocking { val x = vm.playback.entry(Target(TitleDetail(Title("tt5", "movie", "Not here"), null, emptyList(), emptyList(), emptyList(), null, null, null), null)); PlaybackHooks.resolver!!.resolve(x, x.variants[0]) {} } }.exceptionOrNull()?.message)
    }

    @Test fun aShortClipIsNotTheEpisode() {
        launch(emptyList(), "up"); val detail = TitleDetail(Title("tt7770009", "series", "Show"), 50, emptyList(), emptyList(), listOf(Episode(1, 1, "Pilot", null, null, 0)), null, null, null); val t = Target(detail, detail.episodes[0]); val e = vm.playback.entry(t); val x = PlaybackHooks.extras!!
        assertEquals("That source sent a 5-second clip instead of the real thing.", x.notReal(e, e.variants[0], 5_100)); assertNull(x.notReal(e, e.variants[0], 48 * 60_000L))
        x.progress(e, e.variants[0], 5_100, 5_100); assertNull("not counted as watched", vm.library.progress("tt7770009", 1, 1)); x.progress(e, e.variants[0], 60_000, 48 * 60_000L); assertNotNull(vm.library.progress("tt7770009", 1, 1))
        // A sample is passed over; two sources with the same length mean the listing has the running time wrong.
        assertNotNull(x.notReal(e, e.variants[0], 4 * 60_000L)); assertNull(x.notReal(e, e.variants[1], 4 * 60_000L + 2_000)); x.progress(e, e.variants[1], 200_000, 4 * 60_000L + 2_000); assertEquals(200_000L, vm.library.progress("tt7770009", 1, 1)!!.positionMs)
        assertNotNull("a clip stays a clip", x.notReal(e, e.variants[0], 5_100)); assertNotNull(x.notReal(e, e.variants[1], 5_100))
    }
}

private fun StreamActivity.onResumeForTest() { StreamActivity::class.java.getDeclaredMethod("onResume").apply { isAccessible = true }.invoke(this) }
