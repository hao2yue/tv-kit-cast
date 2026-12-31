package com.kitcast.tv.net

import com.kitcast.tv.diag.DiagLog
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Collections

data class NetworkInfoSummary(
    val ip: String,
    val interfaceName: String,
    val isEthernet: Boolean,
    val macAddress: String
)

object NetworkUtils {
    fun getActiveNetwork(): NetworkInfoSummary? {
        return try {
            val interfaces = Collections.list(NetworkInterface.getNetworkInterfaces())
            val candidates = mutableListOf<Pair<Int, NetworkInfoSummary>>()
            for (nif in interfaces) {
                if (!nif.isUp || nif.isLoopback || nif.isVirtual) continue
                val name = (nif.name ?: "").lowercase()
                val isEth = name.startsWith("eth") || name.startsWith("en")
                val isWlan = name.startsWith("wlan") || name.startsWith("wl")
                val mac = try {
                    nif.hardwareAddress?.joinToString(":") { "%02X".format(it) } ?: ""
                } catch (t: Throwable) {
                    DiagLog.w("Net", "读取网卡 ${nif.name} MAC 地址失败", t)
                    ""
                }
                for (addr in Collections.list(nif.inetAddresses)) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                        val ip = addr.hostAddress ?: continue
                        val score = when {
                            isEth && addr.isSiteLocalAddress -> 100
                            isWlan && addr.isSiteLocalAddress -> 90
                            addr.isSiteLocalAddress -> 70
                            isEth -> 50
                            isWlan -> 40
                            else -> 10
                        }
                        candidates.add(score to NetworkInfoSummary(ip, nif.name ?: "unknown", isEth, mac))
                    }
                }
            }
            candidates.maxByOrNull { it.first }?.second
        } catch (t: Throwable) {
            DiagLog.e("Net", "枚举活动网卡失败", t)
            null
        }
    }

    fun describeAllInterfaces(): String {
        return try {
            val out = mutableListOf<String>()
            for (nif in Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!nif.isUp || nif.isLoopback) continue
                for (addr in Collections.list(nif.inetAddresses)) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        out.add("${nif.name}=${addr.hostAddress}")
                    }
                }
            }
            out.joinToString(", ")
        } catch (t: Throwable) {
            DiagLog.w("Net", "读取网卡列表失败", t)
            ""
        }
    }
}
