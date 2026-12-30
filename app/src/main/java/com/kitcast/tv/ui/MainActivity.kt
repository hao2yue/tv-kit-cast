package com.kitcast.tv.ui

import android.app.AlertDialog
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.kitcast.tv.R
import com.kitcast.tv.config.AppPrefs
import com.kitcast.tv.player.PlayerActivity
import com.kitcast.tv.service.DlnaService
import com.kitcast.tv.service.ServiceStatus

class MainActivity : AppCompatActivity(), DlnaService.Companion.StatusListener {
    private lateinit var statusDot: View
    private lateinit var statusText: TextView
    private lateinit var deviceNameText: TextView
    private lateinit var endpointText: TextView
    private lateinit var networkTypeText: TextView
    private lateinit var metaText: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppPrefs.init(this)
        setContentView(R.layout.activity_main)

        statusDot = findViewById(R.id.statusDot)
        statusText = findViewById(R.id.statusText)
        deviceNameText = findViewById(R.id.deviceNameText)
        endpointText = findViewById(R.id.endpointText)
        networkTypeText = findViewById(R.id.networkTypeText)
        metaText = findViewById(R.id.metaText)

        val cardReannounce: View = findViewById(R.id.cardReannounce)
        val cardDecodeTest: View = findViewById(R.id.cardDecodeTest)
        val cardSettings: View = findViewById(R.id.cardSettings)
        val cardDiagnostics: View = findViewById(R.id.cardDiagnostics)

        cardReannounce.setOnClickListener {
            DlnaService.start(this, DlnaService.ACTION_REANNOUNCE)
            Toast.makeText(this, "已重新广播 SSDP 投屏信号", Toast.LENGTH_SHORT).show()
        }
        cardDecodeTest.setOnClickListener {
            showDecodeTestDialog()
        }
        cardSettings.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        cardDiagnostics.setOnClickListener {
            startActivity(Intent(this, DiagnosticsActivity::class.java))
        }

        cardReannounce.requestFocus()
        DlnaService.start(this, DlnaService.ACTION_START)
    }

    override fun onResume() {
        super.onResume()
        DlnaService.addStatusListener(this)
        renderStatus(DlnaService.currentStatus)
        renderMeta()
    }

    override fun onPause() {
        DlnaService.removeStatusListener(this)
        super.onPause()
    }

    override fun onStatusChanged(status: ServiceStatus) {
        renderStatus(status)
    }

    private fun renderStatus(status: ServiceStatus) {
        deviceNameText.text = AppPrefs.deviceName
        if (status.running && status.ip.isNotBlank()) {
            statusDot.setBackgroundResource(R.drawable.dot_ready)
            statusText.text = "DLNA 投屏已就绪"
            statusText.setTextColor(resources.getColor(R.color.kc_green))
            endpointText.text = "${status.ip}:${status.port}"
            val netKind = if (status.isEthernet) "有线网络 (${status.interfaceName})" else "Wi-Fi (${status.interfaceName})"
            networkTypeText.text = netKind
        } else {
            statusDot.setBackgroundResource(R.drawable.dot_waiting)
            statusText.text = status.error.ifBlank { "正在等待网络与服务启动..." }
            statusText.setTextColor(resources.getColor(R.color.kc_amber))
            endpointText.text = "--.--.--.--"
            networkTypeText.text = "请确认电视与手机在同一局域网"
        }
    }

    private fun renderMeta() {
        val loopLabel = if (AppPrefs.loopSingle) "单集循环" else "自动连播"
        metaText.text = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})  ·  默认内核: ${AppPrefs.playerEngine.displayName}  ·  连播: $loopLabel  ·  开机自启: ${if (AppPrefs.autoStartOnBoot) "开" else "关"}  ·  HTTPS 兼容: ${if (AppPrefs.httpsCompatMode) "开" else "关"}"
    }

    private fun showDecodeTestDialog() {
        val items = arrayOf(
            "播放测试视频 1 (HTTP MP4 · 720p H.264)",
            "播放测试视频 2 (HTTPS MP4 · 验证 TLS 1.2)",
            "播放测试视频 3 (HTTPS HLS m3u8 · 验证流媒体)",
            "手动输入测试 URL (mp4 / m3u8 / ts)"
        )
        AlertDialog.Builder(this)
            .setTitle("本机解码与网络测试")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> launchTestPlayer(
                        "http://vjs.zencdn.net/v/oceans.mp4",
                        "测试视频 (HTTP MP4)"
                    )
                    1 -> launchTestPlayer(
                        "https://vjs.zencdn.net/v/oceans.mp4",
                        "测试视频 (HTTPS TLS 1.2)"
                    )
                    2 -> launchTestPlayer(
                        "https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8",
                        "测试视频 (HTTPS HLS m3u8)"
                    )
                    3 -> showCustomUrlDialog()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showCustomUrlDialog() {
        val input = EditText(this).apply {
            hint = "http://... 或 https://..."
            setSingleLine(true)
        }
        AlertDialog.Builder(this)
            .setTitle("输入测试视频地址")
            .setView(input)
            .setPositiveButton("播放") { _, _ ->
                val url = input.text.toString().trim()
                if (url.startsWith("http://", true) || url.startsWith("https://", true)) {
                    launchTestPlayer(url, "自定义测试流")
                } else {
                    Toast.makeText(this, "请输入 http:// 或 https:// 开头的地址", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun launchTestPlayer(url: String, title: String) {
        val intent = Intent(this, PlayerActivity::class.java).apply {
            putExtra(PlayerActivity.EXTRA_URL, url)
            putExtra(PlayerActivity.EXTRA_TITLE, title)
        }
        startActivity(intent)
    }
}
