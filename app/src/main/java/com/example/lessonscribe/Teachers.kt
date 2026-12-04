package com.example.lessonscribe

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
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
    private val MAX = 2500

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Store.init(this)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.parseColor("#0d1117")) }
        tv = TextView(this).apply { textSize = 12f; setTextColor(Color.parseColor("#e6edf3")); setPadding(20, 14, 20, 6); text = "старт (по ссылкам, без кликов)…" }
        root.addView(tv)
        wv = WebView(this)
        wv.settings.javaScriptEnabled = true
        wv.settings.domStorageEnabled = true
        wv.setBackgroundColor(Color.parseColor("#0d1117"))
        root.addView(wv, LinearLayout.LayoutParams(-1, 0, 1f))
        val stop = Button(this).apply { text = "Стоп / сохранить"; setOnClickListener { peekAndFinish() } }
        root.addView(stop)
        setContentView(root)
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
                wv.evaluateJavascript(js.getString("step")) { v ->
                    val o = try { JSONObject(unwrap(v)) } catch (e: Exception) { null }
                    if (o == null) {
                        nulls++
                        if (nulls > 10) { nulls = 0; try { wv.loadUrl(Store.URL) } catch (e: Exception) {} }
                        h.postDelayed(this, 1200); return@evaluateJavascript
                    }
                    nulls = 0
                    val s = o.optString("s"); val m = o.optString("m"); val dbg = o.optString("dbg")
                    tv.text = "poll $polls · $s${if (m.isNotEmpty()) "[$m]" else ""} · $dbg · сохранено:${results.length()}"
                    if (s == "done") {
                        mergeOut(o.optJSONObject("out") ?: JSONObject())
                        finished = true; stopped = true
                        tv.text = "Сохранено учителей: ${results.length()} за сегодня. Запускай 👥 каждый учебный день."
                    } else h.postDelayed(this, 1000)
                }
            } catch (e: Exception) {
                nulls++
                if (nulls > 10) { nulls = 0; try { wv.loadUrl(Store.URL) } catch (e: Exception) {} }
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
                if (results.length() > 0) tv.text = "Сохранено (частично): ${results.length()} учителей за сегодня."
                else diagnose()
            }
        } catch (e: Exception) { diagnose() }
    }

    private fun diagnose() {
        try {
            wv.evaluateJavascript(js.getString("diagnose")) { dv ->
                val d = try { JSONObject(unwrap(dv)) } catch (e: Exception) { JSONObject() }
                val txt = "URL=" + d.optString("url") + " head=" + d.optString("head") + " anchors=" + d.optInt("anchors") + "\n" +
                    (d.optJSONArray("leaves")?.let { (0 until it.length()).joinToString(" | ") { i -> it.optString(i) } } ?: "")
                try { File(Store.dir("teachers"), "diag.txt").writeText(txt) } catch (e: Exception) {}
                tv.text = "ПУСТО. ДИАГНОСТИКА:\n$txt"
            }
        } catch (e: Exception) { tv.text = "ПУСТО" }
    }

    companion object {
        fun unwrap(v: String?): String {
            if (v == null || v == "null" || v.isEmpty()) return ""
            return try { JSONArray("[$v]").getString(0) } catch (e: Exception) { v }
        }
    }
}
