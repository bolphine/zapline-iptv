package com.zapline.books

import android.app.PendingIntent
import android.content.Intent
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.launch

/** Keeps books playing in the background, and is what Android Auto, watches and the lock screen talk to. */
@OptIn(UnstableApi::class)
class PlaybackService : MediaLibraryService() {
    private lateinit var session: MediaLibrarySession
    private val deck get() = Graph.deck

    companion object {
        const val WHO = "who"; const val SPEED = "speed"; const val MARK = "mark"; const val NEXT = "nextChapter"
        const val ROOT = "root"; const val LISTEN = "listen"; const val LIBRARY = "library"; const val CHAPTERS = "chapters"; const val MARKS = "marks"
    }

    override fun onCreate() {
        super.onCreate()
        setMediaNotificationProvider(DefaultMediaNotificationProvider.Builder(this).build().apply { setSmallIcon(R.drawable.ic_stat) })
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).putExtra("player", true), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        session = MediaLibrarySession.Builder(this, deck.player, Callback()).setSessionActivity(open).setCustomLayout(buttons(deck.now.value)).build()
        deck.scope.launch { deck.now.map { it.speed to (it.book?.chapters?.size ?: 0) }.distinctUntilChanged().collect { session.setCustomLayout(buttons(deck.now.value)) } }
        // The car's lists follow the shelf.
        deck.scope.launch { Graph.shelf.changes.collect { listOf(LISTEN, LIBRARY, CHAPTERS, MARKS).forEach { id -> session.notifyChildrenChanged(id, children(id).size, null) } } }
    }

    override fun onGetSession(c: MediaSession.ControllerInfo) = session
    override fun onTaskRemoved(i: Intent?) { if (!deck.now.value.playing) stopSelf() }
    override fun onDestroy() { session.release(); super.onDestroy() }

    /** Buttons beside play: "Who's that?", speed, bookmark, next chapter. The car shows all of them; the lock screen as many as fit. */
    private fun buttons(n: Now): ImmutableList<CommandButton> {
        fun b(id: String, name: String, icon: Int) = CommandButton.Builder().setDisplayName(name).setIconResId(icon).setSessionCommand(SessionCommand(id, Bundle.EMPTY)).build()
        return ImmutableList.of(b(WHO, "Who's that?", R.drawable.ic_who), b(SPEED, "Speed ${"%.2f".format(n.speed).trimEnd('0').trimEnd('.')}×", R.drawable.ic_speed), b(MARK, "Bookmark", R.drawable.ic_bookmark), b(NEXT, "Next chapter", R.drawable.ic_next_chapter))
    }

    // ------------------------------------------------------------------------------------------ what the car can browse

    private fun folder(id: String, title: String, icon: Int, grid: Boolean): MediaItem = MediaItem.Builder().setMediaId(id).setMediaMetadata(MediaMetadata.Builder().setTitle(title).setIsBrowsable(true).setIsPlayable(false)
        .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_AUDIO_BOOKS).setArtworkUri(android.net.Uri.parse("android.resource://$packageName/$icon"))
        .setExtras(Bundle().apply { putInt("android.media.browse.CONTENT_STYLE_PLAYABLE_HINT", if (grid) 2 else 1) }).build()).build()

    private fun playable(s: Shelved) = MediaItem.Builder().setMediaId("book|${s.book.id}").setMediaMetadata(MediaMetadata.Builder().setTitle(s.book.title)
        .setSubtitle(if (s.started) "${left(s)} left · ${s.book.author}" else s.book.author).setArtist(s.book.author).setArtworkUri(CoverProvider.uri(s.book.id)).setIsPlayable(true).setIsBrowsable(false).setMediaType(MediaMetadata.MEDIA_TYPE_AUDIO_BOOK)
        .setExtras(Bundle().apply { putInt("android.media.extra.PLAYBACK_STATUS", if (s.finished) 2 else if (s.started) 1 else 0); putDouble("androidx.media.MediaItem.Extras.COMPLETION_PERCENTAGE", s.fraction.toDouble()) }).build()).build()

    private fun left(s: Shelved) = ((s.leftMs / s.speed) / 60_000).toInt().let { if (it >= 60) "${it / 60} h ${it % 60} min" else "$it min" }

    fun children(id: String): List<MediaItem> {
        val cur = deck.now.value.book ?: deck.lastBook()
        return when (id) {
            ROOT -> listOf(folder(LISTEN, "Listen now", R.drawable.ic_home, true), folder(LIBRARY, "Library", R.drawable.ic_library, true), folder(CHAPTERS, "Chapters", R.drawable.ic_chapters, false), folder(MARKS, "Bookmarks", R.drawable.ic_bookmark, false))
            LISTEN -> Graph.shelf.listening().take(24).map(::playable)
            LIBRARY -> Graph.shelf.all().filter { it.tracks.isNotEmpty() }.sortedBy { it.book.title }.take(200).map(::playable)
            CHAPTERS -> cur?.let { s -> s.chapters.mapIndexed { i, c -> jump("ch|${s.book.id}|$i", c.title, clock(c.startMs), s) } }.orEmpty()
            MARKS -> cur?.let { s -> s.bookmarks.reversed().map { m -> jump("at|${s.book.id}|${m.atMs}", m.note.ifBlank { m.quote.ifBlank { "Bookmark" } }.take(80), clock(m.atMs) + (s.chapterAt(m.atMs)?.let { " · ${it.title}" } ?: ""), s) } }.orEmpty()
            else -> emptyList()
        }
    }
    private fun jump(id: String, title: String, sub: String, s: Shelved) = MediaItem.Builder().setMediaId(id).setMediaMetadata(MediaMetadata.Builder().setTitle(title).setSubtitle(sub).setArtworkUri(CoverProvider.uri(s.book.id)).setIsPlayable(true).setIsBrowsable(false).setMediaType(MediaMetadata.MEDIA_TYPE_AUDIO_BOOK_CHAPTER).build()).build()

    private inner class Callback : MediaLibrarySession.Callback {
        override fun onConnect(s: MediaSession, c: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
            val cmds = MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon().apply { listOf(WHO, SPEED, MARK, NEXT).forEach { add(SessionCommand(it, Bundle.EMPTY)) } }.build()
            return MediaSession.ConnectionResult.AcceptedResultBuilder(s).setAvailableSessionCommands(cmds).setCustomLayout(buttons(deck.now.value)).build()
        }

        override fun onCustomCommand(s: MediaSession, c: MediaSession.ControllerInfo, cmd: SessionCommand, args: Bundle): ListenableFuture<SessionResult> {
            when (cmd.customAction) {
                SPEED -> deck.nextSpeed()
                MARK -> Graph.who.quoteMark()
                NEXT -> deck.chapter(1)
                WHO -> Graph.who.aloud()
                else -> return Futures.immediateFuture(SessionResult(SessionError.ERROR_NOT_SUPPORTED))
            }
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }

        override fun onGetLibraryRoot(s: MediaLibrarySession, b: MediaSession.ControllerInfo, p: LibraryParams?): ListenableFuture<LibraryResult<MediaItem>> {
            val root = MediaItem.Builder().setMediaId(ROOT).setMediaMetadata(MediaMetadata.Builder().setTitle("Zapline Books").setIsBrowsable(true).setIsPlayable(false).setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED).build()).build()
            val extras = Bundle().apply { putBoolean("android.media.browse.CONTENT_STYLE_SUPPORTED", true); putBoolean("android.media.browse.SEARCH_SUPPORTED", true) }
            return Futures.immediateFuture(LibraryResult.ofItem(root, LibraryParams.Builder().setExtras(extras).build()))
        }

        override fun onGetChildren(s: MediaLibrarySession, b: MediaSession.ControllerInfo, parentId: String, page: Int, size: Int, p: LibraryParams?): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val l = children(parentId)
            return Futures.immediateFuture(LibraryResult.ofItemList(ImmutableList.copyOf(l.drop(page * size.coerceAtMost(1000)).take(size)), p))
        }

        override fun onGetItem(s: MediaLibrarySession, b: MediaSession.ControllerInfo, id: String): ListenableFuture<LibraryResult<MediaItem>> {
            val it = Graph.shelf.get(id.substringAfter('|'))?.let(::playable) ?: (children(ROOT)).firstOrNull { x -> x.mediaId == id }
            return Futures.immediateFuture(if (it != null) LibraryResult.ofItem(it, null) else LibraryResult.ofError(SessionError.ERROR_BAD_VALUE))
        }

        private var found: Pair<String, List<MediaItem>> = "" to emptyList()
        override fun onSearch(s: MediaLibrarySession, b: MediaSession.ControllerInfo, q: String, p: LibraryParams?): ListenableFuture<LibraryResult<Void>> {
            deck.scope.launch { val l = look(q); found = q to l.map { playable(Graph.shelf.get(it.id) ?: Shelved(it)) }; l.forEach { remember(it) }; s.notifySearchResultChanged(b, q, l.size, p) }
            return Futures.immediateFuture(LibraryResult.ofVoid())
        }
        override fun onGetSearchResult(s: MediaLibrarySession, b: MediaSession.ControllerInfo, q: String, page: Int, size: Int, p: LibraryParams?): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> =
            Futures.immediateFuture(LibraryResult.ofItemList(ImmutableList.copyOf(if (found.first == q) found.second.drop(page * size).take(size) else emptyList()), p))

        /** "Play" on something: every request becomes "open this book here", and the deck does the rest. */
        override fun onSetMediaItems(s: MediaSession, c: MediaSession.ControllerInfo, items: MutableList<MediaItem>, i: Int, at: Long): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = deck.scope.future {
            val it = items.firstOrNull() ?: throw UnsupportedOperationException()
            val q = it.requestMetadata.searchQuery
            val (book, ms) = when {
                q != null -> (if (q.isBlank()) deck.lastBook()?.book else look(q).firstOrNull()) to null
                it.mediaId.startsWith("ch|") -> it.mediaId.split('|').let { p -> Graph.shelf.get(p[1])?.let { x -> x.book to x.chapters.getOrNull(p[2].toInt())?.startMs } ?: (null to null) }
                it.mediaId.startsWith("at|") -> it.mediaId.split('|').let { p -> Graph.shelf.get(p[1])?.book to p[2].toLong() }
                else -> (Graph.shelf.get(it.mediaId.substringAfter('|')) ?: offered[it.mediaId.substringAfter('|')]?.let(::Shelved))?.book to null
            }
            if (book == null) throw UnsupportedOperationException()
            ready(book, ms)
        }

        override fun onPlaybackResumption(s: MediaSession, c: MediaSession.ControllerInfo): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = deck.scope.future { ready(deck.lastBook()?.book ?: throw UnsupportedOperationException(), null) }

        /** Opens the book on the deck, then tells the session what's on it. */
        private suspend fun ready(b: Book, at: Long?): MediaSession.MediaItemsWithStartPosition {
            deck.play(b, at)
            val end = android.os.SystemClock.elapsedRealtime() + 60_000
            while (deck.player.mediaItemCount == 0) { if (deck.now.value.error != null || android.os.SystemClock.elapsedRealtime() > end) throw UnsupportedOperationException(); kotlinx.coroutines.delay(100) }
            val p = deck.player
            return MediaSession.MediaItemsWithStartPosition((0 until p.mediaItemCount).map { p.getMediaItemAt(it) }, p.currentMediaItemIndex, p.currentPosition.takeIf { it > 0 } ?: C.TIME_UNSET)
        }
    }

    private val offered = HashMap<String, Book>()
    private fun remember(b: Book) { offered[b.id] = b }

    /** The shelf first (that's nearly always what's meant in a car), then the catalogue. */
    private suspend fun look(q: String): List<Book> {
        val w = Matcher.words(q).filter { it !in setOf("the", "a", "by", "audiobook", "book", "play", "on") }
        val own = Graph.shelf.all().filter { s -> val t = Matcher.words(s.book.title + " " + s.book.author + " " + s.book.series.joinToString(" ") { it.name }).toSet(); w.isNotEmpty() && w.count { it in t } >= w.size * 0.6 }.sortedByDescending { it.played }.map { it.book }
        return own.ifEmpty { runCatching { Graph.audible.search(q, 10) }.getOrDefault(emptyList()) }
    }
}

fun clock(ms: Long): String { val s = ms / 1000; return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60) }
