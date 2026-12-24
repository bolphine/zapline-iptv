package com.zapline.iptv.cast

import com.zapline.iptv.stream.Picker
import com.zapline.iptv.stream.Source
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
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.concurrent.CopyOnWriteArrayList

class DlnaTest {
    private val shut = ArrayList<() -> Unit>()
    @After fun after() = shut.forEach { runCatching(it) }

    private val bytes = ByteArray(1_000_000) { (it * 31 + it / 251).toByte() }.also { byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte()).copyInto(it) }

    /** Serves [bytes]; hangs up after 200 KB each time, and refuses "/old" after its first two requests. */
    private fun internet(log: MutableList<String>): MockWebServer = MockWebServer().also { s ->
        shut += { s.shutdown() }
        s.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val rg = request.getHeader("Range")!!.substringAfter("bytes="); log += request.path + " " + rg
                if (request.path == "/old" && log.count { it.startsWith("/old") } > 2) return MockResponse().setResponseCode(403)
                val a = rg.substringBefore('-').toInt(); val z = rg.substringAfter('-').toIntOrNull() ?: (bytes.size - 1); val n = z - a + 1
                val r = MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes $a-$z/${bytes.size}")
                return if (n <= 200_000) r.setBody(Buffer().write(bytes, a, n))
                else r.setBody(Buffer().write(bytes, a, 200_000)).setHeader("Content-Length", n).setSocketPolicy(SocketPolicy.DISCONNECT_AT_END)
            }
        }
        s.start()
    }

    private class Answer(val code: Int, val head: Map<String, String>, val body: ByteArray)
    private fun FileRelay.get(range: String?, headOnly: Boolean = false): Answer { val o = ByteArrayOutputStream(); var c = 0; var h = emptyMap<String, String>(); answer(range, headOnly, o) { x, y -> c = x; h = y }; return Answer(c, h, o.toByteArray()) }

    @Test fun filmArrivesWholeThoughTheServerHangsUpAndTheLinkRunsOut() {
        val log = CopyOnWriteArrayList<String>(); val s = internet(log); var renewed = 0
        val r = FileRelay(s.url("/old").toString(), http = OkHttpClient(), renew = { renewed++; s.url("/new").toString() to emptyMap() }).look()
        assertEquals("video/x-matroska", r.type); assertEquals("mkv", r.ending); assertEquals(1_000_000L, r.size)
        val all = r.get("bytes=0-")
        assertEquals(206, all.code); assertEquals("bytes 0-999999/1000000", all.head["Content-Range"]); assertEquals("1000000", all.head["Content-Length"])
        assertArrayEquals(bytes, all.body); assertEquals(1, renewed)
        assertArrayEquals(bytes.copyOfRange(700_000, 1_000_000), r.get("bytes=700000-").body)
        assertArrayEquals(bytes.copyOfRange(5, 11), r.get("bytes=5-10").body)
        assertArrayEquals(bytes.copyOfRange(999_900, 1_000_000), r.get("bytes=-100").body)
        assertEquals(200, r.get(null).code); assertEquals(416, r.get("bytes=1000000-").code)
        val h = r.get("bytes=0-", headOnly = true); assertEquals(0, h.body.size); assertEquals("1000000", h.head["Content-Length"])
    }

    @Test fun downloadedFilmsPlayToo() {
        val f = java.io.File.createTempFile("a film", ".mkv").apply { writeBytes(bytes); deleteOnExit() }
        val r = FileRelay(f.toURI().toString().replace("file:/", "file:///"), http = OkHttpClient()).look()
        assertEquals(1_000_000L, r.size); assertArrayEquals(bytes.copyOfRange(10, 500_001), r.get("bytes=10-500000").body)
    }

    private fun TvSession.wait(what: String, ms: Long = 12_000, f: (TvSession.Status) -> Boolean) { val end = System.currentTimeMillis() + ms; while (!f(status.value)) { if (System.currentTimeMillis() > end) throw AssertionError("$what: ${status.value}"); Thread.sleep(10) } }
    private fun tv(length: Long = 100_000, cant: (String) -> Boolean = { false }): Pair<FakeTv, TvSession> { val t = FakeTv(length, cant = cant).start(); shut += { t.close() }; val s = TvSession(Dlna.describe(t.url)!!); shut += { s.close() }; return t to s }
    private fun film(): Dlna.Film { val s = internet(CopyOnWriteArrayList()); return Dlna.Film(s.url("/f.mkv").toString(), "Tom & Jerry <1>", "video/x-matroska", 1_000_000) }

    @Test fun opensAtThePlaceAndObeysTheRemote() {
        val (t, s) = tv(); assertEquals("LG webOS TV", s.tv.name); assertTrue(s.tv.isLg)
        s.open(film(), 30_000); s.wait("resumed") { it.state == TvSession.State.PLAYING && it.positionMs >= 30_000 && it.durationMs == 100_000L }
        assertTrue(t.positionMs >= 30_000); assertTrue("Tom &amp;amp; Jerry" !in t.about && "Tom &amp; Jerry" in t.about)
        repeat(3) { s.seekBy(10_000) }; s.wait("jumped") { it.positionMs >= 60_000 }; Thread.sleep(700)
        assertEquals("three taps are one jump", 2, t.asked.count { it.startsWith("Seek") }); assertTrue(t.positionMs in 60_000..66_000)
        s.toggle(); s.wait("paused") { it.state == TvSession.State.PAUSED && t.doing == "PAUSED_PLAYBACK" }
        s.toggle(); s.wait("playing") { it.state == TvSession.State.PLAYING && t.doing == "PLAYING" }
        s.louder(3); Thread.sleep(300); assertEquals(13, t.volume)
        t.remoteStop(); s.wait("stopped at the TV") { it.state == TvSession.State.STOPPED }; val at = s.status.value.positionMs; assertTrue(at >= 60_000)
        s.toggle(); s.wait("carried on") { it.state == TvSession.State.PLAYING && it.positionMs >= at && t.positionMs >= at - 1_000 }
        s.seekTo(93_000); s.wait("ended", 20_000) { it.state == TvSession.State.FINISHED }; assertEquals(100_000L, s.status.value.positionMs)
        s.open(film()); s.wait("another") { it.state == TvSession.State.PLAYING }; s.close(); Thread.sleep(400); assertEquals("STOPPED", t.doing)
    }

    @Test fun saysSoWhenTheTvCantPlayIt() {
        val (_, s) = tv { true }; s.open(film()); s.wait("trouble", 20_000) { it.state == TvSession.State.ERROR && it.wrongFile }
        val (t, l) = tv(); l.open(film()); l.wait("on") { it.state == TvSession.State.PLAYING }; t.close(); l.wait("lost", 40_000) { it.state == TvSession.State.LOST && !it.wrongFile }
    }

    @Test fun englishFirstThenWhatTheTvKnows() {
        fun s(t: String, cached: Boolean = true, spoken: Set<String> = emptySet()) = Source(t, hash = t, cached = cached, seeders = 50, kind = Source.Kind.TORRENT, spoken = spoken)
        val ita = s("Film.2024.iTA.2160p.WEB-DL.DDP5.1.H265-A"); val dub = s("Film.2024.2160p.WEB-DL.DDP5.1.H265-B", spoken = setOf("hi")); val eng = s("Film.2024.1080p.BluRay.TrueHD.7.1.x264-C"); val slow = s("Film.2024.1080p.WEB-DL.AAC-D", cached = false)
        val multi = s("Film.2024.MULTi.1080p.WEB-DL.AAC-E"); val rules = com.zapline.iptv.stream.PickRules()
        assertEquals(eng, Picker.forTv(listOf(ita, dub, eng))); assertEquals(ita, Picker.forTv(listOf(ita, dub)))
        assertEquals(listOf(eng, slow, ita, dub).map { it.key }.toSet(), Picker.usable(listOf(ita, dub, eng, slow), rules).map { it.key }.toSet())
        assertEquals(listOf(eng, slow), Picker.usable(listOf(ita, dub, eng, slow), rules).take(2)); assertEquals(multi, Picker.usable(listOf(ita, slow, multi), rules).first())
        assertEquals(slow, Picker.plainerForTv(listOf(ita, eng, slow), setOf(eng.key))); assertTrue(dub.label(), "Hindi" in dub.label()); assertTrue("Several languages" in multi.label()); assertTrue("anguage" !in eng.label())
        val say = com.zapline.iptv.stream.StremioAddon.Companion::spokenIn
        assertEquals(setOf("en", "hi"), say("📂 Film.2024.1080p\n💾 6 GB 👤 4\n🌐 English + Hindi\n🔗 Site")); assertEquals(setOf("it"), say("Film 2024\n👤 4 💾 2 GB\n🇮🇹"))
        assertEquals(null, s("Film.1080p", spoken = say("Film\nMulti Audio / 🇮🇹 / 🇪🇸")).speaks("en")); assertEquals(true, s("Film.1080p", spoken = say("🇬🇧/🇫🇷")).speaks("en")); assertEquals(emptySet<String>(), say("Film.2024.1080p\nMulti Subs 🇮🇹"))
    }

    @Test fun picksAVersionTheTvKnows() {
        fun s(t: String) = Source(t, hash = t, cached = true, kind = Source.Kind.TORRENT)
        val dv = s("Film.2024.2160p.WEB-DL.DV.HEVC.DDP5.1-A"); val hd = s("Film.2024.2160p.BluRay.REMUX.HEVC.TrueHD.7.1-B"); val dts = s("Film.2024.2160p.BluRay.HDR.DTS-HD.MA.5.1.x265-C")
        val good = s("Film.2024.2160p.WEB-DL.HDR.DDP5.1.H265-D"); val plain = s("Film.2024.1080p.WEB-DL.DDP5.1.H264-E"); val all = listOf(hd, dv, dts, good, plain)
        assertEquals(good, Picker.forTv(all)); assertEquals(plain, Picker.plainerForTv(all, setOf(good.key))); assertEquals(hd, Picker.forTv(listOf(hd)))
    }
}
