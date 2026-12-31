package com.zapline.iptv.stream

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class OfflineTest {
    @get:Rule val tmp = TemporaryFolder()
    private val server = MockWebServer(); private val film = ByteArray(5_000_000) { (it * 31 % 251).toByte() }
    @After fun stop() { runCatching { server.shutdown() } }
    private val http = OkHttpClient(); private val ranges = ArrayList<String?>()

    /** Serves [film] by ranges, dropping the connection after [cut] bytes the first time. */
    private fun serve(cut: Int? = null, ranged: Boolean = true) { var first = true
        server.dispatcher = object : Dispatcher() { override fun dispatch(r: RecordedRequest): MockResponse { val rg = r.getHeader("Range"); synchronized(ranges) { ranges += rg }
            val at = if (ranged) rg?.removePrefix("bytes=")?.removeSuffix("-")?.toInt() ?: 0 else 0; val m = MockResponse().setHeader("Content-Type", "video/x-matroska").setBody(Buffer().write(film, at, film.size - at))
            if (at > 0) m.setResponseCode(206).setHeader("Content-Range", "bytes $at-${film.size - 1}/${film.size}")
            if (cut != null && first) { first = false; m.setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY) }
            return m } }; server.start() }

    @Test fun carriesOnWhereItStopped() = runBlocking {
        serve(cut = 1); val part = File(tmp.root, "a.part.mkv"); val f = Fetcher(http); val url = server.url("/f").toString()
        val e = runCatching { f.fetch(url, emptyMap(), part, 0, { false }) { _, _ -> } }.exceptionOrNull(); assertTrue("$e", e is java.io.IOException); val had = part.length(); assertTrue("$had", had in 1 until film.size.toLong())
        assertEquals(film.size.toLong(), f.fetch(url, emptyMap(), part, film.size.toLong(), { false }) { _, _ -> }); assertEquals(listOf(null, "bytes=$had-"), ranges); assertArrayEquals(film, part.readBytes())
        // Already all there: nothing is asked for.
        assertEquals(film.size.toLong(), f.fetch(url, emptyMap(), part, film.size.toLong(), { false }) { _, _ -> }); assertEquals(2, ranges.size)
    }

    @Test fun startsAgainWhenTheServerCannotCarryOn() = runBlocking {
        serve(ranged = false); val part = File(tmp.root, "a.part.mkv").apply { writeBytes(ByteArray(1000) { 9 }) }
        assertEquals(film.size.toLong(), Fetcher(http).fetch(server.url("/f").toString(), emptyMap(), part, film.size.toLong(), { false }) { _, _ -> }); assertArrayEquals(film, part.readBytes())
    }

    @Test fun stopsWhenAskedAndNoticesWhatIsNotTheFilm() = runBlocking {
        serve(); val part = File(tmp.root, "a.part.mkv"); val f = Fetcher(http); val url = server.url("/f").toString()
        assertNull(f.fetch(url, emptyMap(), part, 0, { true }) { _, _ -> }); assertTrue(part.length() in 1 until film.size.toLong())
        assertTrue(runCatching { f.fetch(url, emptyMap(), part, 6_000_000, { false }) { _, _ -> } }.exceptionOrNull() is Fetcher.Changed)
        server.dispatcher = object : Dispatcher() { override fun dispatch(r: RecordedRequest) = if (r.path == "/page") MockResponse().setHeader("Content-Type", "text/html").setBody("hi") else MockResponse().setResponseCode(403) }
        for (p in listOf("/page", "/old")) assertTrue(p, runCatching { f.fetch(server.url(p).toString(), emptyMap(), File(tmp.root, "b"), 0, { false }) { _, _ -> } }.exceptionOrNull() is Fetcher.Gone)
    }

    @Test fun errorClipsAreToldFromFilms() {
        for ((d, run) in listOf(5_000L to 55, 5_000L to null, 30_000L to 120, 90_000L to 22, 4 * 60_000L to 55, 5_000L to 3)) assertTrue("$d of $run", Clip.isOne(d, run))
        assertTrue("a big file with a minute in it", Clip.isOne(60_000, null, bytes = 2L shl 30))
        for ((d, run) in listOf(55 * 60_000L to 55, 11 * 60_000L to 11, 3 * 60_000L to 3, 20 * 60_000L to 55, 9 * 60_000L to 55, 100 * 60_000L to 130, 8 * 60_000L to null, 0L to 55, 60_000L to null)) assertFalse("$d of $run", Clip.isOne(d, run))
        assertFalse("specials can be short", Clip.isOne(4 * 60_000L, 55, special = true)); assertTrue(Clip.isOne(5_000, 55, special = true))
        assertTrue(Clip.isOneBySize(1_200_000, 55)); assertTrue(Clip.isOneBySize(20_000_000, 55)); assertFalse(Clip.isOneBySize(180_000_000, 55)); assertFalse(Clip.isOneBySize(0, 55)); assertFalse(Clip.isOneBySize(9_000_000, null))
        assertEquals("That source sent a 5-second clip instead of the real thing.", Clip.say(5_120))
    }

    @Test fun aClipRecordedAsWatchedByAnOlderVersionIsForgotten() {
        val kv = MemStore(); val t = Title("tt1", "series", "Show"); Library(kv).apply { record(t, 1, 1, "a", 3_300_000, 3_400_000); record(t, 1, 2, "b", 5_000, 5_000) }
        val l = Library(kv); assertTrue(l.progress("tt1", 1, 1)!!.finished); assertNull(l.progress("tt1", 1, 2))
    }

    private fun kept(id: String, s: Int?, e: Int?, name: String = "Show") = Kept(Library.key(id, s, e), Title(id, if (s == null) "movie" else "series", name, year = "2020", description = "About it"), s, e, e?.let { "Ep $it" }, "1080p", "$name.1080p", "/x/$id-$s-$e.mkv", 100, true, 5, "own:1", "http://a", mapOf("A" to "b"), 55)

    @Test fun downloadsAreKeptAndReadBackAndOldOnesToo() {
        val k = kept("tt1", 1, 2).copy(failed = "no", paused = true); assertEquals(listOf(k), Kept.list(org.json.JSONArray(listOf(k.json())).toString())); assertEquals("/x/tt1-1-2.part.mkv", k.part.path)
        val old = Kept.list("""[{"key":"tt9:1:2","t":{"id":"tt9","type":"series","name":"Show"},"s":1,"e":2,"label":"1080p","id":5,"file":"/m/Show S01E02.mkv"}]""").single()
        assertEquals(5L, old.dm); assertEquals("Show S01E02.mkv", old.release); assertFalse(old.done); assertFalse(old.waiting)
    }

    @Test fun whatToCarryOnWithFromThePhoneAlone() {
        val all = listOf(kept("tt1", 1, 1), kept("tt1", 1, 2), kept("tt1", 1, 4), kept("tt2", null, null, "Film"), kept("tt3", null, null, "Other"))
        val lib = Library(MemStore()); fun at(k: Kept, min: Int, of: Int, t: Long) = lib.record(k.title, k.season, k.episode, null, min * 60_000L, of * 60_000L, t)
        fun now() = Kept.carryOn(all) { lib.progress(it.title.id, it.season, it.episode) }.map { it.key }
        assertEquals(emptyList<String>(), now()); at(all[0], 20, 50, 1); assertEquals(listOf("tt1:1:1"), now())
        at(all[3], 30, 100, 2); assertEquals(listOf("tt2", "tt1:1:1"), now()); at(all[0], 50, 50, 3); assertEquals("finished: the next one", listOf("tt1:1:2", "tt2"), now())
        at(all[1], 50, 50, 4); assertEquals("episode 3 isn't here, 4 is", listOf("tt1:1:4", "tt2"), now()); at(all[2], 50, 50, 5); assertEquals(listOf("tt2"), now())
        assertEquals(listOf("tt1:1:2", "tt1:1:4"), Kept.after(all[0], all).map { it.key }); assertTrue(Kept.after(all[3], all).isEmpty())
        val d = Kept.detail("tt1", all, null)!!; assertEquals(listOf(1, 2, 4), d.episodes.map { it.episode }); assertEquals("Ep 4", d.episodes.last().name); assertEquals(55, d.runtimeMin)
    }

    @Test fun detailsOpenWithoutAConnection() = runBlocking {
        server.dispatcher = object : Dispatcher() { override fun dispatch(r: RecordedRequest) = MockResponse().setBody("""{"meta":{"id":"tt1","imdb_id":"tt1","type":"series","name":"Show","runtime":"55 min","videos":[{"season":1,"episode":1,"name":"Pilot"}]}}""") }; server.start()
        val base = server.url("/").toString().removeSuffix("/"); var off = false; assertEquals("Pilot", Cinemeta(http, base, tmp.root).detail("series", "tt1").episodes.single().name)
        val again = Cinemeta(http, base, tmp.root, { off }); off = true; assertEquals("Pilot", again.detail("series", "tt1").episodes.single().name); assertEquals("nothing was asked", 1, server.requestCount)
        assertTrue(runCatching { again.detail("series", "tt2") }.exceptionOrNull()!!.message!!.startsWith("You're offline")); off = false; server.shutdown()
        assertEquals("a dead connection", "Pilot", Cinemeta(http, base, tmp.root).detail("series", "tt1").episodes.single().name)
    }

    @Test fun subtitlesSkipsAndPicturesAreSavedWithIt() {
        val x = KeptExtras(tmp.root); assertTrue(x.subtitles("tt1:1:2").isEmpty()); assertNull(x.skips("tt1:1:2"))
        x.saveSubtitles("tt1:1:2", listOf(Subtitle("http://s", "eng", "English", "Show.1080p") to SubtitleText(listOf(Cue(1000, 2000, "Hello")))))
        val s = x.subtitles("tt1:1:2").single(); assertEquals("English", s.label); assertEquals("Hello", KeptExtras.text(s).cues.single().text)
        val seg = Segments(intro = listOf(1000L..60_000L), credits = listOf(3_000_000L..-1L)); x.saveSkips("tt1:1:2", seg); assertEquals(seg, x.skips("tt1:1:2"))
        server.dispatcher = object : Dispatcher() { override fun dispatch(r: RecordedRequest) = MockResponse().setBody("pic") }; server.start(); val a = server.url("/a").toString(); val b = server.url("/b").toString()
        x.savePicture(http, a); x.savePicture(http, b); x.uses("tt1:1:2", listOf(a, b)); x.uses("tt1:1:3", listOf(b)); assertEquals("pic", KeptExtras(tmp.root).picture(a)!!.readText()); x.setComplete("tt1:1:2"); assertTrue(x.complete("tt1:1:2"))
        x.remove("tt1:1:2"); assertNull(x.picture(a)); assertEquals("pic", x.picture(b)!!.readText()); assertTrue(x.subtitles("tt1:1:2").isEmpty()); assertFalse(x.complete("tt1:1:2"))
    }
}
