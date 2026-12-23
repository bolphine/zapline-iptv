package com.zapline.books

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.memory.MemoryCache
import com.zapline.iptv.stream.TorBox
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

class BooksApp : Application(), ImageLoaderFactory {
    override fun onCreate() { super.onCreate(); Graph.start(this) }
    override fun newImageLoader() = ImageLoader.Builder(this).memoryCache { MemoryCache.Builder(this).maxSizePercent(0.2).build() }.crossfade(false).build()
}

/** The app's working parts, made once and shared by the screens, the player service and the car. */
object Graph {
    lateinit var app: Application; private set
    lateinit var settings: Settings; private set
    lateinit var shelf: Shelf; private set
    lateinit var audible: Audible; private set
    lateinit var torbox: TorBox; private set
    lateinit var finder: BookFinder; private set
    lateinit var links: Links; private set
    lateinit var ear: Ear; private set
    lateinit var who: WhosThat; private set
    lateinit var deck: Deck; private set
    lateinit var downloads: Downloads; private set
    val librivox by lazy { LibriVox(archive = System.getProperty("zapline.archive") ?: "https://archive.org") }
    val apple by lazy { Apple(base = System.getProperty("zapline.apple") ?: "https://itunes.apple.com") }
    val names = ChapterNames()
    private var addonCache: Pair<List<String>, List<BookAddon>>? = null

    fun addons(): List<BookAddon> { val l = settings.addons; addonCache?.takeIf { it.first == l }?.let { return it.second }; return l.map { BookAddon(it) }.also { addonCache = l to it } }

    fun start(a: Application) {
        app = a
        settings = Settings(a)
        shelf = Shelf(File(a.filesDir, "shelf"), settings)
        audible = Audible(region = settings.region, baseOverride = System.getProperty("zapline.audible"))
        // Tests point these at a local stand-in.
        torbox = TorBox({ settings.torboxKey }, api = System.getProperty("zapline.torbox.api") ?: "https://api.torbox.app/v1/api")
        finder = BookFinder(torbox, { settings.torboxKey.isNotBlank() }, ::addons, { settings.indexers.map { Torznab(it) } }, librivox)
        links = Links(finder)
        downloads = Downloads(a, shelf)
        ear = Ear(a)
        who = WhosThat(a)
        deck = Deck(a)
    }
}

/** Hands covers to Android Auto and the lock screen from the app's own storage. */
class CoverProvider : ContentProvider() {
    companion object {
        fun uri(bookId: String): Uri = Uri.parse("content://com.zapline.books.covers/" + Uri.encode(bookId))
        fun file(ctx: Context, bookId: String) = File(File(ctx.cacheDir, "covers").apply { mkdirs() }, safeName(bookId) + ".jpg")
        /** Fetches and keeps a cover; quick when it's already there. */
        fun fetch(ctx: Context, bookId: String): File? {
            val f = file(ctx, bookId)
            if (f.length() > 0) return f
            val url = Graph.shelf.get(bookId)?.book?.let { it.coverSmall ?: it.cover } ?: return null
            return try {
                val b = runBlocking { withTimeoutOrNull(8_000) { Web.bytes(url, max = 8L shl 20) } } ?: return null
                val t = File(f.path + ".part"); t.writeBytes(b); t.renameTo(f); f
            } catch (_: Exception) { null }
        }
    }
    override fun onCreate() = true
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        val f = fetch(context!!, uri.lastPathSegment ?: return null) ?: throw java.io.FileNotFoundException()
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
    }
    override fun getType(uri: Uri) = "image/jpeg"
    override fun query(u: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?) = null
    override fun insert(u: Uri, v: ContentValues?) = null
    override fun delete(u: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(u: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0
}

fun safeName(id: String) = id.replace(Regex("[^A-Za-z0-9_.-]"), "_").take(120)
