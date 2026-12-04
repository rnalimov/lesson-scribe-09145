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
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class TeachersActivity : Activity() {
    private val h = Handler(Looper.getMainLooper())
    private lateinit var wv: WebView
    private lateinit var tv: TextView
    private val js by lazy { JSONObject(assets.open("teachers_js.json").bufferedReader().use { it.readText() }) }
    private var polls = 0
    private var nulls = 0
    private var finished = false
    private var stopped = false
    private val results = JSONObject()
    private val MAX = 2000

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Store.init(this)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.parseColor("#0d1117")) }
        tv = TextView(this).apply { textSize = 12f; setTextColor(Color.parseColor("#e6edf3")); setPadding(20, 14, 20, 6); text = "старт…" }
        root.addView(tv)
        val holder = FrameLayout(this).apply { visibility = View.INVISIBLE }
        root.addView(holder, LinearLayout.LayoutParams(-1, 1))
        val stop = Button(this).apply { text = "Стоп / сохранить"; setOnClickListener { peekAndFinish() } }
        root.addView(stop)
        setContentView(root)
        wv = WebView(this)
        wv.settings.javaScriptEnabled = true
        wv.settings.domStorageEnabled = true
        holder.addView(wv, FrameLayout.LayoutParams(-1, -1))
        wv.webViewClient = object : WebViewClient() {}
        wv.loadUrl(Store.URL)
        h.postDelayed(poll, 2500)
    }

    override fun onDestroy() { stopped = true; try { wv.destroy() } catch (e: Exception) {}; super.onDestroy() }

    private val poll = object : Runnable {
        override fun run() {
            if (stopped || finished) return
            polls++
            if (polls > MAX) { peekAndFinish(); return }
            try {
                wv.evaluateJavascript(js.getString("crawl")) { v ->
                    val o = try { JSONObject(unwrap(v)) } catch (e: Exception) { null }
                    if (o == null) {
                        nulls++
                        if (nulls > 8) { nulls = 0; try { wv.loadUrl(Store.URL) } catch (e: Exception) {} }
                        h.postDelayed(this, 1200); return@evaluateJavascript
                    }
                    nulls = 0
                    val s = o.optString("s"); val dbg = o.optString("dbg")
                    tv.text = "poll $polls · $s · $dbg · сохранено:${results.length()}"
                    if (s == "done") {
                        mergeOut(o.optJSONObject("out") ?: JSONObject())
                        finished = true; stopped = true
                        tv.text = "Сохранено учителей: ${results.length()} за сегодня. Запускай 👥 каждый учебный день — накопится неделя."
                    } else {
                        h.postDelayed(this, 900)
                    }
                }
            } catch (e: Exception) {
                nulls++
                if (nulls > 8) { nulls = 0; try { wv.loadUrl(Store.URL) } catch (e: Exception) {} }
                h.postDelayed(this, 1500)
            }
        }
    }

    private fun mergeOut(out: JSONObject) {
        try { Store.mergeTeachersDay(out) } catch (e: Exception) {}
        val ks = out.keys(); while (ks.hasNext()) { val k = ks.next(); results.put(k, out.get(k)) }
    }

    private fun peekAndFinish() {
        if (finished) return
        finished = true; stopped = true
        try {
            wv.evaluateJavascript(js.getString("peek")) { pv ->
                val po = try { JSONObject(unwrap(pv)) } catch (e: Exception) { null }
                mergeOut(po?.optJSONObject("out") ?: JSONObject())
                if (results.length() > 0) {
                    tv.text = "Сохранено учителей (частично): ${results.length()} за сегодня. Запускай 👥 каждый день — накопится неделя."
                } else {
                    try {
                        wv.evaluateJavascript(js.getString("diagnose")) { dv ->
                            val d = try { JSONObject(unwrap(dv)) } catch (e: Exception) { JSONObject() }
                            val txt = "URL=" + d.optString("url") + " head=" + d.optString("head") +
                                " uch=" + d.optBoolean("uch") + " cls=" + d.optBoolean("cls") +
                                " leaves=" + d.optInt("n") + "\n" +
                                (d.optJSONArray("leaves")?.let { (0 until it.length()).joinToString(" | ") { i -> it.optString(i) } } ?: "")
                            try { File(Store.dir("teachers"), "diag.txt").writeText(txt) } catch (e: Exception) {}
                            tv.text = "ПУСТО. ДИАГНОСТИКА:\n" + txt
                        }
                    } catch (e: Exception) { tv.text = "ПУСТО" }
                }
            }
        } catch (e: Exception) { tv.text = "ПУСТО (fail)" }
    }

    companion object {
        fun unwrap(v: String?): String {
            if (v == null || v == "null" || v.isEmpty()) return ""
            return try { JSONArray("[$v]").getString(0) } catch (e: Exception) { v }
        }
    }
}
