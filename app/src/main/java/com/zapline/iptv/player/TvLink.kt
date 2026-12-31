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
import com.zapline.iptv.media.FileTrack
import com.zapline.iptv.media.FileTracks
import com.zapline.iptv.media.Languages3
import com.zapline.iptv.model.Channel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.async
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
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
    var variant by mutableStateOf(0); private set
    private var queue: List<PlayEntry> = emptyList(); private var index = 0
    private var now: Order? = null
    private var app: Context? = null
    private var watch: Job? = null; private var opening: Job? = null; private var idle: Job? = null
    private var savedAt = 0L; private var tried = HashSet<Int>(); private var prepared = false; private val skipped = HashSet<Long>()
    /** Nothing has been on for a while and the phone was let go to sleep. */
    private var asleep = false

    // What the film has to choose from, and what's chosen. The TV can't be asked for another sound or subtitle, so a choice
    // means showing it the film with only that one in it, from the same place (see [FileTracks]).
    sealed interface Sub { data object Off : Sub; data class InFile(val id: Long) : Sub; data class Found(val s: PlaybackHooks.Subtitle) : Sub }
    /** The film's own tracks; null while they're being read, or when they can't be ([read] says which). */
    var tracks by mutableStateOf<FileTracks?>(null); private set
    var read by mutableStateOf(false); private set
    var audio by mutableStateOf<Long?>(null); private set
    var sub by mutableStateOf<Sub>(Sub.Off); private set
    /** Subtitles to download; null while looking. */
    var found by mutableStateOf<List<PlaybackHooks.Subtitle>?>(null); private set
    /** Something to know about a choice that didn't work out. */
    var notice by mutableStateOf<String?>(null); private set
    private var wantAudio: Long? = null; private var wantSub: Sub? = null
    private var finding: Deferred<List<PlaybackHooks.Subtitle>>? = null
    /** Subtitles were last taken from the film itself rather than downloaded: do the same for the next episode. */
    private var likesInFile = false
    /** This TV refused a film with a changed track list: from now on only when asked. */
    private var stubborn = false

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
    class Order(val entry: PlayEntry, val variant: Int, val link: Channel, val startMs: Long, val res: PlaybackHooks.Resolved?, internal val picked: Boolean = false) {
        internal var relay: FileRelay? = null; internal var file: FileTracks? = null
        /** Show the TV the file just as it is. */
        internal var plain = false; internal var changed = false
        internal val made = System.currentTimeMillis()
        internal fun again(at: Long) = Order(entry, variant, link, at, res, picked).also { it.relay = relay; it.file = file; it.plain = plain }
    }

    fun load(o: Order) {
        if (o.entry.key != key) tried.clear()
        queue = PlayQueue.items.toList(); index = queue.indexOfFirst { it.key == o.entry.key }.coerceAtLeast(0); send(o)
    }

    private fun begin(e: PlayEntry, v: Int, at: Long, say: String?) {
        keep(); opening?.cancel(); idle?.cancel()
        if (e.key != key) { prepared = false; skipped.clear(); notice = null }
        if (e.key != key || v != variant) forget()
        key = e.key; variant = v; now = null; savedAt = 0; session?.leave(e.name, at)
        tell(TvSession.Status(TvSession.State.LOADING, at, 0, say, e.name))
    }

    private fun forget() { tracks = null; read = false; audio = null; sub = Sub.Off; found = null; wantAudio = null; wantSub = null; finding?.cancel(); finding = null }

    private fun send(o: Order) {
        val s = session ?: return; val ctx = app ?: return
        begin(o.entry, o.variant, o.startMs, null); now = o; tried += o.variant; asleep = false
        CastService.show(ctx, s.tv.name, o.entry.name)
        if (CastProxy.lanAddress() == null) { trouble("Your phone isn't on Wi-Fi. The TV gets the film through it, so both need the same network."); return }
        val look = finding ?: scope.async(Dispatchers.IO) { runCatching { o.res?.subtitles?.invoke() }.getOrNull().orEmpty() }.also { d -> finding = d; scope.launch { val l = runCatching { d.await() }.getOrNull() ?: return@launch; if (finding === d) found = l } }
        fun findOne() = scope.async(Dispatchers.IO) { runCatching { firstThatLoads(look.await(), PlaybackHooks.extras?.tracks(o.entry)?.subLang) }.getOrNull() }
        val early = if (wantSub == null && subtitlesOn(o.entry)) findOne() else null
        opening = scope.launch {
            try {
                val r = o.relay ?: withContext(Dispatchers.IO) { FileRelay(o.link.url, CastProxy.headersOf(o.link), CastProxy.http) { again(o) }.look() }.also { o.relay = it }
                val f = o.file ?: withTimeoutOrNull(6_000) { try { runInterruptible(Dispatchers.IO) { FileTracks.read(r.source()) } } catch (_: java.io.IOException) { null } }.also { o.file = it }
                tracks = f; read = true
                val t = PlaybackHooks.extras?.tracks(o.entry); val prefer = PlaybackHooks.extras?.language ?: Pane.isoLang(com.zapline.iptv.data.Prefs(ctx).audioLang).orEmpty()
                val sound = f?.audio?.firstOrNull { it.id == wantAudio } ?: f?.bestAudio(t?.audioLabel, t?.audioLang, prefer)
                // Not in the language wanted, and nothing better in the file: read along, unless that was turned off.
                val auto = early ?: if (wantSub == null && t?.subtitles != false && prefer.isNotEmpty() && sound != null && sound.tongue.isNotEmpty() && sound.tongue != prefer) findOne() else null
                // Subtitles: the ones picked, else what was on last time. Downloaded ones are nice to have, not worth a long wait.
                val cc: Sub; val text: String?
                when (val w = wantSub) {
                    is Sub.Found -> { text = withTimeoutOrNull(15_000) { withContext(Dispatchers.IO) { runCatching { load(w.s) }.getOrNull() } }; cc = if (text != null) w else Sub.Off; if (text == null) { wantSub = null; notice = "Those subtitles didn't load. Pick another from the list." } }
                    null -> { val own = if (auto == null) null else ownSubtitle(f, t?.subLang, prefer); val got = if (auto == null || likesInFile && own != null) null else withTimeoutOrNull(3_500) { auto.await() }
                        text = got?.second; cc = if (got != null) Sub.Found(got.first) else own?.let { Sub.InFile(it.id) } ?: Sub.Off }
                    else -> { cc = w; text = null }
                }
                val off = text != null || cc == Sub.Off && (wantSub == Sub.Off || t?.subtitles == false)
                val change = if (f == null || o.plain || stubborn && wantAudio == null && wantSub !is Sub.InFile) emptyList() else f.only(sound?.id?.takeIf { f.audio.size > 1 }, (cc as? Sub.InFile)?.id, off)
                r.patches = change; o.changed = change.isNotEmpty()
                if (change.isEmpty() && !o.plain && f != null && (wantAudio != null && wantAudio != f.usual?.id || wantSub is Sub.InFile)) notice = "This file's tracks can't be changed. Pick another version, or use the TV's own remote."
                val asIs = change.isEmpty(); audio = if (asIs && sound?.id != f?.usual?.id) f?.usual?.id else sound?.id; sub = if (asIs && cc is Sub.InFile && f?.subtitles?.size != 1) Sub.Off else cc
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

    /** The TV can't use the app's own subtitle drawing, so it gets the file. */
    private suspend fun load(s: PlaybackHooks.Subtitle): String? = PlaybackHooks.extras?.subtitleText(s)?.takeIf { it.cues.isNotEmpty() }?.srt()
    private suspend fun firstThatLoads(l: List<PlaybackHooks.Subtitle>, lang: String?): Pair<PlaybackHooks.Subtitle, String>? {
        val first = l.firstOrNull { lang != null && Languages3.two(it.lang) == Languages3.two(lang) } ?: l.firstOrNull() ?: return null
        for (s in l.filter { Languages3.two(it.lang) == Languages3.two(first.lang) }.take(3)) runCatching { load(s) }.getOrNull()?.let { return s to it }
        return null
    }
    /** The film's own subtitles in the wanted language: whole ones, as text if possible. */
    private fun ownSubtitle(f: FileTracks?, lang: String?, prefer: String): FileTrack? { val c = Languages3.two(lang).ifEmpty { Languages3.two(prefer) }.ifEmpty { "en" }
        return f?.subtitles?.filter { Languages3.two(it.lang) == c && !it.forced }?.minWithOrNull(compareBy({ it.trouble }, { if (it.extra) 1 else 0 }, { if (Regex("(?i)sdh|hearing|cc").containsMatchIn(it.name)) 1 else 0 })) }
    fun subtitlesOn(e: PlayEntry): Boolean = PlaybackHooks.extras?.tracks(e)?.subtitles ?: app?.let { com.zapline.iptv.data.Prefs(it).subtitlesOn } ?: false

    fun pickAudio(t: FileTrack) {
        if (t.id == audio && (wantAudio == t.id || now?.changed == true)) return
        wantAudio = t.id; audio = t.id; remember { it.copy(audioLang = Languages3.two(t.lang).ifEmpty { null }, audioLabel = t.label) }; reopen()
    }

    fun pickSubtitle(s: Sub) {
        if (s == sub && (s != Sub.Off || wantSub == Sub.Off)) return
        wantSub = s; sub = s
        val lang = when (s) { is Sub.InFile -> { likesInFile = true; tracks?.subtitles?.firstOrNull { it.id == s.id }?.let { Languages3.two(it.lang) } }; is Sub.Found -> { likesInFile = false; s.s.lang }; else -> null }?.ifEmpty { null }
        remember { it.copy(subtitles = s != Sub.Off, subLang = lang ?: it.subLang) }; reopen()
    }

    /** Another version of the same film, from the same place. The one that's on stays on until the new one is ready. */
    fun pickVersion(v: Int) {
        val e = queue.getOrNull(index)?.takeIf { it.key == key && v in it.variants.indices } ?: return
        if (v == variant && status.state !in OVER) return
        tried.clear(); notice = null; go(e, status.positionMs.takeIf { status.state != TvSession.State.FINISHED } ?: 0, "Changing version…", v)
    }

    private fun remember(change: (PlaybackHooks.Tracks) -> PlaybackHooks.Tracks) { val e = queue.getOrNull(index) ?: return; val x = PlaybackHooks.extras ?: return; x.rememberTracks(e, change(x.tracks(e) ?: PlaybackHooks.Tracks())) }

    /** Puts the film on again where it is, with what's now chosen. While a version is still being fetched, the choice waits for it. */
    private fun reopen() { val o = now ?: return; notice = null; send(o.again(if (status.state == TvSession.State.FINISHED) 0 else status.positionMs).also { it.plain = false }) }

    private fun on(s: TvSession, x: TvSession.Status) {
        if (s !== session || x.state == TvSession.State.IDLE || now == null) return
        // Something the TV won't play: try another version before bothering anyone.
        if (x.state == TvSession.State.ERROR && x.wrongFile) {
            val o = now!!
            // First without the changed track list, in case that's what it didn't like.
            if (o.changed && !o.plain) { wantAudio = null; if (wantSub !is Sub.Found) wantSub = null; send(o.again(status.positionMs).also { it.plain = true }); notice = "${s.tv.name} wouldn't play it with those tracks picked out, so it's choosing by itself. Another version may work."; stubborn = true; return }
            if (!o.picked && another()) return
        }
        // An addon's error clip or a sample instead of the film: another version, from the same place, and nothing counts as watched.
        run {
            val o = now!!; val x2 = PlaybackHooks.extras?.takeIf { handled(o.entry, o.variant) != null } ?: return@run; val long = maxOf(x.durationMs, status.durationMs)
            if (x.state !in setOf(TvSession.State.PLAYING, TvSession.State.PAUSED, TvSession.State.FINISHED)) return@run
            val why = x2.notReal(o.entry, o.entry.variants.getOrNull(o.variant) ?: return@run, long) ?: if (x.state == TvSession.State.FINISHED && long <= 0 && System.currentTimeMillis() - o.made < 40_000) "That source ended after a few seconds." else return@run
            tried += o.variant; if (!another(o.startMs, "$why Trying another…")) trouble(why)
            return
        }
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

    private fun another(at: Long = status.positionMs, say: String = "That version didn't play on the TV. Trying another…"): Boolean {
        val e = queue.getOrNull(index)?.takeIf { it.key == key } ?: return false
        if (tried.size > 3 || e.variants.indices.all { it in tried }) return false
        go(e, at, say); return true
    }

    /** Whether [b] is the next episode of the same show as [a]. */
    fun follows(a: PlayEntry, b: PlayEntry): Boolean {
        val x = PlaybackHooks.extras ?: return false; val p = x.about(a) ?: return false; val q = x.about(b) ?: return false
        return p.seasonLabel != null && q.seasonLabel != null && p.line?.substringBeforeLast(" · ") == q.line?.substringBeforeLast(" · ")
    }
    private fun following(): PlayEntry? { val a = queue.getOrNull(index) ?: return null; return queue.getOrNull(index + 1)?.takeIf { follows(a, it) } }
    private fun next(): Boolean { val e = following() ?: return false; index++; tried.clear(); go(e, null, "Next: ${e.name}"); return true }

    /** Puts [e] on by itself: the best version for a TV, or another when some were [tried]. */
    private fun go(e: PlayEntry, at: Long?, say: String, pick: Int? = null) {
        val x = PlaybackHooks.extras; val first = pick ?: e.variants.indices.firstOrNull { it !in tried } ?: 0
        val was = now?.takeIf { pick != null && status.state !in OVER }; val then = status; val had = listOf(tracks, audio, sub, found, wantAudio, wantSub); val look = finding
        if (was != null) finding = null   // kept, in case it has to come back
        begin(e, first, at ?: 0, say); follower?.invoke(e.key, first)
        opening = scope.launch {
            var v = first
            try {
                v = pick ?: x?.forTv(e, tried.toSet())?.takeIf { it in e.variants.indices && it !in tried } ?: first
                variant = v; follower?.invoke(e.key, v)
                val r = handled(e, v)
                val res = if (r == null) PlaybackHooks.Resolved(e.variants[v]) else withContext(Dispatchers.IO) { r.resolve(e, e.variants[v]) { m -> scope.launch { if (key == e.key && variant == v && now == null && status.state == TvSession.State.LOADING) tell(status.copy(message = m)) } } }
                send(Order(e, v, res.channel, at ?: res.resumeMs, res, picked = pick != null))
            } catch (c: CancellationException) { throw c } catch (c: Exception) {
                if (was != null) {
                    // The film from before is still on: go back to it.
                    variant = was.variant; now = was; tracks = had[0] as FileTracks?; read = true; audio = had[1] as Long?; sub = had[2] as Sub; @Suppress("UNCHECKED_CAST") run { found = had[3] as List<PlaybackHooks.Subtitle>? }; wantAudio = had[4] as Long?; wantSub = had[5] as Sub?; finding = look
                    notice = "Couldn't get that version: ${c.message ?: "no answer"}"; follower?.invoke(e.key, was.variant); tell(then); session?.back(then); return@launch
                }
                tried += v; if (pick != null || !another()) trouble(c.message ?: "Couldn't get this version.") }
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
        keep(); opening?.cancel(); idle?.cancel(); watch?.cancel(); s.close(); session = null; key = null; now = null; asleep = false; forget(); notice = null; likesInFile = false; stubborn = false
        status = TvSession.Status(); CastProxy.noFilm(); app?.let { CastService.stop(it) }
        listener?.invoke(status)
    }
}
