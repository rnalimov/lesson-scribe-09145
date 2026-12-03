package com.example.lessonscribe

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.*
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject

class MainActivity : Activity() {
    private lateinit var web: WebView
    private val recv = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            runOnUiThread {
                web.evaluateJavascript("window.setStatus(" + JSONObject.quote(RecordService.status) + ")", null)
                pushData()
            }
        }
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Store.init(this)
        val perms = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) perms.add(Manifest.permission.POST_NOTIFICATIONS)
        requestPermissions(perms.toTypedArray(), 1)
        web = WebView(this)
        web.settings.javaScriptEnabled = true
        web.addJavascriptInterface(Bridge(), "Android")
        setContentView(web)
        web.loadDataWithBaseURL("https://app.local/", Store.buildHtml(), "text/html", "utf-8", null)
        val f = IntentFilter(RecordService.UPD)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(recv, f, Context.RECEIVER_NOT_EXPORTED)
        else registerReceiver(recv, f)
    }

    override fun onResume() { super.onResume(); pushData() }
    override fun onDestroy() { unregisterReceiver(recv); super.onDestroy() }

    private fun pushData() {
        val js = "window.updateData(" + Store.dataJson().toString().replace("</", "<\\/") + ")"
        web.evaluateJavascript(js, null)
    }

    private fun buildContext(day: String): String {
        val sb = StringBuilder()
        if (day == "all") {
            sb.append("ДЗ на сегодня:\n").append(Store.hwToday().toString()).append("\n\n")
            sb.append("Ближайшие события:\n").append(Store.eventsUpcoming().toString()).append("\n\n")
            for (d in Store.days().take(7)) {
                val s = Store.sum(d) ?: continue
                sb.append("=== ").append(d).append(" ===\n").append(s.optString("digest")).append("\n")
                val ls = s.optJSONObject("lessons") ?: continue
                for (k in ls.keys()) { val o = ls.getJSONObject(k)
                    sb.append(k).append(". ").append(o.optString("subject")).append(": ").append(o.optString("summary")).append("\n") }
                sb.append("\n")
            }
        } else {
            val s = Store.sum(day)
            sb.append("День ").append(day).append("\n").append(s?.optString("digest") ?: "").append("\n")
            val ls = s?.optJSONObject("lessons")
            if (ls != null) for (k in ls.keys()) {
                val o = ls.getJSONObject(k)
                sb.append("\nУрок ").append(k).append(" ").append(o.optString("subject")).append("\n")
                val tr = try { Store.txt(day, k.toInt()).readText() } catch (e: Exception) { "" }
                sb.append(tr.take(20000)).append("\n")
            }
        }
        return sb.toString().take(26000)
    }

    inner class Bridge {
        @JavascriptInterface fun start() { runOnUiThread { RecordService.start(this@MainActivity, "BOOT") } }
        @JavascriptInterface fun stop() { runOnUiThread { RecordService.start(this@MainActivity, "STOP") } }
        @JavascriptInterface fun schedule() { runOnUiThread { startActivity(Intent(this@MainActivity, ScheduleActivity::class.java)) } }
        @JavascriptInterface fun settings() { runOnUiThread { settingsDialog() } }
        @JavascriptInterface fun battery() { runOnUiThread { battery() } }
        @JavascriptInterface fun chat(msg: String, day: String) {
            Store.appendChat("user", msg)
            val messages = JSONArray()
            messages.put(JSONObject().put("role", "system").put("content",
                "Ты — ассистент школьника 6и класса. Отвечай на вопросы ТОЛЬКО на основе данных ниже (сводки и расшифровки уроков). Если информации нет — честно скажи. Отвечай кратко, по-русски.\n\nДАННЫЕ:\n" + buildContext(day)))
            val hist = Store.loadChat()
            for (i in maxOf(0, hist.length() - 10) until hist.length()) {
                val m = hist.getJSONObject(i)
                messages.put(JSONObject().put("role", m.getString("role")).put("content", m.getString("content")))
            }
            val reply = try { Groq.chatMessages(messages) } catch (e: Exception) { "Ошибка: " + (e.message ?: "нет связи") }
            Store.appendChat("assistant", reply)
            runOnUiThread { web.evaluateJavascript("window.chatReply(" + JSONObject.quote(reply) + ")", null) }
        }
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
