package com.kitcast.tv.dlna

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class DlnaHttpServerTest {
    private class FakeHandler : DlnaActionHandler {
        var currentSnapshot = TransportSnapshot(state = PlaybackState.STOPPED)
        var lastUri = ""
        var lastMeta = ""
        var lastSeek = ""
        var vol = 35
        var muted = false
        var playCalls = 0
        var stopCalls = 0

        override fun getDeviceName(): String = "测试安卓电视"
        override fun getUdn(): String = "uuid:unit-test-1"
        override fun getSnapshot(): TransportSnapshot = currentSnapshot
        override fun onSetAvTransportUri(uri: String, metadata: String) {
            lastUri = uri
            lastMeta = metadata
            currentSnapshot = currentSnapshot.copy(state = PlaybackState.PLAYING, currentUrl = uri, metadataXml = metadata, positionMs = 15_000L, durationMs = 120_000L)
        }
        override fun onSetNextAvTransportUri(uri: String, metadata: String) {
            currentSnapshot = currentSnapshot.copy(nextUrl = uri, nextMetadataXml = metadata)
        }
        override fun onPlay(speed: String) { playCalls++ }
        override fun onPause() { currentSnapshot = currentSnapshot.copy(state = PlaybackState.PAUSED_PLAYBACK) }
        override fun onStop() { stopCalls++; currentSnapshot = currentSnapshot.copy(state = PlaybackState.STOPPED) }
        override fun onSeek(unit: String, target: String) { lastSeek = "$unit:$target" }
        override fun onNext() {}
        override fun onPrevious() {}
        override fun getVolume(): Int = vol
        override fun onSetVolume(volume: Int) { vol = volume }
        override fun getMute(): Boolean = muted
        override fun onSetMute(muted: Boolean) { this.muted = muted }
    }

    private lateinit var handler: FakeHandler
    private lateinit var server: DlnaHttpServer
    private var port = 0

    @Before
    fun setUp() {
        handler = FakeHandler()
        server = DlnaHttpServer(handler)
        port = server.start("127.0.0.1", 0)
    }

    @After
    fun tearDown() {
        server.stop()
    }

    private fun rawHttp(request: String): Pair<String, String> {
        Socket("127.0.0.1", port).use { s ->
            s.soTimeout = 5000
            s.getOutputStream().write(request.toByteArray(Charsets.UTF_8))
            s.getOutputStream().flush()
            val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
            val headers = StringBuilder()
            var line: String?
            while (reader.readLine().also { line = it } != null) {
                if (line.isNullOrEmpty()) break
                headers.append(line).append("\n")
            }
            val body = reader.readText()
            return headers.toString() to body
        }
    }

    private fun soapPost(path: String, serviceType: String, action: String, inner: String): Pair<String, String> {
        val body = """<?xml version="1.0" encoding="utf-8"?>
<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/">
  <s:Body>
    <u:$action xmlns:u="$serviceType">$inner</u:$action>
  </s:Body>
</s:Envelope>"""
        val bytesLen = body.toByteArray(Charsets.UTF_8).size
        val req = "POST $path HTTP/1.1\r\n" +
            "Host: 127.0.0.1:$port\r\n" +
            "Content-Type: text/xml; charset=\"utf-8\"\r\n" +
            "SOAPACTION: \"$serviceType#$action\"\r\n" +
            "Content-Length: $bytesLen\r\n" +
            "\r\n" + body
        return rawHttp(req)
    }

    @Test
    fun servesDeviceDescriptionXml() {
        val (hdr, body) = rawHttp("GET /device.xml HTTP/1.1\r\nHost: 127.0.0.1:$port\r\n\r\n")
        assertTrue(hdr.startsWith("HTTP/1.1 200 OK"))
        assertTrue(body.contains("<friendlyName>测试安卓电视</friendlyName>"))
        assertTrue(body.contains("<UDN>uuid:unit-test-1</UDN>"))
    }

    @Test
    fun handlesAvTransportLifecycleAndRenderingControl() {
        val setUriRes = soapPost(
            "/AVTransport/control",
            UpnpXml.AV_TRANSPORT_TYPE,
            "SetAVTransportURI",
            "<InstanceID>0</InstanceID><CurrentURI>https://example.com/live.m3u8?a=1&amp;b=2</CurrentURI><CurrentURIMetaData></CurrentURIMetaData>"
        )
        assertTrue(setUriRes.first.startsWith("HTTP/1.1 200 OK"))
        assertEquals("https://example.com/live.m3u8?a=1&b=2", handler.lastUri)

        soapPost("/AVTransport/control", UpnpXml.AV_TRANSPORT_TYPE, "Play", "<InstanceID>0</InstanceID><Speed>1</Speed>")
        assertEquals(1, handler.playCalls)

        val posRes = soapPost("/AVTransport/control", UpnpXml.AV_TRANSPORT_TYPE, "GetPositionInfo", "<InstanceID>0</InstanceID>")
        assertTrue(posRes.second.contains("<RelTime>00:00:15</RelTime>"))
        assertTrue(posRes.second.contains("<TrackDuration>00:02:00</TrackDuration>"))

        soapPost(
            "/AVTransport/control",
            UpnpXml.AV_TRANSPORT_TYPE,
            "SetNextAVTransportURI",
            "<InstanceID>0</InstanceID><NextURI>https://example.com/ep2.m3u8</NextURI><NextURIMetaData></NextURIMetaData>"
        )
        val mediaRes = soapPost("/AVTransport/control", UpnpXml.AV_TRANSPORT_TYPE, "GetMediaInfo", "<InstanceID>0</InstanceID>")
        assertTrue(mediaRes.second.contains("<NextURI>https://example.com/ep2.m3u8</NextURI>"))

        soapPost("/AVTransport/control", UpnpXml.AV_TRANSPORT_TYPE, "Seek", "<InstanceID>0</InstanceID><Unit>REL_TIME</Unit><Target>00:01:05</Target>")
        assertEquals("REL_TIME:00:01:05", handler.lastSeek)

        soapPost("/RenderingControl/control", UpnpXml.RENDERING_CONTROL_TYPE, "SetVolume", "<InstanceID>0</InstanceID><Channel>Master</Channel><DesiredVolume>72</DesiredVolume>")
        val volRes = soapPost("/RenderingControl/control", UpnpXml.RENDERING_CONTROL_TYPE, "GetVolume", "<InstanceID>0</InstanceID><Channel>Master</Channel>")
        assertTrue(volRes.second.contains("<CurrentVolume>72</CurrentVolume>"))

        val protoRes = soapPost("/ConnectionManager/control", UpnpXml.CONNECTION_MANAGER_TYPE, "GetProtocolInfo", "")
        assertTrue(protoRes.second.contains("application/vnd.apple.mpegurl"))

        soapPost("/AVTransport/control", UpnpXml.AV_TRANSPORT_TYPE, "Stop", "<InstanceID>0</InstanceID>")
        assertEquals(1, handler.stopCalls)
    }

    @Test
    fun handlesSubscribeAndUnsubscribe() {
        val (hdr, _) = rawHttp(
            "SUBSCRIBE /AVTransport/event HTTP/1.1\r\n" +
                "Host: 127.0.0.1:$port\r\n" +
                "CALLBACK: <http://127.0.0.1:9/notify>\r\n" +
                "NT: upnp:event\r\n" +
                "TIMEOUT: Second-1800\r\n\r\n"
        )
        assertTrue(hdr.startsWith("HTTP/1.1 200 OK"))
        assertTrue(hdr.contains("SID: uuid:"))
        val sid = hdr.lines().first { it.startsWith("SID:") }.substringAfter("SID:").trim()

        val (unsubHdr, _) = rawHttp(
            "UNSUBSCRIBE /AVTransport/event HTTP/1.1\r\n" +
                "Host: 127.0.0.1:$port\r\n" +
                "SID: $sid\r\n\r\n"
        )
        assertTrue(unsubHdr.startsWith("HTTP/1.1 200 OK"))
    }

    @Test
    fun deliversGenaNotifyOverRawSocket() {
        val received = AtomicReference<String>("")
        val latch = CountDownLatch(1)
        val callbackServer = ServerSocket(0)
        val cbPort = callbackServer.localPort
        val listenerThread = Thread {
            try {
                callbackServer.soTimeout = 5000
                callbackServer.accept().use { client ->
                    client.soTimeout = 3000
                    val reader = BufferedReader(InputStreamReader(client.getInputStream(), Charsets.UTF_8))
                    val sb = StringBuilder()
                    var contentLength = 0
                    var line: String?
                    while (reader.readLine().also { line = it } != null) {
                        if (line.isNullOrEmpty()) break
                        sb.append(line).append("\n")
                        if (line!!.lowercase().startsWith("content-length:")) {
                            contentLength = line!!.substringAfter(":").trim().toIntOrNull() ?: 0
                        }
                    }
                    if (contentLength > 0) {
                        val buf = CharArray(contentLength)
                        var read = 0
                        while (read < contentLength) {
                            val n = reader.read(buf, read, contentLength - read)
                            if (n == -1) break
                            read += n
                        }
                        sb.append("\n").append(buf, 0, read)
                    }
                    received.set(sb.toString())
                    client.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n".toByteArray(Charsets.UTF_8))
                    client.getOutputStream().flush()
                    latch.countDown()
                }
            } catch (_: Throwable) {
            } finally {
                try { callbackServer.close() } catch (_: Throwable) {}
            }
        }.apply { isDaemon = true; start() }

        val (hdr, _) = rawHttp(
            "SUBSCRIBE /AVTransport/event HTTP/1.1\r\n" +
                "Host: 127.0.0.1:$port\r\n" +
                "CALLBACK: <http://127.0.0.1:$cbPort/notify>\r\n" +
                "NT: upnp:event\r\n" +
                "TIMEOUT: Second-1800\r\n\r\n"
        )
        assertTrue(hdr.startsWith("HTTP/1.1 200 OK"))
        assertTrue("Expected GENA NOTIFY delivery", latch.await(4, TimeUnit.SECONDS))
        listenerThread.join(1000)

        val payload = received.get()
        assertTrue("Expected NOTIFY method, got: $payload", payload.startsWith("NOTIFY /notify HTTP/1.1"))
        assertTrue("Expected upnp:event header", payload.contains("NT: upnp:event"))
        assertTrue("Expected TransportState in LastChange", payload.contains("TransportState"))
    }

    @Test
    fun unwrapsCdataInSetAvTransportUri() {
        val res = soapPost(
            "/AVTransport/control",
            UpnpXml.AV_TRANSPORT_TYPE,
            "SetAVTransportURI",
            "<InstanceID>0</InstanceID><CurrentURI><![CDATA[http://192.168.1.5:8080/play?a=1&b=2]]></CurrentURI><CurrentURIMetaData></CurrentURIMetaData>"
        )
        assertTrue(res.first.startsWith("HTTP/1.1 200 OK"))
        assertEquals("http://192.168.1.5:8080/play?a=1&b=2", handler.lastUri)
    }
}
