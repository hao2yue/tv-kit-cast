package com.kitcast.tv.ui

import android.os.Bundle
import android.widget.Button
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.kitcast.tv.R
import com.kitcast.tv.diag.DiagLog
import com.kitcast.tv.service.DlnaService

class DiagnosticsActivity : AppCompatActivity(), DiagLog.Listener {
    private lateinit var summaryText: TextView
    private lateinit var logText: TextView
    private lateinit var logScrollView: ScrollView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_diagnostics)

        summaryText = findViewById(R.id.summaryText)
        logText = findViewById(R.id.logText)
        logScrollView = findViewById(R.id.logScrollView)

        val btnRefresh: Button = findViewById(R.id.btnDiagRefresh)
        val btnReannounce: Button = findViewById(R.id.btnDiagReannounce)
        val btnExport: Button = findViewById(R.id.btnDiagExport)
        val btnClear: Button = findViewById(R.id.btnDiagClear)
        val btnBack: Button = findViewById(R.id.btnDiagBack)

        btnRefresh.setOnClickListener {
            refreshAll()
            Toast.makeText(this, "已刷新状态", Toast.LENGTH_SHORT).show()
        }
        btnReannounce.setOnClickListener {
            DlnaService.start(this, DlnaService.ACTION_REANNOUNCE)
            Toast.makeText(this, "已重新广播 SSDP", Toast.LENGTH_SHORT).show()
            refreshAll()
        }
        btnExport.setOnClickListener {
            try {
                val path = DiagLog.exportLogToStorage(this)
                Toast.makeText(this, "已导出至:\n$path", Toast.LENGTH_LONG).show()
            } catch (t: Throwable) {
                DiagLog.e("Diag", "导出诊断日志失败", t)
                Toast.makeText(this, "导出失败: ${t.message}", Toast.LENGTH_LONG).show()
            }
        }
        btnClear.setOnClickListener {
            DiagLog.clear()
            refreshAll()
        }
        btnBack.setOnClickListener { finish() }

        btnRefresh.requestFocus()
    }

    override fun onResume() {
        super.onResume()
        DiagLog.addListener(this)
        refreshAll()
    }

    override fun onPause() {
        DiagLog.removeListener(this)
        super.onPause()
    }

    override fun onLogUpdated() {
        runOnUiThread { refreshAll() }
    }

    private fun refreshAll() {
        summaryText.text = DiagLog.collectDeviceSummary()
        logText.text = DiagLog.snapshotText()
        logScrollView.post {
            logScrollView.fullScroll(ScrollView.FOCUS_DOWN)
        }
    }
}
