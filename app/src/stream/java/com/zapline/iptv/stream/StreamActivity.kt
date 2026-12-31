package com.zapline.iptv.stream

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.lifecycle.lifecycleScope
import com.zapline.iptv.player.PlayEntry
import com.zapline.iptv.player.PlayQueue
import com.zapline.iptv.player.PlayerActivity
import com.zapline.iptv.ui.Palette
import com.zapline.iptv.ui.ZaplineTheme
import kotlinx.coroutines.launch

class StreamActivity : ComponentActivity() {
    private val vm: StreamViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        // Installers' "Open" button and some launchers start this (phone) screen even on a TV: hand over to the TV one.
        if (StreamApp.isTv(this)) {
            super.onCreate(savedInstanceState)
            startActivity(Intent(this, com.zapline.iptv.stream.tv.TvActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            finish()
            return
        }
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT), navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT))
        super.onCreate(savedInstanceState)
        Palette.setAccent(androidx.compose.ui.graphics.Color(vm.settings.accent))
        // The shared player reads its colour from the IPTV settings: keep it in step.
        com.zapline.iptv.data.Prefs(this).accent = vm.settings.accent
        takeAddon(intent); takeDownloads(intent)
        setContent {
            ZaplineTheme {
                StreamRoot(vm, object : StreamNav {
                    override fun play(list: List<PlayEntry>, index: Int, feed: Boolean) = this@StreamActivity.play(list, index, feed)
                    override fun playRow(items: List<Title>, index: Int) {
                        lifecycleScope.launch { val (q, i) = vm.rowQueue(items, index); if (q.isNotEmpty()) play(q, i, feed = true) }
                    }
                    override fun openUrl(url: String) { try { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))) } catch (_: Exception) {} }
                    override fun openFile(f: java.io.File) {
                        try { startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW).setDataAndType(androidx.core.content.FileProvider.getUriForFile(this@StreamActivity, "$packageName.files", f), "video/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Play with")) }
                        catch (_: Exception) { android.widget.Toast.makeText(this@StreamActivity, "Other apps can't open files kept there.", android.widget.Toast.LENGTH_LONG).show() }
                    }
                    override fun askNotifications() { if (android.os.Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 5) }
                })
            }
        }
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); takeAddon(intent); takeDownloads(intent) }

    /** From the notification: to the downloads. */
    private fun takeDownloads(i: Intent?) { if (i?.getBooleanExtra("downloads", false) == true) { i.removeExtra("downloads"); vm.showDownloads.value = true } }

    /** "Install" on an addon's page opens stremio://…/manifest.json: add it straight away. */
    private fun takeAddon(i: Intent?) {
        val link = i?.dataString?.takeIf { it.startsWith("stremio://") && it.contains("manifest.json") } ?: return
        i.data = null
        val url = link.replaceFirst("stremio://", "https://")
        lifecycleScope.launch {
            val problem = vm.saveAddons((vm.settings.addons + url).distinct().joinToString("\n"))
            android.widget.Toast.makeText(this@StreamActivity, problem ?: "Addon added", android.widget.Toast.LENGTH_LONG).show()
            if (problem != null) vm.incomingAddon.value = url
        }
    }

    private var lastPlay = 0L

    private fun play(list: List<PlayEntry>, index: Int, feed: Boolean) {
        // A double tap shouldn't open the player twice (or fetch the same source twice).
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastPlay < 1500 || list.isEmpty()) return
        lastPlay = now
        PlayQueue.set(list, index)
        PlayQueue.feed = feed
        startActivity(Intent(this, PlayerActivity::class.java))
    }

    override fun onResume() {
        super.onResume()
        vm.cameBack()
        vm.refreshUpNext()
        // Back from the player: the title page shows the new progress.
        vm.title.value = vm.title.value?.copy()
    }
}

/** Lets another app play or keep a downloaded file. */
class KeptFiles : androidx.core.content.FileProvider()

interface StreamNav {
    fun play(list: List<PlayEntry>, index: Int, feed: Boolean = false)
    fun playRow(items: List<Title>, index: Int)
    fun openUrl(url: String)
    /** Plays the file in another app. */
    fun openFile(f: java.io.File) {}
    fun askNotifications() {}
}
