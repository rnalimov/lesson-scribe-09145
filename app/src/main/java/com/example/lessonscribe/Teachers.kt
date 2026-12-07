package com.example.lessonscribe

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

class TeachersActivity : Activity() {
    private val h = Handler(Looper.getMainLooper())
    private lateinit var tv: TextView
    private lateinit var pool: LinearLayout
    private val js by lazy { JSONObject(assets.open("teachers_js.json").bufferedReader().use { it.readText() }) }
    private val codes = LinkedHashSet<String>()
    private val queue = ArrayDeque<String>()
    private val results = JSONObject()
    private var listWv: WebView? = null
    private var agents = 0
    private var idle = 0
    private var started = false
    private var finished = false
    private var stopped = false
    private var polls = 0
    private var lastNew = 0
    private val todayWd: Int get() = (Calendar.getInstance().get(Calendar.DAY_OF_WEEK) + 5) % 7

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Store.init(this)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.parseColor("#0d1117")) }
        tv = TextView(this).apply { textSize = 12f; setTextColor(Color.parseColor("#e6edf3")); setPadding(20, 14, 20, 6); text = "собираю список классов…" }
        root.addView(tv)
        pool = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.INVISIBLE }
        root.addView(pool, LinearLayout.LayoutParams(-1, 1))
        val stop = Button(this).apply { text = "Стоп / сохранить"; setOnClickListener { finishSave() } }
        root.addView(stop)
        setContentView(root)
        val wv = WebView(this)
        wv.settings.javaScriptEnabled = true
        wv.settings.domStorageEnabled = true
        pool.addView(wv, LinearLayout.LayoutParams(-1, -1))
        listWv = wv
        wv.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) { h.postDelayed(listPoll, 1500) }
        }
        wv.loadUrl(Store.URL)
        h.postDelayed(listPoll, 2500)
    }

    override fun onDestroy() { stopped = true; super.onDestroy() }

    private val listPoll = object : Runnable {
        override fun run() {
            if (stopped || finished || started) return
            polls++
            if (polls > 200) { startPool(); return }
            val wv = listWv ?: return
            wv.evaluateJavascript(js.getString("list")) { v ->
                val o = try { JSONObject(unwrap(v)) } catch (e: Exception) { null }
                if (o == null) { h.postDelayed(this, 700); return@evaluateJavascript }
                if (o.optString("stage") == "click") { h.postDelayed(this, 700); return@evaluateJavascript }
                val arr = o.optJSONArray("codes") ?: JSONArray()
                var added = 0
                for (i in 0 until arr.length()) { val c = arr.optString(i); if (c.isNotEmpty() && codes.add(c)) added++ }
                if (added > 0) lastNew = polls
                tv.text = "классов найдено: ${codes.size} · скролл…"
                if (o.optBoolean("atEnd") && polls - lastNew > 3) startPool() else h.postDelayed(this, 400)
            }
        }
    }

    private fun startPool() {
        if (started) return
        started = true
        queue.addAll(codes)
        tv.text = "классов: ${codes.size} · парсю расписания пулом…"
        val am = getSystemService(ACTIVITY_SERVICE) as android.app.ActivityManager
        val safe = (am.memoryClass / 16).coerceIn(4, 16)
        val n = minOf(Store.agentPool, safe)
        tv.text = "агентов: $n (запрошено ${Store.agentPool}, безопасно $safe) · классов: ${codes.size}"
        for (i in 0 until n) {
            val wv = WebView(this)
            wv.settings.javaScriptEnabled = true
            wv.settings.domStorageEnabled = true
            pool.addView(wv, LinearLayout.LayoutParams(-1, 0, 1f))
            agents++
            assign(wv)
        }
        if (queue.isEmpty()) finishSave()
    }

    private fun assign(wv: WebView) {
        if (stopped || finished) return
        if (queue.isEmpty()) {
            idle++
            tv.text = "готово классов: ${codes.size - queue.size} · учителей: ${results.length()}"
            if (idle >= agents) finishSave()
            return
        }
        val code = queue.removeFirst()
        Fetcher(wv, code) { lessons, _ ->
            onLessons(code, lessons)
            assign(wv)
        }.start()
    }

    private fun onLessons(code: String, lessons: JSONArray?) {
        if (lessons == null) return
        val wd = todayWd.toString()
        for (i in 0 until lessons.length()) {
            val o = lessons.optJSONObject(i) ?: continue
            if (o.optBoolean("cancelled")) continue
            val t = o.optString("teacher").trim()
            if (t.isEmpty()) continue
            val byT = results.optJSONObject(t) ?: JSONObject().also { results.put(t, it) }
            val arr = byT.optJSONArray(wd) ?: JSONArray().also { byT.put(wd, it) }
            arr.put(JSONObject().put("start", o.optString("start")).put("end", o.optString("end"))
                .put("subject", o.optString("subject")).put("klass", code))
        }
        tv.text = "очередь классов: ${queue.size} · учителей: ${results.length()}"
    }

    private fun finishSave() {
        if (finished) return
        finished = true; stopped = true
        try { Store.mergeTeachersDay(results) } catch (e: Exception) {}
        runOnUiThread { tv.text = "Сохранено учителей: ${results.length()} за сегодня (из ${codes.size} классов). Запускай 👥 каждый день." }
    }

    companion object {
        fun unwrap(v: String?): String {
            if (v == null || v == "null" || v.isEmpty()) return ""
            return try { JSONArray("[$v]").getString(0) } catch (e: Exception) { v }
        }
    }
}
