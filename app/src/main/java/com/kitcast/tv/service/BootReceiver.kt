package com.kitcast.tv.service

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import com.kitcast.tv.config.AppPrefs
import com.kitcast.tv.diag.DiagLog

object BootStartupPolicy {
    const val ACTION_BOOT_WATCHDOG = "com.kitcast.tv.action.BOOT_WATCHDOG"

    private val PRIMARY_BOOT_ACTIONS = setOf(
        Intent.ACTION_BOOT_COMPLETED,
        "android.intent.action.LOCKED_BOOT_COMPLETED",
        "android.intent.action.QUICKBOOT_POWERON",
        "com.htc.intent.action.QUICKBOOT_POWERON",
        Intent.ACTION_REBOOT,
        Intent.ACTION_MY_PACKAGE_REPLACED
    )

    private val FALLBACK_WAKE_ACTIONS = setOf(
        "android.net.conn.CONNECTIVITY_CHANGE",
        "android.net.wifi.STATE_CHANGE",
        "android.net.wifi.WIFI_STATE_CHANGED",
        Intent.ACTION_MEDIA_MOUNTED,
        Intent.ACTION_USER_PRESENT,
        Intent.ACTION_POWER_CONNECTED,
        "android.intent.action.DREAMING_STOPPED",
        Intent.ACTION_TIME_CHANGED
    )

    enum class Decision {
        START_AND_SCHEDULE_WATCHDOG,
        START_ONLY,
        SKIP_DISABLED,
        SKIP_ALREADY_RUNNING,
        SKIP_UNSUPPORTED_API,
        SKIP_UNKNOWN_ACTION
    }

    fun isPrimaryBootAction(action: String?): Boolean = action != null && action in PRIMARY_BOOT_ACTIONS

    fun decide(
        action: String?,
        autoStartEnabled: Boolean,
        serviceRunning: Boolean,
        sdkInt: Int
    ): Decision {
        if (action.isNullOrBlank()) return Decision.SKIP_UNKNOWN_ACTION
        if (!autoStartEnabled) return Decision.SKIP_DISABLED

        if (action in PRIMARY_BOOT_ACTIONS) {
            return if (sdkInt < 31) {
                Decision.START_AND_SCHEDULE_WATCHDOG
            } else {
                Decision.START_ONLY
            }
        }

        if (action == ACTION_BOOT_WATCHDOG) {
            if (serviceRunning) return Decision.SKIP_ALREADY_RUNNING
            return if (sdkInt < 31) Decision.START_ONLY else Decision.SKIP_UNSUPPORTED_API
        }

        if (action in FALLBACK_WAKE_ACTIONS) {
            if (serviceRunning) return Decision.SKIP_ALREADY_RUNNING
            return if (sdkInt < 31) {
                Decision.START_AND_SCHEDULE_WATCHDOG
            } else {
                Decision.SKIP_UNSUPPORTED_API
            }
        }

        return Decision.SKIP_UNKNOWN_ACTION
    }
}

class BootReceiver : BroadcastReceiver() {
    companion object {
        private const val WATCHDOG_REQUEST_CODE = 2001
        const val DEFAULT_WATCHDOG_DELAY_MS = 35_000L

        fun scheduleWatchdog(context: Context, delayMs: Long = DEFAULT_WATCHDOG_DELAY_MS) {
            try {
                val am = context.applicationContext.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
                val pi = buildWatchdogPendingIntent(context.applicationContext)
                val triggerAt = SystemClock.elapsedRealtime() + delayMs
                am.set(AlarmManager.ELAPSED_REALTIME, triggerAt, pi)
                DiagLog.i("Boot", "已预约 ${delayMs / 1000}s 后开机自启复检")
            } catch (t: Throwable) {
                DiagLog.w("Boot", "预约开机自启复检失败", t)
            }
        }

        fun cancelWatchdog(context: Context) {
            try {
                val am = context.applicationContext.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
                am.cancel(buildWatchdogPendingIntent(context.applicationContext))
            } catch (t: Throwable) {
                DiagLog.w("Boot", "取消开机自启复检失败", t)
            }
        }

        private fun buildWatchdogPendingIntent(context: Context): PendingIntent {
            val intent = Intent(context, BootReceiver::class.java).apply {
                action = BootStartupPolicy.ACTION_BOOT_WATCHDOG
            }
            val flags = if (Build.VERSION.SDK_INT >= 23) {
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
            return PendingIntent.getBroadcast(context, WATCHDOG_REQUEST_CODE, intent, flags)
        }
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        AppPrefs.init(context)
        val running = DlnaService.currentStatus.running
        val decision = BootStartupPolicy.decide(
            action = action,
            autoStartEnabled = AppPrefs.autoStartOnBoot,
            serviceRunning = running,
            sdkInt = Build.VERSION.SDK_INT
        )
        val shortAction = action.substringAfterLast('.')
        when (decision) {
            BootStartupPolicy.Decision.START_AND_SCHEDULE_WATCHDOG -> {
                DiagLog.i("Boot", "收到广播 $shortAction，拉起投屏服务并预约复检 (running=$running)")
                AppPrefs.recordBootEvent("$shortAction -> 拉起服务+复检")
                DlnaService.start(context.applicationContext, DlnaService.ACTION_START)
                scheduleWatchdog(context.applicationContext)
            }
            BootStartupPolicy.Decision.START_ONLY -> {
                DiagLog.i("Boot", "收到广播 $shortAction，拉起投屏服务 (running=$running)")
                AppPrefs.recordBootEvent("$shortAction -> 拉起服务")
                DlnaService.start(context.applicationContext, DlnaService.ACTION_START)
            }
            BootStartupPolicy.Decision.SKIP_DISABLED -> {
                if (BootStartupPolicy.isPrimaryBootAction(action)) {
                    DiagLog.i("Boot", "收到开机广播 $shortAction，但开机自启已关闭")
                    AppPrefs.recordBootEvent("$shortAction -> 已忽略(自启关闭)")
                }
            }
            BootStartupPolicy.Decision.SKIP_ALREADY_RUNNING,
            BootStartupPolicy.Decision.SKIP_UNSUPPORTED_API,
            BootStartupPolicy.Decision.SKIP_UNKNOWN_ACTION -> Unit
        }
    }
}
