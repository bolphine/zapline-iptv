package com.zapline.books

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File

/**
 * Turns stretches of the audiobook into words, entirely on the phone (OpenAI's Whisper "tiny" model running in
 * sherpa-onnx). The model is about 100 MB and is downloaded the first time it's wanted.
 */
class Ear(private val ctx: Context) {
    sealed class Model { data object Missing : Model(); data class Fetching(val part: Float) : Model(); data object Ready : Model(); data class Failed(val why: String) : Model() }

    private val dir = File(ctx.filesDir, "ear").apply { mkdirs() }
    private val base = "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-tiny.en/resolve/main/"
    private val files = listOf("tiny.en-encoder.int8.onnx" to 12_937_772L, "tiny.en-decoder.int8.onnx" to 89_853_865L, "tiny.en-tokens.txt" to 835_554L)
    val megabytes = 104
    val model = MutableStateFlow(if (have()) Model.Ready else Model.Missing)
    /** Tests stand in for the recogniser. */
    var fake: ((Long, Long) -> String)? = null
    val ready get() = fake != null || model.value == Model.Ready

    private fun have() = files.all { (n, s) -> File(dir, n).length().let { it > 0 && kotlin.math.abs(it - s) < s / 50 + 2_000 } }

    suspend fun fetch() = withContext(Dispatchers.IO) {
        if (model.value == Model.Ready || model.value is Model.Fetching) return@withContext
        model.value = Model.Fetching(0f)
        val total = files.sumOf { it.second }; var got = 0L
        try {
            for ((n, size) in files) {
                val f = File(dir, n)
                if (f.length() == size) { got += size; continue }
                val part = File(dir, "$n.part"); var at = part.length()
                val req = Request.Builder().url(base + n).header("User-Agent", Web.AGENT).apply { if (at > 0) header("Range", "bytes=$at-") }.build()
                Web.client.newCall(req).execute().use { r ->
                    if (!r.isSuccessful) throw java.io.IOException("HTTP ${r.code}")
                    if (r.code != 206) at = 0
                    java.io.FileOutputStream(part, at > 0).use { o -> val b = ByteArray(128 * 1024); val i = r.body!!.byteStream(); while (true) { val k = i.read(b); if (k < 0) break; o.write(b, 0, k); at += k; model.value = Model.Fetching(((got + at).toFloat() / total).coerceIn(0f, 1f)); kotlinx.coroutines.yield() } }
                }
                part.renameTo(f); got += f.length()
            }
            model.value = if (have()) Model.Ready else Model.Failed("The download didn't complete. Try again.")
        } catch (e: kotlinx.coroutines.CancellationException) { model.value = Model.Missing; throw e }
        catch (e: Exception) { model.value = Model.Failed("Couldn't download it: ${e.message ?: "no connection"}") }
    }

    fun delete() { release(); dir.listFiles()?.forEach { it.delete() }; model.value = Model.Missing }

    private val lock = Mutex()
    private var rec: OfflineRecognizer? = null
    private var used = 0L

    private fun recognizer(): OfflineRecognizer = rec ?: OfflineRecognizer(null, OfflineRecognizerConfig(
        featConfig = FeatureConfig(sampleRate = 16000, featureDim = 80),
        modelConfig = OfflineModelConfig(whisper = OfflineWhisperModelConfig(File(dir, files[0].first).path, File(dir, files[1].first).path, "en", "transcribe", 1000), tokens = File(dir, files[2].first).path,
            numThreads = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4), modelType = "whisper"))).also { rec = it }
    private fun release() { rec?.release(); rec = null }
    /** The model holds about 200 MB of memory: let go of it when nobody has asked for a while. */
    suspend fun rest() = lock.withLock { if (rec != null && android.os.SystemClock.elapsedRealtime() - used > 90_000) release() }

    /** The words between two moments of a book. */
    suspend fun hear(s: Shelved, fromMs: Long, toMs: Long): Heard = withContext(Dispatchers.Default) {
        fake?.let { return@withContext Heard(fromMs, toMs, it(fromMs, toMs)) }
        lock.withLock {
            runInterruptible {
                val sb = StringBuilder(); var at = fromMs
                // The model listens to half a minute at a time.
                while (at < toMs) {
                    val end = minOf(at + 28_000, toMs)
                    val pcm = sound(s, at, end)
                    if (pcm.size > 8_000) {
                        val r = recognizer(); val st = r.createStream()
                        try { st.acceptWaveform(pcm, 16000); r.decode(st); sb.append(r.getResult(st).text.trim()).append(' ') } finally { st.release() }
                    }
                    at = end
                }
                used = android.os.SystemClock.elapsedRealtime()
                // Silence and music come out as bracketed noises or one phrase over and over.
                Heard(fromMs, toMs, sb.toString().replace(Regex("\\[[^\\]]*\\]|\\([^)]*\\)"), " ").replace(Regex("(\\b.{3,40}?)(?:[ ,.]+\\1){3,}"), "$1").replace(Regex("\\s+"), " ").trim())
            }
        }
    }

    /** Decoded sound, mono, 16 kHz. Crosses from one file into the next when it has to. */
    private fun sound(s: Shelved, fromMs: Long, toMs: Long): FloatArray {
        val (i, off) = s.locate(fromMs)
        val d = s.tracks.getOrNull(i)?.durationMs ?: 0
        val a = decode(Audio.uri(s.book.id, i), off, off + (toMs - fromMs))
        if (d > 0 && off + (toMs - fromMs) > d + 1_000 && i + 1 < s.tracks.size) return a + decode(Audio.uri(s.book.id, i + 1), 0, off + (toMs - fromMs) - d)
        return a
    }

    private fun decode(uri: android.net.Uri, fromMs: Long, toMs: Long): FloatArray {
        val src = Audio.ForDecoder(ctx, uri); val ex = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            ex.setDataSource(src)
            val t = (0 until ex.trackCount).firstOrNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true } ?: return FloatArray(0)
            ex.selectTrack(t); val f = ex.getTrackFormat(t)
            ex.seekTo(fromMs * 1000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val c = MediaCodec.createDecoderByType(f.getString(MediaFormat.KEY_MIME)!!); codec = c
            c.configure(f, null, null, 0); c.start()
            var rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE); var ch = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT); var float = false
            val out = FloatSink(16000); val info = MediaCodec.BufferInfo(); var fed = false
            while (true) {
                if (Thread.interrupted()) throw InterruptedException()
                if (!fed) { val b = c.dequeueInputBuffer(5_000); if (b >= 0) { val n = ex.readSampleData(c.getInputBuffer(b)!!, 0); if (n < 0 || ex.sampleTime > toMs * 1000 + 200_000) { c.queueInputBuffer(b, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); fed = true } else { c.queueInputBuffer(b, 0, n, ex.sampleTime, 0); ex.advance() } } }
                val o = c.dequeueOutputBuffer(info, 5_000)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { val nf = c.outputFormat; rate = nf.getInteger(MediaFormat.KEY_SAMPLE_RATE); ch = nf.getInteger(MediaFormat.KEY_CHANNEL_COUNT); float = nf.containsKey(MediaFormat.KEY_PCM_ENCODING) && nf.getInteger(MediaFormat.KEY_PCM_ENCODING) == android.media.AudioFormat.ENCODING_PCM_FLOAT }
                else if (o >= 0) {
                    val at = info.presentationTimeUs / 1000
                    if (info.size > 0 && at >= fromMs - 60 && at < toMs) {
                        val bb = c.getOutputBuffer(o)!!.order(java.nio.ByteOrder.nativeOrder()); bb.position(info.offset); bb.limit(info.offset + info.size)
                        if (float) { val fb = bb.asFloatBuffer(); val n = fb.remaining() / ch; for (k in 0 until n) { var v = 0f; for (x in 0 until ch) v += fb.get(); out.add(v / ch, rate) } }
                        else { val sb = bb.asShortBuffer(); val n = sb.remaining() / ch; for (k in 0 until n) { var v = 0f; for (x in 0 until ch) v += sb.get() / 32768f; out.add(v / ch, rate) } }
                    }
                    c.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0 || at >= toMs) break
                }
            }
            return out.done()
        } finally { try { codec?.stop() } catch (_: Exception) {}; codec?.release(); ex.release(); src.close() }
    }

    /** Averages down to 16 kHz as samples arrive: plenty for speech. */
    private class FloatSink(private val to: Int) {
        private var a = FloatArray(16000 * 30); private var n = 0; private var pos = 0.0; private var sum = 0f; private var cnt = 0
        fun add(v: Float, rate: Int) {
            sum += v; cnt++; pos += to.toDouble() / rate
            while (pos >= 1.0) { pos -= 1.0; if (n == a.size) a = a.copyOf(n * 2); a[n++] = sum / cnt.coerceAtLeast(1); if (pos < 1.0) { sum = 0f; cnt = 0 } else { cnt = 1; sum = a[n - 1] } }
        }
        fun done(): FloatArray = a.copyOf(n)
    }
}
