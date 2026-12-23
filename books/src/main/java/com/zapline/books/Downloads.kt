package com.zapline.books

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream

/** Books kept on the phone. Files are fetched one after another and carry on from where they stopped. */
class Downloads(private val ctx: Context, private val shelf: Shelf) {
    data class State(val part: Float, val note: String?)
    private val root = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "books")
    val active = MutableStateFlow<Map<String, State>>(emptyMap())
    val queue = java.util.concurrent.ConcurrentLinkedQueue<String>()

    private fun path(s: Shelved, i: Int): File { val t = s.tracks[i]; return File(File(root, safeName(s.book.id)), "%04d_%08x.%s".format(i, t.where.hashCode(), t.name.substringAfterLast('.', "mp3").take(4).filter { it.isLetterOrDigit() }.ifEmpty { "mp3" })) }
    fun file(s: Shelved, i: Int): File? = if (i !in s.tracks.indices) null else path(s, i).takeIf { it.exists() }
    fun done(s: Shelved) = s.tracks.isNotEmpty() && s.tracks.indices.all { path(s, it).exists() }
    fun size(s: Shelved) = File(root, safeName(s.book.id)).walkTopDown().filter { it.isFile }.sumOf { it.length() }

    fun start(id: String) {
        if (id in active.value) return
        active.value += id to State(0f, "Waiting"); queue += id
        val i = Intent(ctx, DownloadService::class.java)
        if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
    }
    fun cancel(id: String) { queue.remove(id); active.value -= id }
    fun delete(id: String) { cancel(id); File(root, safeName(id)).deleteRecursively(); shelf.changes.value++ }

    private fun metered() = (ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).isActiveNetworkMetered

    suspend fun run(id: String) {
        var s = shelf.get(id) ?: return
        if (s.tracks.isEmpty()) { active.value += id to State(0f, "Finding a copy"); s = Graph.deck.fetch(s) }
        val total = s.tracks.sumOf { it.size }.coerceAtLeast(1); var before = 0L
        s.tracks.forEachIndexed { i, t ->
            val f = path(s, i); f.parentFile!!.mkdirs()
            if (f.exists()) { before += t.size; return@forEachIndexed }
            val part = File(f.path + ".part"); var tries = 0
            while (true) {
                if (id !in active.value) return
                while (Graph.settings.wifiOnly && metered()) { if (id !in active.value) return; active.value += id to State((before.toFloat() / total).coerceIn(0f, 1f), "Waiting for Wi-Fi"); delay(5_000) }
                try {
                    var at = part.length()
                    val r = Request.Builder().url(Graph.links.get(t)).header("User-Agent", Web.AGENT).apply { t.headers.forEach { (k, v) -> header(k, v) }; if (at > 0) header("Range", "bytes=$at-") }.build()
                    Web.client.newCall(r).execute().use { x ->
                        if (x.code == 416) { part.delete(); throw java.io.IOException("Starting this part again") }
                        if (!x.isSuccessful) { Graph.links.forget(t); throw java.io.IOException("HTTP ${x.code}") }
                        if (x.code != 206) at = 0
                        FileOutputStream(part, at > 0).use { o -> val b = ByteArray(256 * 1024); val inp = x.body!!.byteStream(); var shown = 0L
                            while (true) { val n = inp.read(b); if (n < 0) break; o.write(b, 0, n); at += n
                                if (at - shown > 1_000_000) { shown = at; if (id !in active.value) return; active.value += id to State(((before + at).toFloat() / total).coerceIn(0f, 1f), if (s.tracks.size > 1) "Part ${i + 1} of ${s.tracks.size}" else null) } } }
                    }
                    part.renameTo(f); before += f.length(); break
                } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (e: Exception) { if (++tries > 6) throw e; delay(tries * 3_000L) }
            }
        }
        shelf.changes.value++
    }
}

class DownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int {
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(NotificationChannel("downloads", "Downloads", NotificationManager.IMPORTANCE_LOW))
        try { ServiceCompat.startForeground(this, 7, note("Downloading", null, 0f), if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0) } catch (_: Exception) { stopSelf(); return START_NOT_STICKY }
        if (job?.isActive != true) job = scope.launch {
            val d = Graph.downloads
            while (isActive) {
                val b = d.queue.poll() ?: break
                val title = Graph.shelf.get(b)?.book?.title ?: "Book"
                val ui = launch { while (true) { d.active.value[b]?.let { s -> show(note(title, s.note, s.part)) }; delay(1_000) } }
                val r = runCatching { d.run(b) }
                ui.cancel()
                r.exceptionOrNull()?.let { e -> if (e !is kotlinx.coroutines.CancellationException) show(NotificationCompat.Builder(this@DownloadService, "downloads").setSmallIcon(R.drawable.ic_stat).setContentTitle("$title didn't download").setContentText(e.message).build(), 8) }
                d.active.value -= b
            }
            ServiceCompat.stopForeground(this@DownloadService, ServiceCompat.STOP_FOREGROUND_REMOVE); stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun show(n: Notification, id: Int = 7) = (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(id, n)
    private fun note(title: String, text: String?, part: Float) = NotificationCompat.Builder(this, "downloads").setSmallIcon(R.drawable.ic_stat).setContentTitle(title).setContentText(text ?: "${(part * 100).toInt()}%")
        .setProgress(100, (part * 100).toInt(), part <= 0f).setOngoing(true).setOnlyAlertOnce(true).setContentIntent(PendingIntent.getActivity(this, 1, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)).build()
    override fun onTimeout(startId: Int, type: Int) { stopSelf() }
    override fun onDestroy() { scope.cancel(); super.onDestroy() }
}
