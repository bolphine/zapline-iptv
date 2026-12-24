package com.zapline.iptv.cast

import com.zapline.iptv.media.ByteSource
import com.zapline.iptv.media.Patch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile

/**
 * Passes one film from the internet (or the phone's storage) to a TV, untouched but for [patches]. Why not give the TV the link itself:
 * TVs often can't open https links or ones that redirect, debrid links run out part-way through a long evening, and a
 * server that hangs up while the film is paused would end it. Here the TV only ever sees one address that keeps working.
 */
class FileRelay(
    link: String,
    private val headers: Map<String, String> = emptyMap(),
    private val http: OkHttpClient,
    /** Gets a new link when this one is refused. Called off the main thread; null when there isn't one. */
    private val renew: (() -> Pair<String, Map<String, String>>?)? = null,
) {
    @Volatile private var link = link
    @Volatile private var head = headers
    @Volatile var size = 0L; private set
    /** By what's in the file, since many links don't say. */
    @Volatile var type = "video/x-matroska"; private set
    @Volatile var ending = "mkv"; private set
    @Volatile var subtitles: ByteArray? = null
    @Volatile var subtitlesUrl: String? = null
    /** What the TV is shown differently from the file: which tracks it has. */
    @Volatile var patches: List<Patch> = emptyList()
    private var front = ByteArray(0)

    /** For looking into the file, through the same link. */
    fun source(): ByteSource = object : ByteSource() {
        override val size: Long get() = this@FileRelay.size.takeIf { it > 0 } ?: -1
        override fun fetch(pos: Long, len: Int): ByteArray {
            if (pos == 0L && front.size == len) return front
            val end = if (size > 0) minOf(size, pos + len) else pos + len; if (end <= pos) return ByteArray(0)
            val p = openFresh(pos, end - 1); if (p.from != pos) { p.close(); throw IOException("The server can't start part-way.") }
            return fill(p, (end - pos).toInt())
        }
    }
    private fun fill(p: Part, want: Int): ByteArray { val b = ByteArray(want); var n = 0; try { while (n < want) { val k = p.body.read(b, n, want - n); if (k < 0) break; n += k } } finally { p.close() }; return if (n == want) b else b.copyOf(n) }

    private class Part(val code: Int, val from: Long, val total: Long, val body: InputStream, val close: () -> Unit)
    class Refused(val code: Int) : IOException(when (code) { 401, 403, 404, 410 -> "The link has run out."; else -> "The server answered with an error ($code)." })

    private fun open(from: Long, to: Long?): Part {
        if (link.startsWith("file:")) {
            val f = File(java.net.URI(link)); val r = RandomAccessFile(f, "r"); r.seek(from)
            return Part(206, from, f.length(), object : InputStream() { override fun read() = r.read(); override fun read(b: ByteArray, o: Int, l: Int) = r.read(b, o, l) }) { r.close() }
        }
        val q = Request.Builder().url(link).header("Range", "bytes=$from-" + (to ?: "")).header("Accept-Encoding", "identity"); head.forEach { (k, v) -> q.header(k, v) }
        val r = http.newCall(q.build()).execute()
        if (!r.isSuccessful) { r.close(); throw Refused(r.code) }
        val range = r.header("Content-Range"); val total = range?.substringAfterLast('/')?.toLongOrNull() ?: if (r.code == 200) r.body?.contentLength() ?: -1 else -1
        return Part(r.code, if (r.code == 206) range?.substringAfter("bytes ")?.substringBefore('-')?.trim()?.toLongOrNull() ?: from else 0, total, r.body!!.byteStream()) { r.close() }
    }

    /** As [open], with a new link when the old one is refused. */
    private fun openFresh(from: Long, to: Long?): Part = try { open(from, to) } catch (e: Refused) {
        if (e.code !in setOf(401, 403, 404, 410, 500, 502, 503)) throw e
        val (l, h) = synchronized(this) { renew?.invoke() } ?: throw e
        link = l; head = h; open(from, to)
    }

    /** Checks the link works and what kind of file it is, before the TV is asked to open it. */
    fun look(): FileRelay {
        val p = openFresh(0, FRONT - 1L); val b = fill(p, FRONT); val n = b.size; front = b
        size = p.total.coerceAtLeast(0)
        fun at(i: Int, s: String) = n >= i + s.length && s.indices.all { b[i + it] == s[it].code.toByte() }
        val (t, e) = when {
            n > 4 && b[0] == 0x1A.toByte() && b[1] == 0x45.toByte() && b[2] == 0xDF.toByte() -> if (String(b, 0, minOf(n, 80), Charsets.ISO_8859_1).contains("webm")) "video/webm" to "webm" else "video/x-matroska" to "mkv"
            at(4, "ftyp") -> if (at(8, "qt")) "video/quicktime" to "mov" else "video/mp4" to "mp4"
            at(0, "RIFF") && at(8, "AVI") -> "video/x-msvideo" to "avi"
            n > 188 && b[0] == 0x47.toByte() && b[188] == 0x47.toByte() -> "video/mp2t" to "ts"
            n > 196 && b[4] == 0x47.toByte() && b[196] == 0x47.toByte() -> "video/vnd.dlna.mpeg-tts" to "m2ts"
            else -> link.substringBefore('?').substringAfterLast('.', "mkv").lowercase().let { x -> Dlna.typeOf("x.$x") to (if (x.length in 2..4) x else "mkv") }
        }
        type = t; ending = e; return this
    }

    /** Answers one request from the TV. [say] writes the first lines; the film follows on [out]. */
    fun answer(range: String?, headOnly: Boolean, out: OutputStream, say: (Int, Map<String, String>) -> Unit) {
        val m = range?.let { Regex("bytes=(\\d*)-(\\d*)").find(it) }; val known = size
        val from = m?.let { val a = it.groupValues[1]; val z = it.groupValues[2]; if (a.isNotEmpty()) a.toLong() else if (known > 0 && z.isNotEmpty()) (known - z.toLong()).coerceAtLeast(0) else 0L } ?: 0L
        if (known in 1..from && m != null) return say(416, mapOf("Content-Range" to "bytes */$known", "Content-Length" to "0"))
        val to = m?.takeIf { it.groupValues[1].isNotEmpty() }?.groupValues?.get(2)?.toLongOrNull()
        val first = if (headOnly && known > 0) null else openFresh(from, if (headOnly) from else to)
        val total = first?.total?.takeIf { it > 0 } ?: known; if (total > 0) size = total
        val whole = first != null && first.code == 200 && from > 0   // a server that can't start part-way
        val start = if (whole) 0L else from; val end = if (total > 0) minOf(to ?: (total - 1), total - 1) else to ?: -1
        val h = linkedMapOf("Content-Type" to type, "Accept-Ranges" to "bytes", "transferMode.dlna.org" to "Streaming", "contentFeatures.dlna.org" to Dlna.FLAGS)
        subtitlesUrl?.let { h["CaptionInfo.sec"] = it }
        if (end >= 0) h["Content-Length"] = (end - start + 1).toString()
        if (m != null && !whole && total > 0) h["Content-Range"] = "bytes $start-$end/$total"
        say(if (m != null && !whole) 206 else 200, h)
        if (headOnly || first == null) { first?.close?.invoke(); return }
        pump(first, start, end, out)
    }

    /**
     * Reads ahead on its own thread, so a hiccup on the internet side isn't one on the TV, and picks up where it was
     * when the server hangs up (they do, when a film is paused).
     */
    private fun pump(first: Part, start: Long, end: Long, out: OutputStream) {
        val lock = Object(); val ready = ArrayDeque<ByteArray>(); var over = false; var gone = false; var sent = 0L; var why: IOException? = null
        val reader = Thread({
            var p: Part? = first; var pos = start; var fails = 0
            try {
                while (true) {
                    if (end in 0 until pos) break
                    try {
                        val q = p ?: openFresh(pos, if (end >= 0) end else null).also { p = it; if (it.from != pos) throw IOException("The server can't carry on from the middle.") }
                        val b = ByteArray(CHUNK); val n = q.body.read(b, 0, if (end >= 0) minOf(CHUNK.toLong(), end - pos + 1).toInt() else CHUNK)
                        if (n < 0) { if (end < 0) break; throw IOException("ended early") }
                        Patch.apply(patches, b, n, pos)
                        pos += n; fails = 0
                        synchronized(lock) {
                            ready.addLast(if (n == CHUNK) b else b.copyOf(n)); lock.notifyAll()
                            // A TV asks for bits all over the file when it opens one: only read far ahead once it's really playing.
                            while (!gone && ready.size >= (8 + sent / 1_000_000).coerceAtMost(AHEAD.toLong())) lock.wait()
                        }
                        if (gone) return@Thread
                    } catch (e: IOException) {
                        if (gone) return@Thread
                        runCatching { p?.close?.invoke() }; p = null
                        if (++fails > 6) { why = e; break }
                        Thread.sleep(minOf(300L * fails * fails, 5_000))
                    }
                }
            } catch (_: InterruptedException) {} finally { runCatching { p?.close?.invoke() }; synchronized(lock) { over = true; lock.notifyAll() } }
        }, "tv-relay").apply { isDaemon = true; start() }
        try {
            while (true) {
                val b = synchronized(lock) { while (ready.isEmpty() && !over) lock.wait(); ready.removeFirstOrNull().also { lock.notifyAll() } } ?: break
                out.write(b); sent += b.size
                if (synchronized(lock) { ready.isEmpty() }) out.flush()
            }
            out.flush(); why?.let { throw it }
        } finally { synchronized(lock) { gone = true; ready.clear(); lock.notifyAll() }; reader.interrupt() }
    }

    private companion object { const val CHUNK = 128 * 1024; const val AHEAD = 192; const val FRONT = 64 * 1024 }   // 24 MB
}
