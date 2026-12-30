package com.kitcast.tv.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.kitcast.tv.config.AppPrefs
import com.kitcast.tv.diag.DiagLog

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        AppPrefs.init(context)
        DiagLog.i("Boot", "收到系统广播: $action, autoStart=${AppPrefs.autoStartOnBoot}")
        if (AppPrefs.autoStartOnBoot) {
            DlnaService.start(context, DlnaService.ACTION_START)
        }
    }
}
