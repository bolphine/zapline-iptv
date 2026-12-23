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
        assertEquals(listOf("harry potter and the philosopher's stone rowling", "harry potter and the philosopher's stone", "harry potter and the stone rowling"), Matcher.queries(b("Harry Potter and the Philosopher’s Stone (Unabridged)", "J.K. Rowling")))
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
        val r = runBlocking { BookFinder(TorBox({ "" }), { false }, { listOf(BookAddon("$b/manifest.json")) }, { emptyList() }, grace = 300).first(Book("librivox:x", "The Art of War", authors = listOf("Sun Tzu"), archive = "x")) }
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

    // ------------------------------------------------------------------------------------------ editions

    private fun iron(t: String = "Iron Gold", id: String = t, by: String = "Pierce Brown", min: Int = 680, r: Int = 10, sub: String? = null) = Book(id, t, sub, authors = listOf(by), minutes = min, ratings = r, language = "english")
    private val part1 = iron("Iron Gold (Part 1 of 2) (Dramatized Adaptation)"); private val part2 = iron("Iron Gold (Part 2 of 2) (Dramatized Adaptation)"); private val plain = iron(min = 1403)
    private fun copy(t: String) = Copy(t, Copy.Kind.ADDON, "x", ready = true, ref = t)

    @Test fun tellsEditionsApart() {
        assertEquals(Edition(true, 1, 2), part1.edition); assertEquals("Dramatised · part 1 of 2", part1.edition.label); assertEquals("Iron Gold", part1.name); assertNull(plain.edition.label)
        assertEquals(Edition(true, 1, 5), Edition.of("The.Way.of.Kings.1.of.5.Dramatized.Adaptation")); assertEquals(Edition(true), Edition.of("Iron Gold Parts 1-2 [GraphicAudio]")); assertEquals(Edition(true), Edition.of("Iron Gold [Graphic Audio] 1-2 of 2"))
        assertEquals(Edition(true, 2), Edition.of("Iron Gold Part 2 (Dramatised)")); assertEquals(Edition(), Edition.of("Morning Star - Red Rising Book 3 of 6")); assertEquals(Edition(), Edition.of("Henry IV Part 1"))
        assertTrue(Book("x", "Good Omens", "The BBC Radio 4 dramatisation").edition.dramatised); assertEquals(Edition(), Edition.of("03 of 40"))
    }

    /** The dramatised parts used to vanish as "duplicates" of the plain reading. */
    @Test fun searchKeepsEveryEdition() {
        val other = iron("Red Rising", r = 99); val fromApple = listOf(iron("Iron Gold (1 of 2) [Dramatized Adaptation]", "apple:1"), iron("Dark Age (1 of 3) [Dramatized Adaptation]", "apple:2"), iron("Goldilocks", "apple:3", "Someone"))
        assertEquals(listOf(plain, part1, part2, other), Shop.merge("iron gold", listOf(part2, plain, other, part1), fromApple))
        assertEquals(listOf(part1, part2, plain, other), Shop.merge("Iron Gold dramatized", listOf(part2, plain, other, part1)))
        assertEquals(listOf(plain, part1, part2, other), Shop.merge("iron gold pierce brown", listOf(other, part2, part1, plain), fromApple))
        // What the first shop doesn't have comes from the second.
        assertEquals(listOf("The Way of Kings", "The Way of Kings (1 of 5) [Dramatized Adaptation]"), Shop.merge("way of kings", listOf(iron("The Way of Kings", by = "Brandon Sanderson")), listOf(iron("The Way of Kings (1 of 5) [Dramatized Adaptation]", by = "Brandon Sanderson"))).map { it.title })
    }

    @Test fun readsApplesNames() {
        val b = Apple.parse(JSONObject("""{"collectionId":1768107473,"artistName":"Pierce Brown","collectionName":"Iron Gold (1 of 2) [Dramatized Adaptation] : Red Rising Saga 4 (Red Rising)","artworkUrl100":"https://a/100x100bb.jpg","releaseDate":"2024-11-21T08:00:00Z"}"""))!!
        assertEquals("Iron Gold (1 of 2) [Dramatized Adaptation]", b.title); assertEquals("Red Rising Saga 4 (Red Rising)", b.subtitle); assertEquals(part1.editionKey, b.editionKey); assertEquals("https://a/600x600bb.jpg", b.cover)
        val d = Apple.parse(JSONObject("""{"collectionId":2,"artistName":"Pierce Brown","collectionName":"Dark Age (Red Rising) (Unabridged)"}"""))!!; assertEquals("Dark Age", d.title); assertEquals("Red Rising", d.subtitle)
    }

    @Test fun onlyTheEditionAskedForIsPlayed() {
        val l = listOf("Iron Gold - Pierce Brown M4B", "Iron Gold (Part 2 of 2) (Dramatized Adaptation) - Pierce Brown", "Iron Gold (Part 1 of 2) (Dramatized Adaptation) - Pierce Brown", "Iron Gold [GraphicAudio] - Pierce Brown", "Red Rising - Pierce Brown").map(::copy)
        fun best(b: Book) = Matcher.rank(l, b).filter { it.reason == null }.map { l.indexOf(it.copy) }
        assertEquals(listOf(0), best(plain)); assertEquals(listOf(2, 3), best(part1)); assertEquals(listOf(1, 3), best(part2))
        assertEquals("Not the dramatised version", Matcher.reject(l[0], part1)); assertEquals("The dramatised version", Matcher.reject(l[3], plain)); assertEquals("Part 2, not part 1", Matcher.reject(l[1], part1))
        assertTrue(Matcher.queries(part1).containsAll(listOf("iron gold brown", "iron gold dramatized", "iron gold graphic audio")))
        // A set of both parts, opened as part 2, plays part 2.
        fun e(vararg p: String) = p.mapIndexed { i, s -> Matcher.Entry(i, s, 100) }
        assertEquals(listOf(2, 3), Matcher.pick(e("Iron Gold/Iron Gold 1 of 2/01.mp3", "Iron Gold/Iron Gold 1 of 2/02.mp3", "Iron Gold/Iron Gold 2 of 2/01.mp3", "Iron Gold/Iron Gold 2 of 2/02.mp3"), part2).map { it.id })
        assertEquals(2, Matcher.pick(e("IG/01 of 02.mp3", "IG/02 of 02.mp3"), iron("Iron Gold [Dramatized Adaptation]")).size)
    }

    @Test fun titlesWithAColonKeepTheirOwnWords() {
        assertEquals("The Return of the King", Matcher.short(Book("x", "The Lord of the Rings: The Return of the King", series = listOf(Series("s", "The Lord of the Rings", "3")))))
        assertEquals("BBC Radio Drama Collection", Matcher.short(Book("x", "Terry Pratchett: BBC Radio Drama Collection", authors = listOf("Terry Pratchett"))))
        assertEquals("Dune", Matcher.short(Book("x", "Dune: Book One in the Dune Chronicles", series = listOf(Series("s", "Dune", "1"))))); assertEquals("Atomic Habits", Matcher.short(Book("x", "Atomic Habits: An Easy & Proven Way")))
    }

    @Test fun aListingNoShopHasBecomesABook() {
        val whole = Listing.book(copy("Iron Gold (Dramatized Adaptation) [GraphicAudio] - Pierce Brown").copy(hash = "a".repeat(40)), listOf(plain.copy(cover = "c"), part1, part2))
        assertEquals("Iron Gold (Dramatised)", whole.title); assertEquals(listOf("Pierce Brown"), whole.authors); assertEquals(1360, whole.minutes); assertTrue(whole.id.startsWith("own:")); assertNull(Matcher.reject(copy("Iron Gold (Dramatized Adaptation) [GraphicAudio] - Pierce Brown"), whole))
        // The very edition a shop lists is that book, with its length and chapters.
        assertEquals(part2, Listing.book(copy("Iron Gold (Part 2 of 2) (Dramatized Adaptation) - Pierce Brown"), listOf(plain, part1, part2)))
        val odd = Listing.book(copy("Some Fan Drama - Jane Doe [MP3] [64 Kbps]").copy(cover = "http://c"), listOf(plain)); assertEquals("Some Fan Drama", odd.title); assertEquals(listOf("Jane Doe"), odd.authors); assertEquals("http://c", odd.cover)
    }

    /** BusTAudioBooks cuts "[Dramatized Adaptation] [Part 2 of 2]" out of names, and gives a page at a time. */
    @Test fun findsPartTwoWhateverTheAddonCallsIt() {
        fun meta(raw: String, i: Int): String { val id = "tbab:" + java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(JSONObject().put("h", "%040x".format(i)).put("n", raw).toString().toByteArray()); return JSONObject().put("id", id).put("type", "audiobook").put("name", raw.replace(Regex("\\[[^\\]]*\\]"), "").replace(Regex("\\s+"), " ").trim()).put("description", "⚡ Instant · 600 MB").toString() }
        val one = (listOf("Iron Gold [Dramatized Adaptation] [Part 1 of 2] - Pierce Brown") + (1..11).map { "Iron Gold $it - Pierce Brown [MP3]" }).mapIndexed { i, r -> meta(r, i + 1) }
        val two = listOf(meta("Iron Gold [Dramatized Adaptation] [Part 2 of 2] - Pierce Brown [M4B]", 99)); val asked = java.util.Collections.synchronizedList(ArrayList<String>())
        val s = MockWebServer(); s.dispatcher = object : Dispatcher() { override fun dispatch(request: RecordedRequest): MockResponse { val p = request.path!!; return when {
            p.endsWith("manifest.json") -> MockResponse().setBody("""{"name":"Bust","catalogs":[{"type":"audiobook","id":"s","extra":[{"name":"search"},{"name":"skip"}]}]}""")
            "/catalog/" in p -> { asked += p.substringAfter("search="); MockResponse().setBody("""{"metas":[${(if ("skip=12" in p) two else one).joinToString(",")}]}""") }
            else -> MockResponse().setResponseCode(404) } } }
        val b = s.url("/").toString().trimEnd('/'); val a = BookAddon("$b/manifest.json"); val f = BookFinder(TorBox({ "" }), { false }, { listOf(a) }, { emptyList() }, LibriVox(archive = "$b/ia", librivox = b))
        runBlocking {
            assertEquals("Iron Gold [Dramatized Adaptation] [Part 2 of 2] - Pierce Brown [M4B]", f.first(part2).best!!.name)
            assertEquals(listOf("iron%20gold%20brown.json", "iron%20gold%20brown&skip=12.json"), asked.toList())
            // The other part was in the same answer: nothing more is asked.
            assertEquals("Iron Gold [Dramatized Adaptation] [Part 1 of 2] - Pierce Brown", f.first(part1).best!!.name); assertEquals(2, asked.size)
        }
        s.shutdown()
    }

    /** A thousand known books have to be sifted between two letters being typed. */
    @Test fun siftingIsQuick() {
        val l = (1..1000).map { iron("Some Title Number $it: A Novel of the Sea (Part ${it % 3 + 1} of 3) [Dramatized Adaptation]", "b$it", "Author ${it % 90} Surname${it % 90}") }
        Shop.merge("some title", l); val t = System.nanoTime(); repeat(20) { Shop.merge("some title number", l) }; val ms = (System.nanoTime() - t) / 20e6
        println("SIFTING 1000 BOOKS: %.1f ms".format(ms)); assertTrue("$ms ms", ms < 40)
    }

    /** Answers show as they come, playing starts with the first good one, and the same question isn't sent twice. */
    @Test fun answersArriveAsTheyCome() {
        val hits = java.util.concurrent.atomic.AtomicInteger(); val s = MockWebServer()
        s.dispatcher = object : Dispatcher() { override fun dispatch(request: RecordedRequest): MockResponse { val p = request.path!!; return when {
            p.endsWith("manifest.json") -> MockResponse().setBody("""{"name":"${if ("/slow" in p) "Slow" else "Quick"}","catalogs":[{"type":"audiobook","id":"s","extra":[{"name":"search"}]}]}""")
            p.startsWith("/slow/catalog") -> MockResponse().setHeadersDelay(3, java.util.concurrent.TimeUnit.SECONDS).setBody("""{"metas":[]}""")
            p.startsWith("/quick/catalog") -> { hits.incrementAndGet(); MockResponse().setHeadersDelay(200, java.util.concurrent.TimeUnit.MILLISECONDS).setBody("""{"metas":[{"id":"x:1","type":"audiobook","name":"Iron Gold (Part 1 of 2) (Dramatized Adaptation) - Pierce Brown","description":"⚡ Instant","poster":"http://p/1.jpg"},{"id":"x:2","type":"audiobook","name":"Iron Gold - Pierce Brown","description":"⚡ Instant"}]}""") }
            else -> MockResponse().setBody("""{"response":{"docs":[]}}""") } } }
        val b = s.url("/").toString().trimEnd('/')
        val f = BookFinder(TorBox({ "" }), { false }, listOf(BookAddon("$b/quick/manifest.json"), BookAddon("$b/slow/manifest.json")).let { l -> { l } }, { emptyList() }, LibriVox(archive = "$b/ia", librivox = b))
        runBlocking {
            val t = System.currentTimeMillis()
            val a = f.first(part1); assertTrue(System.currentTimeMillis() - t < 2_000); assertTrue("Part 1" in a.best!!.title); assertEquals("http://p/1.jpg", a.best!!.cover)
            val n = hits.get(); assertTrue(f.first(part1).best != null); assertEquals(n, hits.get())
            val steps = ArrayList<Look>(); f.look("Iron Gold!").collect { steps += it }
            assertEquals(2, steps.last().copies.size); assertTrue(steps.last().waiting.isEmpty()); assertTrue(steps.any { it.copies.size == 2 && it.waiting == listOf("Slow") })
        }
        s.shutdown()
    }

    /** The real shops, with the book this was built for. */
    @Test fun ironGoldForReal() { assumeTrue(System.getenv("ZAPLINE_LIVE") == "1"); runBlocking {
        val a = Audible(region = "co.uk"); val l = Shop.merge("iron gold", a.search("iron gold", 40)); val by = l.filter { "Pierce Brown" in it.authors }
        assertEquals(listOf(null, "Dramatised · part 1 of 2", "Dramatised · part 2 of 2"), l.take(3).map { it.edition.label }); assertTrue(by.size >= 4)
        assertTrue(a.recall("iron go").any { it.edition.part == 1 })
        val k = runCatching { Apple().search("way of kings dramatized", "co.uk") }.getOrNull() ?: return@runBlocking
        assertEquals(5, Shop.merge("way of kings", a.search("way of kings", 40), k).count { it.edition.dramatised && it.name == "The Way of Kings" })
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

    // ---- the assistant ----

    private val setup = Assistant.Setup("", "k", "claude-sonnet-5-6")

    @Test fun readsASceneWhileItsStillArriving() {
        val t = "NOW: Lyria is in the market on Luna. Philippe is teasing her.\nTALKING: Philippe\nWHO: Kobachi | gadget maker Ephraim buys from | haggling over price\nWHO: **Lyria** | Red from the Mars camps, now a servant\nWORD: Sovereign | elected leader of the Republic\nSURE: low"
        val s = Guide.parse(t)
        assertEquals("Lyria is in the market on Luna. Philippe is teasing her.", s.now); assertEquals("Philippe", s.talking); assertTrue(s.unsure)
        assertEquals(listOf(Guide.Person("Kobachi", "Gadget maker Ephraim buys from", "Haggling over price"), Guide.Person("Lyria", "Red from the Mars camps, now a servant")), s.people); assertEquals(listOf("Sovereign" to "Elected leader of the Republic"), s.words)
        // At every point on the way, what's shown is a beginning of the answer and never a stray key.
        for (i in 0..t.length) Guide.parse(t.take(i)).let { p -> assertTrue("$i: ${p.now}", s.now.startsWith(p.now)); assertTrue(p.people.size <= 2) }
        // One that ignores the shape is still readable.
        assertEquals("They are on Luna. It is night.", Guide.parse("They are on Luna.\nIt is night.").now); assertNull(Guide.parse("NOW: x\nTALKING: unknown").talking)
    }

    @Test fun tellsTheAssistantWhereYouAre() {
        val p2 = part2.copy(series = listOf(Series("s", "Red Rising", "4"))); val m = Memory().apply { (0..9).forEach { add(Heard(it * 28_000L, (it + 1) * 28_000L, "Darrow spoke to Sevro about number $it. " + "The ship was quiet and cold that night. ".repeat(8))) } }
        val c = Guide.context(Place(p2, 2 * 3_600_000L, 8 * 3_600_000L, "Chapter 9", 9, 30, listOf("Red Rising", "Golden Son")), m.story(280_000), 5_000, 600, Guide.Notes(listOf("Kobachi", "Darrow"), "The plot.", listOf("Kobachi" to "A maker."), listOf("Kabatchy" to "Kobachi")))
        for (x in listOf("Iron Gold by Pierce Brown (Red Rising, book 4)", "part 2 of 2", "25% through this recording", "about 62% through the whole novel", "Chapter 9 (9 of 30", "Golden Son", "\"Kabatchy\" is probably Kobachi", "WIKI NOTES ON KOBACHI", "THE LAST FEW MINUTES")) assertTrue("$x\n$c", x in c)
        assertTrue("earlier" , c.indexOf("number 3") in 0 until c.indexOf("THE LAST FEW MINUTES")); assertTrue(c.length < 9_000)
        assertTrue("not heard anything after this place" in Guide.system(true)); assertTrue("Use nothing you know" in Guide.system(false)); assertFalse("ONE RULE" in Guide.system(true, spoil = true))
    }

    @Test fun talksToBothKindsOfService() = runBlocking {
        val (u, b) = Assistant.request(setup, "sys", "CONTEXT", listOf(Assistant.Turn(true, "q1"), Assistant.Turn(false, "a1"), Assistant.Turn(true, "q2")))
        assertEquals("https://api.anthropic.com/v1/messages", u); assertEquals("low", b.getJSONObject("output_config").getString("effort")); assertTrue(b.getInt("max_tokens") >= 4_000)
        val first = b.getJSONArray("messages").getJSONObject(0).getJSONArray("content"); assertEquals("ephemeral", first.getJSONObject(0).getJSONObject("cache_control").getString("type")); assertEquals("q1", first.getJSONObject(1).getString("text")); assertEquals(3, b.getJSONArray("messages").length()); assertFalse(b.has("temperature"))
        assertFalse(Assistant.request(setup.copy(model = "claude-3-5-haiku-20241022"), "s", null, listOf(Assistant.Turn(true, "q"))).second.has("output_config"))
        val s = MockWebServer(); val base = s.url("/v1").toString()
        s.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody("data: {\"choices\":[{\"delta\":{\"role\":\"assistant\"}}]}\n\ndata: {\"choices\":[{\"delta\":{\"content\":\"Hel\"}}]}\n\ndata: {\"choices\":[{\"delta\":{\"content\":\"lo\"}}]}\n\ndata: [DONE]\n\n"))
        val steps = ArrayList<String>(); assertEquals("Hello", Assistant().talk(Assistant.Setup(base, "k", "m"), "s", "c", listOf(Assistant.Turn(true, "q"))) { steps += it }); assertEquals(listOf("Hel", "Hello"), steps)
        assertEquals("c\n\nq", JSONObject(s.takeRequest().body.readUtf8()).getJSONArray("messages").getJSONObject(1).getString("content"))
        s.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody("""{"choices":[{"message":{"content":"Plain"}}]}""")); assertEquals("Plain", Assistant().ask(Assistant.Setup(base, "k", "m"), "s", "q"))
        s.enqueue(MockResponse().setResponseCode(401).setBody("{}")); assertEquals("The AI service didn't accept your key.", runCatching { Assistant().ask(Assistant.Setup(base, "k", "m"), "s", "q") }.exceptionOrNull()!!.message)
        // Claude's own stream, with thinking in front, reached through a stand-in.
        val http = okhttp3.OkHttpClient.Builder().addInterceptor { c -> c.proceed(c.request().newBuilder().url(s.url("/claude")).build()) }.build(); val claude = Assistant(http)
        fun ev(o: String) = "event: x\ndata: $o\n\n"
        s.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream; charset=utf-8").setBody(ev("""{"type":"message_start","message":{}}""") + ev("""{"type":"content_block_delta","index":0,"delta":{"type":"thinking_delta","thinking":"hmm"}}""") + ev("""{"type":"ping"}""") + ev("""{"type":"content_block_delta","index":1,"delta":{"type":"text_delta","text":"He is "}}""") + ev("""{"type":"content_block_delta","index":1,"delta":{"type":"text_delta","text":"Kobachi."}}""") + ev("""{"type":"message_delta","delta":{"stop_reason":"end_turn"}}""")))
        assertEquals("He is Kobachi.", claude.ask(setup, "s", "q")); s.takeRequest(); s.takeRequest(); s.takeRequest().let { assertEquals("k", it.getHeader("x-api-key")) }
        s.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(ev("""{"type":"error","error":{"type":"overloaded_error","message":"Overloaded"}}"""))); assertEquals("The AI service is busy. Try again in a moment.", runCatching { claude.ask(setup, "s", "q") }.exceptionOrNull()!!.message)
        s.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(ev("""{"type":"message_delta","delta":{"stop_reason":"max_tokens"}}"""))); assertTrue(runCatching { claude.ask(setup, "s", "q") }.exceptionOrNull()!!.message!!.contains("ran out of room"))
        // A model that doesn't know the effort setting is asked again without it.
        s.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":{"message":"output_config.effort: not supported"}}""")); s.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(ev("""{"type":"content_block_delta","delta":{"type":"text_delta","text":"ok"}}""")))
        assertEquals("ok", claude.ask(setup, "s", "q")); s.shutdown()
    }

    /** The name this was built for, from the real wiki. */
    @Test fun knowsWhoKabatchyIs() { assumeTrue(System.getenv("ZAPLINE_LIVE") == "1"); runBlocking {
        val w = Wiki(); val r = w.roster(part2.copy(series = listOf(Series("s", "Red Rising", "4"))))!!
        assertTrue(r.here.size > 60 && r.all.size > 300)
        fun who(h: String) = r.meant(h).firstOrNull()
        assertEquals(listOf("Kobachi", "Lorn au Arcos", "Sevro au Barca", "Lysander au Lune", "Cassius au Bellona", "Lyria of Lagalos", "Dido au Raa", "Kavax au Telemanus"), listOf("Kabatchy", "Lornau Arcos", "Severo", "Lisander", "Cassius", "Liria", "Dido", "Kavaks").map(::who))
        assertNull(who("Captain")); assertNull(who("Monday")); assertNull(who("Darrell"))
        val t = w.words(r, "Kobachi")!!; println("KOBACHI PAGE ${t.length} chars"); assertTrue(t.length > 100 && '<' !in t && "Ephraim" in t)
        assertTrue((w.words(r, "Iron Gold", 6_000)?.length ?: 0).also { println("PLOT $it chars") } > 300)
        assertEquals(r.all, Wiki.Roster.from(JSONObject(r.json().toString())).all)
    } }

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
        assertTrue(Guide.context(Place(hail, 1, 2), s, 50_000).let { "Tobias Harker" in it && "blacksmith" in it && "killed" !in it })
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
