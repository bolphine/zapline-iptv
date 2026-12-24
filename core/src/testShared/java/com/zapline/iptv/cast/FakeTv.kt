package com.zapline.iptv.cast

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Stands in for an LG TV, with the habits that matter: it refuses an address that comes without a description, says it's
 * "transitioning" for a while, refuses to jump until the film is really open, and fetches the film from whoever offered it.
 */
class FakeTv(private val lengthMs: Long = 100_000, private val openMs: Long = 300, private val speed: Double = 1.0, private val name: String = "[LG] webOS TV", private val cant: (String) -> Boolean = { false }) {
    val asked = CopyOnWriteArrayList<String>()
    /** What it fetched: address, code, bytes read. */
    val fetched = CopyOnWriteArrayList<Triple<String, Int, Int>>()
    /** The sound and subtitle tracks it was shown in the film it has. */
    @Volatile var tracks: com.zapline.iptv.media.FileTracks? = null
    @Volatile var film: String? = null; @Volatile var about: String = ""; @Volatile var volume = 10
    @Volatile private var state = "NO_MEDIA_PRESENT"; private var base = 0L; private var since = 0L; private var ready = 0L
    private val http = OkHttpClient(); private val server = MockWebServer()
    private var ssdp: MulticastSocket? = null
    val url get() = server.url("/").toString()

    val doing: String @Synchronized get() { val t = System.currentTimeMillis()
        if (state == "TRANSITIONING" && t >= ready) { if (film?.let(cant) == true) state = "STOPPED" else { state = "PLAYING"; since = ready } }
        if (state == "PLAYING" && at() >= lengthMs) { state = "STOPPED"; base = 0 }
        return state }
    val positionMs: Long @Synchronized get() { doing; return at() }
    private fun at() = if (state == "PLAYING") base + ((System.currentTimeMillis() - since) * speed).toLong() else base

    /** The Stop button on its own remote control. */
    @Synchronized fun remoteStop() { base = 0; state = "STOPPED" }

    fun start(host: InetAddress = InetAddress.getByName("127.0.0.1"), answerSearches: Boolean = false): FakeTv {
        server.dispatcher = object : Dispatcher() { override fun dispatch(request: RecordedRequest) = try { answer(request) } catch (e: Exception) { MockResponse().setResponseCode(500).setBody(e.toString()) } }
        server.start(host, 0)
        if (answerSearches) {
            val s = MulticastSocket(1900); s.joinGroup(InetSocketAddress("239.255.255.250", 1900), NetworkInterface.getByInetAddress(host)); ssdp = s
            Thread { val b = ByteArray(2048); while (!s.isClosed) try { val p = DatagramPacket(b, b.size); s.receive(p)
                if (String(p.data, 0, p.length).startsWith("M-SEARCH")) { val a = "HTTP/1.1 200 OK\r\nLOCATION: http://${host.hostAddress}:${server.port}/\r\nST: urn:schemas-upnp-org:device:MediaRenderer:1\r\n\r\n".toByteArray(); s.send(DatagramPacket(a, a.size, p.socketAddress)) } } catch (_: Exception) {} }.apply { isDaemon = true }.start()
        }
        return this
    }
    fun close() { ssdp?.close(); runCatching { server.shutdown() } }

    private fun arg(b: String, n: String) = Regex("<$n>(.*?)</$n>", RegexOption.DOT_MATCHES_ALL).find(b)?.groupValues?.get(1)?.replace("&lt;", "<")?.replace("&gt;", ">")?.replace("&quot;", "\"")?.replace("&amp;", "&").orEmpty()
    private fun ok(action: String, vararg v: Pair<String, Any>) = MockResponse().setHeader("Content-Type", "text/xml").setBody("<?xml version=\"1.0\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\"><s:Body><u:${action}Response xmlns:u=\"x\">" + v.joinToString("") { "<${it.first}>${it.second}</${it.first}>" } + "</u:${action}Response></s:Body></s:Envelope>")
    private fun no(code: Int, why: String) = MockResponse().setResponseCode(500).setBody("<?xml version=\"1.0\"?><s:Envelope xmlns:s=\"x\"><s:Body><s:Fault><detail><UPnPError><errorCode>$code</errorCode><errorDescription>$why</errorDescription></UPnPError></detail></s:Fault></s:Body></s:Envelope>")

    private fun fetch(u: String, range: String?): String = http.newCall(Request.Builder().url(u).apply { range?.let { header("Range", it) } }.build()).execute().use { r -> val b = r.body!!.bytes(); fetched += Triple(u, r.code, b.size); String(b, Charsets.ISO_8859_1) }

    @Synchronized private fun answer(r: RecordedRequest): MockResponse {
        if (r.method == "GET") return MockResponse().setBody("""<?xml version="1.0"?><root xmlns="urn:schemas-upnp-org:device-1-0"><device><deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType><friendlyName>$name</friendlyName><manufacturer>LG Electronics.</manufacturer><modelName>LG TV</modelName><UDN>uuid:fake-$name</UDN><serviceList>
            <service><serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType><controlURL>/AVTransport/control</controlURL></service>
            <service><serviceType>urn:schemas-upnp-org:service:ConnectionManager:1</serviceType><controlURL>/ConnectionManager/control</controlURL></service>
            <service><serviceType>urn:schemas-upnp-org:service:RenderingControl:1</serviceType><controlURL>/RenderingControl/control</controlURL></service></serviceList></device></root>""")
        val a = r.getHeader("SOAPACTION")!!.substringAfter('#').trim('"'); val b = r.body.readUtf8()
        if (!a.startsWith("Get")) asked += a + if (a == "Seek") " " + arg(b, "Target") else ""
        val now = System.currentTimeMillis(); val s = doing
        return when (a) {
            "GetProtocolInfo" -> ok(a, "Source" to "", "Sink" to "http-get:*:video/x-matroska:*,http-get:*:video/mp4:*,http-get:*:audio/mpeg:*")
            "SetAVTransportURI" -> { val m = arg(b, "CurrentURIMetaData"); val u = arg(b, "CurrentURI")
                if ("<DIDL-Lite" !in m || "protocolInfo=\"http-get:*:video/" !in m) return no(714, "Illegal MIME-Type")
                about = m
                try { tracks = com.zapline.iptv.media.FileTracks.read(com.zapline.iptv.media.MemoryByteSource(fetch(u, "bytes=0-65535").toByteArray(Charsets.ISO_8859_1))) } catch (e: Exception) { return no(716, "Resource not found") }
                Regex("<sec:CaptionInfo [^>]*>(.*?)</sec:CaptionInfo>").find(m)?.let { fetch(it.groupValues[1], null) }
                film = u; base = 0; state = "STOPPED"; ok(a) }
            "Play" -> { if (film == null) return no(701, "Transition not available"); if (s == "PAUSED_PLAYBACK") { since = now; state = "PLAYING" } else if (s != "PLAYING") { ready = now + openMs; state = "TRANSITIONING" }; ok(a) }
            "Pause" -> { if (s != "PLAYING") return no(701, "Transition not available"); base = at(); state = "PAUSED_PLAYBACK"; ok(a) }
            "Stop" -> { base = 0; state = if (film == null) "NO_MEDIA_PRESENT" else "STOPPED"; ok(a) }
            "Seek" -> { if (s != "PLAYING" && s != "PAUSED_PLAYBACK") return no(701, "Transition not available"); base = Dlna.ms(arg(b, "Target")); since = now; ok(a) }
            "GetTransportInfo" -> ok(a, "CurrentTransportState" to if (s == "TRANSITIONING") "LG_TRANSITIONING" else s)
            "GetPositionInfo" -> ok(a, "TrackDuration" to if (s == "PLAYING" || s == "PAUSED_PLAYBACK") Dlna.clock(lengthMs) else "00:00:00", "RelTime" to Dlna.clock(at()))
            "GetVolume" -> ok(a, "CurrentVolume" to volume)
            "SetVolume" -> { volume = arg(b, "DesiredVolume").toInt(); ok(a) }
            else -> no(401, "Invalid Action")
        }
    }
}
