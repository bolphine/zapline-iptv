package com.zapline.books

import kotlinx.coroutines.runBlocking
import android.content.Context
import android.graphics.Bitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.zapline.iptv.media.Chapter
import okhttp3.mockwebserver.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.util.concurrent.TimeUnit

/** Walks through the app on a phone-sized screen, with the real catalogues and a stand-in for TorBox and the addon. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi", application = android.app.Application::class)
class BooksUiTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()
    private lateinit var server: MockWebServer
    private lateinit var scenario: ActivityScenario<MainActivity>

    @Before fun setUp() {
        assumeTrue(System.getenv("ZAPLINE_LIVE") == "1")
        server = MockWebServer()
        fun ok(d: String) = MockResponse().setBody("""{"success":true,"data":$d}""")
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(r: RecordedRequest): MockResponse {
                val p = r.path!!
                return when {
                    p.startsWith("/tb/user/me") -> ok("""{"email":"aaron@example.com","plan":2}""")
                    p.startsWith("/tb/torrents/mylist?limit") -> ok("""[{"id":5,"name":"Some.Show.S01E02.1080p.WEB.x264","size":900000000,"download_present":true},{"id":6,"name":"Brandon Sanderson - The Way of Kings (Unabridged) M4B","size":1300000000,"hash":"${"b".repeat(40)}","download_present":true}]""")
                    p.contains("/mylist?limit") -> ok("[]")
                    p.startsWith("/tb/torrents/checkcached") -> ok("[]")
                    p == "/ad/manifest.json" -> MockResponse().setBody("""{"name":"Audiobook addon","catalogs":[{"type":"audiobook","id":"s","extra":[{"name":"search","isRequired":true}]}]}""")
                    p.startsWith("/ad/catalog/audiobook/s/search=iron") -> MockResponse().setHeadersDelay(1200, TimeUnit.MILLISECONDS).setBody("""{"metas":[{"id":"x:11","type":"audiobook","name":"Iron Gold - Pierce Brown","description":"⚡ Instant · M4B · 64 Kbps · 640 MB"},{"id":"x:12","type":"audiobook","name":"Iron Gold (Dramatized Adaptation) [Parts 1-2] - Pierce Brown","description":"⚡ Instant · MP3 · 128 Kbps · 1.2 GB"},{"id":"x:13","type":"audiobook","name":"Iron Gold (Part 1 of 2) (Dramatized Adaptation) - Pierce Brown","description":"Adds to TorBox on play · M4B · 610 MB"}]}""")
                    p.startsWith("/ad/catalog/audiobook/s/search=") -> MockResponse().setBody("""{"metas":[{"id":"x:1","type":"audiobook","name":"Andy Weir - Project Hail Mary [Ray Porter]","description":"⚡ Instant on TorBox\nM4B · 64 Kbps · 442 MB"},{"id":"x:2","type":"audiobook","name":"Andy Weir - The Martian","description":"⚡ Instant\nMP3 · 300 MB"}]}""")
                    p.startsWith("/ad/stream/audiobook/") -> MockResponse().setBody("""{"streams":[{"url":"${server.url("/files/phm.m4b")}","title":"Project Hail Mary.m4b","behaviorHints":{"filename":"Project Hail Mary.m4b","videoSize":463470592}}]}""")
                    // An addon that runs while the place it searches is out of reach: it calls that "no results".
                    p == "/bad/manifest.json" -> MockResponse().setBody("""{"name":"Phone addon","catalogs":[{"type":"audiobook","id":"s","extra":[{"name":"search","isRequired":true}]}]}""")
                    p.startsWith("/bad/catalog/") -> MockResponse().setBody("""{"metas":[]}""")
                    p.startsWith("/bad/app/search") -> MockResponse().setResponseCode(503).setBody("""{"results":[],"error":"Search is unavailable right now — Site: fetch failed"}""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        System.setProperty("zapline.torbox.api", server.url("/tb").toString())
        ctx.getSharedPreferences("books", Context.MODE_PRIVATE).edit().clear().commit()
        // The test runner can't bind services: screens talk to the deck directly anyway.
        org.robolectric.Shadows.shadowOf(ctx as android.app.Application).declareComponentUnbindable(android.content.ComponentName(ctx, PlaybackService::class.java))
        Graph.start(ctx as android.app.Application)
    }
    @After fun tearDown() { if (::scenario.isInitialized) runCatching { scenario.close() }; if (::server.isInitialized) server.shutdown() }

    private fun pump(ms: Long) { compose.mainClock.advanceTimeBy(100); ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS) }
    private fun waitFor(what: String, timeout: Long = 45_000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + timeout
        while (true) { pump(100); Thread.sleep(40); if (try { cond() } catch (_: Throwable) { false }) return; if (System.currentTimeMillis() > end) throw AssertionError("Timed out waiting for $what") }
    }
    private fun has(t: String, sub: Boolean = false) = compose.onAllNodesWithText(t, substring = sub).fetchSemanticsNodes().isNotEmpty()
    private fun shot(name: String, settle: Long = 1500) {
        val end = System.currentTimeMillis() + settle
        while (System.currentTimeMillis() < end) { pump(100); Thread.sleep(60) }
        val dir = File("build/shots").apply { mkdirs() }
        scenario.onActivity { a -> val v = a.window.decorView; val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888); v.draw(android.graphics.Canvas(b)); File(dir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } }
    }

    private val m = 60_000L
    private val war = Book("librivox:war_and_peace_01_librivox", "War and Peace, Book 01: 1805", authors = listOf("Leo Tolstoy"), narrators = listOf("LibriVox volunteers"), minutes = 331, archive = "war_and_peace_01_librivox",
        cover = "https://archive.org/services/img/war_and_peace_01_librivox", coverSmall = "https://archive.org/services/img/war_and_peace_01_librivox", summary = "Russian society during the Napoleonic era.")

    @Test fun walkthrough() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        waitFor("welcome") { has("Start listening") }
        shot("01-welcome", 500)
        compose.onAllNodes(hasSetTextAction()).onFirst().performTextInput(server.url("/ad/manifest.json").toString().replace("http://", "https://"))
        compose.onNodeWithText("Add").performClick()
        waitFor("addon added") { has("✓  localhost", sub = true) || has("✓", sub = true) }
        compose.onNodeWithText("Start listening").performScrollTo().performClick()
        waitFor("home") { has("Popular now") }
        shot("02-home-new", 5000)

        compose.onNodeWithText("Search").performClick()
        compose.onAllNodes(hasSetTextAction()).onFirst().performTextInput("project hail mary")
        waitFor("results") { has("read by Ray Porter", sub = true) }
        shot("03-search", 4000)
        compose.onAllNodesWithText("read by Ray Porter", substring = true).onFirst().performClick()
        waitFor("copy found") { has("Ready · Audiobook addon", sub = true) }
        shot("04-book", 4000)
        compose.onNodeWithText("Copies").performClick()
        waitFor("copies") { has("Search your sources yourself") }
        Graph.deck.scope
        compose.onAllNodesWithText("Ready", substring = true).fetchSemanticsNodes()

        // Pressing play opens the addon's file; no TorBox key was ever given.
        val page = Graph.deck
        scenario.onActivity { page.play(Graph.shelf.all().firstOrNull()?.book ?: hail()) }
        waitFor("on the deck") { page.now.value.book?.tracks?.size == 1 }
        assertEquals(server.url("/files/phm.m4b").toString(), page.now.value.book!!.tracks[0].where)
        assertEquals("", Graph.settings.torboxKey)
        shotAll("04b-copies")
        scenario.close()
    }
    private fun hail() = Book("B08GB2RLKM", "Project Hail Mary", authors = listOf("Andy Weir"), narrators = listOf("Ray Porter"), minutes = 970, language = "english")

    @Test fun listeningAndWho() {
        Graph.settings.welcomed = true
        // Three chapters into a free classic, whose text the app fetched by itself.
        val chapters = (1..28).map { Chapter("Chapter %02d".format(it), (it - 1) * 711_000L, it * 711_000L) }
        val tracks = (1..28).map { Track("https://archive.org/download/war_and_peace_01_librivox/x$it.mp3", "Chapter %02d".format(it), 5_000_000, 711_000L) }
        val at = 190_000L
        Graph.shelf.save(Shelved(war, tracks, chapters, "k", "LibriVox", positionMs = at, played = System.currentTimeMillis(), probed = true, speed = 1.2f, bookmarks = listOf(Bookmark(90_000, "", "Can one be calm in times like these if one has any feeling?", 1))))
        val t = java.time.LocalDate.now(); (0..6).forEach { Graph.settings.addListened((20 + it * 13) * m, t.minusDays(it.toLong())) }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        Graph.who.adoptText(Graph.shelf.get(war.id)!!.let { it.copy(book = it.book.copy(textUrl = "https://www.gutenberg.org/ebooks/2600.txt.utf-8")) }, null)
        waitFor("text kept") { Graph.shelf.get(war.id)!!.textFile != null }
        waitFor("home") { has("Popular now") }
        shot("05-home", 5000)
        scenario.onActivity { Graph.deck.play(war, at, start = false) }
        waitFor("loaded") { Graph.deck.now.value.book != null }
        compose.onAllNodesWithText("War and Peace, Book 01: 1805").onLast().performClick()
        waitFor("player") { has("Who's that?") }
        shot("06-player", 3000)

        // What the real model heard at this point of the real recording.
        Graph.ear.fake = { _, _ -> "known that you wished it, the entertainment would have been put off, said the prince, who, like a wound up clock, before us as habit, that things he didn't even wish to be believed. Known teeth, well, and what has been decided about Navazil Kiyas this patch, you know everything. What can one say about it, replied the prince in a cold, listless tone. What has been decided, they have decided that Bonaparte has burned his boats, and I believe that we are ready to burn ours. Prince Vasily always spoke languidly, like an actor repeating a stale part. Anapavlovnashia, on the contrary, despite her 40 years, over-flowed with animation" }
        compose.onNodeWithText("Who's that?").performClick()
        try { waitFor("answer") { Graph.who.asked.value?.known != null } } catch (e: AssertionError) { throw AssertionError("asked: " + Graph.who.asked.value?.let { "working=${it.working} name=${it.name} known=${it.known != null} problem=${it.problem} passage=${it.passage?.exact} names=${it.passage?.names?.map { n -> n.first }} text=${it.passage?.text?.take(80)} book=${Graph.shelf.get(war.id)!!.textFile}" }, e) }
        val a = Graph.who.asked.value!!
        assertTrue(a.passage!!.exact)
        Graph.who.pick("Anna Pávlovna"); waitFor("Anna") { Graph.who.asked.value?.known?.name == "Anna Pávlovna" }
        val b = Graph.who.asked.value!!
        assertTrue(b.known!!.first.text, b.known!!.first.text.contains("maid of honor and favorite of the Empress"))
        assertTrue(a.passage!!.names.map { it.first }.toString(), a.passage!!.names.any { it.first == "Novosíltsev" } && a.passage!!.names.any { it.first.contains("Vasíli") })
        assertTrue("only people met so far", a.everyone.none { it.first.contains("Natásha") })
        assertTrue(Graph.who.spoken(b.known!!).startsWith("Anna Pávlovna. First mentioned"))
        shotDialog("07-who")
        Graph.ear.fake = null
        scenario.close()
    }

    /** With a key: what's in the TorBox account, matched to the catalogue. */
    @Test fun myTorBoxAndMagnets() {
        Graph.settings.welcomed = true; Graph.settings.torboxKey = "k"
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.onNodeWithText("Library").performClick()
        compose.onNodeWithText("My TorBox").performClick()
        waitFor("own books") { has("The Way of Kings", sub = true) }
        assertFalse(has("Some.Show", sub = true))
        shot("08-torbox", 500)
        compose.onNodeWithText("The Way of Kings", substring = true).performClick()
        waitFor("which book") { has("read by", sub = true) }
        shotAll("09-which")
        compose.onAllNodesWithText("Brandon Sanderson · read by", substring = true).onFirst().performClick()
        waitFor("page") { has("The Way of Kings") }
        compose.onAllNodes(hasText("Settings")).onFirst()
        shot("10-page", 4000)
        scenario.close()
    }

    /** A dramatised version, found in the shop, in the listener's own places, and from the plain book's page. */
    @Test fun findsTheDramatisedVersion() {
        Graph.settings.welcomed = true; Graph.settings.addons = listOf(server.url("/ad/manifest.json").toString())
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.onNodeWithText("Search").performClick()
        compose.onAllNodes(hasSetTextAction()).onFirst().performTextInput("iron gold")
        val t = System.currentTimeMillis()
        waitFor("shop results") { has("Dramatised · part 1 of 2") && has("Dramatised · part 2 of 2") }
        println("SHOP RESULTS AFTER ${System.currentTimeMillis() - t} ms")
        waitFor("own places") { has("Your sources · 3") }
        shot("14-search-editions", 3000)
        compose.onAllNodesWithText("Dramatised").onFirst().performClick(); waitFor("dramas") { has("Dramatised · part 1 of 2") && !has("Red Rising") }
        shot("15-search-dramatised", 3000)
        // Picked from the listener's own places: opens as that recording, and plays exactly that copy.
        compose.onNodeWithText("Your sources", substring = true).performClick(); waitFor("list") { has("Iron Gold (Dramatized Adaptation) [Parts 1-2] - Pierce Brown") }
        shot("16-search-sources", 1500)
        compose.onNodeWithText("Iron Gold (Dramatized Adaptation) [Parts 1-2] - Pierce Brown").performClick()
        waitFor("its page") { has("Listen") && has("Other versions") }
        shot("17-dramatised-page", 3000)
        compose.onNodeWithText("Listen").performClick()
        waitFor("on the deck") { Graph.deck.now.value.book?.tracks?.isNotEmpty() == true }
        Graph.deck.now.value.book!!.let { assertEquals("Iron Gold", it.book.name); assertTrue(it.book.edition.dramatised); assertTrue("Parts 1-2" in it.copyName!!) }
        scenario.close()
        // The shop's part 1 looks for part 1, never the plain reading.
        val p1 = runBlocking { Graph.audible.search("iron gold", 40).first { it.edition.part == 1 } }
        assertTrue(runBlocking { Graph.finder.find(p1) }.copies.filter { it.reason == null }.map { it.copy.name }.let { l -> l.size == 2 && l.all { "Dramatized" in it } })
    }

    @Test fun settingsLook() {
        Graph.settings.welcomed = true
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.onNodeWithText("Settings").performClick()
        shot("11-settings", 800)
        scenario.close()
    }

    @Test fun anAddonThatCantSearchSaysWhy() {
        Graph.settings.welcomed = true
        Graph.settings.addons = listOf(server.url("/bad/manifest.json").toString(), server.url("/ad/manifest.json").toString())
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.onNodeWithText("Settings").performClick()
        waitFor("addons listed") { compose.onAllNodesWithText("Test").fetchSemanticsNodes().size == 2 }
        compose.onAllNodesWithText("Test")[1].performScrollTo().performClick(); compose.onAllNodesWithText("Test")[0].performClick()
        waitFor("why not") { has("The addon is running, but the site it searches can't be reached.") && has("Working: 2 results for “Dune”") }
        shot("12-addon-test", 500)
        scenario.close()
        // The same reason on a book's page.
        Graph.settings.addons = Graph.settings.addons.take(1)
        scenario = ActivityScenario.launch(MainActivity::class.java)
        scenario.onActivity { androidx.lifecycle.ViewModelProvider(it)[BooksVm::class.java].open(hail()) }
        waitFor("why on the page") { has("Phone addon: The addon is running, but the site it searches can't be reached.") }
        shot("13-no-copy", 2500)
        scenario.close()
    }

    private fun shotAll(name: String) = shotDialog(name)
    /** Sheets are windows of their own. */
    private fun shotDialog(name: String) {
        val end = System.currentTimeMillis() + 2500
        while (System.currentTimeMillis() < end) { pump(100); Thread.sleep(60) }
        val wm = Class.forName("android.view.WindowManagerGlobal").getMethod("getInstance").invoke(null)
        val views = wm.javaClass.getDeclaredField("mViews").apply { isAccessible = true }.get(wm) as List<*>
        val main = views.first() as android.view.View
        val b = Bitmap.createBitmap(main.width, main.height, Bitmap.Config.ARGB_8888); val c = android.graphics.Canvas(b)
        views.forEach { v -> (v as android.view.View).draw(c) }
        File("build/shots/$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun whatTheCarSees() {
        Graph.settings.welcomed = true
        Graph.shelf.save(Shelved(war, listOf(Track("https://x/1.mp3", "1", 1, 100 * m)), listOf(Chapter("One", 0, 40 * m), Chapter("Two", 40 * m, 100 * m)), "k", "x", positionMs = 50 * m, played = 5, probed = true, bookmarks = listOf(Bookmark(41 * m, "", "A line", 1))))
        Graph.settings.lastBook = war.id
        val s = Robolectric.buildService(PlaybackService::class.java).create().get()
        assertEquals(listOf("Listen now", "Library", "Chapters", "Bookmarks"), s.children(PlaybackService.ROOT).map { it.mediaMetadata.title.toString() })
        val b = s.children(PlaybackService.LISTEN).single()
        assertEquals(war.title, b.mediaMetadata.title); assertEquals("50 min left · Leo Tolstoy", b.mediaMetadata.subtitle); assertEquals("content", b.mediaMetadata.artworkUri!!.scheme)
        assertEquals(listOf("One", "Two"), s.children(PlaybackService.CHAPTERS).map { it.mediaMetadata.title.toString() })
        assertEquals("A line", s.children(PlaybackService.MARKS).single().mediaMetadata.title)
        // A car connecting for real: root, lists, and playing a chapter from the list.
        val token = androidx.media3.session.SessionToken(ctx, android.content.ComponentName(ctx, PlaybackService::class.java))
        assertNotNull(token)
        val p = Graph.deck.player
        assertTrue(p.isCommandAvailable(androidx.media3.common.Player.COMMAND_SEEK_TO_NEXT))
        Graph.deck.play(war, start = false); waitFor("deck") { p.mediaItemCount == 1 }
        assertEquals(50 * m, Graph.deck.now.value.posMs)
        p.seekToNext(); assertEquals(50 * m + 30_000, Graph.deck.now.value.posMs)
        p.seekToPrevious(); assertEquals(50 * m, Graph.deck.now.value.posMs)
        Graph.settings.buttonsSkipChapters = true; p.seekToPrevious(); assertEquals(40 * m, Graph.deck.now.value.posMs)
        Graph.deck.nextSpeed(); assertEquals(1.2f, Graph.deck.now.value.speed)
        s.onDestroy()
    }
}
