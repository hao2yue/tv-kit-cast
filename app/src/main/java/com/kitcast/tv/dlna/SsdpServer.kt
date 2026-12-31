package com.kitcast.tv.dlna

import com.kitcast.tv.diag.DiagLog
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class SsdpServer {
    companion object {
        const val MULTICAST_ADDR = "239.255.255.250"
        const val MULTICAST_PORT = 1900
        private const val SERVER_HEADER = "Linux/3.10 UPnP/1.0 KitCast/1.0"
        private const val CACHE_MAX_AGE = 1800

        fun allTargets(udn: String): List<String> = listOf(
            "upnp:rootdevice",
            udn,
            UpnpXml.DEVICE_TYPE,
            UpnpXml.AV_TRANSPORT_TYPE,
            UpnpXml.RENDERING_CONTROL_TYPE,
            UpnpXml.CONNECTION_MANAGER_TYPE
        )

        fun buildUsn(target: String, udn: String): String {
            return if (target == udn) udn else "$udn::$target"
        }

        fun matchSearchTargets(stHeader: String?, udn: String): List<String> {
            val st = stHeader?.trim() ?: return emptyList()
            if (st.isEmpty()) return emptyList()
            if (st.equals("ssdp:all", ignoreCase = true)) {
                return allTargets(udn)
            }
            return allTargets(udn).filter { it.equals(st, ignoreCase = true) }
        }

        fun httpDateNow(): String {
            val sdf = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US)
            sdf.timeZone = TimeZone.getTimeZone("GMT")
            return sdf.format(Date())
        }

        fun buildMSearchResponse(
            target: String,
            udn: String,
            locationUrl: String,
            bootId: Int = 1,
            configId: Int = 1
        ): String {
            val usn = buildUsn(target, udn)
            return "HTTP/1.1 200 OK\r\n" +
                "CACHE-CONTROL: max-age=$CACHE_MAX_AGE\r\n" +
                "DATE: ${httpDateNow()}\r\n" +
                "EXT:\r\n" +
                "LOCATION: $locationUrl\r\n" +
                "SERVER: $SERVER_HEADER\r\n" +
                "ST: $target\r\n" +
                "USN: $usn\r\n" +
                "BOOTID.UPNP.ORG: $bootId\r\n" +
                "CONFIGID.UPNP.ORG: $configId\r\n" +
                "\r\n"
        }

        fun buildNotifyMessage(
            target: String,
            udn: String,
            locationUrl: String,
            nts: String,
            bootId: Int = 1,
            configId: Int = 1
        ): String {
            val usn = buildUsn(target, udn)
            return buildString {
                append("NOTIFY * HTTP/1.1\r\n")
                append("HOST: $MULTICAST_ADDR:$MULTICAST_PORT\r\n")
                if (nts == "ssdp:alive") {
                    append("CACHE-CONTROL: max-age=$CACHE_MAX_AGE\r\n")
                    append("LOCATION: $locationUrl\r\n")
                    append("SERVER: $SERVER_HEADER\r\n")
                }
                append("NT: $target\r\n")
                append("NTS: $nts\r\n")
                append("USN: $usn\r\n")
                append("BOOTID.UPNP.ORG: $bootId\r\n")
                append("CONFIGID.UPNP.ORG: $configId\r\n")
                append("\r\n")
            }
        }

        fun parseHeader(message: String, headerName: String): String? {
            val lines = message.split("\r\n", "\n")
            val prefix = "$headerName:"
            for (i in 1 until lines.size) {
                val line = lines[i]
                if (line.length >= prefix.length && line.startsWith(prefix, ignoreCase = true)) {
                    return line.substring(prefix.length).trim()
                }
            }
            return null
        }
    }

    private val running = AtomicBoolean(false)
    private var socket: MulticastSocket? = null
    private var multicastGroup: InetAddress? = null
    private var networkInterface: NetworkInterface? = null
    private var receiverThread: Thread? = null
    private var scheduler: ScheduledExecutorService? = null

    @Volatile private var currentIp: String = ""
    @Volatile private var currentPort: Int = 49152
    @Volatile private var currentUdn: String = ""
    @Volatile private var bootId: Int = ((System.currentTimeMillis() / 1000L) and 0x7FFFFFFFL).toInt().coerceAtLeast(1)

    private val locationUrl: String
        get() = "http://$currentIp:$currentPort/device.xml"

    @Synchronized
    fun start(ip: String, port: Int, udn: String, interfaceName: String? = null) {
        stop()
        currentIp = ip
        currentPort = port
        currentUdn = udn
        running.set(true)

        try {
            val group = InetAddress.getByName(MULTICAST_ADDR)
            val nif = if (!interfaceName.isNullOrBlank()) {
                try {
                    NetworkInterface.getByName(interfaceName)
                } catch (t: Throwable) {
                    DiagLog.w("SSDP", "按名称获取网卡 $interfaceName 失败", t)
                    null
                }
            } else null

            val ms = MulticastSocket(null)
            ms.reuseAddress = true
            ms.soTimeout = 2000
            ms.timeToLive = 4
            ms.bind(InetSocketAddress(MULTICAST_PORT))
            if (nif != null) {
                try {
                    ms.networkInterface = nif
                    ms.joinGroup(InetSocketAddress(group, MULTICAST_PORT), nif)
                } catch (t: Throwable) {
                    DiagLog.w("SSDP", "指定网卡加入组播失败，回退默认组播加入", t)
                    ms.joinGroup(group)
                }
            } else {
                ms.joinGroup(group)
            }

            socket = ms
            multicastGroup = group
            networkInterface = nif

            receiverThread = Thread({ listenLoop(ms) }, "KitCast-SSDP").apply {
                isDaemon = true
                start()
            }

            scheduler = Executors.newSingleThreadScheduledExecutor { r ->
                Thread(r, "KitCast-SSDP-Notify").apply { isDaemon = true }
            }.also { exec ->
                exec.scheduleAtFixedRate({
                    if (running.get()) sendAliveBurst()
                }, 0L, 45L, TimeUnit.SECONDS)
            }

            DiagLog.i("SSDP", "已启动多播监听 $MULTICAST_ADDR:$MULTICAST_PORT -> $locationUrl")
        } catch (t: Throwable) {
            running.set(false)
            DiagLog.e("SSDP", "启动 SSDP 失败", t)
            throw t
        }
    }

    private fun listenLoop(ms: MulticastSocket) {
        val buf = ByteArray(2048)
        while (running.get() && !ms.isClosed) {
            try {
                val packet = DatagramPacket(buf, buf.size)
                ms.receive(packet)
                val msg = String(packet.data, 0, packet.length, Charsets.UTF_8)
                if (msg.startsWith("M-SEARCH", ignoreCase = true)) {
                    handleMSearch(ms, packet, msg)
                }
            } catch (_: java.net.SocketTimeoutException) {
                // Expected to check running flag periodically
            } catch (t: Throwable) {
                if (running.get()) {
                    DiagLog.w("SSDP", "接收异常", t)
                }
            }
        }
    }

    private fun handleMSearch(ms: MulticastSocket, packet: DatagramPacket, msg: String) {
        val st = parseHeader(msg, "ST") ?: return
        val targets = matchSearchTargets(st, currentUdn)
        if (targets.isEmpty()) return

        DiagLog.ssdpSearchCount.incrementAndGet()
        val loc = locationUrl
        val senderAddr = packet.address
        val senderPort = packet.port
        for (target in targets) {
            try {
                val resp = buildMSearchResponse(target, currentUdn, loc, bootId).toByteArray(Charsets.UTF_8)
                val out = DatagramPacket(resp, resp.size, senderAddr, senderPort)
                ms.send(out)
                DiagLog.ssdpReplyCount.incrementAndGet()
            } catch (t: Throwable) {
                DiagLog.w("SSDP", "回复 M-SEARCH 失败", t)
            }
        }
    }

    fun sendAliveBurst() {
        val ms = socket ?: return
        val group = multicastGroup ?: return
        if (!running.get() || ms.isClosed) return
        Thread({
            try {
                val loc = locationUrl
                for (repeat in 0..1) {
                    for (target in allTargets(currentUdn)) {
                        val bytes = buildNotifyMessage(target, currentUdn, loc, "ssdp:alive", bootId)
                            .toByteArray(Charsets.UTF_8)
                        ms.send(DatagramPacket(bytes, bytes.size, group, MULTICAST_PORT))
                        DiagLog.ssdpNotifyCount.incrementAndGet()
                    }
                    if (repeat == 0) Thread.sleep(150L)
                }
            } catch (t: Throwable) {
                if (running.get()) DiagLog.w("SSDP", "发送 alive 广播失败", t)
            }
        }, "KitCast-SSDP-Burst").apply { isDaemon = true; start() }
    }

    private fun sendByeByeSync() {
        val ms = socket ?: return
        val group = multicastGroup ?: return
        if (ms.isClosed) return
        try {
            val loc = locationUrl
            for (target in allTargets(currentUdn)) {
                val bytes = buildNotifyMessage(target, currentUdn, loc, "ssdp:byebye", bootId)
                    .toByteArray(Charsets.UTF_8)
                ms.send(DatagramPacket(bytes, bytes.size, group, MULTICAST_PORT))
            }
        } catch (t: Throwable) {
            DiagLog.w("SSDP", "发送 byebye 广播失败", t)
        }
    }

    @Synchronized
    fun stop() {
        if (!running.getAndSet(false) && socket == null) return
        try {
            scheduler?.shutdownNow()
        } catch (t: Throwable) {
            DiagLog.w("SSDP", "关闭 SSDP 定时任务异常", t)
        }
        scheduler = null

        sendByeByeSync()

        try {
            val ms = socket
            val group = multicastGroup
            val nif = networkInterface
            if (ms != null && group != null && !ms.isClosed) {
                try {
                    if (nif != null) {
                        ms.leaveGroup(InetSocketAddress(group, MULTICAST_PORT), nif)
                    } else {
                        ms.leaveGroup(group)
                    }
                } catch (t: Throwable) {
                    DiagLog.w("SSDP", "退出 SSDP 组播组异常", t)
                }
                ms.close()
            }
        } catch (t: Throwable) {
            DiagLog.w("SSDP", "关闭 SSDP Socket 异常", t)
        }
        socket = null
        multicastGroup = null
        networkInterface = null
        receiverThread = null
        DiagLog.i("SSDP", "已停止 SSDP 监听")
    }
}
