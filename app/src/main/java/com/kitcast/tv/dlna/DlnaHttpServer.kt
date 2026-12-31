package com.kitcast.tv.dlna

import com.kitcast.tv.diag.DiagLog
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLSocketFactory

interface DlnaActionHandler {
    fun getDeviceName(): String
    fun getUdn(): String
    fun getSnapshot(): TransportSnapshot

    fun onSetAvTransportUri(uri: String, metadata: String)
    fun onSetNextAvTransportUri(uri: String, metadata: String)
    fun onPlay(speed: String)
    fun onPause()
    fun onStop()
    fun onSeek(unit: String, target: String)
    fun onNext()
    fun onPrevious()

    fun getVolume(): Int
    fun onSetVolume(volume: Int)
    fun getMute(): Boolean
    fun onSetMute(muted: Boolean)
}

class DlnaHttpServer(private val handler: DlnaActionHandler) {
    private data class HttpRequest(
        val method: String,
        val path: String,
        val headers: Map<String, String>,
        val body: String
    )

    private data class Subscription(
        val sid: String,
        val servicePath: String,
        val callbackUrl: String,
        val seq: AtomicInteger = AtomicInteger(0)
    )

    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private var pool: ExecutorService? = null
    private val subscriptions = ConcurrentHashMap<String, Subscription>()

    @Volatile var boundPort: Int = 0
        private set
    @Volatile var advertisedIp: String = "127.0.0.1"
        private set

    @Synchronized
    fun start(ip: String, preferredPort: Int, maxFallbackAttempts: Int = 10): Int {
        stop()
        advertisedIp = ip
        var lastError: Throwable? = null
        val attempts = if (preferredPort == 0) 0 else maxFallbackAttempts
        for (offset in 0..attempts) {
            val portToTry = if (preferredPort == 0) 0 else preferredPort + offset
            try {
                val ss = ServerSocket()
                ss.reuseAddress = true
                ss.bind(InetSocketAddress(portToTry))
                serverSocket = ss
                boundPort = ss.localPort
                running.set(true)
                pool = Executors.newCachedThreadPool { r ->
                    Thread(r, "KitCast-HTTP-Worker").apply { isDaemon = true }
                }
                acceptThread = Thread({ acceptLoop(ss) }, "KitCast-HTTP-Accept").apply {
                    isDaemon = true
                    start()
                }
                DiagLog.i("HTTP", "DLNA HTTP 服务已启动: http://$advertisedIp:$boundPort/device.xml")
                return boundPort
            } catch (t: Throwable) {
                DiagLog.w("HTTP", "绑定端口 $portToTry 失败，尝试下一端口", t)
                lastError = t
            }
        }
        DiagLog.e("HTTP", "启动 HTTP 服务失败 (preferredPort=$preferredPort)", lastError)
        throw IllegalStateException("Unable to bind DLNA HTTP port", lastError)
    }

    @Synchronized
    fun stop() {
        running.set(false)
        subscriptions.clear()
        try {
            serverSocket?.close()
        } catch (t: Throwable) {
            DiagLog.w("HTTP", "关闭 ServerSocket 异常", t)
        }
        serverSocket = null
        try {
            pool?.shutdownNow()
        } catch (t: Throwable) {
            DiagLog.w("HTTP", "关闭 HTTP 线程池异常", t)
        }
        pool = null
        acceptThread = null
    }

    fun notifyAvTransportChanged(snapshot: TransportSnapshot) {
        val xml = UpnpXml.buildAvTransportLastChange(snapshot)
        notifySubscribers("/AVTransport/event", xml)
    }

    fun notifyRenderingControlChanged(volume: Int, muted: Boolean) {
        val xml = UpnpXml.buildRenderingControlLastChange(volume, muted)
        notifySubscribers("/RenderingControl/event", xml)
    }

    private fun notifySubscribers(servicePath: String, payloadXml: String) {
        val executor = pool ?: return
        val targets = subscriptions.values.filter { it.servicePath.equals(servicePath, ignoreCase = true) }
        for (sub in targets) {
            executor.submit {
                sendGenaNotify(sub, payloadXml)
            }
        }
    }

    private fun sendGenaNotify(sub: Subscription, payloadXml: String) {
        // Use raw Socket instead of HttpURLConnection because Java/Android HttpURLConnection
        // rejects the UPnP "NOTIFY" HTTP method with ProtocolException.
        var socket: Socket? = null
        try {
            val url = URL(sub.callbackUrl)
            val isHttps = url.protocol.equals("https", ignoreCase = true)
            val host = url.host
            if (host.isNullOrBlank()) return
            val port = if (url.port > 0) url.port else if (isHttps) 443 else 80
            val path = url.file.ifEmpty { "/" }
            val bytes = payloadXml.toByteArray(Charsets.UTF_8)
            val seq = sub.seq.getAndIncrement()

            val rawSocket = Socket()
            rawSocket.connect(InetSocketAddress(host, port), 2500)
            rawSocket.soTimeout = 2500
            val activeSocket = if (isHttps) {
                (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(rawSocket, host, port, true).also {
                    it.soTimeout = 2500
                }
            } else {
                rawSocket
            }
            socket = activeSocket

            val hostHeader = if ((isHttps && port == 443) || (!isHttps && port == 80)) host else "$host:$port"
            val reqHeaders = buildString {
                append("NOTIFY $path HTTP/1.1\r\n")
                append("HOST: $hostHeader\r\n")
                append("CONTENT-TYPE: text/xml; charset=\"utf-8\"\r\n")
                append("CONTENT-LENGTH: ${bytes.size}\r\n")
                append("NT: upnp:event\r\n")
                append("NTS: upnp:propchange\r\n")
                append("SID: ${sub.sid}\r\n")
                append("SEQ: $seq\r\n")
                append("CONNECTION: close\r\n")
                append("\r\n")
            }
            val out = activeSocket.getOutputStream()
            out.write(reqHeaders.toByteArray(Charsets.UTF_8))
            out.write(bytes)
            out.flush()

            val statusLine = BufferedReader(InputStreamReader(activeSocket.getInputStream(), Charsets.UTF_8)).readLine() ?: ""
            if (statusLine.contains(" 412 ")) {
                subscriptions.remove(sub.sid)
            }
        } catch (t: Throwable) {
            DiagLog.w("HTTP", "发送 GENA NOTIFY 失败 (${sub.callbackUrl})", t)
        } finally {
            try {
                socket?.close()
            } catch (t: Throwable) {
                DiagLog.w("HTTP", "关闭 GENA Socket 异常", t)
            }
        }
    }

    private fun acceptLoop(ss: ServerSocket) {
        while (running.get() && !ss.isClosed) {
            try {
                val client = ss.accept()
                client.soTimeout = 10_000
                pool?.submit { handleClient(client) }
            } catch (t: Throwable) {
                if (!running.get()) break
                DiagLog.w("HTTP", "接受 HTTP 连接异常", t)
            }
        }
    }

    private fun handleClient(socket: Socket) {
        socket.use { s ->
            try {
                val req = readHttpRequest(BufferedInputStream(s.getInputStream())) ?: return
                DiagLog.httpRequestCount.incrementAndGet()
                val out = s.getOutputStream()
                routeRequest(req, out)
                out.flush()
            } catch (t: Throwable) {
                DiagLog.w("HTTP", "处理客户端请求异常 (${s.remoteSocketAddress})", t)
            }
        }
    }

    private fun readHttpRequest(input: InputStream): HttpRequest? {
        val headerBytes = ByteArrayOutputStream()
        var prev3 = 0
        var prev2 = 0
        var prev1 = 0
        var matched = false
        while (true) {
            val b = input.read()
            if (b == -1) break
            headerBytes.write(b)
            if (prev3 == '\r'.code && prev2 == '\n'.code && prev1 == '\r'.code && b == '\n'.code) {
                matched = true
                break
            }
            if (prev1 == '\n'.code && b == '\n'.code) {
                matched = true
                break
            }
            prev3 = prev2; prev2 = prev1; prev1 = b
            if (headerBytes.size() > 64 * 1024) return null
        }
        if (!matched && headerBytes.size() == 0) return null

        val headerStr = headerBytes.toString("UTF-8")
        val lines = headerStr.split("\r\n", "\n").filter { it.isNotEmpty() }
        if (lines.isEmpty()) return null
        val requestParts = lines[0].trim().split(" ")
        if (requestParts.size < 2) return null
        val method = requestParts[0].uppercase()
        val rawPath = requestParts[1].substringBefore("?")

        val headers = LinkedHashMap<String, String>()
        for (i in 1 until lines.size) {
            val idx = lines[i].indexOf(':')
            if (idx > 0) {
                val k = lines[i].substring(0, idx).trim().lowercase()
                val v = lines[i].substring(idx + 1).trim()
                headers[k] = v
            }
        }

        val transferEncoding = headers["transfer-encoding"] ?: ""
        val bodyBytes = when {
            transferEncoding.contains("chunked", ignoreCase = true) -> readChunkedBody(input)
            else -> {
                val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
                if (contentLength in 1..(2 * 1024 * 1024)) readFixedBody(input, contentLength) else ByteArray(0)
            }
        }
        return HttpRequest(method, rawPath, headers, String(bodyBytes, Charsets.UTF_8))
    }

    private fun readFixedBody(input: InputStream, length: Int): ByteArray {
        val buf = ByteArray(length)
        var readTotal = 0
        while (readTotal < length) {
            val n = input.read(buf, readTotal, length - readTotal)
            if (n == -1) break
            readTotal += n
        }
        return if (readTotal == length) buf else buf.copyOf(readTotal)
    }

    private fun readChunkedBody(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        while (true) {
            val sizeLine = readAsciiLine(input) ?: break
            val size = sizeLine.substringBefore(";").trim().toIntOrNull(16) ?: break
            if (size == 0) {
                // Consume trailing CRLF
                readAsciiLine(input)
                break
            }
            val chunk = readFixedBody(input, size)
            out.write(chunk)
            readAsciiLine(input) // CRLF after chunk
            if (out.size() > 2 * 1024 * 1024) break
        }
        return out.toByteArray()
    }

    private fun readAsciiLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val b = input.read()
            if (b == -1) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(b.toChar())
        }
    }

    private fun routeRequest(req: HttpRequest, out: OutputStream) {
        val path = req.path
        val baseUrl = "http://$advertisedIp:$boundPort"

        when (req.method) {
            "OPTIONS" -> {
                writeResponse(out, 200, "OK", "text/plain", "", mapOf("Allow" to "GET, HEAD, POST, SUBSCRIBE, UNSUBSCRIBE, OPTIONS"))
            }
            "GET", "HEAD" -> {
                val headOnly = req.method == "HEAD"
                when (path) {
                    "/device.xml", "/description.xml" -> {
                        val xml = UpnpXml.buildDeviceDescription(handler.getUdn(), handler.getDeviceName(), baseUrl)
                        writeResponse(out, 200, "OK", "text/xml; charset=\"utf-8\"", xml, headOnly = headOnly)
                    }
                    "/AVTransport.xml" -> {
                        writeResponse(out, 200, "OK", "text/xml; charset=\"utf-8\"", UpnpXml.AV_TRANSPORT_SCPD, headOnly = headOnly)
                    }
                    "/RenderingControl.xml" -> {
                        writeResponse(out, 200, "OK", "text/xml; charset=\"utf-8\"", UpnpXml.RENDERING_CONTROL_SCPD, headOnly = headOnly)
                    }
                    "/ConnectionManager.xml" -> {
                        writeResponse(out, 200, "OK", "text/xml; charset=\"utf-8\"", UpnpXml.CONNECTION_MANAGER_SCPD, headOnly = headOnly)
                    }
                    "/health", "/" -> {
                        val body = """{"status":"ok","name":"${UpnpXml.xmlEscape(handler.getDeviceName())}","port":$boundPort}"""
                        writeResponse(out, 200, "OK", "application/json; charset=utf-8", body, headOnly = headOnly)
                    }
                    else -> {
                        writeResponse(out, 404, "Not Found", "text/plain", "Not Found", headOnly = headOnly)
                    }
                }
            }
            "SUBSCRIBE" -> handleSubscribe(req, out)
            "UNSUBSCRIBE" -> handleUnsubscribe(req, out)
            "POST" -> handleSoapPost(req, out)
            else -> writeResponse(out, 405, "Method Not Allowed", "text/plain", "Method Not Allowed")
        }
    }

    private fun handleSubscribe(req: HttpRequest, out: OutputStream) {
        val existingSid = req.headers["sid"]
        if (!existingSid.isNullOrBlank()) {
            val sub = subscriptions[existingSid]
            if (sub != null) {
                writeResponse(out, 200, "OK", "text/plain", "", mapOf("SID" to sub.sid, "TIMEOUT" to "Second-1800"))
                return
            }
        }
        val rawCallback = req.headers["callback"] ?: ""
        val callbackUrl = rawCallback.substringAfter("<", "").substringBefore(">", "").trim()
        val sid = "uuid:${UUID.randomUUID()}"
        if (callbackUrl.startsWith("http://", ignoreCase = true) || callbackUrl.startsWith("https://", ignoreCase = true)) {
            val sub = Subscription(sid, req.path, callbackUrl)
            subscriptions[sid] = sub
            val initialXml = when {
                req.path.contains("AVTransport", ignoreCase = true) -> UpnpXml.buildAvTransportLastChange(handler.getSnapshot())
                req.path.contains("RenderingControl", ignoreCase = true) -> UpnpXml.buildRenderingControlLastChange(handler.getVolume(), handler.getMute())
                else -> UpnpXml.buildConnectionManagerEvent()
            }
            pool?.submit { sendGenaNotify(sub, initialXml) }
        }
        writeResponse(out, 200, "OK", "text/plain", "", mapOf("SID" to sid, "TIMEOUT" to "Second-1800"))
    }

    private fun handleUnsubscribe(req: HttpRequest, out: OutputStream) {
        val sid = req.headers["sid"]
        if (!sid.isNullOrBlank()) subscriptions.remove(sid)
        writeResponse(out, 200, "OK", "text/plain", "")
    }

    private fun handleSoapPost(req: HttpRequest, out: OutputStream) {
        val soapActionHeader = req.headers["soapaction"]?.trim()?.trim('"') ?: ""
        val actionFromHeader = soapActionHeader.substringAfter("#", "")
        val action = actionFromHeader.ifBlank { extractActionFromBody(req.body) }

        val responseXml = try {
            when {
                req.path.contains("AVTransport", ignoreCase = true) -> dispatchAvTransport(action, req.body)
                req.path.contains("RenderingControl", ignoreCase = true) -> dispatchRenderingControl(action, req.body)
                req.path.contains("ConnectionManager", ignoreCase = true) -> dispatchConnectionManager(action)
                else -> null
            }
        } catch (t: Throwable) {
            DiagLog.e("SOAP", "执行动作失败: $action", t)
            val fault = UpnpXml.soapFault(501, t.message ?: "Action Failed")
            writeResponse(out, 500, "Internal Server Error", "text/xml; charset=\"utf-8\"", fault)
            return
        }

        if (responseXml != null) {
            writeResponse(out, 200, "OK", "text/xml; charset=\"utf-8\"", responseXml)
        } else {
            val fault = UpnpXml.soapFault(401, "Invalid Action: $action")
            writeResponse(out, 500, "Internal Server Error", "text/xml; charset=\"utf-8\"", fault)
        }
    }

    private fun dispatchAvTransport(action: String, body: String): String? {
        val svc = UpnpXml.AV_TRANSPORT_TYPE
        return when (action) {
            "SetAVTransportURI" -> {
                val uri = extractTagValue(body, "CurrentURI")
                val meta = extractTagValue(body, "CurrentURIMetaData")
                DiagLog.i("SOAP", "SetAVTransportURI: ${uri.take(120)}")
                handler.onSetAvTransportUri(uri, meta)
                UpnpXml.soapEnvelope(svc, action, "")
            }
            "SetNextAVTransportURI" -> {
                val uri = extractTagValue(body, "NextURI")
                val meta = extractTagValue(body, "NextURIMetaData")
                handler.onSetNextAvTransportUri(uri, meta)
                UpnpXml.soapEnvelope(svc, action, "")
            }
            "Play" -> {
                val speed = extractTagValue(body, "Speed").ifBlank { "1" }
                handler.onPlay(speed)
                UpnpXml.soapEnvelope(svc, action, "")
            }
            "Pause" -> {
                handler.onPause()
                UpnpXml.soapEnvelope(svc, action, "")
            }
            "Stop" -> {
                handler.onStop()
                UpnpXml.soapEnvelope(svc, action, "")
            }
            "Seek" -> {
                val unit = extractTagValue(body, "Unit").ifBlank { "REL_TIME" }
                val target = extractTagValue(body, "Target")
                handler.onSeek(unit, target)
                UpnpXml.soapEnvelope(svc, action, "")
            }
            "Next" -> {
                handler.onNext()
                UpnpXml.soapEnvelope(svc, action, "")
            }
            "Previous" -> {
                handler.onPrevious()
                UpnpXml.soapEnvelope(svc, action, "")
            }
            "GetTransportInfo" -> {
                val snap = handler.getSnapshot()
                val status = if (snap.errorMessage.isNotEmpty()) "ERROR_OCCURRED" else "OK"
                UpnpXml.soapEnvelope(
                    svc, action,
                    """<CurrentTransportState>${snap.state.upnpValue}</CurrentTransportState>
      <CurrentTransportStatus>$status</CurrentTransportStatus>
      <CurrentSpeed>1</CurrentSpeed>"""
                )
            }
            "GetPositionInfo" -> {
                val snap = handler.getSnapshot()
                val track = if (snap.currentUrl.isNotEmpty()) 1 else 0
                val dur = UpnpXml.formatTime(snap.durationMs)
                val pos = UpnpXml.formatTime(snap.positionMs)
                UpnpXml.soapEnvelope(
                    svc, action,
                    """<Track>$track</Track>
      <TrackDuration>$dur</TrackDuration>
      <TrackMetaData>${UpnpXml.xmlEscape(snap.metadataXml)}</TrackMetaData>
      <TrackURI>${UpnpXml.xmlEscape(snap.currentUrl)}</TrackURI>
      <RelTime>$pos</RelTime>
      <AbsTime>$pos</AbsTime>
      <RelCount>2147483647</RelCount>
      <AbsCount>2147483647</AbsCount>"""
                )
            }
            "GetMediaInfo" -> {
                val snap = handler.getSnapshot()
                val nrTracks = if (snap.currentUrl.isNotEmpty()) 1 else 0
                val dur = UpnpXml.formatTime(snap.durationMs)
                UpnpXml.soapEnvelope(
                    svc, action,
                    """<NrTracks>$nrTracks</NrTracks>
      <MediaDuration>$dur</MediaDuration>
      <CurrentURI>${UpnpXml.xmlEscape(snap.currentUrl)}</CurrentURI>
      <CurrentURIMetaData>${UpnpXml.xmlEscape(snap.metadataXml)}</CurrentURIMetaData>
      <NextURI>${UpnpXml.xmlEscape(snap.nextUrl)}</NextURI>
      <NextURIMetaData>${UpnpXml.xmlEscape(snap.nextMetadataXml)}</NextURIMetaData>
      <PlayMedium>NETWORK</PlayMedium>
      <RecordMedium>NOT_IMPLEMENTED</RecordMedium>
      <WriteStatus>NOT_IMPLEMENTED</WriteStatus>"""
                )
            }
            "GetDeviceCapabilities" -> {
                UpnpXml.soapEnvelope(
                    svc, action,
                    """<PlayMedia>NETWORK</PlayMedia>
      <RecMedia>NOT_IMPLEMENTED</RecMedia>
      <RecQualityModes>NOT_IMPLEMENTED</RecQualityModes>"""
                )
            }
            "GetTransportSettings" -> {
                UpnpXml.soapEnvelope(
                    svc, action,
                    """<PlayMode>NORMAL</PlayMode>
      <RecQualityMode>NOT_IMPLEMENTED</RecQualityMode>"""
                )
            }
            "GetCurrentTransportActions" -> {
                UpnpXml.soapEnvelope(svc, action, "<Actions>Play,Pause,Stop,Seek,Next,Previous</Actions>")
            }
            else -> null
        }
    }

    private fun dispatchRenderingControl(action: String, body: String): String? {
        val svc = UpnpXml.RENDERING_CONTROL_TYPE
        return when (action) {
            "ListPresets" -> UpnpXml.soapEnvelope(svc, action, "<CurrentPresetNameList>FactoryDefaults</CurrentPresetNameList>")
            "SelectPreset" -> UpnpXml.soapEnvelope(svc, action, "")
            "GetVolume" -> UpnpXml.soapEnvelope(svc, action, "<CurrentVolume>${handler.getVolume()}</CurrentVolume>")
            "SetVolume" -> {
                val vol = extractTagValue(body, "DesiredVolume").toIntOrNull()?.coerceIn(0, 100) ?: 50
                handler.onSetVolume(vol)
                UpnpXml.soapEnvelope(svc, action, "")
            }
            "GetMute" -> UpnpXml.soapEnvelope(svc, action, "<CurrentMute>${if (handler.getMute()) 1 else 0}</CurrentMute>")
            "SetMute" -> {
                val raw = extractTagValue(body, "DesiredMute").trim()
                val muted = raw == "1" || raw.equals("true", ignoreCase = true)
                handler.onSetMute(muted)
                UpnpXml.soapEnvelope(svc, action, "")
            }
            else -> null
        }
    }

    private fun dispatchConnectionManager(action: String): String? {
        val svc = UpnpXml.CONNECTION_MANAGER_TYPE
        return when (action) {
            "GetProtocolInfo" -> UpnpXml.soapEnvelope(
                svc, action,
                """<Source></Source>
      <Sink>${UpnpXml.xmlEscape(UpnpXml.PROTOCOL_INFO_SINK)}</Sink>"""
            )
            "GetCurrentConnectionIDs" -> UpnpXml.soapEnvelope(svc, action, "<ConnectionIDs>0</ConnectionIDs>")
            "GetCurrentConnectionInfo" -> UpnpXml.soapEnvelope(
                svc, action,
                """<RcsID>0</RcsID>
      <AVTransportID>0</AVTransportID>
      <ProtocolInfo></ProtocolInfo>
      <PeerConnectionManager></PeerConnectionManager>
      <PeerConnectionID>-1</PeerConnectionID>
      <Direction>Input</Direction>
      <Status>OK</Status>"""
            )
            else -> null
        }
    }

    private fun extractActionFromBody(body: String): String {
        val m = Regex("<(?:[a-zA-Z0-9_]+:)?([a-zA-Z0-9_]+)\\s+xmlns(?::[a-zA-Z0-9_]+)?=\"urn:schemas-upnp-org:service:").find(body)
        return m?.groupValues?.get(1) ?: ""
    }

    private fun extractTagValue(xml: String, tagName: String): String {
        val regex = Regex("<(?:[a-zA-Z0-9_]+:)?$tagName(?:\\s[^>]*)?>(.*?)</(?:[a-zA-Z0-9_]+:)?$tagName>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        val raw = regex.find(xml)?.groupValues?.get(1)?.trim() ?: return ""
        val unwrapped = if (raw.startsWith("<![CDATA[") && raw.endsWith("]]>")) {
            raw.removePrefix("<![CDATA[").removeSuffix("]]>")
        } else {
            UpnpXml.xmlUnescape(raw)
        }
        return unwrapped.trim()
    }

    private fun writeResponse(
        out: OutputStream,
        statusCode: Int,
        reason: String,
        contentType: String,
        body: String,
        extraHeaders: Map<String, String> = emptyMap(),
        headOnly: Boolean = false
    ) {
        val bodyBytes = body.toByteArray(Charsets.UTF_8)
        val headers = buildString {
            append("HTTP/1.1 $statusCode $reason\r\n")
            append("Content-Type: $contentType\r\n")
            append("Content-Length: ${bodyBytes.size}\r\n")
            append("EXT:\r\n")
            append("SERVER: Linux/3.10 UPnP/1.0 KitCast/1.0\r\n")
            append("Connection: close\r\n")
            for ((k, v) in extraHeaders) {
                append("$k: $v\r\n")
            }
            append("\r\n")
        }
        out.write(headers.toByteArray(Charsets.UTF_8))
        if (!headOnly && bodyBytes.isNotEmpty()) {
            out.write(bodyBytes)
        }
    }
}
