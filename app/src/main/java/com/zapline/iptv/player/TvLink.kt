package com.zapline.iptv.player

import android.content.Context
import android.net.wifi.WifiManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.zapline.iptv.cast.Dlna
import com.zapline.iptv.cast.FileRelay
import com.zapline.iptv.cast.Tv
import com.zapline.iptv.cast.TvSession
import com.zapline.iptv.model.Channel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.InetAddress

/**
 * A film playing on a TV that has no Google Cast (LG and most others), over DLNA. It belongs to the app rather than to
 * the player screen, so the film, its saved place and the next episode carry on when that's closed or the phone is locked.
 */
object TvLink {
    private val scope = MainScope()
    var session by mutableStateOf<TvSession?>(null); private set
    var status by mutableStateOf(TvSession.Status()); private set
    /** What's on the TV: the entry's key and which version of it. */
    var key by mutableStateOf<String?>(null); private set
    var variant = 0; private set
    private var queue: List<PlayEntry> = emptyList(); private var index = 0
    private var now: Order? = null
    private var app: Context? = null
    private var watch: Job? = null; private var opening: Job? = null; private var idle: Job? = null
    private var savedAt = 0L; private var tried = HashSet<Int>(); private var prepared = false; private val skipped = HashSet<Long>()
    /** Nothing has been on for a while and the phone was let go to sleep. */
    private var asleep = false

    /** The player screen, when there is one: told when the TV moves on to another episode or version. */
    var follower: ((key: String, variant: Int) -> Unit)? = null
    /** Told of every change (state, place, message). */
    var listener: ((TvSession.Status) -> Unit)? = null

    /** True when [k] is on the TV and well. */
    fun holds(k: String): Boolean = session != null && key == k && status.state in setOf(TvSession.State.LOADING, TvSession.State.PLAYING, TvSession.State.PAUSED)

    /** Puts what the TV is playing back in the player's queue, to open its remote control again. */
    fun restoreQueue(): Boolean { if (session == null || queue.isEmpty()) return false; if (PlayQueue.items.none { it.key == key }) PlayQueue.items = queue; PlayQueue.index = PlayQueue.items.indexOfFirst { it.key == key }.coerceAtLeast(0); return true }

    // ------------------------------------------------------------------------------------------ finding TVs

    /** Looks for TVs until [stop]. Blocks: call it on its own thread. */
    fun find(ctx: Context, stop: () -> Boolean, found: (Tv) -> Unit) {
        // Without this lock many phones throw away the answers to a search to save power.
        val lock = try { (ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager).createMulticastLock("Zapline:find").apply { setReferenceCounted(false); acquire() } } catch (_: Throwable) { null }
        try { val me = CastProxy.lanAddress()?.let { InetAddress.getByName(it) }; while (!stop()) { Dlna.find(12_000, me, stop = stop, found = found); if (!stop()) Thread.sleep(500) } }
        catch (_: Exception) {} finally { try { lock?.release() } catch (_: Throwable) {} }
    }

    // ------------------------------------------------------------------------------------------ playing

    fun connect(ctx: Context, tv: Tv) {
        keep(); opening?.cancel(); idle?.cancel(); session?.close(); watch?.cancel(); app = ctx.applicationContext
        val s = TvSession(tv); session = s; key = null; now = null; asleep = false
        CastService.show(app!!, tv.name, null)
        tell(TvSession.Status(TvSession.State.LOADING))
        watch = scope.launch { s.status.collect { on(s, it) } }
    }

    /** One film to put on: [variant] is which version of [entry], [link] where it is. */
    class Order(val entry: PlayEntry, val variant: Int, val link: Channel, val startMs: Long, val res: PlaybackHooks.Resolved?)

    fun load(o: Order) {
        if (o.entry.key != key) tried.clear()
        queue = PlayQueue.items.toList(); index = queue.indexOfFirst { it.key == o.entry.key }.coerceAtLeast(0); send(o)
    }

    private fun begin(e: PlayEntry, v: Int, at: Long, say: String?) {
        keep(); opening?.cancel(); idle?.cancel()
        if (e.key != key) { prepared = false; skipped.clear() }
        key = e.key; variant = v; now = null; savedAt = 0; session?.leave(e.name, at)
        tell(TvSession.Status(TvSession.State.LOADING, at, 0, say, e.name))
    }

    private fun send(o: Order) {
        val s = session ?: return; val ctx = app ?: return
        begin(o.entry, o.variant, o.startMs, null); now = o; tried += o.variant; asleep = false
        CastService.show(ctx, s.tv.name, o.entry.name)
        if (CastProxy.lanAddress() == null) { trouble("Your phone isn't on Wi-Fi. The TV gets the film through it, so both need the same network."); return }
        val subs = scope.async(Dispatchers.IO) { runCatching { subtitles(o) }.getOrNull() }
        opening = scope.launch {
            try {
                val r = withContext(Dispatchers.IO) { FileRelay(o.link.url, CastProxy.headersOf(o.link), CastProxy.http) { again(o) }.look() }
                val text = withTimeoutOrNull(3_500) { subs.await() }   // nice to have, not worth a long wait
                val (url, sub) = withContext(Dispatchers.IO) { CastProxy.film(r, o.entry.name, text) } ?: throw java.io.IOException("Your phone isn't on Wi-Fi.")
                s.open(Dlna.Film(url, o.entry.name, r.type, r.size, 0, sub), o.startMs)
            } catch (e: CancellationException) { throw e } catch (e: Exception) { if (!another()) trouble(e.message ?: "Couldn't open this for the TV.") }
        }
    }

    private fun handled(e: PlayEntry, v: Int) = PlaybackHooks.resolver?.takeIf { r -> e.variants.getOrNull(v)?.let { r.handles(it.url) } == true }

    private fun again(o: Order): Pair<String, Map<String, String>>? {
        val r = handled(o.entry, o.variant) ?: return null; val v = o.entry.variants[o.variant]
        return try { r.failed(o.entry, v); runBlocking { withTimeoutOrNull(25_000) { r.resolve(o.entry, v) {} } }?.channel?.let { it.url to CastProxy.headersOf(it) } } catch (_: Exception) { null }
    }

    /** The TV can't use the app's own subtitle drawing, so it gets the file, when subtitles are wanted. */
    private suspend fun subtitles(o: Order): String? {
        val x = PlaybackHooks.extras ?: return null; if (!subtitlesOn(o.entry)) return null
        val lang = x.tracks(o.entry)?.subLang
        val l = o.res?.subtitles?.invoke().orEmpty(); val s = l.firstOrNull { lang != null && it.lang == lang } ?: l.firstOrNull() ?: return null
        return x.subtitleText(s)?.takeIf { it.cues.isNotEmpty() }?.srt()
    }
    fun subtitlesOn(e: PlayEntry): Boolean = PlaybackHooks.extras?.tracks(e)?.subtitles ?: app?.let { com.zapline.iptv.data.Prefs(it).subtitlesOn } ?: false

    /** Subtitles go along with the film, so changing them means opening it again at the same place. */
    fun setSubtitles(on: Boolean) {
        val o = now ?: return; val x = PlaybackHooks.extras ?: return
        x.rememberTracks(o.entry, (x.tracks(o.entry) ?: PlaybackHooks.Tracks()).copy(subtitles = on))
        send(Order(o.entry, o.variant, o.link, status.positionMs, o.res))
    }

    private fun on(s: TvSession, x: TvSession.Status) {
        if (s !== session || x.state == TvSession.State.IDLE || now == null) return
        // Something the TV won't play: try another version before bothering anyone.
        if (x.state == TvSession.State.ERROR && x.wrongFile && another()) return
        val old = status; tell(x); val t = System.currentTimeMillis()
        if (x.state == TvSession.State.PLAYING && t - savedAt > 5_000 || x.state != old.state && x.state in setOf(TvSession.State.PAUSED, TvSession.State.STOPPED, TvSession.State.FINISHED, TvSession.State.LOST)) { savedAt = t; keep() }
        if (x.state == TvSession.State.PLAYING) extras(s, x)
        if (x.state != old.state) idle?.cancel()
        if (asleep && x.state in setOf(TvSession.State.LOADING, TvSession.State.PLAYING)) { asleep = false; CastService.show(app!!, s.tv.name, x.title) }
        if (x.state == TvSession.State.FINISHED && next()) return
        if (x.state != old.state && x.state in OVER) windDown()
    }
    /** Nothing on for a while: let the phone sleep. With the remote control open the link stays, or the phone would start playing out loud. */
    private fun windDown() { idle?.cancel(); idle = scope.launch { delay(10 * 60_000L); if (listener == null) disconnect() else { asleep = true; CastService.stop(app!!) } } }
    private val OVER = setOf(TvSession.State.STOPPED, TvSession.State.FINISHED, TvSession.State.ERROR, TvSession.State.LOST)

    /** The same help as on the phone: intros skipped (when that's turned on) and the next episode got ready early. */
    private fun extras(s: TvSession, x: TvSession.Status) {
        val e = now?.entry ?: return; val h = PlaybackHooks.extras ?: return; if (x.durationMs <= 0) return
        if (h.autoSkip) h.skipAt(e, x.positionMs, x.durationMs)?.let { k -> if (!k.label.contains("credits", true) && skipped.add(k.startMs)) s.seekTo(k.endMs) }
        if (!prepared && x.positionMs > x.durationMs * 0.75) { prepared = true; following()?.let { PlaybackHooks.resolver?.prepare(it) } }
    }

    private fun tell(x: TvSession.Status) { status = x; listener?.invoke(x) }
    private fun trouble(m: String) { tell(status.copy(state = TvSession.State.ERROR, message = m)); windDown() }
    private fun keep() {
        val x = status; val o = now ?: return; if (x.durationMs <= 0 || x.positionMs <= 0) return
        place(app ?: return, o.entry, o.link, if (x.state == TvSession.State.FINISHED) x.durationMs else x.positionMs, x.durationMs)
    }

    /** Saves a place reached on a TV, as if it had been watched on the phone. */
    fun place(ctx: Context, e: PlayEntry, ch: Channel, posMs: Long, durMs: Long) { try { if (handled(e, 0) != null) PlaybackHooks.extras?.progress(e, ch, posMs, durMs) else com.zapline.iptv.data.Prefs(ctx).saveResume(ch.url, posMs, durMs) } catch (_: Exception) {} }

    private fun another(): Boolean {
        val e = queue.getOrNull(index)?.takeIf { it.key == key } ?: return false
        if (tried.size > 3 || e.variants.indices.all { it in tried }) return false
        go(e, status.positionMs, "That version didn't play on the TV. Trying another…"); return true
    }

    /** Whether [b] is the next episode of the same show as [a]. */
    fun follows(a: PlayEntry, b: PlayEntry): Boolean {
        val x = PlaybackHooks.extras ?: return false; val p = x.about(a) ?: return false; val q = x.about(b) ?: return false
        return p.seasonLabel != null && q.seasonLabel != null && p.line?.substringBeforeLast(" · ") == q.line?.substringBeforeLast(" · ")
    }
    private fun following(): PlayEntry? { val a = queue.getOrNull(index) ?: return null; return queue.getOrNull(index + 1)?.takeIf { follows(a, it) } }
    private fun next(): Boolean { val e = following() ?: return false; index++; tried.clear(); go(e, null, "Next: ${e.name}"); return true }

    /** Puts [e] on by itself: the best version for a TV, or another when some were [tried]. */
    private fun go(e: PlayEntry, at: Long?, say: String) {
        val x = PlaybackHooks.extras; val first = e.variants.indices.firstOrNull { it !in tried } ?: 0
        begin(e, first, at ?: 0, say); follower?.invoke(e.key, first)
        opening = scope.launch {
            var v = first
            try {
                v = x?.forTv(e, tried.toSet())?.takeIf { it in e.variants.indices && it !in tried } ?: first
                variant = v; follower?.invoke(e.key, v)
                val r = handled(e, v)
                val res = if (r == null) PlaybackHooks.Resolved(e.variants[v]) else withContext(Dispatchers.IO) { r.resolve(e, e.variants[v]) { m -> scope.launch { if (key == e.key && variant == v && now == null && status.state == TvSession.State.LOADING) tell(status.copy(message = m)) } } }
                send(Order(e, v, res.channel, at ?: res.resumeMs, res))
            } catch (c: CancellationException) { throw c } catch (c: Exception) { tried += v; if (!another()) trouble(c.message ?: "Couldn't get this version.") }
        }
    }

    /** The screen couldn't get a link for the TV. */
    fun failed(message: String) { if (session != null) trouble(message) }

    fun toggle() { session?.toggle() }
    fun seekBy(ms: Long) { session?.seekBy(ms) }
    fun seekTo(ms: Long) { session?.seekTo(ms) }
    fun louder(up: Boolean) { session?.louder(if (up) 3 else -3) }

    fun disconnect() {
        val s = session ?: return
        keep(); opening?.cancel(); idle?.cancel(); watch?.cancel(); s.close(); session = null; key = null; now = null; asleep = false
        status = TvSession.Status(); CastProxy.noFilm(); app?.let { CastService.stop(it) }
        listener?.invoke(status)
    }
}
