package com.zapline.iptv.stream

import android.app.DownloadManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import org.json.JSONArray
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Films and episodes kept on the phone. They download one after another in the background and carry on from where they
 * stopped, with a fresh link when the old one ran out. Everything needed to watch without a connection is kept with them.
 */
class Downloads(private val ctx: Context, private val settings: StreamSettings) {
    /** How far the one being fetched is. */
    data class Live(val bytes: Long, val total: Long, val perSecond: Long = 0, val note: String? = null) { val part get() = if (total > 0) (bytes.toFloat() / total).coerceIn(0f, 1f) else 0f }
    enum class State { NONE, RUNNING, PAUSED, DONE, FAILED, MISSING }

    /** Somewhere downloads can be kept. [where]: the folder, as a person would look for it. */
    data class Place(val id: String, val dir: File, val name: String, val where: String, val note: String)

    val extras = KeptExtras(File(ctx.filesDir, "offline"))
    val items = MutableStateFlow(Kept.list(settings.store.getString("downloads", "[]")!!))
    val live = MutableStateFlow<Map<String, Live>>(emptyMap())
    val bg = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    /** Finds the source again when its link ran out, or another when it was only a clip (true). True with it when it's the same file, so what's there can be kept. */
    @Volatile var renew: (suspend (Kept, Boolean) -> Triple<Playable, Source, Boolean>)? = null
    private val dm get() = ctx.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
    private val fetcher = Fetcher(OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(40, TimeUnit.SECONDS).build())

    init { settle() }

    // ------------------------------------------------------------------------------------------ the list

    @Synchronized private fun change(f: (List<Kept>) -> List<Kept>) { items.value = f(items.value); settings.store.edit().putString("downloads", JSONArray(items.value.map { it.json() }).toString()).apply() }
    private fun change(key: String, f: (Kept) -> Kept) = change { l -> l.map { if (it.key == key) f(it) else it } }

    fun find(key: String): Kept? = items.value.firstOrNull { it.key == key }
    fun state(k: Kept?): State = when { k == null -> State.NONE; k.done -> if (File(k.file).length() > 0) State.DONE else State.MISSING; k.failed != null -> State.FAILED; k.paused -> State.PAUSED; else -> State.RUNNING }
    /** The finished file for [key]. */
    fun localFile(key: String): File? = find(key)?.takeIf { state(it) == State.DONE }?.let { File(it.file) }
    fun ready(): List<Kept> = items.value.filter { state(it) == State.DONE }

    fun add(t: Target, link: Playable, src: Source) {
        val ext = link.fileName.substringAfterLast('.', "").lowercase().takeIf { it in setOf("mkv", "mp4", "m4v", "avi", "mov", "webm", "ts") } ?: "mkv"
        val base = (t.label.replace(" · ", " ") + (t.title.yearNumber?.takeIf { t.episode == null }?.let { " ($it)" } ?: "")).replace(Regex("[^\\p{L}\\p{N} ._()-]"), "").trim().ifEmpty { "Video" }.take(120)
        remove(t.key)
        val dir = usable(place()); var f = File(dir, "$base.$ext"); var n = 2
        while (f.exists() || items.value.any { it.file == f.path }) f = File(dir, "$base (${n++}).$ext")
        change { it + Kept(t.key, t.title, t.season, t.ep, t.episode?.name, src.label(), src.title, f.path, added = System.currentTimeMillis(), source = src.key, url = link.url, headers = link.headers, runtimeMin = t.detail.runtimeMin) }
        kick()
    }

    fun pause(key: String) = change(key) { it.copy(paused = true) }
    fun resume(key: String) { change(key) { it.copy(done = it.done && File(it.file).exists(), paused = false, failed = null, dm = -1) }; kick() }

    fun remove(key: String) {
        val k = find(key) ?: return
        change { l -> l.filter { it.key != key } }; live.update { it - key }
        bg.launch { if (k.dm >= 0) runCatching { dm.remove(k.dm) }; if (find(key)?.file != k.file) { File(k.file).delete(); k.part.delete() }
            if (find(key) == null) extras.remove(key) }
    }

    /** Downloads begun by Android's download manager, before Zapline did it itself. */
    fun settle() { items.value.filter { !it.done && it.dm >= 0 && it.failed == null }.forEach { k -> try {
        dm.query(DownloadManager.Query().setFilterById(k.dm))?.use { c ->
            if (!c.moveToFirst()) { change(k.key) { if (File(k.file).length() > 0) it.copy(done = true, size = File(k.file).length()) else it.copy(failed = "It never finished.", dm = -1) }; return@use }
            fun n(col: String) = c.getLong(c.getColumnIndexOrThrow(col))
            when (n(DownloadManager.COLUMN_STATUS).toInt()) {
                DownloadManager.STATUS_SUCCESSFUL -> { change(k.key) { it.copy(done = true, size = File(k.file).length()) }; live.update { it - k.key } }
                DownloadManager.STATUS_FAILED -> { change(k.key) { it.copy(failed = "It didn't finish.", dm = -1) }; live.update { it - k.key } }
                else -> live.update { it + (k.key to Live(n(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR), n(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))) }
            }
        } } catch (_: Exception) {} } }

    // ------------------------------------------------------------------------------------------ where they're kept

    fun places(): List<Place> {
        val own = "Android/data/${ctx.packageName}/files/Movies"
        val dirs = ctx.getExternalFilesDirs(Environment.DIRECTORY_MOVIES).filterNotNull()
        val phone = Place("app", dirs.firstOrNull() ?: File(ctx.filesDir, "Movies"), "Inside Zapline", "Internal storage/$own", "Out of sight of the Files app and your gallery. They go if you uninstall Zapline.")
        val shared = if (Build.VERSION.SDK_INT >= 30) Place("movies", File(@Suppress("DEPRECATION") Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), "Zapline"), "Movies folder", "Internal storage/Movies/Zapline", "Shows in the Files app, and in your gallery. VLC and other players can open them too. They stay if you uninstall Zapline.") else null
        val cards = dirs.drop(1).filter { runCatching { Environment.isExternalStorageRemovable(it) }.getOrDefault(true) }.mapIndexed { i, d -> Place("card$i", d, "SD card", "SD card/$own", "Out of sight of the Files app and your gallery. They go if you uninstall Zapline.") }
        return listOfNotNull(phone, shared) + cards
    }
    fun place(): Place = places().let { l -> l.firstOrNull { it.id == settings.place } ?: l.first() }
    fun placeOf(k: Kept): Place? = places().firstOrNull { k.file.startsWith(it.dir.path + "/") }
    /** The folder, or the app's own when it can't be written to. */
    private fun usable(p: Place): File = p.dir.takeIf { it.isDirectory || it.mkdirs() } ?: places().first().dir.also { it.mkdirs() }
    fun used(): Long = items.value.sumOf { k -> if (k.done) File(k.file).length() else k.part.length() }
    fun free(): Long = place().dir.let { d -> generateSequence(d) { it.parentFile }.firstOrNull { it.exists() }?.usableSpace ?: 0 }

    // ------------------------------------------------------------------------------------------ fetching

    /** Starts the background work when there's any. */
    fun kick() {
        if (items.value.none { it.waiting } || DownloadService.running) return
        try { val i = Intent(ctx, DownloadService::class.java); ctx.startForegroundService(i) } catch (_: Exception) {}   // not allowed from the background: it starts when the app is next opened
    }

    /** One after another until there's nothing left, or no connection for a while. */
    suspend fun work(online: () -> Boolean) {
        while (true) {
            val k = items.value.filter { it.waiting }.minByOrNull { it.added } ?: return
            try { if (!fetch(k, online)) return } catch (e: CancellationException) { throw e } catch (e: Exception) { change(k.key) { it.copy(failed = e.message ?: "It didn't download.") } }
            live.update { it - k.key }
        }
    }

    private suspend fun fetch(k0: Kept, online: () -> Boolean): Boolean {
        val key = k0.key; var tries = 0; var renewed = 0
        fun now() = find(key)?.takeIf { it.waiting }
        while (true) {
            var k = now() ?: return true
            // Hours without a connection shouldn't cost battery: leave it until the app is opened, or it's back.
            var waited = 0L
            while (!online()) { live.update { it + (key to Live(k.part.length(), k.size, note = "Waiting for a connection")) }; if (waited > 5 * 60_000 || now() == null) return false; delay(3_000); waited += 3_000 }
            if (k.url.isEmpty()) { k = again(k, "Getting the link…") }
            k = housed(k); val before = k.part.length(); var mark = System.nanoTime(); var had = before; var rate = 0L
            try {
                val n = awake { fetcher.fetch(k.url, k.headers, k.part, k.size, { now() == null }) { at, total ->
                    if (total > 0 && k.size == 0L) { if (Clip.isOneBySize(total, k.runtimeMin)) throw Fetcher.Clipped(); if (find(key)?.size != total) change(key) { it.copy(size = total) } }
                    val t = System.nanoTime(); val s = (t - mark) / 1e9; if (s > 1) { val r = ((at - had) / s).toLong(); rate = if (rate == 0L) r else (rate * 2 + r) / 3; mark = t; had = at }
                    live.update { it + (key to Live(at, total, rate)) }
                } } ?: return true
                if (Clip.isOneBySize(n, k.runtimeMin)) { k.part.delete(); throw Fetcher.Clipped() }
                val f = File(k.file); if (!k.part.renameTo(f)) throw java.io.IOException("Couldn't save the file.")
                change(key) { it.copy(done = true, size = n, url = "", headers = emptyMap()) }
                if (placeOf(k)?.id == "movies") android.media.MediaScannerConnection.scanFile(ctx, arrayOf(f.path), null, null)
                return true
            } catch (e: CancellationException) { throw e } catch (e: Fetcher.NoRoom) { throw e }
            catch (e: java.io.IOException) {
                if (now() == null) return true
                if (!online()) continue
                if (find(key)!!.part.length() > before + 5_000_000) { tries = 0; renewed = 0 }
                if (e is Fetcher.Gone || e is Fetcher.Changed) { if (++renewed > 4) throw e; again(find(key)!!, if (e is Fetcher.Clipped) "Trying another source…" else "Getting a fresh link…", e is Fetcher.Clipped); delay(renewed * 1_000L) }
                else if (e is java.io.FileNotFoundException) { if (++tries > 2) throw e; housed(find(key)!!, elsewhere = true) }
                else { if (++tries > 6) throw e; live.update { it + (key to Live(find(key)!!.part.length(), k.size, note = "Trying again…")) }; delay(tries * 3_000L); if (tries == 3) again(find(key)!!, "Getting a fresh link…") }
            }
        }
    }

    /** Its folder, made when it isn't there. When it can't be, or won't take files (a card taken out), the app's own. */
    private fun housed(k: Kept, elsewhere: Boolean = false): Kept {
        val own = places().first().dir; val dir = File(k.file).parentFile!!
        if (!elsewhere && (dir.isDirectory || dir.mkdirs()) || dir == own && own.isDirectory) return k
        own.mkdirs(); change(k.key) { it.copy(file = File(own, File(it.file).name).path, size = 0) }
        return find(k.key) ?: k
    }

    private suspend fun again(k: Kept, note: String, clip: Boolean = false): Kept {
        live.update { it + (k.key to Live(k.part.length(), k.size, note = note)) }
        val (link, src, same) = (renew ?: throw java.io.IOException("Open Zapline to carry on."))(k, clip)
        if (!same) k.part.delete()
        change(k.key) { it.copy(url = link.url, headers = link.headers, source = src.key, label = src.label(), release = src.title, size = if (same) it.size else 0) }
        return find(k.key) ?: k
    }

    /** Keeps the processor and Wi-Fi going while something is arriving, and only then. */
    @Suppress("DEPRECATION")
    private suspend fun <T> awake(f: suspend () -> T): T {
        val cpu = runCatching { (ctx.getSystemService(Context.POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "zapline:download").apply { setReferenceCounted(false); acquire(6 * 3600_000L) } }.getOrNull()
        val wifi = runCatching { (ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager).createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "zapline:download").apply { setReferenceCounted(false); acquire() } }.getOrNull()
        try { return f() } finally { runCatching { cpu?.release() }; runCatching { wifi?.release() } }
    }

    companion object {
        private var one: Pair<Context, Downloads>? = null
        /** The same one for the app and the background work. */
        @Synchronized fun of(ctx: Context): Downloads { val a = ctx.applicationContext; one?.takeIf { it.first === a }?.let { return it.second }; return Downloads(a, StreamSettings(a)).also { one = a to it } }
    }
}

/** Keeps downloads going with the app closed, and shows how far they are. */
class DownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel("downloads", "Downloads", NotificationManager.IMPORTANCE_LOW))
        try { ServiceCompat.startForeground(this, 71, note("Downloading", null, 0f), if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0) } catch (_: Exception) { stopSelf(); return START_NOT_STICKY }
        if (job?.isActive != true) { running = true; job = scope.launch {
            val d = Downloads.of(applicationContext); val net = Net.of(applicationContext)
            val ui = launch { while (true) { d.live.value.entries.firstOrNull()?.let { (k, l) -> val x = d.find(k); val more = d.items.value.count { it.waiting } - 1
                nm.notify(71, note(x?.let { it.title.name + (it.code?.let { c -> " · $c" } ?: "") } ?: "Downloading", l.note ?: listOfNotNull("${(l.part * 100).toInt()}%", Source.sizeLabel(l.total), more.takeIf { it > 0 }?.let { "$it more to go" }).joinToString(" · "), l.part)) }; delay(1_000) } }
            try { d.work { net.connected() } } finally { ui.cancel(); running = false }
            ServiceCompat.stopForeground(this@DownloadService, ServiceCompat.STOP_FOREGROUND_REMOVE); stopSelf()
            // Added in the moment it was finishing.
            if (net.connected()) d.kick()
        } }
        return START_NOT_STICKY
    }

    private fun note(title: String, text: String?, part: Float): Notification = NotificationCompat.Builder(this, "downloads").setSmallIcon(android.R.drawable.stat_sys_download).setContentTitle(title).setContentText(text)
        .setProgress(100, (part * 100).toInt(), part <= 0f).setOngoing(true).setOnlyAlertOnce(true)
        .setContentIntent(PendingIntent.getActivity(this, 1, Intent(this, StreamActivity::class.java).putExtra("downloads", true).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)).build()
    // Android 15 gives this kind of work six hours a day. What's left carries on when the app is next opened.
    override fun onTimeout(startId: Int, type: Int) { stopSelf() }
    override fun onDestroy() { running = false; scope.cancel(); super.onDestroy() }
    companion object { @Volatile var running = false }
}
