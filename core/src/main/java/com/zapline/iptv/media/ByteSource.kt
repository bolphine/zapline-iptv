package com.zapline.iptv.media

import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/** Random access to a file that may be on a server: headers and chapter tables are read without downloading the rest. */
abstract class ByteSource {
    /** Total size, or -1 until known. */
    abstract val size: Long
    protected abstract fun fetch(pos: Long, len: Int): ByteArray
    open val blockSize: Int = 64 * 1024

    private val blocks = object : LinkedHashMap<Long, ByteArray>(32, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<Long, ByteArray>) = size > 48
    }

    /** Up to [len] bytes at [pos]; shorter at the end of the file. */
    @Synchronized fun read(pos: Long, len: Int): ByteArray {
        if (len <= 0 || (size in 0..pos)) return ByteArray(0)
        if (len > blockSize * 4) return fetch(pos, len)
        val out = java.io.ByteArrayOutputStream(len)
        var at = pos
        val end = pos + len
        while (at < end) {
            val b = at / blockSize
            val block = blocks.getOrPut(b) { fetch(b * blockSize, blockSize) }
            val off = (at - b * blockSize).toInt()
            if (off >= block.size) break
            val n = minOf((end - at).toInt(), block.size - off)
            out.write(block, off, n)
            at += n
            if (block.size < blockSize) { if (at >= b * blockSize + block.size) break }
        }
        return out.toByteArray()
    }

    fun u8(pos: Long) = read(pos, 1).let { if (it.isEmpty()) throw IOException("End of file") else it[0].toInt() and 0xff }
    fun u32(pos: Long): Long { val b = read(pos, 4); if (b.size < 4) throw IOException("End of file"); return be(b, 0, 4) }
    fun u64(pos: Long): Long { val b = read(pos, 8); if (b.size < 8) throw IOException("End of file"); return be(b, 0, 8) }

    companion object {
        fun be(b: ByteArray, off: Int, n: Int): Long { var v = 0L; for (i in 0 until n) v = (v shl 8) or (b[off + i].toLong() and 0xff); return v }
    }
}

class FileByteSource(file: File) : ByteSource(), java.io.Closeable {
    private val raf = RandomAccessFile(file, "r")
    override val size: Long = raf.length()
    override fun fetch(pos: Long, len: Int): ByteArray {
        if (pos >= size) return ByteArray(0)
        val b = ByteArray(minOf(len.toLong(), size - pos).toInt())
        raf.seek(pos); raf.readFully(b)
        return b
    }
    override fun close() = raf.close()
}

class MemoryByteSource(private val data: ByteArray) : ByteSource() {
    override val size: Long get() = data.size.toLong()
    override fun fetch(pos: Long, len: Int): ByteArray =
        if (pos >= data.size) ByteArray(0) else data.copyOfRange(pos.toInt(), minOf(data.size.toLong(), pos + len).toInt())
}

class HttpByteSource(private val http: OkHttpClient, private val url: String, private val headers: Map<String, String> = emptyMap(),
                     private val agent: String = "Zapline/1.0") : ByteSource() {
    override var size: Long = -1; private set

    override fun fetch(pos: Long, len: Int): ByteArray {
        val last = if (size > 0) minOf(size - 1, pos + len - 1) else pos + len - 1
        if (last < pos) return ByteArray(0)
        val req = Request.Builder().url(url).header("Range", "bytes=$pos-$last").header("User-Agent", agent)
            .apply { headers.forEach { (k, v) -> header(k, v) } }.build()
        http.newCall(req).execute().use { r ->
            if (r.code == 416) return ByteArray(0)
            // A server that ignores Range would send the whole film: only acceptable for the very start.
            if (r.code != 206 && !(r.code == 200 && pos == 0L)) throw IOException("HTTP ${r.code}")
            r.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull()?.let { size = it }
            if (r.code == 200) r.header("Content-Length")?.toLongOrNull()?.let { size = it }
            val src = r.body?.source() ?: return ByteArray(0)
            val want = (last - pos + 1)
            src.request(want)
            return src.buffer.readByteArray(minOf(src.buffer.size, want))
        }
    }
}
