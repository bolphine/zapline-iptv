package com.zapline.iptv.stream

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Playing what the user put in their own TorBox account. */
class ShelfTest {
    private val server = MockWebServer(); private val asked = ArrayList<String>()
    private val torrents = JSONArray(); private val usenet = JSONArray()
    @After fun stop() { runCatching { server.shutdown() } }

    private fun item(id: Int, name: String, files: List<Pair<String, Double>>, ready: Boolean = true, progress: Double = 1.0, hash: String = "%040x".format(id)) = JSONObject().put("id", id).put("name", name).put("hash", hash)
        .put("size", (files.sumOf { it.second } * (1L shl 30)).toLong()).put("download_present", ready).put("download_finished", ready).put("progress", progress).put("download_state", if (ready) "cached" else "downloading").put("created_at", "2026-12-%02dT10:00:00Z".format(id % 28 + 1))
        .put("files", JSONArray(files.mapIndexed { i, (n, gb) -> JSONObject().put("id", i).put("name", "$name/$n").put("short_name", n.substringAfterLast('/')).put("size", (gb * (1L shl 30)).toLong()) }))
    private fun ok(d: Any) = MockResponse().setBody(JSONObject().put("success", true).put("data", d).toString())

    private fun start(addon: (String) -> MockResponse = { ok(JSONObject()) }): Triple<TorBox, Shelf, String> {
        server.dispatcher = object : Dispatcher() { override fun dispatch(r: RecordedRequest): MockResponse { val p = r.path!!; synchronized(asked) { asked += p }
            return when {
                "/torrents/mylist?limit" in p -> ok(torrents); "/usenet/mylist?limit" in p -> ok(usenet); "/webdl/mylist?limit" in p -> ok(JSONArray())
                "/torrents/mylist?id=" in p -> ok((0 until torrents.length()).map { torrents.getJSONObject(it) }.first { it.getInt("id") == Regex("id=(\\d+)").find(p)!!.groupValues[1].toInt() })
                "/requestdl" in p -> ok("https://cdn.example/" + Regex("(?:torrent|usenet)_id=(\\d+)&file_id=(\\d+)").find(p)!!.let { it.groupValues[1] + "/" + it.groupValues[2] })
                "/createtorrent" in p -> { torrents.put(item(77, "Some.Thing.S01-S02.2160p", emptyList(), ready = false, progress = 0.34, hash = "a".repeat(40))); ok(JSONObject().put("torrent_id", 77)) }
                else -> addon(p)
            } } }
        server.start(); val base = server.url("/").toString().removeSuffix("/")
        val tb = TorBox({ "k" }, api = "$base/v1/api"); return Triple(tb, Shelf(tb, MemStore()) { true }, base)
    }
    private fun show(name: String = "The Sample Show", year: String = "1999–2007", id: String = "tt1") = TitleDetail(Title(id, "series", name, year = year), 55, emptyList(), emptyList(), (1..6).flatMap { s -> (1..13).map { Episode(s, it, "x", null, null, 0) } }, null, null, null)
    private fun film(name: String, year: String, id: String = "tt2") = Target(TitleDetail(Title(id, "movie", name, year = year), 120, emptyList(), emptyList(), emptyList(), null, null, null), null)
    private fun ep(d: TitleDetail, s: Int, e: Int) = Target(d, d.episodes.first { it.season == s && it.episode == e })
    private fun box(name: (Int, Int) -> String) = (1..6).flatMap { s -> (1..13).map { name(s, it) to 3.6 } }

    @Test fun aBoxSetPlaysAsEveryEpisode() = runBlocking {
        torrents.put(item(5, "The.Sample.Show.1999.S01-S06.2160p.WEB-DL.DDP5.1.H.265-ME", box { s, e -> "Season $s/%02d - Name.mkv".format(e) }))
        val (tb, shelf, _) = start(); val e = StreamEngine(tb, { emptyList() }, { PickRules() }, null, shelf = shelf); val d = show()
        for ((s, n) in listOf(1 to 1, 3 to 4, 6 to 13)) {
            val l = e.sources(ep(d, s, n)); val best = l.best!!
            assertTrue(best.owned && best.instant); assertEquals(2160, best.release.height); assertEquals("In your TorBox", best.availability()); assertTrue(best.label(), "3.6 GB" in best.label() && "set" !in best.label())
            assertEquals("https://cdn.example/5/${(s - 1) * 13 + n - 1}", e.link(best, ep(d, s, n)).url)
        }
        assertTrue(asked.filter { "limit" in it }.all { "bypass_cache=true" in it })
    }

    @Test fun matchesTheRightTitle() {
        fun s(n: String, y: String? = null) = Title("tt1", "series", n, year = y)
        fun m(n: String, y: String? = null) = Title("tt1", "movie", n, year = y)
        val yes = listOf("The.Sample.Show.S01-S06.2160p" to s("The Sample Show"), "Sample Show (1999) Season 1-6" to s("The Sample Show", "1999–2007"), "[Grp] Sample Show - 04 [1080p]" to s("Sample Show"), "www.site.org - Sample.Show.S02" to s("Sample Show"),
            "The.Office.US.S03.1080p" to s("The Office", "2005–2013"), "Pokemon S01" to s("Pokémon"), "Graces.Anatomy.S01" to s("Grace's Anatomy"), "Law.and.Order.S01" to s("Law & Order"), "Film.2024.2160p.BluRay" to m("Film", "2024"), "Blade.Runner.2049.2017.2160p" to m("Blade Runner 2049", "2017"),
            "1917.2019.1080p" to m("1917", "2019"), "Se7en 1995" to m("Se7en", "1995"), "Film.2160p.WEB-DL" to m("Film", "2024"), "Sample Show Complete Series 4K" to s("Sample Show"), "Sample.Show.2003.S05.1080p" to s("Sample Show", "1999–2007"))
        for ((r, t) in yes) assertTrue("$r = ${t.name}", Shelf.matches(r, t))
        val no = listOf("Film.2.2026.2160p" to m("Film", "2024"), "Film.2010.1080p" to m("Film", "2024"), "Film.Part.Two.2024" to m("Film", "2021"), "The.Sample.Show.Of.Horrors.S01" to s("The Sample Show"), "Blade.Runner.1982.2160p" to m("Blade Runner 2049", "2017"),
            "Better.Sample.Show.S01" to s("Sample Show"), "Film" to s("Film Club"))
        for ((r, t) in no) assertFalse("$r is not ${t.name}", Shelf.matches(r, t))
        assertEquals("the sample show", Shelf.nameOf("The.Sample.Show.1999.S01-S06.2160p.WEB-DL")); assertEquals("blade runner", Shelf.nameOf("Blade.Runner.2049.2017.2160p").take(12)); assertEquals("1917", Shelf.nameOf("1917.2019.1080p"))
    }

    @Test fun aLinkedDownloadPlaysFirstAndAFilePickedByHandPlacesTheRest() = runBlocking {
        // Nothing in these names says which show or episode it is.
        torrents.put(item(9, "disc rips", listOf("b/title one.mkv" to 20.0, "b/title three.mkv" to 21.0, "b/title two a.mkv" to 19.0, "b/zz last.mkv" to 18.0)))
        val (tb, shelf, base) = start { ok(JSONObject()).setBody("""{"streams":[{"name":"[TB+] A 4k","title":"Sample.Show.S02E03.2160p.WEB-DL.DDP5.1\n💾 6 GB","url":"$BASE/x"}]}""") }
        val d = show(); val t = ep(d, 2, 3); val e = StreamEngine(tb, { listOf(StremioAddon("$base/manifest.json")) }, { PickRules(maxMbps = 10) }, null, shelf = shelf)
        assertEquals(1, e.sources(t).usable.size); val i = shelf.items().single(); assertNull(e.sources(t).usable.firstOrNull { it.own != null })
        shelf.link("tt1", i); assertNull("not sure which file: doesn't guess", shelf.fileFor(i, shelf.links("tt1").single(), t))
        shelf.pin("tt1", i, 2, 3, i.files.first { "one" in it.name }.id); e.forgetAll()
        val l = e.sources(t).usable; assertEquals(2, l.size); assertTrue(l[0].own!!.linked); assertEquals("https://cdn.example/9/0", e.link(l[0], t).url); assertEquals("Added by you", l[0].origin)
        assertEquals("disc rips/b/title three.mkv", shelf.fileFor(i, shelf.links("tt1").single(), ep(d, 2, 4))!!.name); assertNull(shelf.fileFor(i, shelf.links("tt1").single(), ep(d, 3, 4)))
        // Same thing added again under another number: still linked.
        assertTrue(shelf.links("tt1").single().isFor(i.copy(id = 1234)))
        shelf.unlink("tt1", shelf.links("tt1").single()); e.forgetAll(); assertEquals(1, e.sources(t).usable.size)
    }

    @Test fun films() = runBlocking {
        torrents.put(item(1, "Film.2024.2160p.WEB-DL", listOf("Film.2024.2160p.mkv" to 15.0, "Sample/sample.mkv" to 0.1)))
        torrents.put(item(2, "Film Trilogy 1080p", listOf("Film.2024.1080p.mkv" to 8.0, "Film.2.2026.1080p.mkv" to 12.0, "Film.3.2028.1080p.mkv" to 9.0)))
        usenet.put(item(3, "Film.2024.720p.HDTV", listOf("abc123.mkv" to 2.0)))
        val (tb, shelf, _) = start(); val t = film("Film", "2024"); val l = shelf.sources(t)
        assertEquals(setOf("own:torrents:1:0", "own:torrents:2:0", "own:usenet:3:0"), l.map { it.key }.toSet())
        assertEquals("https://cdn.example/1/0", StreamEngine(tb, { emptyList() }, { PickRules() }, null, shelf = shelf).let { it.link(it.sources(t).best!!, t).url }); assertEquals(1, shelf.sources(film("Film 2", "2026")).size)
        assertTrue(shelf.sources(film("Something Else", "2024")).isEmpty())
    }

    @Test fun aMagnetLinkIsAddedAndShowsHowFarItIs() = runBlocking {
        val (tb, shelf, _) = start(); val d = show("Unrelated Name"); val t = ep(d, 1, 2)
        assertEquals("That isn't a magnet link. It should start with magnet:?", runCatching { shelf.add("tt1", "https://example.org") }.exceptionOrNull()?.message)
        val l = shelf.add("tt1", "here: magnet:?xt=urn:btih:${"A".repeat(40)}&dn=Some.Thing.S01-S02.2160p&tr=udp%3A%2F%2Fx"); assertEquals("Some.Thing.S01-S02.2160p", l.name); assertEquals(l, shelf.links("tt1").single())
        val s = shelf.sources(t).single(); assertFalse(s.instant); assertEquals("Downloading on TorBox · 34%", s.availability()); assertEquals(listOf(s), Picker.usable(listOf(s), PickRules(), 1, 2, 55))
        // While it downloads, something that starts at once comes first.
        val hd = Source("Unrelated.Name.S01E02.1080p.WEB-DL", kind = Source.Kind.DIRECT, url = "http://x", cached = true); assertEquals(hd, Picker.usable(listOf(s, hd), PickRules(), 1, 2, 55).first())
    }

    @Test fun aFileThatIsNoKnownTitleStillPlays() = runBlocking {
        torrents.put(item(4, "holiday video", listOf("beach.day.mp4" to 1.0, "party.mp4" to 2.0)))
        val (tb, shelf, _) = start(); val i = shelf.items().single(); val title = Shelf.looseTitle(i, i.files[1]); assertEquals("party", title.name)
        val t = Target(TitleDetail(title, null, emptyList(), emptyList(), emptyList(), null, null, null), null); val e = StreamEngine(tb, { error("no addon is asked about it") }, { PickRules() }, null, shelf = shelf)
        assertEquals("https://cdn.example/4/1", e.link(e.sources(t).best!!, t).url)
    }

    @Test fun zippedDownloadsAreKnown() = runBlocking { torrents.put(item(6, "Show", listOf("Show.zip" to 300.0))); assertTrue(start().second.items().single().zipped) }

    @Test fun withoutAKeyNothingIsAsked() = runBlocking {
        val (tb, _, _) = start(); val shelf = Shelf(tb, MemStore()) { false }; assertTrue(shelf.sources(film("Film", "2024")).isEmpty()); assertTrue(asked.isEmpty())
        val e = StreamEngine(tb, { emptyList() }, { PickRules() }, null, hasKey = { false }, shelf = shelf); assertTrue(runCatching { e.sources(film("Film", "2024")) }.exceptionOrNull() is NoSourcesConfigured)
    }
    @Test fun aFullAccountIsStillQuick() = runBlocking {
        for (n in 1..500) torrents.put(item(1000 + n, "Another.Programme.$n.S01-S06.1080p.WEB-DL", box { s, e -> "Season $s/Another.Programme.$n.S%02dE%02d.1080p.WEB-DL.DDP5.1.H.264.mkv".format(s, e) }))
        torrents.put(item(5, "The.Sample.Show.S01-S06.2160p", box { s, e -> "Season $s/%02d - Name.mkv".format(e) }))
        val (_, shelf, _) = start(); val d = show(); shelf.items(); shelf.sources(ep(d, 1, 1))
        val from = System.nanoTime(); repeat(5) { assertEquals(1, shelf.sources(ep(d, 3, 4 + it)).size) }; val ms = (System.nanoTime() - from) / 5_000_000; println("matching: $ms ms"); assertTrue("$ms ms", ms < 60)
    }
    private companion object { const val BASE = "http://127.0.0.1" }
}
