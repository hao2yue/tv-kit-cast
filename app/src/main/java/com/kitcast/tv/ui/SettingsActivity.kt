package com.kitcast.tv.ui

import android.app.AlertDialog
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.kitcast.tv.R
import com.kitcast.tv.config.AppPrefs
import com.kitcast.tv.config.PlayerEngine
import com.kitcast.tv.service.BootReceiver
import com.kitcast.tv.service.DlnaService

class SettingsActivity : AppCompatActivity() {
    private lateinit var btnDeviceName: Button
    private lateinit var btnAutoStart: Button
    private lateinit var btnEngine: Button
    private lateinit var btnHttpsCompat: Button
    private lateinit var btnLoopSingle: Button
    private lateinit var btnBack: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppPrefs.init(this)
        setContentView(R.layout.activity_settings)

        btnDeviceName = findViewById(R.id.btnDeviceName)
        btnAutoStart = findViewById(R.id.btnAutoStart)
        btnEngine = findViewById(R.id.btnEngine)
        btnHttpsCompat = findViewById(R.id.btnHttpsCompat)
        btnLoopSingle = findViewById(R.id.btnLoopSingle)
        btnBack = findViewById(R.id.btnBack)

        btnDeviceName.setOnClickListener { showNameDialog() }
        btnAutoStart.setOnClickListener {
            AppPrefs.autoStartOnBoot = !AppPrefs.autoStartOnBoot
            if (!AppPrefs.autoStartOnBoot) {
                BootReceiver.cancelWatchdog(this)
            }
            refreshLabels()
        }
        btnEngine.setOnClickListener {
            AppPrefs.playerEngine = if (AppPrefs.playerEngine == PlayerEngine.EXOPLAYER) {
                PlayerEngine.MEDIAPLAYER
            } else {
                PlayerEngine.EXOPLAYER
            }
            refreshLabels()
        }
        btnHttpsCompat.setOnClickListener {
            AppPrefs.httpsCompatMode = !AppPrefs.httpsCompatMode
            refreshLabels()
        }
        btnLoopSingle.setOnClickListener {
            AppPrefs.loopSingle = !AppPrefs.loopSingle
            refreshLabels()
        }
        btnBack.setOnClickListener { finish() }

        refreshLabels()
        btnDeviceName.requestFocus()
    }

    private fun refreshLabels() {
        btnDeviceName.text = "设备投屏名称：  ${AppPrefs.deviceName}   (点击修改)"
        btnAutoStart.text = "开机自动启动投屏服务：  ${if (AppPrefs.autoStartOnBoot) "已开启" else "已关闭"}"
        btnEngine.text = "默认播放内核：  ${AppPrefs.playerEngine.displayName}"
        btnHttpsCompat.text = "Android 4.4 HTTPS 兼容模式 (TLS 1.2)：  ${if (AppPrefs.httpsCompatMode) "已开启 (推荐)" else "已关闭"}"
        btnLoopSingle.text = "单集循环播放：  ${if (AppPrefs.loopSingle) "已开启（当前视频播完重播）" else "已关闭（播完自动连播下一集）"}"
    }

    private fun showNameDialog() {
        val presets = arrayOf(
            "客厅电视 (KitCast)",
            "卧室电视 (KitCast)",
            "书房电视 (KitCast)",
            "安卓电视 (KitCast)",
            "自定义输入..."
        )
        AlertDialog.Builder(this)
            .setTitle("选择或输入投屏名称")
            .setItems(presets) { _, which ->
                if (which < presets.lastIndex) {
                    applyDeviceName(presets[which])
                } else {
                    showCustomNameInput()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showCustomNameInput() {
        val edit = EditText(this).apply {
            setText(AppPrefs.deviceName)
            setSingleLine(true)
        }
        AlertDialog.Builder(this)
            .setTitle("自定义投屏名称")
            .setView(edit)
            .setPositiveButton("保存") { _, _ ->
                applyDeviceName(edit.text.toString())
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun applyDeviceName(name: String) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        AppPrefs.deviceName = clean
        refreshLabels()
        DlnaService.start(this, DlnaService.ACTION_RELOAD_CONFIG)
        Toast.makeText(this, "已更新为「$clean」并重新广播", Toast.LENGTH_SHORT).show()
    }
}
