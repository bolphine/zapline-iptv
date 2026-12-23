package com.zapline.iptv.cast

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.w3c.dom.Element
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.xml.parsers.DocumentBuilderFactory

/**
 * DLNA: the way to hand a film to a TV that has no Google Cast (LG, Samsung, Sony, Panasonic…). The TV is given an
 * address and plays the file with its own player, so nothing is re-encoded and the phone's screen isn't involved.
 */
class Tv(
    /** Stays the same between searches. */
    val id: String,
    val name: String,
    val model: String?,
    val maker: String?,
    val host: String,
    val play: Service,
    val volume: Service?,
    val info: Service?,
) {
    class Service(val type: String, val control: String)
    val isLg: Boolean get() = listOfNotNull(name, model, maker).any { Regex("(?i)\\blge?\\b|webos").containsMatchIn(it) }
}

/** What a TV said when it refused: 701 not now, 714 wrong type of file, 716 address not found… */
class TvRefused(val code: Int, message: String) : IOException(message)

object Dlna {
    val http: OkHttpClient by lazy { OkHttpClient.Builder().connectTimeout(4, TimeUnit.SECONDS).readTimeout(12, TimeUnit.SECONDS).build() }

    // ------------------------------------------------------------------------------------------ finding TVs

    private const val RENDERER = "urn:schemas-upnp-org:device:MediaRenderer:1"
    private const val TRANSPORT = "urn:schemas-upnp-org:service:AVTransport:1"
    /** Where LG TVs describe their player, for networks that swallow the search. */
    private const val LG_PORT = 1686

    /**
     * Looks for TVs for [ms], telling [found] about each as it answers. Blocks; run it off the main thread.
     * Asks everyone at once first; Wi-Fi that doesn't pass that on is worked round by asking each address in turn.
     */
    fun find(ms: Long, me: InetAddress? = null, group: InetSocketAddress = InetSocketAddress("239.255.255.250", 1900), neighbours: Boolean = true, stop: () -> Boolean = { false }, found: (Tv) -> Unit) {
        val seen = ConcurrentHashMap.newKeySet<String>(); val pool = Executors.newFixedThreadPool(24) { Thread(it, "tv-finder").apply { isDaemon = true } }
        val any = java.util.concurrent.atomic.AtomicInteger()
        fun look(url: String) { if (seen.add(url)) pool.execute { try { describe(url)?.let { tv -> if (seen.add(tv.id) && showsVideo(tv)) { any.incrementAndGet(); found(tv) } } } catch (_: Exception) { seen.remove(url) } } }
        try {
            socket(me).use { s ->
                s.soTimeout = 300
                val start = System.currentTimeMillis(); val asks = ArrayDeque(listOf(0L, 700L, 2_000L, 4_500L)); var swept = false
                val buf = ByteArray(4096)
                while (System.currentTimeMillis() - start < ms && !stop()) {
                    val t = System.currentTimeMillis() - start
                    if (asks.firstOrNull()?.let { t >= it } == true) { asks.removeFirst(); for (st in listOf(RENDERER, TRANSPORT)) runCatching { s.send(ask(st, group)) } }
                    if (neighbours && !swept && t > 2_500 && any.get() == 0) {
                        swept = true
                        around(me).forEach { h ->
                            runCatching { s.send(ask(RENDERER, InetSocketAddress(h, 1900))) }
                            pool.execute { if (!stop() && open(h, LG_PORT)) look("http://${h.hostAddress}:$LG_PORT/") }
                        }
                    }
                    val p = DatagramPacket(buf, buf.size)
                    try { s.receive(p) } catch (_: SocketTimeoutException) { continue }
                    location(String(p.data, 0, p.length, Charsets.ISO_8859_1))?.let(::look)
                }
            }
        } finally { pool.shutdown() }
    }

    private fun socket(me: InetAddress?): DatagramSocket {
        val nif = me?.let { runCatching { NetworkInterface.getByInetAddress(it) }.getOrNull() }
        return MulticastSocket(if (me != null) InetSocketAddress(me, 0) else InetSocketAddress(0)).apply { timeToLive = 3; if (nif != null) runCatching { networkInterface = nif } }
    }
    private fun ask(target: String, to: InetSocketAddress): DatagramPacket {
        val b = "M-SEARCH * HTTP/1.1\r\nHOST: ${to.address?.hostAddress ?: "239.255.255.250"}:${to.port}\r\nMAN: \"ssdp:discover\"\r\nMX: 1\r\nST: $target\r\n\r\n".toByteArray()
        return DatagramPacket(b, b.size, to)
    }
    internal fun location(answer: String): String? = answer.lines().firstOrNull { it.startsWith("location:", true) }?.substringAfter(':')?.trim()?.takeIf { it.startsWith("http://") }

    /** The other addresses on this home network (the last number changes). */
    internal fun around(me: InetAddress?): List<InetAddress> { val b = me?.address?.takeIf { it.size == 4 } ?: return emptyList(); return (1..254).filter { it != (b[3].toInt() and 255) }.map { InetAddress.getByAddress(byteArrayOf(b[0], b[1], b[2], it.toByte())) } }
    private fun open(h: InetAddress, port: Int) = try { Socket().use { it.connect(InetSocketAddress(h, port), 500); true } } catch (_: Exception) { false }

    /** Reads a device's description; null when it isn't something that plays media. */
    fun describe(url: String): Tv? {
        val xml = http.newCall(Request.Builder().url(url).build()).execute().use { r -> if (!r.isSuccessful) return null; r.body!!.string() }
        val d = parse(xml); val base = (d.text("URLBase")?.takeIf { it.startsWith("http") } ?: url).toHttpUrlOrNull() ?: return null
        val services = d.all("service").mapNotNull { s -> val t = s.text("serviceType") ?: return@mapNotNull null; val c = s.text("controlURL")?.let { base.resolve(it) } ?: return@mapNotNull null; Tv.Service(t, c.toString()) }
        fun of(n: String) = services.firstOrNull { ":service:$n:" in it.type }
        val name = d.text("friendlyName") ?: return null
        return Tv(d.text("UDN") ?: url, name.replace(Regex("^\\[(\\w+)]\\s*"), "$1 ").trim(), d.text("modelName"), d.text("manufacturer"), base.host, of("AVTransport") ?: return null, of("RenderingControl"), of("ConnectionManager"))
    }

    /** Speakers answer the same search as TVs. When a device won't say what it plays, it's kept. */
    private fun showsVideo(tv: Tv): Boolean = accepts(tv).let { l -> l.isEmpty() || l.any { it.startsWith("video/") || it == "*" } }

    /** File types the TV says it plays. */
    fun accepts(tv: Tv): Set<String> = try { val s = tv.info ?: return emptySet(); call(s, "GetProtocolInfo").text("Sink").orEmpty().split(',').mapNotNull { it.split(':').getOrNull(2)?.trim()?.lowercase() }.filter { it.isNotEmpty() }.toSet() } catch (_: IOException) { emptySet() }

    // ------------------------------------------------------------------------------------------ talking to one

    class Film(val url: String, val title: String, val type: String, val size: Long = 0, val durationMs: Long = 0, val subtitles: String? = null, val picture: String? = null)
    enum class Doing { PLAYING, PAUSED, STOPPED, BUSY }
    class At(val positionMs: Long, val durationMs: Long)

    /** Range requests are honoured, and the TV may keep the connection waiting while it's paused. */
    const val FLAGS = "DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000"

    fun open(tv: Tv, f: Film) = instance(tv.play, "SetAVTransportURI", "CurrentURI" to f.url, "CurrentURIMetaData" to about(f))
    fun play(tv: Tv) = instance(tv.play, "Play", "Speed" to "1")
    fun pause(tv: Tv) = instance(tv.play, "Pause")
    fun stop(tv: Tv) = instance(tv.play, "Stop")
    fun seek(tv: Tv, ms: Long) = instance(tv.play, "Seek", "Unit" to "REL_TIME", "Target" to clock(ms))
    fun doing(tv: Tv): Doing = when (instance(tv.play, "GetTransportInfo").text("CurrentTransportState")?.uppercase()) {
        "PLAYING" -> Doing.PLAYING; "PAUSED_PLAYBACK", "PAUSED_RECORDING" -> Doing.PAUSED; "STOPPED", "NO_MEDIA_PRESENT" -> Doing.STOPPED; else -> Doing.BUSY   // LG adds states of its own while it opens a file
    }
    fun at(tv: Tv): At = instance(tv.play, "GetPositionInfo").let { At(ms(it.text("RelTime")), ms(it.text("TrackDuration"))) }
    fun volume(tv: Tv): Int? = tv.volume?.let { instance(it, "GetVolume", "Channel" to "Master").text("CurrentVolume")?.toIntOrNull() }
    fun volume(tv: Tv, to: Int) { tv.volume?.let { instance(it, "SetVolume", "Channel" to "Master", "DesiredVolume" to to.coerceIn(0, 100).toString()) } }

    private fun instance(s: Tv.Service, action: String, vararg args: Pair<String, String>) = call(s, action, "InstanceID" to "0", *args)

    private fun call(s: Tv.Service, action: String, vararg args: Pair<String, String>): Element {
        val body = "<?xml version=\"1.0\" encoding=\"utf-8\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body><u:$action xmlns:u=\"${s.type}\">" +
            args.joinToString("") { (k, v) -> "<$k>${esc(v)}</$k>" } + "</u:$action></s:Body></s:Envelope>"
        val r = Request.Builder().url(s.control).header("SOAPACTION", "\"${s.type}#$action\"").post(body.toByteArray().toRequestBody("text/xml; charset=\"utf-8\"".toMediaType())).build()
        http.newCall(r).execute().use { a ->
            val t = a.body?.string().orEmpty(); val x = runCatching { parse(t) }.getOrNull()
            if (!a.isSuccessful) throw TvRefused(x?.text("errorCode")?.toIntOrNull() ?: a.code, x?.text("errorDescription") ?: "HTTP ${a.code}")
            return x ?: throw IOException("The TV's answer couldn't be read.")
        }
    }

    /** What the TV wants to know about a film before it touches it. LG refuses the address without this. */
    fun about(f: Film): String = buildString {
        append("<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\" xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\" xmlns:dlna=\"urn:schemas-dlna-org:metadata-1-0/\" xmlns:sec=\"http://www.sec.co.kr/\" xmlns:pv=\"http://www.pv.com/pvns/\">")
        append("<item id=\"1\" parentID=\"0\" restricted=\"1\"><dc:title>").append(esc(f.title)).append("</dc:title><upnp:class>object.item.videoItem</upnp:class>")
        f.picture?.let { append("<upnp:albumArtURI>").append(esc(it)).append("</upnp:albumArtURI>") }
        append("<res protocolInfo=\"http-get:*:").append(f.type).append(':').append(FLAGS).append('"')
        if (f.size > 0) append(" size=\"").append(f.size).append('"')
        if (f.durationMs > 0) append(" duration=\"").append(clock(f.durationMs)).append(".000\"")
        // Three makers' ways of naming a subtitle file. A TV ignores the ones it doesn't know.
        f.subtitles?.let { append(" pv:subtitleFileType=\"SRT\" pv:subtitleFileUri=\"").append(esc(it)).append('"') }
        append('>').append(esc(f.url)).append("</res>")
        f.subtitles?.let { u -> append("<res protocolInfo=\"http-get:*:text/srt:*\">").append(esc(u)).append("</res><sec:CaptionInfo sec:type=\"srt\">").append(esc(u)).append("</sec:CaptionInfo><sec:CaptionInfoEx sec:type=\"srt\">").append(esc(u)).append("</sec:CaptionInfoEx>") }
        append("</item></DIDL-Lite>")
    }

    fun typeOf(name: String): String = when (name.substringBefore('?').substringAfterLast('.').lowercase()) {
        "mkv" -> "video/x-matroska"; "mp4", "m4v" -> "video/mp4"; "mov" -> "video/quicktime"; "avi" -> "video/x-msvideo"; "ts", "m2ts", "mts" -> "video/mp2t"; "webm" -> "video/webm"; "wmv" -> "video/x-ms-wmv"; "mpg", "mpeg" -> "video/mpeg"; else -> "video/x-matroska"
    }
    private val names = listOf(setOf("video/x-matroska", "video/x-mkv", "video/matroska"), setOf("video/x-msvideo", "video/avi", "video/divx", "video/x-divx"), setOf("video/mp2t", "video/vnd.dlna.mpeg-tts", "video/mpeg"), setOf("video/mp4", "video/x-m4v"))
    /** The name this TV has for [type]: some say x-mkv, some x-matroska. */
    fun typeFor(type: String, accepted: Set<String>): String = if (accepted.isEmpty() || type in accepted) type else names.firstOrNull { type in it }?.firstOrNull { it in accepted } ?: type

    fun clock(ms: Long): String { val s = ms.coerceAtLeast(0) / 1000; return "%d:%02d:%02d".format(java.util.Locale.ROOT, s / 3600, s / 60 % 60, s % 60) }
    fun ms(clock: String?): Long { val p = clock?.trim()?.substringBefore('.')?.split(':')?.map { it.toLongOrNull() ?: return 0 } ?: return 0; return if (p.size != 3) 0 else (p[0] * 3600 + p[1] * 60 + p[2]) * 1000 }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
    private fun parse(xml: String): Element = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = false; isExpandEntityReferences = false }.newDocumentBuilder()
        .apply { setErrorHandler(null); setEntityResolver { _, _ -> org.xml.sax.InputSource(java.io.StringReader("")) } }.parse(org.xml.sax.InputSource(java.io.StringReader(xml.trim().trimStart('\uFEFF')))).documentElement
    private fun Element.all(tag: String): List<Element> { val l = getElementsByTagName(tag); return (0 until l.length).mapNotNull { l.item(it) as? Element } }
    private fun Element.text(tag: String): String? = all(tag).firstOrNull()?.textContent?.trim()?.takeIf { it.isNotEmpty() }
}
