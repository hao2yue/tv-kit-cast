package com.kitcast.tv

import android.util.Log
import androidx.multidex.MultiDexApplication
import com.kitcast.tv.config.AppPrefs
import com.kitcast.tv.diag.DiagLog
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class KitCastApp : MultiDexApplication() {
    override fun onCreate() {
        super.onCreate()
        AppPrefs.init(this)
        DiagLog.i("App", "KitCast 启动: deviceName=${AppPrefs.deviceName}, api=${android.os.Build.VERSION.SDK_INT}")

        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val sw = StringWriter()
                throwable.printStackTrace(PrintWriter(sw))
                val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
                val summary = "[$ts] Thread=${thread.name}\n${sw.toString().take(3000)}"
                AppPrefs.saveLastCrash(summary)
                DiagLog.e("Crash", summary)
            } catch (t: Throwable) {
                Log.e("KitCast/Crash", "保存崩溃记录失败", t)
            }
            defaultHandler?.uncaughtException(thread, throwable)
        }
    }
}
