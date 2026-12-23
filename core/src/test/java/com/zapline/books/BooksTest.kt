package com.zapline.books

import com.zapline.iptv.stream.TorBox
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class BooksTest {
    private val hail = Book("B08", "Project Hail Mary", authors = listOf("Andy Weir"), narrators = listOf("Ray Porter"), minutes = 970, language = "english")
    private val radiance = Book("B00", "Words of Radiance", authors = listOf("Brandon Sanderson"), narrators = listOf("Kate Reading", "Michael Kramer"), series = listOf(Series("s", "The Stormlight Archive", "2")), minutes = 2893)
    private fun c(t: String, gb: Double = 0.5, ready: Boolean? = true, kind: Copy.Kind = Copy.Kind.TORRENT) = Copy(t, kind, "x", (gb * (1L shl 30)).toLong(), 20, ready, hash = t.hashCode().toString())

    @Test fun picksTheRightCopy() {
        val l = listOf(c("Andy Weir - Project Hail Mary (Ray Porter) [M4B] 64kbps", 0.45), c("Andy Weir - Project Hail Mary MP3 128k", 0.9, false), c("Andy Weir - The Martian [M4B]"), c("Project Hail Mary - Andy Weir (German) Hörbuch"),
            c("Andy Weir Collection: The Martian, Artemis, Project Hail Mary FLAC", 9.0), c("Project Hail Mary Andy Weir.epub", 0.003))
        val r = Matcher.rank(l, hail)
        assertEquals(l[0], r[0].copy)
        fun why(i: Int) = r.first { it.copy == l[i] }.reason
        assertEquals("Another book", why(2)); assertEquals("Another language", why(3)); assertEquals("Text, not audio", why(5))
        assertNull(why(4)); assertNull(why(1))
        assertEquals("Another author", Matcher.reject(c("Radiance words of comfort - Someone Else words of radiance"), radiance))
        assertEquals("Dune", Matcher.shortTitle("Dune: Book One in the Dune Chronicles"))
    }

    @Test fun picksFilesInsideBundles() {
        fun e(vararg p: String) = p.mapIndexed { i, s -> Matcher.Entry(i, s, 100) }
        val pack = e("Stormlight/01 - The Way of Kings/01.mp3", "Stormlight/01 - The Way of Kings/02.mp3", "Stormlight/02 - Words of Radiance/part 2.mp3", "Stormlight/02 - Words of Radiance/part 10.mp3", "Stormlight/02 - Words of Radiance/part 1.mp3", "Stormlight/02 - Words of Radiance/book.epub")
        assertEquals(listOf("part 1.mp3", "part 2.mp3", "part 10.mp3"), Matcher.pick(pack, radiance).map { it.path.substringAfterLast('/') })
        assertEquals("book.epub", Matcher.text(pack, radiance)!!.path.substringAfterLast('/'))
        assertEquals(listOf(1), Matcher.pick(e("S/Book 1 - The Way of Kings.m4b", "S/Book 2 - Words of Radiance.m4b", "S/Book 3 - Oathbringer.m4b"), radiance).map { it.id })
        // Discs are parts of one book, not separate books.
        assertEquals(4, Matcher.pick(e("PHM/CD1/01.mp3", "PHM/CD1/02.mp3", "PHM/CD2/01.mp3", "PHM/CD2/02.mp3"), hail).size)
        assertEquals("The Boy Who Lived", Matcher.trackTitle("x/03 - The Boy Who Lived.mp3", 2, hail)); assertEquals("Part 3", Matcher.trackTitle("Project Hail Mary - 03 of 40.mp3", 2, hail))
    }

    @Test fun torznabAndMagnets() {
        val l = Torznab.parse("""<rss><channel><item><title>Andy Weir &amp; Co - Project Hail Mary [M4B]</title><size>483729408</size><link>http://x/dl</link><torznab:attr name="seeders" value="42"/><torznab:attr name="magneturl" value="magnet:?xt=urn:btih:ABCDEF0123456789ABCDEF0123456789ABCDEF01&amp;dn=PHM"/></item></channel></rss>""", "home")
        assertEquals("abcdef0123456789abcdef0123456789abcdef01", l.single().hash); assertEquals(42, l[0].seeders); assertEquals("M4B", l[0].format)
        assertEquals("Project Hail Mary [M4B]", Torznab.nameOf("magnet:?xt=urn:btih:abc&dn=Project+Hail%20Mary+%5BM4B%5D"))
        assertThrows(java.io.IOException::class.java) { Torznab.parse("<error code=\"100\" description=\"Invalid API Key\"/>", "x") }
    }

    @Test fun findsAndOpensThroughTorBoxAndAnAddon() = runBlocking {
        val s = MockWebServer()
        fun ok(d: String) = MockResponse().setBody("""{"success":true,"data":$d}""")
        s.dispatcher = object : Dispatcher() {
            override fun dispatch(r: RecordedRequest): MockResponse {
                val p = r.path!!
                return when {
                    p.startsWith("/tb/torrents/mylist?limit") -> ok("""[{"id":7,"name":"Andy Weir - Project Hail Mary (2021) M4B","size":480000000,"hash":"${"a".repeat(40)}","download_present":true},{"id":8,"name":"Some.Film.1080p","size":4,"download_present":true}]""")
                    p.startsWith("/tb/webdl/mylist") -> ok("[]"); p.startsWith("/tb/usenet/mylist") -> MockResponse().setResponseCode(403).setBody("""{"success":false,"error":"PLAN_RESTRICTED_FEATURE"}""")
                    p.startsWith("/tb/torrents/mylist?id=7") -> ok("""{"id":7,"download_present":true,"files":[{"id":0,"name":"PHM/cover.jpg","size":3},{"id":1,"name":"PHM/Project Hail Mary.m4b","size":480000000},{"id":2,"name":"PHM/Project Hail Mary.epub","size":900000}]}""")
                    p.startsWith("/tb/torrents/requestdl") -> ok("\"https://cdn/${Regex("file_id=(\\d+)").find(p)!!.groupValues[1]}\"")
                    p == "/ad/manifest.json" -> MockResponse().setBody("""{"name":"Audio Addon","catalogs":[{"type":"audiobook","id":"s","extra":[{"name":"search","isRequired":true}]}]}""")
                    p.startsWith("/ad/catalog/audiobook/s/search=") -> MockResponse().setBody("""{"metas":[{"id":"tbab:1","type":"audiobook","name":"Project Hail Mary - Andy Weir","description":"⚡ Instant on TorBox\nMP3 · 64 Kbps · 420 MB"}]}""")
                    p.startsWith("/ad/stream/audiobook/tbab%3A1.json") -> MockResponse().setBody("""{"streams":[{"url":"https://cdn/2.mp3","title":"02 - Two.mp3"},{"url":"https://cdn/1.mp3","title":"01 - One.mp3"}]}""")
                    p == "/films/manifest.json" -> MockResponse().setBody("""{"name":"Films","catalogs":[{"type":"movie","id":"m","extra":[{"name":"search"}]}]}""")
                    p.startsWith("/ia/advancedsearch") -> MockResponse().setBody("""{"response":{"docs":[]}}""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        s.start()
        val b = s.url("/").toString().trimEnd('/')
        val tb = TorBox({ "key" }, api = "$b/tb")
        val f = BookFinder(tb, { true }, { listOf(BookAddon("$b/ad/manifest.json")) }, { emptyList() }, LibriVox(archive = "$b/ia", librivox = b))
        val r = f.find(hail)
        assertEquals("Your TorBox", r.best!!.origin)
        assertEquals(setOf("Your TorBox", "Audio Addon"), r.copies.filter { it.reason == null }.map { it.copy.origin }.toSet())
        val o = f.open(r.best!!, hail)
        assertEquals(listOf("torbox:torrents:7:1"), o.tracks.map { it.where }); assertEquals("torbox:torrents:7:2", o.text!!.where)
        assertEquals("https://cdn/1", f.link(o.tracks[0]))
        val a = f.open(r.copies.first { it.copy.kind == Copy.Kind.ADDON }.copy, hail)
        assertEquals(listOf("https://cdn/1.mp3", "https://cdn/2.mp3"), a.tracks.map { it.where })
        // Without a key: only the addon is asked.
        assertEquals(listOf("Audio Addon"), BookFinder(tb, { false }, { listOf(BookAddon("$b/ad/manifest.json")) }, { emptyList() }, LibriVox(archive = "$b/ia", librivox = b)).find(hail).copies.map { it.copy.origin })
        assertThrows(java.io.IOException::class.java) { runBlocking { BookAddon("$b/films/manifest.json").load() } }
        s.shutdown()
    }

    @Test fun asksInWordsEverySiteMatches() {
        fun b(t: String, a: String) = Book("x", t, authors = listOf(a))
        assertEquals(listOf("project hail mary weir", "project hail mary"), Matcher.queries(b("Project Hail Mary: A Novel", "Andy Weir")))
        assertEquals(listOf("harry potter and the philosopher's stone rowling", "harry potter and the philosopher's stone", "harry potter and the stone rowling"), Matcher.queries(b("Harry Potter and the Philosopher’s Stone (Full-Cast Edition)", "J.K. Rowling")))
        assertEquals("spider-man us&them jr".replace("&", " "), Matcher.queries(b("Spider-Man, Us & Them", "Jr"))[0])
        assertEquals("king", Matcher.surname("Martin Luther King Jr."))
        assertNull(Matcher.reject(c("Letter from Birmingham Jail - Martin Luther King"), Book("x", "Letter from Birmingham Jail", authors = listOf("Martin Luther King Jr."))))
    }

    /** A stand-in for BusTAudioBooks, which hides why a search failed and whose links run out. */
    private class Bust(var error: String? = null, var gen: Int = 1, var up: Boolean = true) : Dispatcher() {
        val hash = "b".repeat(40)
        val id = "tbab:" + java.util.Base64.getUrlEncoder().withoutPadding().encodeToString("""{"h":"$hash","m":"magnet:?xt=urn:btih:$hash&dn=x","n":"Project Hail Mary"}""".toByteArray())
        val asked = java.util.Collections.synchronizedList(ArrayList<String>())
        override fun dispatch(request: RecordedRequest): MockResponse { val p = request.path!!; asked += p; return when {
            !up -> MockResponse().setResponseCode(500)
            p == "/b/manifest.json" -> MockResponse().setBody("""{"name":"Bust","catalogs":[{"type":"audiobook","id":"s","extra":[{"name":"search"}]}]}""")
            p.startsWith("/b/catalog/") -> MockResponse().setBody(if (error != null || "hail" !in p) """{"metas":[]}""" else """{"metas":[{"id":"$id","type":"audiobook","name":"Project Hail Mary - Andy Weir","description":"⚡ Instant · M4B · 480 MB"}]}""")
            p.startsWith("/b/app/search") -> if (error != null) MockResponse().setResponseCode(503).setBody(JSONObject().put("results", org.json.JSONArray()).put("error", error).toString()) else MockResponse().setBody("""{"results":[]}""")
            p.startsWith("/b/stream/") -> MockResponse().setBody("""{"streams":[{"url":"http://cdn/$gen/1.mp3","title":"01.mp3"},{"url":"http://cdn/$gen/2.mp3","title":"02.mp3"}]}""")
            p.startsWith("/tb/torrents/createtorrent") -> MockResponse().setBody("""{"success":true,"data":{"torrent_id":9}}""")
            p.startsWith("/tb/torrents/mylist?id=9") -> MockResponse().setBody("""{"success":true,"data":{"id":9,"download_present":true,"files":[{"id":4,"name":"PHM.m4b","size":480000000}]}}""")
            p.startsWith("/tb/") -> MockResponse().setBody("""{"success":true,"data":[]}""")
            p.startsWith("/ia/") -> MockResponse().setBody("""{"response":{"docs":[]}}""")
            else -> MockResponse().setResponseCode(404)
        } }
    }
    private fun bust(d: Bust, key: Boolean = false, f: suspend (BookFinder, String) -> Unit) { val s = MockWebServer(); s.dispatcher = d; val b = s.url("/").toString().trimEnd('/')
        try { runBlocking { f(BookFinder(TorBox({ if (key) "key" else "" }, api = "$b/tb"), { key }, { listOf(BookAddon("$b/b/manifest.json")) }, { emptyList() }, LibriVox(archive = "$b/ia", librivox = b)), b) } } finally { s.shutdown() } }

    @Test fun saysWhyAnAddonFindsNothing() = bust(Bust("Search is unavailable right now — AudiobookBay: fetch failed")) { f, b ->
        assertEquals("Bust: The addon is running, but the site it searches can't be reached.", f.find(hail).problem)
        assertEquals("The site it searches answered with an error (403).", BookAddon.plainly("Search is unavailable right now — X: X HTTP 403 for https://x/"))
        assertEquals("It has nowhere to search. Open its set-up page and add a search source.", BookAddon.plainly("No search source is set up — add one on the configure page."))
        val none = BookFinder(TorBox({ "" }), { false }, { emptyList() }, { emptyList() }, LibriVox(archive = "$b/ia", librivox = b)).find(hail)
        assertTrue(none.problem!!.startsWith("Nothing is set up"))
        val off = java.net.ServerSocket(0).use { it.localPort }
        assertEquals("127.0.0.1:$off: The addon isn't running. Start it again, then retry.", BookFinder(TorBox({ "" }), { false }, { listOf(BookAddon("http://127.0.0.1:$off/manifest.json")) }, { emptyList() }, LibriVox(archive = "$b/ia", librivox = b)).find(hail).problem)
        assertEquals("http://127.0.0.1:7000/x/manifest.json", BookAddon.address("stremio://127.0.0.1:7000/x/manifest.json")); assertEquals("https://a.com/manifest.json", BookAddon.address(" stremio://a.com/manifest.json"))
    }

    @Test fun aSlowAddonDoesntHoldUpACopyAlreadyFound() {
        val s = MockWebServer(); s.dispatcher = object : Dispatcher() { override fun dispatch(request: RecordedRequest) = MockResponse().setHeadersDelay(3, java.util.concurrent.TimeUnit.SECONDS).setBody("{}") }
        val b = s.url("/").toString().trimEnd('/')
        val t = System.currentTimeMillis()
        val r = runBlocking { BookFinder(TorBox({ "" }), { false }, { listOf(BookAddon("$b/manifest.json")) }, { emptyList() }, grace = 300).find(Book("librivox:x", "The Art of War", authors = listOf("Sun Tzu"), archive = "x")) }
        assertEquals("x", r.best!!.ref); assertTrue(System.currentTimeMillis() - t < 2_500)
        s.shutdown()
    }

    /** An addon on the phone is plain http, but its link arrives as https or stremio. */
    @Test fun takesALocalAddonsLinkInAnyForm() = bust(Bust()) { _, b ->
        val rest = b.replace("localhost", "127.0.0.1").removePrefix("http://") + "/b"
        for (l in listOf("http://$rest/manifest.json", "https://$rest/manifest.json", "stremio://$rest/manifest.json", " https://$rest/manifest.json\n", "http://$rest/configure")) {
            val a = BookAddon(l).load(); assertEquals("http://$rest/manifest.json", a.link); assertEquals(1, a.search("project hail mary weir").size)
        }
    }

    @Test fun aWorkingAddonWithNoMatchSaysSo() = bust(Bust()) { f, _ -> assertEquals("Bust found nothing for this book.", f.find(radiance).problem); assertNull(f.find(hail).problem) }

    @Test fun addonLinksAreRenewed() { val d = Bust(); bust(d) { f, _ ->
        val o = f.open(f.find(hail).best!!, hail); val t = o.tracks
        assertEquals("http://cdn/1/1.mp3", t[0].where)
        val back = Track.from(JSONObject(t[1].json().toString())); assertEquals(t[1], back)
        var now = System.currentTimeMillis(); val l = Links(f) { now }
        withContextIO {
            assertEquals("http://cdn/1/2.mp3", l.get(back))
            // Refused: asks the addon again, once for both parts.
            d.gen = 2; val before = d.asked.count { "/stream/" in it }
            l.forget(back); assertEquals("http://cdn/2/2.mp3", l.get(back)); assertEquals("http://cdn/2/2.mp3", l.get(back))
            assertEquals(before + 1, d.asked.count { "/stream/" in it })
            // A day later both are renewed without being refused first, with one question.
            now += 24 * 3600_000L; d.gen = 3
            assertEquals("http://cdn/3/1.mp3", l.get(t[0])); assertEquals("http://cdn/3/2.mp3", l.get(back)); assertEquals(before + 2, d.asked.count { "/stream/" in it })
            // The addon isn't there: the old link is tried, and only when that's refused does it give up, saying why.
            now += 24 * 3600_000L; d.up = false; val fresh = Links(f) { now }
            assertEquals("http://cdn/1/1.mp3", fresh.get(t[0])); fresh.forget(t[0])
            assertTrue(assertThrows(java.io.IOException::class.java) { fresh.get(t[0]) }.message!!.contains("addon"))
        }
        // A book saved by 1.0 knows its page only as the copy's key.
        val old = JSONObject(Shelved(hail, listOf(Track("http://cdn/1/1.mp3", "01.mp3")), copyKey = t[0].page).json().toString())
        assertEquals(t[0].page, Shelved.from(old).tracks[0].page)
    } }
    private suspend fun withContextIO(f: () -> Unit) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { f() }

    @Test fun withATorBoxKeyTheAddonIsOnlyNeededToSearch() { val d = Bust(); bust(d, key = true) { f, _ ->
        assertEquals(listOf("torbox:torrents:9:4"), f.open(f.find(hail).best!!, hail).tracks.map { it.where })
        assertFalse(d.asked.any { "/stream/" in it })
    } }

    // ------------------------------------------------------------------------------------------ who's that?

    private val story = """CHAPTER ONE

It was raining when Marlowe Finch reached Ashdown. The innkeeper, a stout woman called Bess Harker, let her in without a word. “You'll be the new doctor,” said Bess. Marlowe nodded. Bess Harker was the only person in Ashdown who had known the old one, and she did not like to speak of him at all, which Marlowe noticed at once and put away to think about later in the night.

${"The rain went on and the fire burned low while the two women talked about roads and prices and the state of the bridge. ".repeat(6)}

CHAPTER TWO

In the morning a tall man stood by the gate. “That is my brother Tobias,” said Bess. “He never sleeps.” Tobias Harker was a blacksmith, and he had burned his left hand badly the winter before. Marlowe looked at the hand and said nothing. Tobias laughed.

${"They walked down to the river together and back again before the bells had finished ringing over the wet roofs of the town. ".repeat(6)}

CHAPTER THREE

It was Tobias who had killed the old doctor. Bess Harker had known all along. Marlowe ran for the bridge.

${"Nobody followed her, and the river was louder than it had any right to be on such a still and empty evening in the spring. ".repeat(6)}"""

    @Test fun namesInAPassage() {
        assertEquals(listOf("Anna Pavlovna", "Prince Vasili"), Names.find("“Well,” said Anna Pavlovna, turning. However, Prince Vasili's coat was wet.").map { it.name })
        assertEquals(listOf("Mr. Bennet", "Longbourn"), Names.find("Mr. Bennet was at Longbourn on Monday.").map { it.name })
        assertEquals("Anna Pavlovna", Names.closest("Anapavlovna", listOf("Prince Andrew", "Anna Pavlovna", "Pierre")))
        assertEquals("Kaladin", Names.closest("Caladin", listOf("Shallan", "Kaladin", "Dalinar"))); assertEquals("Shallan", Names.closest("Shalan", listOf("Shallan", "Kaladin")))
        assertNull(Names.closest("Robert", listOf("Shallan", "Kaladin")))
    }

    @Test fun knowsOnlyWhatHasBeenHeard() {
        val b = BookText.plain(story)
        assertEquals(listOf("CHAPTER ONE", "CHAPTER TWO", "CHAPTER THREE"), b.chapters.map { it.first })
        val m = Memory().apply { totalMs = 600_000; setText(b) }
        // Recognised speech is never perfect: "Tobias Harker" came out wrong, and it still finds the place.
        val p = m.passage(Heard(200_000, 228_000, "in the morning a tall man stood by the gate that is my brother to buy us said bess he never sleeps to bias harker was a black smith and he had burned his left hand badly the winter before"))
        assertTrue(p.exact)
        assertEquals("Tobias Harker", p.names[0].first)
        val s = m.story(228_000, p.upTo)
        val t = s.known("Tobias Harker")!!
        assertEquals("Tobias Harker", t.name); assertTrue(t.aliases.contains("Tobias"))
        val all = (listOf(t.first, t.latest) + t.facts).joinToString(" ") { it.text }
        assertTrue(all, all.contains("my brother Tobias") && all.contains("blacksmith")); assertFalse("no spoilers", all.contains("killed"))
        assertEquals("CHAPTER TWO", t.first.chapter)
        assertTrue(s.cast.isPlace(s.cast.find("Ashdown")!!)); assertFalse(s.cast.isPlace(s.cast.find("Bess")!!))
        assertEquals("the one hardly met yet, not whoever's been there all along", "Tobias Harker", m.likeliest(p.copy(names = listOf("Ashdown" to 0..1, "Bess Harker" to 0..1, "Tobias Harker" to 0..1)), s))
        val bess = s.known("Bess")!!
        assertEquals("Bess Harker", bess.name); assertTrue(bess.first.text.contains("innkeeper"))
        assertFalse(s.cast.people.any { p2 -> s.cast.known(p2)?.let { k -> (k.facts + k.latest).any { "killed" in it.text } } == true })
        // Times come back from places in the text.
        val at = s.timeOf(t.first)!!; assertTrue("$at", at in 190_000..220_000)
        val again = Memory().apply { totalMs = 600_000; load(JSONObject(m.json().toString())); setText(b) }
        assertEquals(m.wordAt(210_000)!!.toDouble(), again.wordAt(210_000)!!.toDouble(), 15.0)
        assertTrue(Assistant.aboutPrompt(hail, t, s).let { "blacksmith" in it && "killed" !in it })
    }

    @Test fun worksFromTheAudioAloneWithoutAnyText() {
        val m = Memory(listOf("Kaladin", "Shallan Davar")).apply { audioChapters = listOf("One" to 0L, "Two" to 60_000L) }
        m.add(Heard(0, 28_000, "Kaladin was a surgeon's son from Hearthstone. He carried the spear badly."))
        m.add(Heard(60_000, 88_000, "Kaladin looked at Syl. Syl laughed and spun in the wind above Kaladin."))
        val p = m.passage(Heard(88_000, 116_000, "She did not answer Caladin at once. Then Shalan Davar came in with her drawings."))
        assertFalse(p.exact); assertEquals(listOf("Shallan Davar", "Kaladin"), p.names.map { it.first })
        val k = m.story(116_000).known("Kaladin")!!
        assertTrue(k.first.text.contains("surgeon's son")); assertEquals("One", k.first.chapter); assertEquals(listOf("One", "Two"), k.perChapter.map { it.first })
        assertEquals(1, m.story(30_000).known("Kaladin")!!.timesNamed)
    }

    @Test fun readsEpubs() {
        val z = java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(z).use { o ->
            fun add(n: String, t: String) { o.putNextEntry(java.util.zip.ZipEntry(n)); o.write(t.toByteArray()); o.closeEntry() }
            add("META-INF/container.xml", """<container><rootfiles><rootfile full-path="OEBPS/content.opf"/></rootfiles></container>""")
            add("OEBPS/content.opf", """<package><manifest><item href="b%20two.xhtml" id="b"/><item id="a" href="a.xhtml"/></manifest><spine><itemref idref="a"/><itemref idref="b"/></spine></package>""")
            add("OEBPS/a.xhtml", "<html><head><title>x</title></head><body><h2>Chapter 1</h2><p>It&#8217;s &amp; was <i>raining</i>.</p><p>${"More words here. ".repeat(40)}</p></body></html>")
            add("OEBPS/b two.xhtml", "<html><body><h1>Chapter 2</h1><p>Second. ${"Even more words. ".repeat(40)}</p></body></html>")
        }
        val b = BookText.parse("x.epub", z.toByteArray())
        assertEquals(listOf("Chapter 1", "Chapter 2"), b.chapters.map { it.first }); assertTrue(b.text.contains("It’s & was raining.")); assertEquals("Chapter 2", b.chapterAt(b.text.indexOf("Second")))
    }

    @Test fun chaptersFromFilesNamesAndTheCatalogue() {
        fun ch(vararg p: Pair<String, Long>, end: Long) = p.mapIndexed { i, x -> com.zapline.iptv.media.Chapter(x.first, x.second, p.getOrNull(i + 1)?.second ?: end) }
        val m = 60_000L
        val one = listOf(Track("a", "PHM.m4b", durationMs = 100 * m)); val two = listOf(Track("a", "01.mp3", durationMs = 50 * m), Track("b", "02.mp3", durationMs = 50 * m))
        val known = ch("Opening Credits" to 0, "Chapter 1: Waking" to m, end = 100 * m)
        fun info(c: List<com.zapline.iptv.media.Chapter>) = com.zapline.iptv.media.MediaInfo(chapters = c)
        // Numbered chapters in the file take the catalogue's names.
        assertEquals(listOf("Opening Credits", "Chapter 1: Waking"), Chaptering.build(one, listOf(info(ch("001" to 0, "002" to m, end = 100 * m))), known, hail).map { it.title })
        assertEquals(listOf("Prologue" to 0L, "One" to 10 * m, "Two" to 50 * m, "Three" to 60 * m), Chaptering.build(two, listOf(info(ch("Prologue" to 0, "One" to 10 * m, end = 50 * m)), info(ch("Two" to 0, "Three" to 10 * m, end = 50 * m))), null, hail).map { it.title to it.startMs })
        assertEquals(known, Chaptering.build(one, listOf(null), known, hail))
        assertEquals("a different recording's times aren't used", 3, Chaptering.build(one, listOf(null), ch("x" to 0, "y" to m, end = 160 * m), hail).size)
        assertEquals(listOf("Part 1", "Part 2"), Chaptering.build(two, listOf(null, null), null, hail).map { it.title })
        val s = Shelved(hail, two, positionMs = 70 * m, chapters = known, bookmarks = listOf(Bookmark(5, "n", "q", 1)))
        assertEquals(1 to 20 * m, s.locate(s.positionMs)); assertEquals(0.7f, s.fraction, 0.001f); assertEquals("Chapter 1: Waking", s.chapterAt(70 * m)!!.title)
        assertEquals(s, Shelved.from(JSONObject(s.json().toString())))
        assertEquals(0 to 5L, Shelved(hail, listOf(Track("a", "1"), Track("b", "2"))).locate(5))
    }

    @Test fun wikiPages() {
        val p = Wiki.parse("""<div><aside class="portable-infobox"><img src="https://static/x.png"/><div class="pi-item pi-data"><h3 class="pi-data-label pi-secondary-font">Species</h3><div class="pi-data-value pi-font">Human<sup>[1]</sup></div></div></aside><p>Short.</p><p><b>Kaladin</b> is a <a href="#">Windrunner</a> of the Knights Radiant and the son of a surgeon.<sup>[2]</sup></p></div>""", "Kaladin", "u", "s")
        assertEquals("Human", p.facts.single().second); assertEquals("Kaladin is a Windrunner of the Knights Radiant and the son of a surgeon.", p.intro); assertEquals("https://static/x.png", p.image)
        assertTrue(Wiki().guesses(radiance).let { it[0] == "https://coppermind.net" && "https://stormlightarchive.fandom.com" in it })
    }

    // ------------------------------------------------------------------------------------------ against the real services

    @Test fun live() = runBlocking {
        assumeTrue(System.getenv("ZAPLINE_LIVE") == "1")
        val a = Audible()
        val b = a.search("project hail mary").first()
        assertEquals("Project Hail Mary", b.title); assertEquals(listOf("Andy Weir"), b.authors); assertTrue(b.minutes > 900 && b.cover!!.startsWith("https"))
        assertTrue(a.browse("19378442031").size > 10); assertTrue(a.similar(b.id).isNotEmpty())
        val sl = a.series("B00HX2EXIS"); assertEquals("The Way of Kings", sl.first().title); assertTrue(sl.any { it.title == "Words of Radiance" })
        assertTrue(ChapterNames().get("B0052EFCH0", "co.uk")!!.size > 50)
        val lv = LibriVox(); val f = lv.search("war and peace tolstoy book 01")
        println(f.take(4).map { it.title to it.textUrl }); assertTrue(f.isNotEmpty())
        val t = lv.tracks("war_and_peace_01_librivox"); assertEquals(28, t.size); assertTrue(t[0].durationMs > 800_000)
        val w = Wiki().find("Kaladin", radiance); println(w); assertNotNull(w)
    }
}
