package com.zapline.iptv.media

import java.nio.charset.Charset

data class Chapter(val title: String, val startMs: Long, val endMs: Long = -1)

/** What a media file says about itself: read from its headers, so it works on a remote file in a few small requests. */
data class MediaInfo(
    val durationMs: Long = 0,
    val chapters: List<Chapter> = emptyList(),
    val title: String? = null,
    val album: String? = null,
    val artist: String? = null,
    val narrator: String? = null,
    val track: Int? = null,
    /** Embedded cover art's place in the file (offset, length), when small enough to be worth reading. */
    val cover: Pair<Long, Int>? = null,
)

/** Reads chapters, length and tags from MKV, MP4/M4B, MP3 and FLAC files. */
object MediaProbe {
    fun probe(s: ByteSource): MediaInfo {
        val head = s.read(0, 16)
        if (head.size < 12) return MediaInfo()
        return when {
            ByteSource.be(head, 0, 4) == 0x1A45DFA3L -> Mkv(s).read()
            String(head, 4, 4, Charsets.ISO_8859_1) in setOf("ftyp", "moov", "mdat", "free", "skip", "wide") -> Mp4(s).read()
            String(head, 0, 4, Charsets.ISO_8859_1) == "fLaC" -> flac(s)
            String(head, 0, 3, Charsets.ISO_8859_1) == "ID3" || (head[0].toInt() and 0xff == 0xff && head[1].toInt() and 0xe0 == 0xe0) -> Mp3(s).read()
            else -> MediaInfo()
        }.let { it.copy(chapters = tidy(it.chapters, it.durationMs)) }
    }

    /** In order, with ends filled in, and without the zero-length ones some tools write. */
    private fun tidy(l: List<Chapter>, dur: Long): List<Chapter> {
        val s = l.filter { it.startMs >= 0 && (dur <= 0 || it.startMs < dur) }.sortedBy { it.startMs }.distinctBy { it.startMs }
        return s.mapIndexed { i, c -> c.copy(title = c.title.trim().ifEmpty { "Chapter ${i + 1}" }, endMs = s.getOrNull(i + 1)?.startMs ?: dur.takeIf { it > c.startMs } ?: c.endMs) }
    }

    private fun flac(s: ByteSource): MediaInfo {
        val b = s.read(4 + 4, 18)
        if (b.size < 18) return MediaInfo()
        val rate = ((b[10].toLong() and 0xff) shl 12) or ((b[11].toLong() and 0xff) shl 4) or ((b[12].toLong() and 0xff) shr 4)
        val total = ((b[13].toLong() and 0x0f) shl 32) or ByteSource.be(b, 14, 4)
        return MediaInfo(durationMs = if (rate > 0) total * 1000 / rate else 0)
    }
}

private class Mkv(val s: ByteSource) {
    private data class El(val id: Long, val data: Long, val size: Long) { val end get() = data + size }

    private fun el(pos: Long): El? {
        val h = s.read(pos, 12)
        if (h.size < 2) return null
        val idLen = Integer.numberOfLeadingZeros(h[0].toInt() and 0xff) - 24 + 1
        if (idLen > 4 || h.size < idLen + 1) return null
        val id = ByteSource.be(h, 0, idLen)
        val f = h[idLen].toInt() and 0xff
        val szLen = Integer.numberOfLeadingZeros(f) - 24 + 1
        if (szLen > 8 || h.size < idLen + szLen) return null
        var sz = (f and (0xff shr szLen)).toLong()
        for (i in 1 until szLen) sz = (sz shl 8) or (h[idLen + i].toLong() and 0xff)
        val unknown = sz == (1L shl (7 * szLen)) - 1
        return El(id, pos + idLen + szLen, if (unknown) Long.MAX_VALUE / 4 else sz)
    }

    private inline fun each(from: Long, end: Long, f: (El) -> Boolean) {
        var p = from
        while (p < end) { val e = el(p) ?: return; if (!f(e)) return; p = e.end }
    }

    private fun uint(e: El) = ByteSource.be(s.read(e.data, e.size.toInt().coerceIn(0, 8)), 0, e.size.toInt().coerceIn(0, 8))
    private fun float(e: El) = when (e.size) { 4L -> Float.fromBits(uint(e).toInt()).toDouble(); 8L -> Double.fromBits(uint(e)); else -> 0.0 }

    fun read(): MediaInfo {
        val ebml = el(0) ?: return MediaInfo()
        val seg = el(ebml.end)?.takeIf { it.id == 0x18538067L } ?: return MediaInfo()
        val found = HashMap<Long, El>()                // sections seen on the way to the picture
        val index = HashMap<Long, Long>()              // sections the file's own index points at (often after the picture)
        each(seg.data, minOf(seg.end, seg.data + 4_000_000)) { e ->
            if (e.id == 0x1F43B675L) return@each false   // first cluster: the picture starts here
            found[e.id] = e
            if (e.id == 0x114D9B74L) each(e.data, e.end) { sk ->
                if (sk.id == 0x4DBBL) {
                    var id = 0L; var pos = -1L
                    each(sk.data, sk.end) { x -> if (x.id == 0x53ABL) id = uint(x) else if (x.id == 0x53ACL) pos = uint(x); true }
                    if (pos >= 0) index.putIfAbsent(id, seg.data + pos)
                }
                true
            }
            true
        }
        fun open(id: Long): El? = found[id] ?: index[id]?.let { el(it) }?.takeIf { it.id == id }
        var dur = 0L
        open(0x1549A966L)?.let { info ->
            var scale = 1_000_000L; var d = 0.0
            each(info.data, info.end) { x -> if (x.id == 0x2AD7B1L) scale = uint(x) else if (x.id == 0x4489L) d = float(x); true }
            dur = (d * scale / 1_000_000).toLong()
        }
        val ch = ArrayList<Chapter>()
        open(0x1043A770L)?.let { c ->
            var edition = 0
            each(c.data, c.end) { ed ->
                if (ed.id == 0x45B9L && edition++ == 0) each(ed.data, ed.end) { a ->
                    if (a.id == 0xB6L) {
                        var start = 0L; var end = -1L; var name = ""; var hidden = false
                        each(a.data, a.end) { x ->
                            when (x.id) {
                                0x91L -> start = uint(x) / 1_000_000
                                0x92L -> end = uint(x) / 1_000_000
                                0x98L -> hidden = uint(x) == 1L
                                0x80L -> each(x.data, x.end) { d -> if (d.id == 0x85L && name.isEmpty()) name = String(s.read(d.data, d.size.toInt().coerceAtMost(400)), Charsets.UTF_8); true }
                            }
                            true
                        }
                        if (!hidden) ch += Chapter(name, start, end)
                    }
                    true
                }
                true
            }
        }
        return MediaInfo(dur, ch)
    }
}

private class Mp4(val s: ByteSource) {
    private data class Box(val type: String, val data: Long, val end: Long)

    private fun box(p: Long, limit: Long): Box? {
        val h = s.read(p, 16)
        if (h.size < 8) return null
        var size = ByteSource.be(h, 0, 4)
        var head = 8
        if (size == 1L) { if (h.size < 16) return null; size = ByteSource.be(h, 8, 8); head = 16 } else if (size == 0L) size = limit - p
        if (size < head) return null
        return Box(String(h, 4, 4, Charsets.ISO_8859_1), p + head, p + size)
    }

    private fun boxes(from: Long, end: Long): List<Box> {
        val out = ArrayList<Box>()
        var p = from
        while (p + 8 <= end) { val b = box(p, end) ?: break; out += b; p = b.end }
        return out
    }
    private fun Box.kids(skip: Int = 0) = boxes(data + skip, end)
    private fun Box.kid(t: String, skip: Int = 0) = kids(skip).firstOrNull { it.type == t }

    fun read(): MediaInfo {
        val end = if (s.size > 0) s.size else Long.MAX_VALUE / 4
        val moov = boxes(0, end).firstOrNull { it.type == "moov" } ?: return MediaInfo()
        val kids = moov.kids()
        val mvhd = kids.firstOrNull { it.type == "mvhd" }
        val dur = mvhd?.let { m -> if (s.u8(m.data) == 1) s.u64(m.data + 24) * 1000 / s.u32(m.data + 20).coerceAtLeast(1) else s.u32(m.data + 16) * 1000 / s.u32(m.data + 12).coerceAtLeast(1) } ?: 0L
        val udta = kids.firstOrNull { it.type == "udta" }
        val nero = udta?.kid("chpl")?.let(::chpl).orEmpty()
        val qt = try { trackChapters(kids.filter { it.type == "trak" }) } catch (_: Exception) { emptyList() }
        // The QuickTime track has no 255-chapter limit and carries full titles: prefer whichever knows more.
        val chapters = if (qt.size >= nero.size) qt else nero
        val tags = udta?.kid("meta", 0)?.let { it.kid("ilst", 4) ?: it.kid("ilst") }?.kids().orEmpty().associateBy { it.type }
        fun data(t: String) = tags[t]?.kid("data")
        fun text(t: String) = data(t)?.let { d -> String(s.read(d.data + 8, (d.end - d.data - 8).toInt().coerceIn(0, 2000)), Charsets.UTF_8).trim().ifEmpty { null } }
        val cover = data("covr")?.let { d -> (d.data + 8) to (d.end - d.data - 8).coerceAtMost(12_000_000).toInt() }?.takeIf { it.second > 100 }
        return MediaInfo(dur, chapters, text("\u00a9nam"), text("\u00a9alb"), text("\u00a9ART") ?: text("aART"), text("\u00a9nrt") ?: text("\u00a9wrt"),
            data("trkn")?.let { d -> s.read(d.data + 8, 4).takeIf { it.size == 4 }?.let { ByteSource.be(it, 2, 2).toInt() } }?.takeIf { it > 0 }, cover)
    }

    private fun chpl(b: Box): List<Chapter> {
        val raw = s.read(b.data, (b.end - b.data).toInt().coerceIn(0, 200_000))
        if (raw.size < 6) return emptyList()
        // Version 1 has a 4-byte reserved field before the count.
        var p = if (raw[0].toInt() == 1) 8 else 4
        val n = raw[p].toInt() and 0xff; p++
        val out = ArrayList<Chapter>()
        repeat(n) {
            if (p + 9 > raw.size) return out
            val t = ByteSource.be(raw, p, 8) / 10_000; val len = raw[p + 8].toInt() and 0xff
            if (p + 9 + len > raw.size) return out
            out += Chapter(String(raw, p + 9, len, Charsets.UTF_8), t); p += 9 + len
        }
        return out
    }

    private fun trackChapters(traks: List<Box>): List<Chapter> {
        val byId = traks.associateBy { t -> t.kid("tkhd")!!.let { h -> if (s.u8(h.data) == 1) s.u32(h.data + 20) else s.u32(h.data + 12) } }
        val ref = traks.firstNotNullOfOrNull { t -> t.kid("tref")?.kid("chap")?.let { s.u32(it.data) } } ?: return emptyList()
        val mdia = byId[ref]?.kid("mdia") ?: return emptyList()
        val scale = mdia.kid("mdhd")!!.let { h -> if (s.u8(h.data) == 1) s.u32(h.data + 20) else s.u32(h.data + 12) }.coerceAtLeast(1)
        val stbl = mdia.kid("minf")?.kid("stbl")?.kids().orEmpty().associateBy { it.type }
        val stsz = stbl["stsz"] ?: return emptyList()
        val fixed = s.u32(stsz.data + 4); val count = s.u32(stsz.data + 8).toInt().coerceAtMost(3000)
        val sizes = if (fixed > 0) LongArray(count) { fixed } else s.read(stsz.data + 12, count * 4).let { b -> LongArray(b.size / 4) { ByteSource.be(b, it * 4, 4) } }
        val starts = ArrayList<Long>()
        stbl["stts"]!!.let { b ->
            var t = 0L
            for (i in 0 until s.u32(b.data + 4).toInt()) { val n = s.u32(b.data + 8 + i * 8L); val d = s.u32(b.data + 12 + i * 8L); for (k in 0 until n) { if (starts.size >= count) break; starts += t; t += d } }
        }
        val co = stbl["stco"]; val co64 = stbl["co64"]
        val chunks = if (co != null) LongArray(s.u32(co.data + 4).toInt().coerceAtMost(3000)) { s.u32(co.data + 8 + it * 4L) }
            else if (co64 != null) LongArray(s.u32(co64.data + 4).toInt().coerceAtMost(3000)) { s.u64(co64.data + 8 + it * 8L) } else return emptyList()
        val offs = LongArray(sizes.size) { -1 }
        val stsc = stbl["stsc"]!!
        val runs = (0 until s.u32(stsc.data + 4).toInt()).map { s.u32(stsc.data + 8 + it * 12L).toInt() to s.u32(stsc.data + 12 + it * 12L).toInt() }
        var smp = 0
        for (c in chunks.indices) {
            val per = runs.last { it.first <= c + 1 }.second
            var o = chunks[c]
            repeat(per) { if (smp < sizes.size) { offs[smp] = o; o += sizes[smp]; smp++ } }
        }
        return sizes.indices.mapNotNull { i ->
            if (offs[i] < 0 || i >= starts.size) return@mapNotNull null
            val b = s.read(offs[i], sizes[i].toInt().coerceIn(0, 1000))
            if (b.size < 2) return@mapNotNull null
            val n = ByteSource.be(b, 0, 2).toInt().coerceAtMost(b.size - 2)
            val utf16 = n >= 2 && b[2].toInt() and 0xff in 0xfe..0xff && b[3].toInt() and 0xff in 0xfe..0xff
            Chapter(String(b, 2, n, if (utf16) Charsets.UTF_16 else Charsets.UTF_8), starts[i] * 1000 / scale)
        }
    }
}

private class Mp3(val s: ByteSource) {
    fun read(): MediaInfo {
        var audio = 0L
        var info = MediaInfo()
        val h = s.read(0, 10)
        if (h.size == 10 && String(h, 0, 3, Charsets.ISO_8859_1) == "ID3") {
            val ver = h[3].toInt()
            val size = syncsafe(h, 6)
            audio = 10L + size
            info = tags(ver, 10L, 10L + size)
        }
        return info.copy(durationMs = duration(audio))
    }

    private fun syncsafe(b: ByteArray, o: Int) = ((b[o].toLong() and 0x7f) shl 21) or ((b[o + 1].toLong() and 0x7f) shl 14) or ((b[o + 2].toLong() and 0x7f) shl 7) or (b[o + 3].toLong() and 0x7f)

    private fun str(b: ByteArray, off: Int, len: Int): String {
        if (len <= 1) return ""
        val cs: Charset = when (b[off].toInt()) { 1 -> Charsets.UTF_16; 2 -> Charsets.UTF_16BE; 3 -> Charsets.UTF_8; else -> Charsets.ISO_8859_1 }
        return String(b, off + 1, len - 1, cs).trim('\u0000', ' ', '\uFEFF')
    }

    private fun tags(ver: Int, from: Long, end: Long): MediaInfo {
        val text = HashMap<String, String>(); val ch = ArrayList<Chapter>(); var cover: Pair<Long, Int>? = null
        fun frames(p0: Long, e: Long, on: (String, Long, Int) -> Unit) {
            var p = p0
            while (p + 10 <= e) {
                val f = s.read(p, 10); if (f.size < 10 || f[0].toInt() == 0) return
                val id = String(f, 0, 4, Charsets.ISO_8859_1)
                val n = (if (ver >= 4) syncsafe(f, 4) else ByteSource.be(f, 4, 4)).toInt()
                if (n <= 0 || p + 10 + n > e) return
                on(id, p + 10, n); p += 10 + n
            }
        }
        if (ver >= 3) frames(from, end) { id, p, n ->
            when {
                id == "CHAP" -> {
                    val b = s.read(p, minOf(n, 4000)); val z = b.indexOf(0)
                    if (z >= 0 && z + 17 <= b.size) {
                        var title = ""
                        frames(p + z + 17, p + n) { sid, sp, sn -> if (sid == "TIT2") title = str(s.read(sp, sn), 0, sn) }
                        ch += Chapter(title, ByteSource.be(b, z + 1, 4), ByteSource.be(b, z + 5, 4))
                    }
                }
                id == "APIC" && n > 200 -> {
                    val b = s.read(p, 300); var z = 1
                    while (z < b.size && b[z].toInt() != 0) z++
                    z += 2
                    val wide = b[0].toInt() in 1..2
                    while (z < b.size - 1 && !(b[z].toInt() == 0 && (!wide || b[z + 1].toInt() == 0))) z += if (wide) 2 else 1
                    z += if (wide) 2 else 1
                    if (z < b.size) cover = (p + z) to (n - z)
                }
                id.startsWith("T") && n < 4000 -> text[id] = str(s.read(p, n), 0, n)
            }
        }
        return MediaInfo(0, ch, text["TIT2"], text["TALB"], text["TPE1"], text["TCOM"], text["TRCK"]?.substringBefore('/')?.trim()?.toIntOrNull(), cover)
    }

    /** From the first frame: the VBR header's frame count when there is one, otherwise the bitrate and size. */
    private fun duration(start: Long): Long {
        val b = s.read(start, 8192)
        var i = 0
        while (i + 4 < b.size) {
            if (b[i].toInt() and 0xff == 0xff && b[i + 1].toInt() and 0xe0 == 0xe0) {
                val v = (b[i + 1].toInt() shr 3) and 3; val layer = (b[i + 1].toInt() shr 1) and 3
                val br = (b[i + 2].toInt() shr 4) and 15; val sr = (b[i + 2].toInt() shr 2) and 3
                if (v != 1 && layer == 1 && br in 1..14 && sr != 3) {
                    val mpeg1 = v == 3
                    val rate = intArrayOf(44100, 48000, 32000)[sr] shr (when (v) { 3 -> 0; 2 -> 1; else -> 2 })
                    val kbps = (if (mpeg1) intArrayOf(32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320) else intArrayOf(8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160))[br - 1]
                    val mono = (b[i + 3].toInt() shr 6) and 3 == 3
                    val x = i + 4 + (if (mpeg1) (if (mono) 17 else 32) else (if (mono) 9 else 17))
                    val per = if (mpeg1) 1152L else 576L
                    if (x + 12 <= b.size) {
                        val tag = String(b, x, 4, Charsets.ISO_8859_1)
                        if ((tag == "Xing" || tag == "Info") && b[x + 7].toInt() and 1 == 1) return ByteSource.be(b, x + 8, 4) * per * 1000 / rate
                    }
                    if (i + 4 + 32 + 18 <= b.size && String(b, i + 36, 4, Charsets.ISO_8859_1) == "VBRI") return ByteSource.be(b, i + 36 + 14, 4) * per * 1000 / rate
                    return if (s.size > 0) (s.size - start) * 8 / kbps else 0
                }
            }
            i++
        }
        return 0
    }
}
