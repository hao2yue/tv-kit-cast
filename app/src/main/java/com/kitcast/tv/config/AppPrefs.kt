package com.kitcast.tv.config

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

enum class PlayerEngine(val displayName: String) {
    EXOPLAYER("ExoPlayer 2.19 (推荐)"),
    MEDIAPLAYER("系统原生 MediaPlayer");

    companion object {
        fun fromName(name: String?): PlayerEngine {
            return values().firstOrNull { it.name == name } ?: EXOPLAYER
        }
    }
}

object AppPrefs {
    private const val PREF_NAME = "kitcast_prefs"
    private const val KEY_DEVICE_NAME = "device_name"
    private const val KEY_UDN = "udn"
    private const val KEY_AUTO_START = "auto_start_on_boot"
    private const val KEY_PLAYER_ENGINE = "player_engine"
    private const val KEY_HTTPS_COMPAT = "https_compat_mode"
    private const val KEY_HTTP_PORT = "http_port"
    private const val KEY_LOOP_SINGLE = "loop_single"
    private const val KEY_LAST_CRASH = "last_crash"
    private const val KEY_BOOT_HISTORY = "boot_trigger_history"
    private const val MAX_BOOT_HISTORY = 5

    @Volatile
    private var prefs: SharedPreferences? = null

    fun init(context: Context) {
        if (prefs == null) {
            prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            // Ensure persistent UDN exists
            udn
        }
    }

    private fun requirePrefs(): SharedPreferences {
        return checkNotNull(prefs) { "AppPrefs.init(context) must be called first" }
    }

    fun defaultDeviceName(): String {
        val model = (Build.MODEL ?: "").trim()
        return if (model.isNotEmpty()) "$model (KitCast)" else "安卓电视 (KitCast)"
    }

    var deviceName: String
        get() = requirePrefs().getString(KEY_DEVICE_NAME, null)?.takeIf { it.isNotBlank() } ?: defaultDeviceName()
        set(value) {
            val trimmed = value.trim().ifEmpty { defaultDeviceName() }
            requirePrefs().edit().putString(KEY_DEVICE_NAME, trimmed).apply()
        }

    val udn: String
        get() {
            val p = requirePrefs()
            val existing = p.getString(KEY_UDN, null)
            if (!existing.isNullOrBlank()) return existing
            val created = "uuid:${UUID.randomUUID()}"
            p.edit().putString(KEY_UDN, created).apply()
            return created
        }

    var autoStartOnBoot: Boolean
        get() = requirePrefs().getBoolean(KEY_AUTO_START, true)
        set(value) {
            requirePrefs().edit().putBoolean(KEY_AUTO_START, value).apply()
        }

    var playerEngine: PlayerEngine
        get() = PlayerEngine.fromName(requirePrefs().getString(KEY_PLAYER_ENGINE, null))
        set(value) {
            requirePrefs().edit().putString(KEY_PLAYER_ENGINE, value.name).apply()
        }

    var httpsCompatMode: Boolean
        get() = requirePrefs().getBoolean(KEY_HTTPS_COMPAT, Build.VERSION.SDK_INT < 24)
        set(value) {
            requirePrefs().edit().putBoolean(KEY_HTTPS_COMPAT, value).apply()
        }

    var httpPort: Int
        get() = requirePrefs().getInt(KEY_HTTP_PORT, 49152)
        set(value) {
            requirePrefs().edit().putInt(KEY_HTTP_PORT, value).apply()
        }

    var loopSingle: Boolean
        get() = requirePrefs().getBoolean(KEY_LOOP_SINGLE, false)
        set(value) {
            requirePrefs().edit().putBoolean(KEY_LOOP_SINGLE, value).apply()
        }

    val lastCrash: String
        get() = requirePrefs().getString(KEY_LAST_CRASH, "") ?: ""

    fun saveLastCrash(text: String) {
        // commit() synchronously so it persists before process dies
        requirePrefs().edit().putString(KEY_LAST_CRASH, text).commit()
    }

    fun clearLastCrash() {
        requirePrefs().edit().remove(KEY_LAST_CRASH).apply()
    }

    val bootHistory: String
        get() = requirePrefs().getString(KEY_BOOT_HISTORY, "") ?: ""

    fun recordBootEvent(event: String) {
        val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        val line = "[$ts] $event"
        val existing = bootHistory
            .lineSequence()
            .filter { it.isNotBlank() }
            .toMutableList()
        existing.add(0, line)
        val trimmed = existing.take(MAX_BOOT_HISTORY).joinToString("\n")
        // commit() synchronously so it persists even if TV ROM kills the process shortly after boot
        requirePrefs().edit().putString(KEY_BOOT_HISTORY, trimmed).commit()
    }
}
