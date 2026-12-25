package com.zapline.iptv.stream

import android.graphics.Bitmap
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.time.LocalDate
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h780dp-xxhdpi")
class SeasonsTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val live = System.getenv("ZAPLINE_LIVE") == "1"
    private val all = Seasons.parse(javaClass.getResourceAsStream("/seasons.txt")!!.readBytes().toString(Charsets.UTF_8))
    @After fun after() { System.clearProperty("zapline.today") }

    @Test fun listsAreWhole() {
        assertEquals(listOf("Christmas", "New Year", "Valentine's", "Easter", "Summer", "Halloween"), all.map { it.name })
        for (s in all) { assertTrue(s.name, s.groups.size >= 3); for (g in s.groups) { assertTrue(g.name, g.picks.size >= 12); assertEquals(g.name, g.picks.size, g.picks.map { it.key }.distinct().size) } }
        for (p in all.flatMap { it.picks }) { assertTrue(p.toString(), Regex("tt\\d{7,9}").matches(p.title.id) && p.title.yearNumber in 1920..2027 && p.title.ratingNumber != null && p.title.genres.isNotEmpty()); if (p.season != null) assertTrue(p.title.isSeries && p.episode != null && !p.episodeName.isNullOrBlank()) }
        val x = all.first(); assertTrue(x.picks.size > 150); assertTrue(x.picks.any { it.title.name == "Home Alone" }); assertTrue(x.picks.any { it.episodeName == "White Christmas" })
    }

    @Test fun eachComesAtItsTime() {
        fun on(d: String) = Seasons.current(all, LocalDate.parse(d)).map { it.name }
        assertEquals(listOf("Christmas"), on("2026-12-25")); assertEquals(listOf("New Year", "Christmas"), on("2026-12-30")); assertEquals(listOf("New Year"), on("2027-01-01")); assertEquals(emptyList<String>(), on("2027-01-20"))
        assertEquals(listOf("Valentine's"), on("2027-02-14")); assertEquals(LocalDate.of(2027, 3, 28), Seasons.easter(2027)); assertEquals(LocalDate.of(2026, 4, 5), Seasons.easter(2026)); assertEquals(listOf("Easter"), on("2027-03-26")); assertEquals(listOf("Summer"), on("2027-07-10")); assertEquals(listOf("Halloween"), on("2027-10-31"))
        val c = all.first(); assertEquals("Merry Christmas!", c.line(LocalDate.parse("2026-12-25"))); assertEquals("5 sleeps to go", c.line(LocalDate.parse("2026-12-20"))); assertEquals("It's Christmas Eve", c.line(LocalDate.parse("2026-12-24"))); assertEquals("Merry Christmas!", c.heading(LocalDate.parse("2026-12-25"))); assertEquals("Christmas · 5 sleeps to go", c.heading(LocalDate.parse("2026-12-20"))); assertEquals("Any time of year", c.line(LocalDate.parse("2026-07-01")))
        val d = LocalDate.parse("2026-12-25"); assertEquals(c.today(d), c.today(d)); assertTrue(c.today(d) != c.today(d.plusDays(1)))
    }

    /** 2.3 crashed here: with a watchlist, the big cards went from two (the season's) to six while the page was loading. */
    @Test fun opensWithAWatchlistWhileTheHomePageIsLoading() {
        System.setProperty("zapline.today", "2026-12-25")
        val t = all.first().picks.map { it.title }.distinctBy { it.id }
        val sc = ActivityScenario.launch(StreamActivity::class.java); waitFor("setup") { has("Look around first") }; compose.onNodeWithText("Look around first").performClick()
        lateinit var vm: StreamViewModel; sc.onActivity { vm = ViewModelProvider(it)[StreamViewModel::class.java] }; waitFor("Christmas") { vm.seasonsNow.value.isNotEmpty() }
        val list = Row("Your watchlist", t.take(2)); val popular = Row("Popular films", t.drop(40).take(20)); val new = Row("New films this year", t.drop(60).take(20)); val you = Row(FOR_YOU, t.drop(80).take(20))
        for (rows in listOf(listOf(list), listOf(list, popular), listOf(list, popular, new), listOf(list), listOf(list, you, popular, new), emptyList(), listOf(list, popular, new)))
            for (loading in listOf(true, false)) { vm.home.value = HomeState(emptyList(), rows, loading = loading); repeat(6) { ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS); Thread.sleep(15) }; compose.waitForIdle() }
        assertTrue(has("zapline")); sc.close()
    }

    private fun waitFor(what: String, timeout: Long = 25_000, cond: () -> Boolean) { val end = System.currentTimeMillis() + timeout
        while (true) { ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS); Thread.sleep(30); if (try { cond() } catch (_: Throwable) { false }) return; if (System.currentTimeMillis() > end) throw AssertionError("Timed out waiting for $what") } }
    private fun has(t: String) = compose.onAllNodesWithText(t, substring = true).fetchSemanticsNodes().isNotEmpty()
    private fun shot(sc: ActivityScenario<*>, name: String) { repeat(if (live) 60 else 4) { ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS); Thread.sleep(50) }; val dir = File("build/streamshots").apply { mkdirs() }
        sc.onActivity { a -> val v = a.window.decorView; val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888); v.draw(android.graphics.Canvas(b)); File(dir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } } }

    @Test fun christmasIsOnTheHomeScreenAndTheOthersUnderSearch() {
        System.setProperty("zapline.today", "2026-12-25")
        val sc = ActivityScenario.launch(StreamActivity::class.java); waitFor("setup") { has("Look around first") }; compose.onNodeWithText("Look around first").performClick()
        lateinit var vm: StreamViewModel; sc.onActivity { vm = ViewModelProvider(it)[StreamViewModel::class.java] }
        waitFor("Christmas") { vm.seasonsNow.value.isNotEmpty() }; if (live) waitFor("home") { vm.home.value.rows.isNotEmpty() }
        waitFor("the section") { compose.onNode(androidx.compose.ui.test.hasScrollToIndexAction() and androidx.compose.ui.test.hasAnyDescendant(androidx.compose.ui.test.hasText("zapline"))).performScrollToNode(androidx.compose.ui.test.hasText("See all")); has("Merry Christmas!") }
        shot(sc, "30-home-christmas"); compose.onNodeWithText("See all").performClick()
        waitFor("the page") { has("Pick one for me") && has("The ones everyone watches") }; shot(sc, "31-christmas")
        if (live) { waitFor("new films") { vm.fresh.value["christmas"].orEmpty().size >= 3 }; println("fresh: " + vm.fresh.value["christmas"]!!.map { it.name + " " + it.year }) }
        // An episode opens at that episode.
        val ep = vm.season.value!!.picks.first { it.season != null }; vm.openPick(ep); if (live) { waitFor("episode") { vm.title.value?.episode?.let { it.season == ep.season && it.episode == ep.episode } == true } }; vm.title.value = null
        vm.surprise(vm.season.value!!); assertNotNull(vm.title.value); vm.title.value = null; waitFor("back on the page") { has("Pick one for me") && compose.onAllNodesWithContentDescription("Back").fetchSemanticsNodes().size == 1 }
        compose.onNodeWithContentDescription("Back").performClick(); waitFor("home again") { vm.season.value == null && !has("Pick one for me") }
        compose.onNodeWithContentDescription("Search").performClick(); waitFor("tiles") { has("Seasons") && has("Halloween") }; shot(sc, "32-search-seasons")
        compose.onNodeWithContentDescription("Halloween films and series").performClick(); waitFor("Halloween") { has("Not too scary") || has("The classics") }; shot(sc, "33-halloween")
        vm.season.value = null; vm.settings.seasonal = false; vm.loadSeasons(); waitFor("switched off") { vm.seasonsNow.value.isEmpty() }; vm.settings.seasonal = true
        sc.close()
    }
}
