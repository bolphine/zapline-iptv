package com.zapline.iptv.stream

import com.zapline.iptv.media.*
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.*
import org.junit.Assert.*
import org.junit.Test

class PlaybackLogicTest {
    private fun media(n: String) = MemoryByteSource(javaClass.getResourceAsStream("/media/$n")!!.readBytes())

    @Test fun chaptersFromEveryContainer() {
        for (f in listOf("book.m4b", "book-fast.m4a", "book.mp3", "film.mkv")) {
            val i = MediaProbe.probe(media(f))
            assertEquals(f, listOf("Opening", "Part One – Café", "End Credits"), i.chapters.map { it.title })
            assertEquals(f, listOf(0L, 4000L, 12000L), i.chapters.map { it.startMs })
            assertEquals(f, 12000L, i.chapters[1].endMs)
            assertTrue("$f length ${i.durationMs}", i.durationMs in 19_500..20_700)
        }
        val b = MediaProbe.probe(media("book.m4b"))
        assertEquals("The Test Book", b.title); assertEquals("Jane Author", b.artist); assertEquals("Nick Narrator", b.narrator)
        assertTrue(MediaProbe.probe(media("a.flac")).durationMs in 19_900..20_100)
        assertEquals(MediaInfo(), MediaProbe.probe(MemoryByteSource(ByteArray(500) { 7 })))
    }

    /** Over the network only the header parts are asked for. */
    @Test fun chaptersOverHttpWithRanges() {
        val data = javaClass.getResourceAsStream("/media/book.m4b")!!.readBytes()
        val s = MockWebServer()
        s.dispatcher = object : Dispatcher() {
            override fun dispatch(r: RecordedRequest): MockResponse {
                val (a, b) = Regex("bytes=(\\d+)-(\\d+)").find(r.getHeader("Range")!!)!!.destructured
                val end = minOf(b.toInt(), data.size - 1)
                return MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes $a-$end/${data.size}").setBody(okio.Buffer().write(data, a.toInt(), end - a.toInt() + 1))
            }
        }
        s.start()
        val i = MediaProbe.probe(HttpByteSource(OkHttpClient(), s.url("/x").toString()))
        assertEquals(3, i.chapters.size)
        s.shutdown()
    }

    @Test fun introAndCreditsFromChapterNames() {
        val min = 60_000L
        val s = Segments.fromChapters(listOf(Chapter("Previously on", 0, min), Chapter("Opening", min, 2 * min + 30_000), Chapter("Part A", 2 * min + 30_000, 12 * min), Chapter("The Opening of the Gates", 12 * min, 21 * min), Chapter("End Credits", 21 * min, 23 * min)), 23 * min)
        assertEquals(listOf(min..(2 * min + 30_000)), s.intro)
        assertEquals(listOf(0L..min), s.recap)
        assertEquals(21 * min, s.creditsStart())
        assertTrue(Segments.fromChapters(listOf(Chapter("Chapter 1", 0, min), Chapter("Chapter 2", min, 5 * min)), 5 * min).isEmpty)
    }

    @Test fun subtitlesParseShiftAndOverlap() {
        val t = SubtitleText.parse("\uFEFF1\r\n00:00:01,000 --> 00:00:03,500\r\n<i>Hello</i> there\r\n\r\n2\r\n00:00:03,000 --> 00:00:05,000\r\n- [door slams]\r\n- Who's that?\r\n3\r\n00:01:00,5 --> 00:01:02,000\r\n[music]\r\n")
        assertEquals(3, t.cues.size)
        assertEquals("Hello there", t.at(1500).single().text); assertTrue(t.at(1500).single().italic)
        assertEquals(2, t.at(3200).size)
        assertTrue(t.at(5500).isEmpty()); assertTrue(t.at(0).isEmpty())
        assertEquals(60_500, t.cues[2].startMs)
        val c = t.withoutSoundDescriptions()
        assertEquals(2, c.cues.size); assertEquals("- Who's that?", c.cues[1].text)
        assertEquals("Hi", SubtitleText.parse("WEBVTT\n\n00:01.000 --> 00:02.000 align:middle\nHi\n").cues.single().text)
    }

    @Test fun subtitlesForTheSameReleaseComeFirst() {
        val r = Release.parse("Breaking.Bad.S01E01.1080p.BluRay.DTS-HD.MA.5.1.x264-DON")
        val name = "Breaking.Bad.S01E01.1080p.BluRay.DTS-HD.MA.5.1.x264-DON"
        val same = Subtitles.match(r, name, "Breaking.Bad.S01E01.1080p.BluRay.x264-DON.srt")
        val disc = Subtitles.match(r, name, "Breaking.Bad.S01E01.720p.BluRay.x264-CLUE.srt")
        val tv = Subtitles.match(r, name, "Breaking.Bad.S01E01.720p.HDTV.x264-BiA.srt")
        assertTrue("$same $disc $tv", same > disc && disc > tv)
    }

    private fun src(t: String, gb: Double, kind: Source.Kind = Source.Kind.DIRECT, h: String? = null) =
        Source(t, sizeBytes = (gb * (1L shl 30)).toLong(), kind = kind, url = if (kind == Source.Kind.DIRECT) "http://x/$t" else null, hash = h, cached = true)

    @Test fun withoutAKeyOnlyReadyLinksPlay() {
        val l = listOf(src("Film.2024.2160p.WEB-DL.HEVC-A", 18.0, Source.Kind.TORRENT, "h1"), src("Film.2024.1080p.WEB-DL.x264-B", 6.0))
        val r = Picker.rank(l, PickRules(canFetch = false))
        assertEquals("Film.2024.1080p.WEB-DL.x264-B", r.first().source.title)
        assertEquals(Picker.NEEDS_KEY, r.last().reason)
        assertTrue(SourceList(Picker.rank(l.take(1), PickRules(canFetch = false)), emptyList()).problem()!!.contains("TorBox key"))
        assertNull(SourceList(r, emptyList()).problem())
    }

    @Test fun engineNeverCallsTorBoxWithoutAKey() = runBlocking {
        val s = MockWebServer()
        val paths = java.util.Collections.synchronizedList(ArrayList<String>())
        s.dispatcher = object : Dispatcher() {
            override fun dispatch(r: RecordedRequest): MockResponse {
                paths += r.path!!
                return when {
                    r.path!!.startsWith("/addon/stream") -> MockResponse().setBody("""{"streams":[{"name":"[RD+] MediaFusion","title":"Film.2024.1080p.WEB-DL.x264-B\n💾 6 GB","url":"${s.url("/go")}"},
                        {"name":"Other","title":"Film.2024.2160p.WEB-DL.HEVC-A\n💾 18 GB","infoHash":"abc"}]}""")
                    r.path == "/go" -> MockResponse().setResponseCode(302).setHeader("Location", s.url("/cdn/film.mkv"))
                    r.path == "/cdn/film.mkv" -> MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes 0-0/600").setHeader("Content-Type", "video/x-matroska").setBody("a")
                    else -> MockResponse().setResponseCode(500)
                }
            }
        }
        s.start()
        val engine = StreamEngine(TorBox({ "" }, api = s.url("/tb").toString()), { listOf(StremioAddon(s.url("/addon/manifest.json").toString())) }, { PickRules() }, null, hasKey = { false })
        val t = Target(TitleDetail(Title("tt1", "movie", "Film"), 100, emptyList(), emptyList(), emptyList(), null, null, null), null)
        val list = engine.sources(t)
        assertEquals("Film.2024.1080p.WEB-DL.x264-B", list.best!!.title)
        assertEquals(1, list.usable.size)
        assertEquals(s.url("/cdn/film.mkv").toString(), engine.link(list.best!!, t).url)
        assertTrue(paths.toString(), paths.none { it.startsWith("/tb") })
        s.shutdown()
    }

    @Test fun lighterVersionWhenItKeepsStopping() {
        val big = src("Film.2024.2160p.BluRay.REMUX.HEVC.TrueHD.7.1-A", 70.0)
        val mid = src("Film.2024.2160p.WEB-DL.HEVC-B", 18.0); val hd = src("Film.2024.1080p.WEB-DL.x264-C", 6.0)
        assertEquals(mid, Picker.lighter(big, listOf(big, mid, hd)))
        assertEquals(hd, Picker.lighter(mid, listOf(big, mid, hd)))
        assertNull(Picker.lighter(hd, listOf(big, mid, hd)))
    }
}
