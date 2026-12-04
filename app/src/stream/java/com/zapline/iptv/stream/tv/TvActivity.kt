package com.zapline.iptv.stream.tv

import android.app.SearchManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.speech.RecognizerIntent
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.lifecycle.lifecycleScope
import com.zapline.iptv.player.PlayEntry
import com.zapline.iptv.player.PlayQueue
import com.zapline.iptv.stream.StreamViewModel
import com.zapline.iptv.stream.Title
import com.zapline.iptv.ui.Palette
import com.zapline.iptv.ui.ZaplineTheme
import kotlinx.coroutines.launch

/** Zapline Stream on Google TV / Android TV: the same app, laid out for a remote. */
class TvActivity : ComponentActivity() {
    private val vm: StreamViewModel by viewModels()
    private val state = TvState()
    private var lastPlay = 0L

    /** The remote's microphone through the system speech recogniser (Google TV shows its own listening screen). */
    private val voice = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val text = r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.trim()
        if (!text.isNullOrEmpty()) searchFor(text)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Palette.setAccent(androidx.compose.ui.graphics.Color(vm.settings.accent))
        com.zapline.iptv.data.Prefs(this).accent = vm.settings.accent
        setContent {
            ZaplineTheme {
                TvRoot(vm, object : TvNav {
                    override fun play(list: List<PlayEntry>, index: Int) = this@TvActivity.play(list, index, false)
                    override fun playRow(items: List<Title>, index: Int) {
                        lifecycleScope.launch { val (q, i) = vm.rowQueue(items, index); if (q.isNotEmpty()) play(q, i, true) }
                    }
                    override fun voiceSearch() = startVoice()
                    override fun openUrl(url: String) { try { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))) } catch (_: Exception) {
                        Toast.makeText(this@TvActivity, "No app on this TV can open that", Toast.LENGTH_SHORT).show() } }
                }, state)
            }
        }
        handleSearch(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleSearch(intent)
    }

    /** Searches sent from the system (e.g. "search Zapline Stream for…"). */
    private fun handleSearch(i: Intent?) {
        if (i?.action == Intent.ACTION_SEARCH) i.getStringExtra(SearchManager.QUERY)?.takeIf { it.isNotBlank() }?.let(::searchFor)
    }

    private fun searchFor(text: String) {
        vm.title.value = null
        state.tab = 1
        vm.search(text, submit = true)
        state.searchTick++
    }

    private fun startVoice() {
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_WEB_SEARCH)
            .putExtra(RecognizerIntent.EXTRA_PROMPT, "Say a film or series")
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        try { voice.launch(i) } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "Voice search isn't available on this TV. Use the on-screen keyboard.", Toast.LENGTH_LONG).show()
            state.tab = 1
        }
    }

    /** The remote's search / assistant key opens voice search here instead of leaving the app. */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_SEARCH || keyCode == KeyEvent.KEYCODE_VOICE_ASSIST) { startVoice(); return true }
        return super.onKeyDown(keyCode, event)
    }

    private fun play(list: List<PlayEntry>, index: Int, feed: Boolean) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastPlay < 1500 || list.isEmpty()) return
        lastPlay = now
        PlayQueue.set(list, index)
        PlayQueue.feed = feed
        startActivity(Intent(this, TvPlayerActivity::class.java))
    }

    override fun onResume() {
        super.onResume()
        vm.refreshUpNext()
        vm.title.value = vm.title.value?.copy()
    }
}
