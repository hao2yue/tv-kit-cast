package com.kitcast.tv.diag

import android.content.Context
import android.media.MediaCodecList
import android.os.Build
import android.os.Environment
import android.util.Log
import com.kitcast.tv.config.AppPrefs
import com.kitcast.tv.net.NetworkUtils
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

object DiagLog {
    private const val MAX_ENTRIES = 300
    private val timeFormat = ThreadLocal.withInitial {
        SimpleDateFormat("HH:mm:ss", Locale.US)
    }

    data class Entry(
        val time: String,
        val level: Char,
        val tag: String,
        val message: String
    ) {
        fun format(): String = "[$time] $level/$tag: $message"
    }

    interface Listener {
        fun onLogUpdated()
    }

    private val entries = ArrayDeque<Entry>(MAX_ENTRIES)
    private val listeners = CopyOnWriteArrayList<Listener>()

    val ssdpSearchCount = AtomicInteger(0)
    val ssdpReplyCount = AtomicInteger(0)
    val ssdpNotifyCount = AtomicInteger(0)
    val httpRequestCount = AtomicInteger(0)

    @Volatile var lastCastUrl: String = ""
    @Volatile var lastCastTitle: String = ""
    @Volatile var lastError: String = ""

    @Volatile var serviceRunning: Boolean = false
    @Volatile var serviceEndpoint: String = ""
    @Volatile var serviceNetworkLabel: String = ""

    fun i(tag: String, message: String) {
        record('I', tag, message)
        safeAndroidLog { Log.i("KitCast/$tag", message) }
    }

    fun w(tag: String, message: String, tr: Throwable? = null) {
        val full = if (tr != null) "$message (${tr.javaClass.simpleName}: ${tr.message})" else message
        record('W', tag, full)
        safeAndroidLog {
            if (tr != null) Log.w("KitCast/$tag", full, tr) else Log.w("KitCast/$tag", full)
        }
    }

    fun e(tag: String, message: String, tr: Throwable? = null) {
        val full = if (tr != null) "$message (${tr.javaClass.simpleName}: ${tr.message})" else message
        lastError = full
        record('E', tag, full)
        safeAndroidLog { Log.e("KitCast/$tag", full, tr) }
    }

    private inline fun safeAndroidLog(block: () -> Unit) {
        try {
            block()
        } catch (_: Throwable) {
            // Safe when running JVM unit tests
        }
    }

    private fun record(level: Char, tag: String, message: String) {
        val ts = try {
            timeFormat.get()?.format(Date()) ?: ""
        } catch (t: Throwable) {
            safeAndroidLog { Log.w("KitCast/Diag", "格式化日志时间失败", t) }
            ""
        }
        val entry = Entry(ts, level, tag, message)
        synchronized(entries) {
            if (entries.size >= MAX_ENTRIES) {
                entries.removeFirst()
            }
            entries.addLast(entry)
        }
        for (l in listeners) {
            try {
                l.onLogUpdated()
            } catch (t: Throwable) {
                safeAndroidLog { Log.w("KitCast/Diag", "通知日志监听失败", t) }
            }
        }
    }

    fun addListener(listener: Listener) {
        listeners.addIfAbsent(listener)
    }

    fun removeListener(listener: Listener) {
        listeners.remove(listener)
    }

    fun snapshotText(): String {
        synchronized(entries) {
            if (entries.isEmpty()) return "（暂无日志）"
            return entries.joinToString("\n") { it.format() }
        }
    }

    fun clear() {
        synchronized(entries) {
            entries.clear()
        }
        for (l in listeners) {
            try {
                l.onLogUpdated()
            } catch (t: Throwable) {
                safeAndroidLog { Log.w("KitCast/Diag", "清空日志通知监听失败", t) }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun queryVideoDecoders(): String {
        return try {
            val avc = mutableListOf<String>()
            val hevc = mutableListOf<String>()
            val count = MediaCodecList.getCodecCount()
            for (i in 0 until count) {
                val info = MediaCodecList.getCodecInfoAt(i)
                if (info.isEncoder) continue
                val types = info.supportedTypes
                for (t in types) {
                    if (t.equals("video/avc", ignoreCase = true) && !avc.contains(info.name)) {
                        avc.add(info.name)
                    } else if (t.equals("video/hevc", ignoreCase = true) && !hevc.contains(info.name)) {
                        hevc.add(info.name)
                    }
                }
            }
            buildString {
                append("H.264: ").append(if (avc.isEmpty()) "未检测到" else avc.joinToString(", "))
                append("\nH.265/HEVC: ").append(if (hevc.isEmpty()) "不支持" else hevc.joinToString(", "))
            }
        } catch (t: Throwable) {
            w("Diag", "解码器探测失败", t)
            "解码器探测失败: ${t.message}"
        }
    }

    @Suppress("DEPRECATION")
    fun collectDeviceSummary(): String {
        val abis = if (Build.VERSION.SDK_INT >= 21) {
            Build.SUPPORTED_ABIS.joinToString(", ")
        } else {
            listOfNotNull(Build.CPU_ABI, Build.CPU_ABI2).filter { it.isNotBlank() }.joinToString(", ")
        }
        val netAll = NetworkUtils.describeAllInterfaces()
        val bootHistory = AppPrefs.bootHistory.ifBlank { "无" }
        val lastCrash = AppPrefs.lastCrash.ifBlank { "无" }
        return buildString {
            appendLine("=== 设备与系统 ===")
            appendLine("设备: ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("系统: Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("ABI: $abis")
            appendLine("投屏名称: ${AppPrefs.deviceName}")
            appendLine("UDN: ${AppPrefs.udn}")
            appendLine("默认内核: ${AppPrefs.playerEngine.displayName}")
            appendLine("HTTPS 兼容(TLS 1.2): ${if (AppPrefs.httpsCompatMode) "开启" else "关闭"}")
            appendLine("开机自启: ${if (AppPrefs.autoStartOnBoot) "开启" else "关闭"}")
            appendLine()
            appendLine("=== 服务与网络 ===")
            appendLine("服务状态: ${if (serviceRunning) "运行中" else "未运行"}")
            appendLine("HTTP 端点: ${serviceEndpoint.ifBlank { "未绑定" }}")
            appendLine("当前网卡: ${serviceNetworkLabel.ifBlank { "未知" }}")
            appendLine("所有活动 IPv4: ${netAll.ifBlank { "无" }}")
            appendLine()
            appendLine("=== 协议统计 ===")
            appendLine("SSDP M-SEARCH 收到: ${ssdpSearchCount.get()}")
            appendLine("SSDP 单播回复: ${ssdpReplyCount.get()}")
            appendLine("SSDP NOTIFY 广播: ${ssdpNotifyCount.get()}")
            appendLine("HTTP/SOAP 请求: ${httpRequestCount.get()}")
            appendLine("最近投屏标题: ${lastCastTitle.ifBlank { "无" }}")
            appendLine("最近投屏地址: ${lastCastUrl.ifBlank { "无" }}")
            appendLine("最近错误: ${lastError.ifBlank { "无" }}")
            appendLine()
            appendLine("=== 视频硬解/软解 ===")
            appendLine(queryVideoDecoders())
            appendLine()
            appendLine("=== 最近自启记录 ===")
            appendLine(bootHistory)
            appendLine()
            appendLine("=== 上次崩溃记录 ===")
            appendLine(lastCrash)
        }.trimEnd()
    }

    fun exportLogToStorage(context: Context): String {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val content = collectDeviceSummary() + "\n\n=== 实时日志 ===\n" + snapshotText() + "\n"
        val candidates = mutableListOf<File>()
        try {
            val dl = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            if (dl != null) candidates.add(File(dl, "kitcast-diag-$stamp.txt"))
        } catch (t: Throwable) {
            w("Diag", "获取公共下载目录失败", t)
        }
        context.getExternalFilesDir(null)?.let {
            candidates.add(File(it, "kitcast-diag-$stamp.txt"))
        }
        candidates.add(File(context.filesDir, "kitcast-diag-$stamp.txt"))

        var lastEx: Throwable? = null
        for (file in candidates) {
            try {
                file.parentFile?.mkdirs()
                file.writeText(content, Charsets.UTF_8)
                i("Diag", "已导出诊断日志: ${file.absolutePath}")
                return file.absolutePath
            } catch (t: Throwable) {
                w("Diag", "写入诊断日志到 ${file.absolutePath} 失败", t)
                lastEx = t
            }
        }
        throw IllegalStateException("导出失败: ${lastEx?.message}", lastEx)
    }
}
