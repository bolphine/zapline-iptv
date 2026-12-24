package com.zapline.iptv.media

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** On files made by the two usual MKV makers and an MP4, each with three sound and two subtitle tracks. */
class FileTracksTest {
    private val files = listOf("ffmpeg.mkv", "mkvmerge.mkv", "film.mp4")
    private fun load(n: String) = javaClass.getResourceAsStream("/tracks/$n")!!.readBytes()
    private fun patched(b: ByteArray, l: List<Patch>) = b.copyOf().also { Patch.apply(l, it, it.size, 0) }

    @Test fun readsWhatIsInThem() { for (n in files) {
        val t = FileTracks.read(MemoryByteSource(load(n)))!!
        assertEquals(n, listOf("it", "en", "en"), t.audio.map { Languages3.two(it.lang) }); assertEquals(n, listOf("en", "de"), t.subtitles.map { Languages3.two(it.lang) })
        assertEquals(n, listOf("Dolby Digital", "Dolby Digital+", "AAC"), t.audio.map { it.codec }); assertEquals("it", Languages3.two(t.usual!!.lang))
        if (n.endsWith("mkv")) { assertEquals(listOf("Italian · Dolby Digital 5.1", "English · Dolby Digital+ mono", "English · Director's commentary · AAC mono"), t.audio.map { it.label }); assertEquals(listOf("English", "German"), t.subtitles.map { it.label }) }
    } }

    @Test fun leavesOnlyWhatWasChosen() { for (n in files) {
        val b = load(n); val t = FileTracks.read(MemoryByteSource(b))!!
        assertTrue(t.only(null, null, false).isEmpty())
        for (a in listOf(null) + t.audio) for ((s, none) in listOf<Pair<FileTrack?, Boolean>>(null to false, null to true) + t.subtitles.map { it to false }) {
            val p = t.only(a?.id, s?.id, none); val c = patched(b, p); val u = FileTracks.read(MemoryByteSource(c))!!
            assertEquals(b.size, c.size); assertTrue(p.sumOf { it.bytes.size } < 6_000)
            assertEquals(n, if (a == null) t.audio.map { it.id } else listOf(a.id), u.audio.map { it.id }); assertEquals(n, if (s != null) listOf(s.id) else if (none) emptyList() else t.subtitles.map { it.id }, u.subtitles.map { it.id })
            // The film's data still names the others, and some players give up on a number that isn't in the list.
            if (n.endsWith("mkv")) assertEquals(t.all.map { it.id }.toSet(), u.all.map { it.id }.toSet())
            assertEquals(1, u.all.count { it.kind == FileTrack.Kind.VIDEO }); if (a != null) assertEquals(a.id, u.usual!!.id); if (s != null) assertTrue(u.subtitles[0].default)
            System.getenv("TRACKS_OUT")?.let { File(it, "${n.substringBefore('.')}-a${a?.id ?: "x"}-s${s?.id ?: if (none) "none" else "x"}.${n.substringAfter('.')}").writeBytes(c) }
            // In pieces of any size, as it goes to a TV.
            val d = b.copyOf(); var i = 0; while (i < d.size) { val k = minOf(777, d.size - i); val x = d.copyOfRange(i, i + k); Patch.apply(p, x, k, i.toLong()); x.copyInto(d, i); i += k }; assertArrayEquals(c, d)
        }
    } }

    @Test fun startsWithTheRightSound() {
        val t = FileTracks.read(MemoryByteSource(load("mkvmerge.mkv")))!!
        assertEquals("Dolby Digital+", t.bestAudio(null, null, "en")!!.codec)          // not the Italian it opens with, nor the commentary
        assertEquals("it", Languages3.two(t.bestAudio(null, "ita", "en")!!.lang))      // chosen for this show before
        assertEquals("AAC", t.bestAudio("English · Director's commentary · AAC mono", "en", "en")!!.codec)
        assertEquals("it", Languages3.two(t.bestAudio(null, null, "fr")!!.lang)); assertEquals("it", Languages3.two(t.bestAudio(null, null, "")!!.lang))
    }

    @Test fun englishWheneverThereIsAny() {
        var n = 0L; fun a(lang: String, name: String = "", codec: String = "AAC", ch: Int = 6) = FileTrack(++n, FileTrack.Kind.AUDIO, lang, name, codec, ch)
        fun first(vararg l: FileTrack, usual: Int = 0) = l.indexOf(FileTracks.best(l.toList(), l[usual].id, null, null, "en"))
        assertEquals(1, first(a("ita"), a("eng"))); assertEquals(2, first(a("eng", "Commentary by the director"), a("ita"), a("en")))
        assertEquals(1, first(a("", "Italiano"), a("", "English 5.1")))                  // no tags, only names
        assertEquals(1, first(a("eng", "Русский дубляж"), a("und", "Original")))         // tagged English by mistake
        assertEquals(1, first(a("rus"), a("und"))); assertEquals(0, first(a("jpn"), a("kor")))
        assertEquals(2, first(a("fre"), a("eng", "", "Dolby TrueHD", 8), a("eng", "", "Dolby Digital")))   // one the TV knows
        assertEquals("Italian · AAC 5.1", a("", "Italiano").label); assertEquals("English · AAC 5.1", a("und", "English").label)
    }

    @Test fun otherFilesAreLeftAlone() { assertNull(FileTracks.read(MemoryByteSource(ByteArray(5_000)))); assertNull(FileTracks.read(MemoryByteSource(load("ffmpeg.mkv").copyOf(300)))) }

    @Test fun languageCodes() { assertEquals("de", Languages3.two("ger")); assertEquals("de", Languages3.two("deu")); assertEquals("pt", Languages3.two("pt-BR")); assertEquals("", Languages3.two("und")); assertEquals("Japanese", Languages3.name("jpn")); assertNull(Languages3.name(null)) }
}
