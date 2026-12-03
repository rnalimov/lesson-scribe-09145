package com.example.lessonscribe

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.*
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.webkit.WebView
import android.widget.*

class MainActivity : Activity() {
    private lateinit var web: WebView
    private lateinit var tv: TextView
    private val recv = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) { runOnUiThread { reload() } }
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Store.init(this)
        val perms = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) perms.add(Manifest.permission.POST_NOTIFICATIONS)
        requestPermissions(perms.toTypedArray(), 1)

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        tv = TextView(this).apply { textSize = 13f; setPadding(24, 20, 24, 4) }
        root.addView(tv)
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun btn(t: String, f: () -> Unit) = Button(this).apply { text = t; textSize = 12f; setOnClickListener { f() } }
        row.addView(btn("▶ Старт") { RecordService.start(this, "BOOT") })
        row.addView(btn("⏹") { RecordService.start(this, "STOP") })
        row.addView(btn("🗓") { startActivity(Intent(this, ScheduleActivity::class.java)) })
        row.addView(btn("🔑") { settingsDialog() })
        row.addView(btn("🔋") { battery() })
        root.addView(row)
        web = WebView(this)
        root.addView(web, LinearLayout.LayoutParams(-1, -1))
        setContentView(root)
        val f = IntentFilter(RecordService.UPD)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(recv, f, Context.RECEIVER_NOT_EXPORTED)
        else registerReceiver(recv, f)
    }

    override fun onResume() { super.onResume(); reload() }
    override fun onDestroy() { unregisterReceiver(recv); super.onDestroy() }

    private fun reload() {
        tv.text = (if (RecordService.running) "Служба: " else "Служба выключена. ") + RecordService.status
        web.loadDataWithBaseURL(null, Store.buildHtml(), "text/html", "utf-8", null)
    }

    private fun settingsDialog() {
        val lay = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(40, 20, 40, 0) }
        val ek = EditText(this).apply { hint = "Groq API key (gsk_…)"; setText(Store.key) }
        val ec = EditText(this).apply { hint = "Класс"; setText(Store.cls) }
        lay.addView(ek); lay.addView(ec)
        AlertDialog.Builder(this).setTitle("Настройки").setView(lay)
            .setPositiveButton("OK") { _, _ ->
                Store.key = ek.text.toString().trim()
                Store.cls = ec.text.toString().trim().ifEmpty { "6и" }
            }.setNegativeButton("Отмена", null).show()
    }

    private fun battery() {
        try { startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))) }
        catch (e: Exception) { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
    }
}
