package com.zapline.books

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.FileDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** Working web links for tracks. Debrid links stop working after a few hours, so they're fetched when needed and refetched when refused. */
class Links(private val finder: BookFinder) {
    private val known = ConcurrentHashMap<String, Pair<String, Long>>()
    fun get(t: Track): String {
        if (!t.where.startsWith("torbox:")) return t.where
        known[t.where]?.takeIf { System.currentTimeMillis() - it.second < 2 * 3600_000L }?.let { return it.first }
        return runBlocking { finder.link(t) }.also { known[t.where] = it to System.currentTimeMillis() }
    }
    fun forget(t: Track) { known.remove(t.where) }
}

/**
 * Where the player (and the recogniser) read audio from: the downloaded file when there is one, otherwise the web
 * through a cache on the phone. Everything uses addresses like zbook://<book>/<track number>.
 */
@OptIn(UnstableApi::class)
object Audio {
    fun uri(bookId: String, track: Int): Uri = Uri.Builder().scheme("zbook").authority("b").appendPath(bookId).appendPath(track.toString()).build()
    fun of(uri: Uri): Pair<Shelved, Int>? { val s = uri.pathSegments; return Graph.shelf.get(s.getOrNull(0) ?: return null)?.let { it to (s.getOrNull(1)?.toIntOrNull() ?: return null) } }

    private var cache: SimpleCache? = null
    @Synchronized private fun cache(ctx: Context) = cache ?: SimpleCache(File(ctx.cacheDir, "audio"), LeastRecentlyUsedCacheEvictor(700L shl 20), StandaloneDatabaseProvider(ctx)).also { cache = it }

    fun factory(ctx: Context): DataSource.Factory {
        val web = DataSource.Factory { BookSource() }
        val cached = CacheDataSource.Factory().setCache(cache(ctx)).setUpstreamDataSourceFactory(web).setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
            .setCacheKeyFactory { d -> of(d.uri)?.let { (s, i) -> safeName(s.book.id) + ":" + (s.tracks.getOrNull(i)?.let { t -> t.where.hashCode().toString() + ":" + t.size } ?: i) } ?: d.uri.toString() }
        return DataSource.Factory { Chooser(cached.createDataSource()) }
    }

    /** Downloaded files play from the phone, everything else goes through the cache. */
    private class Chooser(private val net: DataSource) : DataSource {
        private val file = FileDataSource()
        private var cur: DataSource? = null
        override fun addTransferListener(l: TransferListener) { net.addTransferListener(l); file.addTransferListener(l) }
        override fun open(d: DataSpec): Long {
            val (s, i) = of(d.uri) ?: throw IOException("This book isn't on your shelf any more.")
            val f = Graph.downloads.file(s, i)
            return if (f != null) { cur = file; file.open(d.buildUpon().setUri(Uri.fromFile(f)).build()) } else { cur = net; net.open(d) }
        }
        override fun read(b: ByteArray, o: Int, n: Int) = cur!!.read(b, o, n)
        override fun getUri() = cur?.uri
        override fun getResponseHeaders() = cur?.responseHeaders ?: emptyMap()
        override fun close() { cur?.close(); cur = null }
    }

    private class BookSource : DataSource {
        private var http: HttpDataSource? = null
        private val listeners = ArrayList<TransferListener>()
        private var asked: Uri? = null
        override fun addTransferListener(l: TransferListener) { listeners += l }
        override fun open(d: DataSpec): Long {
            val (s, i) = of(d.uri) ?: throw IOException("This book isn't on your shelf any more.")
            val t = s.tracks.getOrNull(i) ?: throw IOException("This part is missing.")
            asked = d.uri
            var tried = false
            while (true) {
                val url = try { Graph.links.get(t) } catch (e: IOException) { throw HttpDataSource.HttpDataSourceException(e.message ?: "No connection", e, d, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, HttpDataSource.HttpDataSourceException.TYPE_OPEN) }
                val h = OkHttpDataSource.Factory(Web.client).setUserAgent(Web.AGENT).createDataSource()
                t.headers.forEach { (k, v) -> h.setRequestProperty(k, v) }
                listeners.forEach(h::addTransferListener)
                try { val n = h.open(d.buildUpon().setUri(url).build()); http = h; return n }
                catch (e: HttpDataSource.InvalidResponseCodeException) {
                    h.close()
                    // The link has gone stale: get a new one, once.
                    if (!tried && e.responseCode != 416 && t.where.startsWith("torbox:")) { tried = true; Graph.links.forget(t); continue }
                    throw e
                }
            }
        }
        override fun read(b: ByteArray, o: Int, n: Int) = http!!.read(b, o, n)
        override fun getUri() = asked
        override fun getResponseHeaders() = http?.responseHeaders ?: emptyMap()
        override fun close() { http?.close(); http = null }
    }

    /** The same bytes for Android's own audio decoder, used by the recogniser: what's already been played comes from the cache. */
    class ForDecoder(ctx: Context, private val uri: Uri) : android.media.MediaDataSource() {
        private val src = factory(ctx).createDataSource()
        private var at = -1L
        private var total = -2L
        @Synchronized private fun openAt(p: Long): Boolean {
            if (at >= 0) src.close()
            at = -1
            val n = try { src.open(DataSpec.Builder().setUri(uri).setPosition(p).build()) } catch (e: androidx.media3.datasource.DataSourceException) { if (e.reason == PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE) return false else throw e }
            if (n != C.LENGTH_UNSET.toLong()) total = p + n
            at = p; return true
        }
        @Synchronized override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            if (size == 0) return 0
            if (total >= 0 && position >= total) return -1
            if (at != position && !openAt(position)) return -1
            var n = 0
            while (n < size) { val r = src.read(buffer, offset + n, size - n); if (r == C.RESULT_END_OF_INPUT) break; n += r }
            at += n
            return if (n == 0) -1 else n
        }
        @Synchronized override fun getSize(): Long { if (total == -2L) { openAt(0); if (total == -2L) total = -1 }; return total }
        @Synchronized override fun close() { try { src.close() } catch (_: Exception) {} }
    }
}
