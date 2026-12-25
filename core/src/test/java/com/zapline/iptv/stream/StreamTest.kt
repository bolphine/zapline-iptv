package com.zapline.iptv.stream

import com.zapline.iptv.data.KeyValueStore
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MemStore : KeyValueStore {
    val m = HashMap<String, Any?>()
    override fun getString(key: String, def: String?) = m[key] as String? ?: def
    override fun getBoolean(key: String, def: Boolean) = m[key] as Boolean? ?: def
    override fun getInt(key: String, def: Int) = m[key] as Int? ?: def
    override fun getLong(key: String, def: Long) = m[key] as Long? ?: def
    override fun getFloat(key: String, def: Float) = m[key] as Float? ?: def
    @Suppress("UNCHECKED_CAST") override fun getStringSet(key: String, def: Set<String>?) = m[key] as Set<String>? ?: def
    override fun contains(key: String) = key in m
    override val all: Map<String, *> get() = m
    override fun edit() = object : KeyValueStore.Editor {
        override fun putString(key: String, v: String?) = apply { m[key] = v }
        override fun putBoolean(key: String, v: Boolean) = apply { m[key] = v }
        override fun putInt(key: String, v: Int) = apply { m[key] = v }
        override fun putLong(key: String, v: Long) = apply { m[key] = v }
        override fun putFloat(key: String, v: Float) = apply { m[key] = v }
        override fun putStringSet(key: String, v: Set<String>?) = apply { m[key] = v }
        override fun remove(key: String) = apply { m.remove(key) }
        override fun clear() = apply { m.clear() }
        override fun apply() {}
        override fun commit() = true
    }
}

class ReleaseTest {
    @Test fun parsesA4kRemux() {
        val r = Release.parse("Dune.Part.Two.2024.2160p.UHD.BluRay.REMUX.DV.HDR10.HEVC.TrueHD.7.1.Atmos-FGT")
        assertEquals(2160, r.height); assertTrue(r.dolbyVision); assertTrue(r.hdr); assertEquals("HEVC", r.codec)
        assertEquals(Release.Audio.ATMOS, r.audio); assertEquals("7.1", r.channels); assertEquals(Release.SourceKind.REMUX, r.source)
        assertEquals("FGT", r.group); assertFalse(r.junk); assertNull(r.season)
    }

    @Test fun parsesWebEpisodes() {
        val r = Release.parse("The.Bear.S03E04.1080p.DSNP.WEB-DL.DDP5.1.H.264-NTb")
        assertEquals(1080, r.height); assertEquals(3, r.season); assertEquals(4, r.episode); assertFalse(r.pack)
        assertEquals(Release.Audio.DDP, r.audio); assertEquals("5.1", r.channels); assertEquals(Release.SourceKind.WEBDL, r.source); assertEquals("AVC", r.codec)
    }

    @Test fun recognisesPacksCamsAndDubs() {
        assertTrue(Release.parse("Breaking Bad S02 1080p BluRay x265").pack)
        assertTrue(Release.parse("Breaking Bad S01-S05 Complete 1080p").pack)
        assertTrue(Release.parse("Gladiator II 2024 HDCAM x264").junk)
        assertTrue(Release.parse("Movie 2024 1080p HDTS").junk)
        assertFalse(Release.parse("Movie 2024 1080p WEB-DL DTS-HD MA 5.1").junk)
        assertEquals(setOf("it"), Release.parse("Film 2023 1080p iTA AC3").languages)
        assertTrue(Release.parse("Film 2023 1080p MULTi WEB-DL").multiAudio)
        assertEquals(Release.Audio.DTSHDMA, Release.parse("Film 2023 1080p BluRay DTS-HD MA 5.1").audio)
    }
}

class PickerTest {
    private fun src(t: String, gb: Double, seeds: Int = 50, cached: Boolean? = false, kind: Source.Kind = Source.Kind.TORRENT) =
        Source(t, sizeBytes = (gb * (1L shl 30)).toLong(), seeders = seeds, cached = cached, kind = kind, hash = t.hashCode().toString(16))

    @Test fun instantBeatsBetterButUncached() {
        val l = Picker.usable(listOf(
            src("Film 2024 2160p BluRay REMUX DV HDR TrueHD Atmos", 60.0, 900, cached = false),
            src("Film 2024 1080p WEB-DL DDP5.1 H264", 6.0, 20, cached = true),
        ), PickRules(), runtimeMin = 120)
        assertEquals("Film 2024 1080p WEB-DL DDP5.1 H264", l.first().title)
    }

    @Test fun amongInstantPicksSharpestBestAudioWithinBandwidth() {
        val l = Picker.usable(listOf(
            src("Film 2024 1080p WEB-DL AAC2.0 H264", 3.0, cached = true),
            src("Film 2024 2160p WEB-DL DDP5.1 Atmos HDR HEVC", 18.0, cached = true),
            src("Film 2024 2160p UHD BluRay REMUX HDR TrueHD Atmos 7.1", 80.0, cached = true),   // ~89 Mb/s for 2 h: too heavy
            src("Film 2024 CAM", 1.5, cached = true),
        ), PickRules(maxMbps = 60), runtimeMin = 120)
        assertEquals("Film 2024 2160p WEB-DL DDP5.1 Atmos HDR HEVC", l.first().title)
        assertTrue(l.none { it.title.contains("CAM") })
    }

    @Test fun avoidsDolbyVisionOnlyOnPhonesWithoutIt() {
        val dvOnly = src("Show S01E01 2160p WEB-DL DV DDP5.1 HEVC", 5.0, cached = true)
        val hdr = src("Show S01E01 2160p WEB-DL HDR DDP5.1 HEVC", 5.0, cached = true)
        assertEquals(hdr.title, Picker.usable(listOf(dvOnly, hdr), PickRules(deviceDolbyVision = false), 1, 1, 50).first().title)
        val hybrid = src("Show S01E01 2160p WEB-DL DV HDR10 DDP5.1 HEVC", 5.0, cached = true)
        assertTrue(Picker.reject(hybrid, PickRules(), 1, 1) == null)
        assertTrue(Picker.score(hybrid, PickRules(), 50, true) > Picker.score(dvOnly, PickRules(), 50, true))
    }

    @Test fun episodeFiltering() {
        val r = PickRules()
        assertNotNull(Picker.reject(src("Show S01E02 1080p", 1.0), r, 1, 1))
        assertNotNull(Picker.reject(src("Show S02 1080p WEB", 20.0), r, 1, 1))
        assertNull(Picker.reject(src("Show S01 1080p WEB", 20.0), r, 1, 1))
        assertNull(Picker.reject(src("Show S01-S04 Complete 1080p", 80.0), r, 3, 2))
        assertNull(Picker.reject(src("Show S01E01-E03 1080p", 3.0), r, 1, 2))
        assertNotNull(Picker.reject(src("Show S01E01 1080p", 1.0, seeds = 1), r, 1, 1))
        assertNull(Picker.reject(src("Show S01E01 1080p", 1.0, seeds = 0, cached = true), r, 1, 1))
    }

    @Test fun dubsInOtherLanguagesGoLast() {
        val l = Picker.usable(listOf(src("Film 2024 2160p iTA HDR", 15.0, cached = true), src("Film 2024 1080p WEB-DL", 4.0, cached = true)), PickRules(), runtimeMin = 100)
        assertEquals("Film 2024 1080p WEB-DL", l.first().title)
    }

    @Test fun labels() {
        val s = src("Film 2024 2160p BluRay REMUX DV HDR10 TrueHD 7.1 Atmos", 58.0, cached = true)
        assertEquals("4K · Dolby Vision · Atmos 7.1 · Remux · 58 GB", s.label())
        assertEquals("Instant", s.availability())
    }
}

class FilePickerTest {
    private val pack = listOf(
        FilePicker.File(0, "Show.S01.1080p/Show.S01E01.1080p.mkv", 1_000), FilePicker.File(1, "Show.S01.1080p/Show.S01E02.1080p.mkv", 1_100),
        FilePicker.File(2, "Show.S01.1080p/Show.S01E02.sample.mkv", 50), FilePicker.File(3, "Show.S01.1080p/info.nfo", 1),
        FilePicker.File(4, "Show.S01.1080p/Show.S01E10.1080p.mkv", 1_200),
    )

    @Test fun picksTheEpisode() {
        assertEquals(1, FilePicker.choose(pack, 1, 2)?.id)
        assertEquals(4, FilePicker.choose(pack, 1, 10)?.id)
        assertNull(FilePicker.choose(pack, 1, 7))
    }

    @Test fun filmPicksTheBiggestVideo() {
        val f = listOf(FilePicker.File(0, "Film/Sample/sample.mkv", 90), FilePicker.File(1, "Film/Film.2024.mkv", 9_000), FilePicker.File(2, "Film/Film.srt", 5))
        assertEquals(1, FilePicker.choose(f, null, null)?.id)
    }

    @Test fun episodesNamedWithoutSeason() {
        val f = listOf(FilePicker.File(0, "Anime S2/[Grp] Anime - 03 [1080p].mkv", 500), FilePicker.File(1, "Anime S2/[Grp] Anime - 04 [1080p].mkv", 500))
        assertEquals(1, FilePicker.choose(f, 2, 4)?.id)
    }
}

class TorBoxTest {
    private fun server(handler: (RecordedRequest) -> MockResponse) = MockWebServer().apply {
        dispatcher = object : Dispatcher() { override fun dispatch(request: RecordedRequest) = handler(request) }
        start()
    }

    private fun ok(data: Any?) = MockResponse().setBody(JSONObject().put("success", true).put("error", JSONObject.NULL).put("detail", "ok").put("data", data ?: JSONObject.NULL).toString())

    @Test fun addonSourcesCheckedAgainstTorBoxAndResolved() = runBlocking {
        var polls = 0
        val s = server { r ->
            val p = r.path!!
            when {
                p.startsWith("/addon/manifest.json") -> MockResponse().setBody("""{"id":"x","name":"Torrentio","resources":["stream"]}""")
                p.startsWith("/addon/stream/series/tt0903747:1:2.json") -> MockResponse().setBody(JSONObject().put("streams", JSONArray()
                    .put(JSONObject().put("name", "Torrentio\n1080p").put("title", "Breaking.Bad.S01.1080p.BluRay.x265-GRP\n👤 40 💾 8 GB").put("infoHash", "aaa"))
                    .put(JSONObject().put("name", "Torrentio\n720p").put("title", "Breaking.Bad.S01E02.720p.HDTV\n👤 3 💾 500 MB").put("infoHash", "bbb"))
                    .put(JSONObject().put("name", "Torrentio\n4k").put("title", "Breaking.Bad.S01E02.2160p.WEB-DL\n👤 1 💾 4 GB").put("infoHash", "ccc"))).toString())
                p.startsWith("/v1/api/torrents/checkcached") -> { assertEquals("Bearer KEY", r.getHeader("Authorization")); ok(JSONArray().put(JSONObject().put("hash", "aaa"))) }
                p.startsWith("/v1/api/torrents/createtorrent") -> { assertTrue(r.body.readUtf8().contains("magnet=magnet")); ok(JSONObject().put("torrent_id", 77).put("hash", "aaa")) }
                p.startsWith("/v1/api/torrents/mylist") -> {
                    polls++
                    if (polls == 1) ok(JSONObject().put("id", 77).put("download_state", "metaDL").put("progress", 0).put("files", JSONArray()))
                    else ok(JSONObject().put("id", 77).put("download_present", true).put("download_state", "cached").put("files", JSONArray()
                        .put(JSONObject().put("id", 0).put("name", "BB.S01/Breaking.Bad.S01E01.mkv").put("size", 1000))
                        .put(JSONObject().put("id", 1).put("name", "BB.S01/Breaking.Bad.S01E02.mkv").put("size", 1001))))
                }
                p.startsWith("/v1/api/torrents/requestdl") -> { assertTrue(p.contains("torrent_id=77") && p.contains("file_id=1") && p.contains("redirect=false")); ok("https://cdn.example/bb.mkv") }
                else -> MockResponse().setResponseCode(404)
            }
        }
        val base = s.url("/").toString().removeSuffix("/")
        val tb = TorBox({ "KEY" }, api = "$base/v1/api")
        val addon = StremioAddon("$base/addon/manifest.json").load()
        assertEquals("Torrentio", addon.name)
        val detail = TitleDetail(Title("tt0903747", "series", "Breaking Bad"), 47, emptyList(), emptyList(), listOf(Episode(1, 2, "Two", null, null, 0)), null, null, null)
        val engine = StreamEngine(tb, { listOf(addon) }, { PickRules() }, null)
        val t = Target(detail, detail.episodes[0])
        val list = engine.sources(t)
        val best = list.best!!
        assertEquals("aaa", best.hash)       // the cached pack beats an uncached 4K with one seed and an uncached 720p
        assertEquals(true, best.cached)
        assertEquals("Too few seeds", list.ranked.first { it.source.hash == "ccc" }.reason)
        val statuses = ArrayList<String>()
        val play = engine.link(best, t) { statuses += it }
        assertEquals("https://cdn.example/bb.mkv", play.url)
        assertEquals("Breaking.Bad.S01E02.mkv", play.fileName)
        assertTrue(statuses.any { it.contains("Finding") })
        s.shutdown()
    }

    @Test fun noAddonsSaysWhatToDo() = runBlocking {
        val detail = TitleDetail(Title("tt1", "movie", "Film"), 100, emptyList(), emptyList(), emptyList(), null, null, null)
        val e = runCatching { StreamEngine(TorBox({ "k" }), { emptyList() }, { PickRules() }, null).sources(Target(detail, null)) }.exceptionOrNull()
        assertTrue(e is NoSourcesConfigured)
    }

    @Test fun addonRedirectsAreFollowedOnce() = runBlocking {
        var addonHits = 0
        val s = server { r ->
            when {
                r.path!!.startsWith("/playback/") -> { addonHits++; MockResponse().setResponseCode(302).setHeader("Location", "/cdn/file.mkv") }
                r.path!!.startsWith("/cdn/file.mkv") -> { assertEquals("bytes=0-0", r.getHeader("Range")); MockResponse().setResponseCode(206).setHeader("Content-Type", "video/x-matroska").setHeader("Content-Range", "bytes 0-0/58000000000").setBody("x") }
                r.path!!.startsWith("/dead") -> MockResponse().setResponseCode(404)
                else -> MockResponse().setResponseCode(404)
            }
        }
        val base = s.url("/").toString().removeSuffix("/")
        val tb = TorBox({ "k" }, api = "$base/v1/api")
        val p = tb.resolve(Source("Film.2024.2160p", kind = Source.Kind.DIRECT, url = "$base/playback/abc", origin = "MediaFusion"), null, null)
        assertEquals("$base/cdn/file.mkv", p.url)
        assertEquals(58_000_000_000L, p.sizeBytes)
        assertEquals(1, addonHits)
        val e = runCatching { tb.resolve(Source("x", kind = Source.Kind.DIRECT, url = "$base/dead"), null, null) }.exceptionOrNull()
        assertEquals("This source didn't open (HTTP 404).", e?.message)
        s.shutdown()
    }

    @Test fun explainsABadKey() = runBlocking {
        val s = server { MockResponse().setResponseCode(403).setBody("""{"success":false,"error":"BAD_TOKEN","detail":"Invalid token","data":null}""") }
        val base = s.url("/").toString().removeSuffix("/")
        val e = runCatching { TorBox({ "nope" }, api = "$base/v1/api").account() }.exceptionOrNull()
        assertEquals("TorBox didn't accept your API key.", e?.message)
        s.shutdown()
    }
}

class AddonAndSkipTest {
    @Test fun readsTorrentioStyleStreams() {
        val arr = JSONArray()
            .put(JSONObject().put("name", "[TB+] Torrentio\n4k DV").put("title", "Dune.Part.Two.2024.2160p.WEB-DL.DV.HDR.DDP5.1.Atmos.HEVC\n👤 412 💾 18.4 GB ⚙️ ThePirateBay").put("url", "https://torrentio/resolve/x"))
            .put(JSONObject().put("name", "Torrentio\n1080p").put("title", "Dune.Part.Two.2024.1080p.BluRay.x264\n👤 90 💾 9.1 GB").put("infoHash", "abc").put("fileIdx", 0))
        val l = StremioAddon.parseStreams(arr, "Torrentio")
        assertEquals(Source.Kind.DIRECT, l[0].kind); assertEquals(true, l[0].cached); assertTrue(l[0].instant); assertEquals(412, l[0].seeders); assertEquals(2160, l[0].release.height)
        assertEquals((18.4 * (1L shl 30)).toLong(), l[0].sizeBytes)
        assertEquals(Source.Kind.TORRENT, l[1].kind); assertEquals("abc", l[1].hash); assertEquals(0, l[1].fileIdx)
    }

    @Test fun plainFileNamesTakeTheirQualityFromThePackOrTheHeading() {
        val arr = JSONArray()
            .put(JSONObject().put("name", "Addon ⚡").put("description", "📂 Show.S01.2160p.WEB-DL.DV.HDR.DDP5.1.H.265-GRP\n💾 8 GB").put("url", "https://a/1").put("behaviorHints", JSONObject().put("filename", "Show S01E01 Pilot.mkv")))
            .put(JSONObject().put("name", "[TB+] Addon\n4k HDR").put("title", "Show S01E01\n👤 9 💾 8 GB").put("url", "https://a/2").put("behaviorHints", JSONObject().put("filename", "Show S01E01.mkv")))
            .put(JSONObject().put("name", "[TB+] Addon\n1080p").put("title", "Show.S01E01.1080p.BluRay.x264-OLD\n👤 90 💾 4 GB").put("url", "https://a/3"))
            .put(JSONObject().put("name", "[TB+] Addon 4K").put("title", "Show.S01E01.1080p.WEB-DL\n💾 3 GB").put("url", "https://a/4").put("behaviorHints", JSONObject().put("filename", "Show.S01E01.1080p.WEB-DL.mkv")))
            .put(JSONObject().put("name", "Addon").put("title", "Show S01E02").put("url", "https://a/5"))
        val l = StremioAddon.parseStreams(arr, "Addon")
        assertEquals(listOf(2160, 2160, 1080, 1080, 0), l.map { it.release.height })
        assertTrue(l[0].release.hdr && l[0].release.dolbyVision && l[1].release.hdr); assertEquals(listOf(1 to 1, 1 to 1), l.take(2).map { it.release.season to it.release.episode })
        assertEquals(l[0], Picker.usable(l, PickRules(), 1, 1, 55).first()); assertTrue(Picker.rank(l, PickRules(), 1, 2).first { it.source == l[0] }.reason != null)
    }

    @Test fun aRemasterWinsOverTheCopyAShowWasStartedIn() {
        fun s(t: String, cached: Boolean = true) = Source(t, kind = Source.Kind.TORRENT, hash = t, cached = cached, seeders = 40)
        val old = s("Show.S01E02.1080p.BluRay.DTS-HD.MA.5.1.x264-OLD"); val new = s("Show.S01E02.2160p.WEB-DL.DDP5.1.H.265-NEW"); val slow = s("Show.S01E02.2160p.WEB-DL.DDP5.1.H.265-SLOW", cached = false)
        fun first(lib: Library, l: List<Source>) = Picker.rank(l, PickRules(), 1, 2, 55).let { r -> val b = Picker.sharpest(l, PickRules()); r.maxByOrNull { it.score + lib.releaseBonus("tt9", it.source, b) }!!.source }
        val lib = Library(MemStore()); lib.rememberRelease("tt9", old)
        assertEquals(new, first(lib, listOf(old, new))); assertEquals(old, first(lib, listOf(old, slow)))
        // Watched in 1080p although there was 4K (picked by hand, or a slow connection): it stays that way.
        lib.rememberRelease("tt9", old, top = 2160); assertEquals(old, first(lib, listOf(old, new)))
    }

    @Test fun uncachedMarksAreNotInstant() {
        val arr = JSONArray()
            .put(JSONObject().put("name", "[TB download] Torrentio\n4k").put("title", "Film.2024.2160p.WEB-DL\n👤 12 💾 9 GB").put("url", "https://t/r/1"))
            .put(JSONObject().put("name", "[TB⚡] Comet 1080p").put("description", "Film.2024.1080p.BluRay\n💾 6 GB").put("url", "https://c/r/2"))
            .put(JSONObject().put("name", "AIO ⏳ 4K").put("description", "Film 2024 2160p\nuncached").put("url", "https://a/r/3"))
        val l = StremioAddon.parseStreams(arr, "x")
        assertEquals(listOf(false, true, false), l.map { it.instant })
        val best = Picker.usable(l, PickRules(), runtimeMin = 120).first()
        assertEquals("https://c/r/2", best.url)
    }

    @Test fun readsMediaFusionStreams() {
        val arr = JSONArray()
            .put(JSONObject().put("name", "MediaFusion | ElfHosted TB ⚡️ 4K").put("description", "📂 Dune.Part.Two.2024.2160p.WEB-DL.DV.HDR.DDP5.1.Atmos.H.265-FLUX\n💾 18.4 GB 👤 412\n🔗 TorrentGalaxy")
                .put("url", "https://mediafusion.example/streaming_provider/abc/playback/xyz"))
            .put(JSONObject().put("name", "MediaFusion | ElfHosted TB ⏳ 1080p").put("description", "📂 Dune.Part.Two.2024.1080p.BluRay.x264-SPARKS\n💾 9.1 GB 👤 88")
                .put("url", "https://mediafusion.example/streaming_provider/abc/playback/def"))
        val l = StremioAddon.parseStreams(arr, "MediaFusion")
        assertEquals("Dune.Part.Two.2024.2160p.WEB-DL.DV.HDR.DDP5.1.Atmos.H.265-FLUX", l[0].title)
        assertEquals(true, l[0].instant); assertEquals(412, l[0].seeders); assertEquals(2160, l[0].release.height); assertEquals(Release.Audio.ATMOS, l[0].release.audio)
        assertEquals(false, l[1].instant)
        assertEquals("FLUX", l[0].release.group)
    }

    @Test fun readsImdbSuggestions() {
        val j = JSONObject("""{"d":[{"i":{"imageUrl":"https://m.media-amazon.com/images/M/x._V1_.jpg"},"id":"tt0903747","l":"Breaking Bad","q":"TV series","qid":"tvSeries","s":"Bryan Cranston, Aaron Paul","y":2008},
            {"id":"nm2647420","l":"Brea Grant"},{"id":"tt9243946","l":"El Camino","qid":"movie","y":2019},{"id":"tt1","l":"A Game","qid":"videoGame"}]}""")
        val l = Suggest.parse(j)
        assertEquals(listOf("Breaking Bad", "El Camino"), l.map { it.name })
        assertEquals("series", l[0].type); assertEquals("2008", l[0].year); assertEquals("https://m.media-amazon.com/images/M/x._V1_QL75_UX300_.jpg", l[0].poster)
    }

    @Test fun readsSkipTimes() {
        val s = SkipTimes.parseTheIntroDb(JSONObject("""{"tvdb_id":81189,"type":"tv","season":1,"episode":2,"intro":[{"start_ms":314499,"end_ms":331115}],"credits":[{"start_ms":2848491,"end_ms":null}]}"""))
        assertEquals(314499L..331115L, s.intro.first())
        assertEquals("Skip intro" to (314499L..331115L), s.at(320_000, 2_900_000))
        assertEquals("Skip credits", s.at(2_850_000, 2_900_000)?.first)
        assertNull(s.at(100_000, 2_900_000))
        assertEquals(2848491L, s.creditsStart())
        val i = SkipTimes.parseIntroDb(JSONObject("""{"intro":{"start_ms":314500,"end_ms":331000},"recap":null,"outro":{"start_ms":2843000,"end_ms":2901000}}"""))
        assertEquals(1, i.intro.size); assertEquals(1, i.credits.size)
    }

    @Test fun readsCinemetaDetail() {
        val m = JSONObject("""{"imdb_id":"tt0903747","id":"tt0903747","type":"series","name":"Breaking Bad","runtime":"49 min","moviedb_id":1396,"tvdb_id":81189,
            "genre":["Drama"],"videos":[{"season":1,"episode":2,"name":"Cat's in the Bag...","released":"2008-01-27T05:00:00.000Z"},{"season":1,"episode":1,"name":"Pilot"},{"season":0,"episode":1,"name":"Special"}],
            "trailerStreams":[{"ytId":"abc"}]}""")
        val d = Cinemeta.parseDetail(m, "series")
        assertEquals(49, d.runtimeMin); assertEquals(1396, d.tmdbId); assertEquals(listOf(1, 0), d.seasons)
        assertEquals("Pilot", d.episodes.first { it.season == 1 }.name)
        assertEquals(2, d.next(d.episodes.first { it.season == 1 && it.episode == 1 })?.episode)
        assertEquals("abc", d.trailerYoutube)
    }
}

class LibraryTest {
    @Test fun continueWatchingAndNextEpisode() {
        val lib = Library(MemStore())
        val film = Title("tt1", "movie", "Film", genres = listOf("Action"))
        val show = Title("tt2", "series", "Show", genres = listOf("Drama", "Action"))
        lib.record(film, null, null, null, 30 * 60_000L, 120 * 60_000L, now = 1000)
        lib.record(show, 1, 1, "Pilot", 47 * 60_000L, 48 * 60_000L, now = 2000)
        val up = lib.continueWatching { w -> Episode(w.season!!, w.episode!! + 1, "Two", null, null, 0) }
        assertEquals(listOf("tt2", "tt1"), up.map { it.title.id })
        assertTrue(up[0].isNextEpisode); assertEquals(2, up[0].episode)
        assertEquals(30 * 60_000L, up[1].resumeMs)
        assertEquals("Action", lib.favouriteGenres(1).first())
        assertTrue(lib.toggleWatchlist(film)); assertTrue(lib.inWatchlist("tt1")); assertFalse(lib.toggleWatchlist(film))
        val s = Source("Show.S01E02.1080p.WEB-DL-NTb", kind = Source.Kind.TORRENT, hash = "h")
        lib.rememberRelease("tt2", s)
        assertTrue(lib.releaseBonus("tt2", Source("Show.S01E03.1080p.WEB-DL-NTb", kind = Source.Kind.TORRENT)) > lib.releaseBonus("tt2", Source("Show.S01E03.1080p.WEB-DL-OTHER", kind = Source.Kind.TORRENT)))
    }
}

class RecommenderTest {
    private fun t(id: String, type: String, genres: List<String>, cast: List<String> = emptyList(), dir: List<String> = emptyList(), rating: String = "7.5", year: String = "2020", pop: Double = 1.0) =
        Title(id, type, id, year = year, rating = rating, genres = genres, cast = cast, director = dir, popularity = pop)

    private val pool = listOf(
        t("sf1", "movie", listOf("Sci-Fi", "Action"), listOf("Actor A"), listOf("Villeneuve")),
        t("sf2", "movie", listOf("Sci-Fi", "Drama"), dir = listOf("Nolan")),
        t("sf3", "movie", listOf("Sci-Fi", "Adventure"), listOf("Actor B")),
        t("rom1", "movie", listOf("Romance", "Comedy"), pop = 9.0),
        t("rom2", "movie", listOf("Romance", "Drama"), pop = 8.0),
        t("hor1", "movie", listOf("Horror"), pop = 7.0),
        t("seen", "movie", listOf("Sci-Fi", "Action")),
    )

    @Test fun learnsTasteAndSkipsSeen() = runBlocking {
        val now = System.currentTimeMillis()
        val hist = listOf(
            Watched(t("seen", "movie", listOf("Sci-Fi", "Action"), listOf("Actor A"), listOf("Villeneuve")), null, null, null, 110 * 60_000L, 115 * 60_000L, now - 86_400_000L),
            // Started a romcom a week ago and gave up after 5 minutes.
            Watched(t("old", "movie", listOf("Romance", "Comedy")), null, null, null, 5 * 60_000L, 100 * 60_000L, now - 7 * 86_400_000L),
        )
        val r = Recommender({ _, _, _ -> pool }, { hist }, { emptyList() })
        val p = r.profile(now)
        assertTrue(p.genres["Sci-Fi"]!! > 0.5); assertTrue((p.genres["Romance"] ?: 0.0) < 0)
        val recs = r.forYou(5)
        assertTrue("seen ones are hidden", recs.none { it.id == "seen" })
        assertEquals("sf1", recs.first().id)           // same genres, actor and director
        assertTrue(recs.indexOfFirst { it.id.startsWith("rom") } > recs.indexOfFirst { it.id == "sf3" })
    }

    @Test fun coldStartIsPopular() = runBlocking {
        val r = Recommender({ _, _, _ -> pool }, { emptyList() }, { emptyList() })
        assertEquals("rom1", r.forYou(3).first().id)
    }

    @Test fun moreLikeThisAndVariety() = runBlocking {
        val r = Recommender({ _, _, _ -> pool }, { emptyList() }, { emptyList() })
        val seed = t("dune", "movie", listOf("Sci-Fi", "Adventure"), listOf("Actor B"), listOf("Villeneuve"))
        val more = r.moreLike(seed, 4)
        assertTrue(more.take(2).all { it.id.startsWith("sf") })
        assertTrue(more.none { it.id == "dune" })
        // Diversify: with a heavy penalty for sameness, a non-sci-fi title gets in early.
        val div = r.diversify(pool.map { it to (if (it.genres.contains("Sci-Fi")) 1.0 else 0.6) }, 3, lambda = 0.3)
        assertTrue(div.any { !it.genres.contains("Sci-Fi") })
    }
}
