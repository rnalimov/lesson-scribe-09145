package com.example.lessonscribe

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

class MaxService : Service() {
    private val h = Handler(Looper.getMainLooper())
    private lateinit var wv: WebView
    private val js by lazy { JSONObject(assets.open("max_js.json").bufferedReader().use { it.readText() }) }
    private var lastDaily = ""
    private var lastAssist = 0L
    private var pageReady = false
    override fun onBind(i: Intent?): IBinder? = null
    override fun onCreate() {
        super.onCreate(); Store.init(this)
        try {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel("maxbot", "MAX-бот", NotificationManager.IMPORTANCE_LOW))
            val n = Notification.Builder(this, "maxbot").setContentTitle("MAX-бот").setContentText("работает").setSmallIcon(android.R.drawable.ic_dialog_info).build()
            startForeground(77, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } catch (e: Exception) {}
        wv = WebView(this); wv.settings.javaScriptEnabled = true; wv.settings.domStorageEnabled = true
        wv.webViewClient = object : WebViewClient() { override fun onPageFinished(v: WebView?, u: String?) { pageReady = true } }
        h.postDelayed(tick, 8000)
    }
    override fun onStartCommand(i: Intent?, f: Int, s: Int): Int {
        if (i?.getStringExtra("act") == "SEND") h.post { ensureLoaded { sendOutbox() } }
        return START_STICKY
    }
    override fun onDestroy() { h.removeCallbacks(tick); try { wv.destroy() } catch (e: Exception) {}; super.onDestroy() }
    private val tick = object : Runnable {
        override fun run() {
            val c = Calendar.getInstance(); val hour = c.get(Calendar.HOUR_OF_DAY); val day = Store.today()
            if (hour == 21 && c.get(Calendar.MINUTE) < 6 && lastDaily != day) { lastDaily = day; Store.lastMaxDay = day; ensureLoaded { monthlyScroll() } }
            if (Store.chatHelper && hour in 9..20) { val now = System.currentTimeMillis(); if (now - lastAssist >= 180000) { lastAssist = now; ensureLoaded { assist() } } }
            if (Store.outbox().length() > 0) ensureLoaded { sendOutbox() }
            h.postDelayed(this, 20000)
        }
    }
    private fun ensureLoaded(then: () -> Unit) { if (!pageReady) { wv.loadUrl(Store.maxUrl); h.postDelayed({ pollState(0, then) }, 4000) } else pollState(0, then) }
    private fun pollState(i: Int, then: () -> Unit) {
        if (i > 20) return
        wv.evaluateJavascript(js.getString("state")) { v ->
            val o = try { JSONObject(unwrap(v)) } catch (e: Exception) { null }
            if (o != null && o.optBoolean("logged")) then() else h.postDelayed({ pollState(i + 1, then) }, 2000)
        }
    }
    private fun monthlyScroll() { scrollStep(0) }
    private fun scrollStep(i: Int) {
        if (i > 90) { readAndSave(); return }
        wv.evaluateJavascript(js.getString("scrollUp")) { v ->
            val o = try { JSONObject(unwrap(v)) } catch (e: Exception) { null }
            val ch = o?.optBoolean("changed") ?: false
            if (!ch && i > 10) readAndSave() else h.postDelayed({ scrollStep(i + 1) }, 900)
        }
    }
    private fun readAndSave() {
        wv.evaluateJavascript(js.getString("readAll")) { v ->
            val arr = try { JSONArray(unwrap(v)) } catch (e: Exception) { JSONArray() }
            val out = JSONArray(); val cut = dayMinus(30)
            for (i in 0 until arr.length()) { val o = arr.optJSONObject(i) ?: continue; val d = resolveDay(o.optString("day")); if (d.isNotEmpty() && d < cut) continue; out.put(JSONObject().put("day", d).put("sender", o.optString("sender")).put("text", o.optString("text"))) }
            Store.replaceMax(out)
        }
    }
    private fun assist() {
        wv.evaluateJavascript(js.getString("readAll")) { v ->
            val arr = try { JSONArray(unwrap(v)) } catch (e: Exception) { JSONArray() }
            val n = arr.length(); var target: JSONObject? = null
            for (i in n - 1 downTo maxOf(0, n - 12)) { val o = arr.optJSONObject(i) ?: continue; val key = o.optString("sender") + "|" + o.optString("text"); if (key == Store.answered) break; if (o.optString("text").contains("?")) { target = o; break } }
            val t = target ?: return@evaluateJavascript
            val key = t.optString("sender") + "|" + t.optString("text")
            val ctx = StringBuilder(); for (i in maxOf(0, n - 15) until n) { val o = arr.optJSONObject(i) ?: continue; ctx.append(o.optString("sender")).append(": ").append(o.optString("text")).append("\n") }
            Thread {
                try {
                    val sys = "Ты — вежливый помощник в школьном чате. Отвечай кратко (1-3 предложения), по-русски, только если знаешь ответ из контекста.\n" + ctx + "\n" + Store.maxContext().take(8000)
                    val ans = Groq.chatWithContext(sys, JSONArray().put(JSONObject().put("role", "user").put("content", "Вопрос из чата: " + t.optString("text"))))
                    val clean = Store.sanitize(ans).take(400)
                    if (clean.isNotEmpty() && !clean.startsWith("Ошибка")) {
                        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
                        if (hour in 9..20) h.post { wv.evaluateJavascript(js.getString("send").replace("__T__", JSONObject.quote(clean))) { } }
                        Store.answered = key
                        Store.appendMax(JSONArray().put(JSONObject().put("day", Store.today()).put("sender", "(бот)").put("text", clean)))
                    }
                } catch (e: Exception) {}
            }.start()
        }
    }
    private fun chatQuery(): String {
        val q = Store.maxQuery.trim()
        return if (q.isNotEmpty()) q.lowercase() else Store.cls.lowercase().replace(Regex("\\s+"), "")
    }

    /** Отправка сообщений, которые пользователь разрешил ассистенту отправить. */
    private fun sendOutbox() {
        val o = Store.outbox().optJSONObject(0) ?: return
        val id = o.optString("id"); val text = o.optString("text").take(700)
        if (text.isEmpty()) { Store.dropOutbox(id); return }
        wv.evaluateJavascript(js.getString("find").replace("__Q__", JSONObject.quote(chatQuery()))) { fv ->
            val fo = try { JSONObject(unwrap(fv)) } catch (e: Exception) { null }
            if (fo == null || !fo.optBoolean("ok")) {
                Store.maxSendError = "чат MAX не найден"
                if (Store.bumpOutbox(id) >= 8) {
                    Store.dropOutbox(id)
                    Store.appendChat("tool", "⛔ MAX: сообщение не отправлено — чат не найден. Открой 💬 MAX, войди и выбери чат класса.")
                    try { sendBroadcast(Intent(RecordService.UPD).setPackage(packageName)) } catch (e: Exception) {}
                }
                return@evaluateJavascript
            }
            h.postDelayed({
                wv.evaluateJavascript(js.getString("send").replace("__T__", JSONObject.quote(text))) { sv ->
                    val so = try { JSONObject(unwrap(sv)) } catch (e: Exception) { null }
                    if (so != null && so.optBoolean("ok")) {
                        Store.dropOutbox(id); Store.markMaxSent(); Store.maxSendError = ""
                        Store.appendMax(JSONArray().put(JSONObject().put("day", Store.today()).put("sender", "(отправлено)").put("text", text)))
                        try { sendBroadcast(Intent(RecordService.UPD).setPackage(packageName)) } catch (e: Exception) {}
                        h.postDelayed({ sendOutbox() }, 5000)
                    } else {
                        Store.maxSendError = "не удалось отправить в MAX"
                        if (Store.bumpOutbox(id) >= 8) {
                            Store.dropOutbox(id)
                            Store.appendChat("tool", "⛔ MAX: сообщение не отправлено (поле ввода не найдено). Открой чат вручную и повтори просьбу.")
                            try { sendBroadcast(Intent(RecordService.UPD).setPackage(packageName)) } catch (e: Exception) {}
                        }
                    }
                }
            }, 2500)
        }
    }

    private fun resolveDay(d: String): String { val c = Calendar.getInstance(); return when (d) { "TODAY" -> Store.today(); "YESTER" -> { c.add(Calendar.DAY_OF_YEAR, -1); SimpleDateFormat("yyyy-MM-dd", Locale.US).format(c.time) }; else -> d } }
    private fun dayMinus(n: Int): String { val c = Calendar.getInstance(); c.add(Calendar.DAY_OF_YEAR, -n); return SimpleDateFormat("yyyy-MM-dd", Locale.US).format(c.time) }
    companion object {
        fun kick(c: Context) { try { c.startForegroundService(Intent(c, MaxService::class.java).putExtra("act", "SEND")) } catch (e: Exception) {} }
        fun unwrap(v: String?): String { if (v == null || v == "null" || v.isEmpty()) return ""; return try { JSONArray("[$v]").getString(0) } catch (e: Exception) { v } } }
}
