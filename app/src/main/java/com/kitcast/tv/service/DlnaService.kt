package com.kitcast.tv.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.kitcast.tv.R
import com.kitcast.tv.config.AppPrefs
import com.kitcast.tv.diag.DiagLog
import com.kitcast.tv.dlna.DlnaController
import com.kitcast.tv.dlna.DlnaHttpServer
import com.kitcast.tv.dlna.SsdpServer
import com.kitcast.tv.net.NetworkUtils
import com.kitcast.tv.ui.MainActivity
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

data class ServiceStatus(
    val running: Boolean = false,
    val ip: String = "",
    val port: Int = 0,
    val interfaceName: String = "",
    val isEthernet: Boolean = false,
    val deviceName: String = "",
    val error: String = ""
)

class DlnaService : Service() {
    companion object {
        const val ACTION_START = "com.kitcast.tv.action.START"
        const val ACTION_STOP = "com.kitcast.tv.action.STOP"
        const val ACTION_REANNOUNCE = "com.kitcast.tv.action.REANNOUNCE"
        const val ACTION_RELOAD_CONFIG = "com.kitcast.tv.action.RELOAD_CONFIG"

        private const val CHANNEL_ID = "kitcast_dlna_service"
        private const val NOTIFICATION_ID = 1001
        private const val WATCHDOG_INTERVAL_MS = 15_000L

        @Volatile
        var currentStatus: ServiceStatus = ServiceStatus()
            private set

        interface StatusListener {
            fun onStatusChanged(status: ServiceStatus)
        }

        private val listeners = CopyOnWriteArrayList<StatusListener>()

        fun addStatusListener(listener: StatusListener) {
            listeners.addIfAbsent(listener)
        }

        fun removeStatusListener(listener: StatusListener) {
            listeners.remove(listener)
        }

        fun start(context: Context, action: String = ACTION_START) {
            val intent = Intent(context, DlnaService::class.java).apply { this.action = action }
            try {
                if (Build.VERSION.SDK_INT >= 26) {
                    ContextCompat.startForegroundService(context, intent)
                } else {
                    context.startService(intent)
                }
            } catch (t: Throwable) {
                DiagLog.e("Service", "启动 DlnaService 失败", t)
            }
        }
    }

    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "KitCast-Service-Worker").apply { isDaemon = true }
    }
    private val mainHandler = Handler(Looper.getMainLooper())

    private var httpServer: DlnaHttpServer? = null
    private var ssdpServer: SsdpServer? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var connectivityReceiver: BroadcastReceiver? = null

    @Volatile private var boundIp: String = ""
    @Volatile private var boundInterface: String = ""
    @Volatile private var boundPort: Int = 0
    @Volatile private var destroying: Boolean = false

    private val watchdogRunnable = object : Runnable {
        override fun run() {
            if (!destroying) {
                worker.submit { ensureNetworkServers(forceRestart = false) }
                mainHandler.postDelayed(this, WATCHDOG_INTERVAL_MS)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        AppPrefs.init(this)
        DlnaController.attachContext(this)
        createNotificationChannel()
        startForegroundCompat("正在初始化投屏服务...")
        acquireNetworkLocks()
        registerConnectivityWatcher()
        mainHandler.postDelayed(watchdogRunnable, WATCHDOG_INTERVAL_MS)
        DiagLog.i("Service", "DlnaService onCreate")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_REANNOUNCE -> {
                worker.submit {
                    if (boundIp.isBlank() || httpServer == null || ssdpServer == null) {
                        ensureNetworkServers(forceRestart = true)
                    } else {
                        ssdpServer?.sendAliveBurst()
                        DiagLog.i("Service", "已手动重新广播 SSDP 发现")
                    }
                }
            }
            ACTION_RELOAD_CONFIG -> {
                worker.submit {
                    ensureNetworkServers(forceRestart = true)
                }
            }
            else -> {
                worker.submit {
                    ensureNetworkServers(forceRestart = false)
                }
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        if (AppPrefs.autoStartOnBoot && Build.VERSION.SDK_INT < 31) {
            DiagLog.i("Service", "任务被移除，已预约 3 秒后自恢复投屏服务")
            BootReceiver.scheduleWatchdog(applicationContext, 3_000L)
        }
    }

    override fun onDestroy() {
        destroying = true
        mainHandler.removeCallbacks(watchdogRunnable)
        unregisterConnectivityWatcher()
        stopServersSync()
        releaseNetworkLocks()
        worker.shutdownNow()
        updateStatus(ServiceStatus(running = false, deviceName = AppPrefs.deviceName))
        DiagLog.i("Service", "DlnaService onDestroy")
        super.onDestroy()
    }

    private fun ensureNetworkServers(forceRestart: Boolean) {
        if (destroying) return
        val net = NetworkUtils.getActiveNetwork()
        if (net == null) {
            stopServersSync()
            val msg = "等待网络连接（请检查电视 Wi-Fi 或网线）"
            updateStatus(ServiceStatus(running = false, deviceName = AppPrefs.deviceName, error = msg))
            updateNotification(msg)
            return
        }

        val ipChanged = net.ip != boundIp || net.interfaceName != boundInterface
        if (!forceRestart && !ipChanged && httpServer != null && ssdpServer != null) {
            return
        }

        stopServersSync()
        try {
            val http = DlnaHttpServer(DlnaController)
            val port = http.start(net.ip, AppPrefs.httpPort)
            DlnaController.attachHttpServer(http)

            val ssdp = SsdpServer()
            ssdp.start(net.ip, port, AppPrefs.udn, net.interfaceName)

            httpServer = http
            ssdpServer = ssdp
            boundIp = net.ip
            boundInterface = net.interfaceName
            boundPort = port

            val kind = if (net.isEthernet) "有线网络" else "Wi-Fi"
            val status = ServiceStatus(
                running = true,
                ip = net.ip,
                port = port,
                interfaceName = net.interfaceName,
                isEthernet = net.isEthernet,
                deviceName = AppPrefs.deviceName,
                error = ""
            )
            updateStatus(status)
            updateNotification("已就绪 · ${net.ip}:$port ($kind)")
            DiagLog.i("Service", "DLNA 已就绪: ${AppPrefs.deviceName} @ ${net.ip}:$port (${net.interfaceName})")
        } catch (t: Throwable) {
            stopServersSync()
            val err = "启动投屏服务失败: ${t.message}"
            DiagLog.e("Service", err, t)
            updateStatus(ServiceStatus(running = false, deviceName = AppPrefs.deviceName, error = err))
            updateNotification(err)
        }
    }

    private fun stopServersSync() {
        try {
            ssdpServer?.stop()
        } catch (t: Throwable) {
            DiagLog.w("Service", "停止 SSDP 服务异常", t)
        }
        ssdpServer = null
        try {
            httpServer?.stop()
        } catch (t: Throwable) {
            DiagLog.w("Service", "停止 HTTP 服务异常", t)
        }
        httpServer = null
        DlnaController.attachHttpServer(null)
        boundIp = ""
        boundInterface = ""
        boundPort = 0
    }

    private fun updateStatus(status: ServiceStatus) {
        currentStatus = status
        DiagLog.serviceRunning = status.running
        DiagLog.serviceEndpoint = if (status.running) "http://${status.ip}:${status.port}/device.xml" else ""
        DiagLog.serviceNetworkLabel = if (status.interfaceName.isNotBlank()) {
            val type = if (status.isEthernet) "有线" else "Wi-Fi"
            "${status.interfaceName} ($type)"
        } else ""

        mainHandler.post {
            for (listener in listeners) {
                try {
                    listener.onStatusChanged(status)
                } catch (t: Throwable) {
                    DiagLog.w("Service", "通知状态监听异常", t)
                }
            }
        }
    }

    private fun acquireNetworkLocks() {
        try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            multicastLock = wm.createMulticastLock("KitCast-MulticastLock").apply {
                setReferenceCounted(false)
                acquire()
            }
            @Suppress("DEPRECATION")
            val lockMode = if (Build.VERSION.SDK_INT >= 29) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = wm.createWifiLock(lockMode, "KitCast-WifiLock").apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (t: Throwable) {
            DiagLog.w("Service", "获取 MulticastLock/WifiLock 异常", t)
        }
    }

    private fun releaseNetworkLocks() {
        try {
            if (multicastLock?.isHeld == true) multicastLock?.release()
        } catch (t: Throwable) {
            DiagLog.w("Service", "释放 MulticastLock 异常", t)
        }
        multicastLock = null
        try {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        } catch (t: Throwable) {
            DiagLog.w("Service", "释放 WifiLock 异常", t)
        }
        wifiLock = null
    }

    @Suppress("DEPRECATION")
    private fun registerConnectivityWatcher() {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (destroying) return
                if (intent?.action == Intent.ACTION_SCREEN_ON) {
                    worker.submit {
                        if (boundIp.isNotBlank() && httpServer != null && ssdpServer != null) {
                            ssdpServer?.sendAliveBurst()
                            DiagLog.i("Service", "屏幕唤醒，已补发 SSDP 发现广播")
                        } else {
                            ensureNetworkServers(forceRestart = false)
                        }
                    }
                } else {
                    worker.submit { ensureNetworkServers(forceRestart = false) }
                }
            }
        }
        connectivityReceiver = receiver
        try {
            val filter = IntentFilter().apply {
                addAction(ConnectivityManager.CONNECTIVITY_ACTION)
                addAction(Intent.ACTION_SCREEN_ON)
            }
            registerReceiver(receiver, filter)
        } catch (t: Throwable) {
            DiagLog.w("Service", "注册网络与唤醒监听失败", t)
        }
    }

    private fun unregisterConnectivityWatcher() {
        val r = connectivityReceiver ?: return
        connectivityReceiver = null
        try {
            unregisterReceiver(r)
        } catch (t: Throwable) {
            DiagLog.w("Service", "注销网络监听异常", t)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val ch = NotificationChannel(
                CHANNEL_ID,
                "KitCast 投屏接收服务",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "保持 DLNA 投屏接收服务在后台运行"
            }
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(text: String): Notification {
        val flags = if (Build.VERSION.SDK_INT >= 23) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val pi = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), flags)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_cast)
            .setContentTitle(AppPrefs.deviceName)
            .setContentText(text)
            .setContentIntent(pi)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun startForegroundCompat(text: String) {
        try {
            val fgType = if (Build.VERSION.SDK_INT >= 29) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            } else {
                0
            }
            ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(text), fgType)
        } catch (t: Throwable) {
            DiagLog.w("Service", "startForeground 失败", t)
        }
    }

    private fun updateNotification(text: String) {
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIFICATION_ID, buildNotification(text))
        } catch (t: Throwable) {
            DiagLog.w("Service", "更新前台通知失败", t)
        }
    }
}
