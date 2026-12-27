package com.zapline.iptv.stream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A whole show in one download: the right episode has to come out of it, whatever the files are called. */
class BoxSetTest {
    private var n = 0
    private fun f(name: String, gb: Double = 3.5) = FilePicker.File(n++, name, (gb * (1L shl 30)).toLong())
    private fun pick(l: List<FilePicker.File>, s: Int, e: Int) = FilePicker.choose(l, s, e)?.name
    /** Six seasons of 13; later seasons are bigger, so picking "the biggest episode 4" shows up as the wrong season. */
    private fun set(name: (Int, Int) -> String) = (1..6).flatMap { s -> (1..13).map { e -> f(name(s, e), 3.0 + s * 0.1 + e * 0.01) } }
    private fun p(i: Int) = "%02d".format(i)

    @Test fun everyEpisodeOfEveryNaming() {
        val namings = listOf<Pair<String, (Int, Int) -> String>>(
            "S03E04 in one folder" to { s, e -> "Show S01-S06 2160p/Show.S${p(s)}E${p(e)}.Name.2160p.WEB-DL.DDP5.1.H.265-GRP.mkv" },
            "season folders, S03E04" to { s, e -> "Show/Season $s/Show S${p(s)}E${p(e)}.mkv" },
            "season folders, Episode 4" to { s, e -> "Show (1999)/Season $s/Episode $e.mkv" },
            "season folders, 04 - Name" to { s, e -> "Show Complete 2160p/Season ${p(s)}/${p(e)} - Some Name.mkv" },
            "S03 folders, E04" to { s, e -> "Show/S${p(s)}/E${p(e)}.mkv" },
            "season folders with quality, 5.1 in the file" to { s, e -> "Show/Show.S${p(s)}.2160p.HMAX.WEB-DL.DDP5.1.H.265/${p(e)}.Name.DDP5.1.H.265.mkv" },
            "3x04" to { s, e -> "Show/Show ${s}x${p(e)} Name.mkv" },
            "a number in the show's name" to { s, e -> "Brooklyn 24/Season $s/24 - ${p(e)} - Name.mkv" },
            "Series 3, 4 of 13" to { s, e -> "Show/Series $s/Show - $e of 13 (1999).mkv" },
            "double digits, 7.1 and a year" to { s, e -> "Show.1999.S${p(s)}.2160p/Show.1999.${p(e)}.2160p.TrueHD.7.1.x265.10bit.mkv" },
            "304" to { s, e -> "Show/Season $s/Show - $s${p(e)} - Name.mkv" },
        )
        val wrong = ArrayList<String>()
        for ((what, name) in namings) {
            val l = set(name)
            for (s in 1..6) for (e in 1..13) { val got = pick(l, s, e); if (got != name(s, e)) { wrong += "$what: wanted ${name(s, e)}, got $got"; } }
        }
        println("wrong: ${wrong.size}"); wrong.groupBy { it.substringBefore(':') }.forEach { (k, v) -> println("  ${v.size}  ${v.first()}") }
        assertTrue(wrong.size.toString(), wrong.isEmpty())
    }

    @Test fun oneFolderNumberedStraightThrough() {
        val l = (1..78).map { f("Show Complete/Show ${p(it)}.mkv") }
        assertEquals("Show Complete/Show 30.mkv", FilePicker.choose(l, 3, 4, absolute = 30)?.name); assertEquals("Show Complete/Show 04.mkv", FilePicker.choose(l, 1, 4, absolute = 4)?.name)
        // One season on its own: absolute number 30 isn't in it, so 4 means episode 4.
        assertEquals("Show/Show 04.mkv", FilePicker.choose((1..13).map { f("Show/Show ${p(it)}.mkv") }, 3, 4, absolute = 30)?.name)
        // "304" for season 3 episode 4, all in one folder.
        val three = (1..6).flatMap { s -> (1..13).map { e -> f("Show/Show $s${p(e)}.mkv") } }
        for (s in 1..6) for (e in 1..13) assertEquals("Show/Show $s${p(e)}.mkv", FilePicker.choose(three, s, e, absolute = (s - 1) * 13 + e)?.name)
    }

    @Test fun twoEpisodesInOneFile() {
        val l = listOf(f("Show/Season 1/Show S01E01-E02.mkv"), f("Show/Season 1/Show S01E03.mkv"), f("Show/Season 1/Show S01E04-1080p.mkv"))
        assertEquals(l[0], FilePicker.choose(l, 1, 2)); assertEquals(l[1], FilePicker.choose(l, 1, 3)); assertEquals(l[2], FilePicker.choose(l, 1, 4)); assertNull(FilePicker.choose(l, 1, 10))
    }

    @Test fun extrasAreNotEpisodes() {
        val l = set { s, e -> "Show/Season $s/${p(e)} - Name.mkv" } + f("Show/Extras/01 - Making of.mkv", 20.0) + f("Show/Season 1/Featurettes/02 - Cast.mkv", 20.0)
        assertEquals("Show/Season 1/01 - Name.mkv", pick(l, 1, 1)); assertEquals("Show/Season 1/02 - Name.mkv", pick(l, 1, 2))
    }

    @Test fun saysNoRatherThanTheWrongEpisode() {
        assertNull(pick(set { s, e -> "Show/Season $s/Episode $e.mkv" }, 7, 4))
        assertNull(pick(set { s, e -> "Show/Season $s/Episode $e.mkv" }, 2, 14))
    }

    @Test fun recognisesWhichSeasonsASetHolds() {
        val r = PickRules()
        fun ok(t: String, season: Int) = Picker.reject(Source(t, kind = Source.Kind.TORRENT, hash = "h", cached = true), r, season, 4) == null
        for (t in listOf("Show S01-S06 2160p", "Show.S01-S06.2160p.WEB-DL", "Show S01 - S06 4K", "Show Season 1-6 2160p", "Show.Seasons.1-6.2160p", "Show Seasons 1 to 6 2160p", "Show.Season.1-6.2160p", "Show S01-06 2160p",
            "Show.1999.The.Complete.Series.2160p", "Show S01 S02 S03 S04 S05 S06 2160p", "Show Season 1, 2, 3, 4, 5, 6 2160p", "Show Season 1 to Season 6", "Show S01E01-S06E21 2160p", "Show Season 1-6 Complete 2160p")) assertTrue(t, ok(t, 3))
        for (t in listOf("Show S01 COMPLETE 2160p", "Show Season 1 Complete 2160p", "Show S01 2160p", "Show S04-S06 2160p", "Show Complete Season 1 2160p")) assertTrue("not $t", !ok(t, 3))
    }

    @Test fun aSetsSizeIsNotTheEpisodes() {
        val gb = 1L shl 30
        val set = Source("Show S03E04 2160p WEB-DL", sizeBytes = 312 * gb, kind = Source.Kind.DIRECT, url = "http://a", cached = true)
        val hd = Source("Show S03E04 1080p WEB-DL", sizeBytes = 3 * gb, kind = Source.Kind.DIRECT, url = "http://b", cached = true)
        assertEquals("http://a", Picker.usable(listOf(hd, set), PickRules(), 3, 4, 55).first().url)
    }
}
