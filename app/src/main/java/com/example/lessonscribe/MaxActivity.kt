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
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MaxActivity : Activity() {
    private lateinit var wv: WebView
    private lateinit var tv: TextView
    private var ready = false
    private var reading = false

    private val js by lazy { JSONObject(assets.open("max_js.json").bufferedReader().use { it.readText() }) }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Store.init(this)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.parseColor("#0d1117")) }
        tv = TextView(this).apply { textSize = 13f; setTextColor(Color.parseColor("#e6edf3")); setPadding(20, 14, 20, 6)
            text = "Войди в свой аккаунт MAX прямо в окне ниже (телефон + код). Потом: «Я вошёл» → «Найти чат» → «Читать»." }
        root.addView(tv)
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(8, 0, 8, 6) }
        fun bt(t: String, f: () -> Unit) = Button(this).apply { text = t; textSize = 12f; setOnClickListener { f() } }
        bar.addView(bt("Я вошёл") { ready = true; tv.text = "Готово. «Найти чат» — автопоиск по классу, или открой чат руками и сразу «Читать»." })
        bar.addView(bt("Найти чат") { findChat() })
        bar.addView(bt("Читать") { readMsgs() })
        bar.addView(bt("Дамп") { dump() })
        bar.addView(bt("↻") { wv.reload() })
        root.addView(bar)
        wv = WebView(this)
        wv.settings.javaScriptEnabled = true
        wv.settings.domStorageEnabled = true
        wv.settings.userAgentString = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36"
        root.addView(wv, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        wv.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) { }
        }
        wv.loadUrl(Store.maxUrl)
    }

    override fun onDestroy() { try { wv.destroy() } catch (e: Exception) {}; super.onDestroy() }

    private fun query(): String {
        val q = Store.maxQuery.trim()
        if (q.isNotEmpty()) return q.lowercase()
        return Store.cls.lowercase().replace(Regex("\\s+"), "")
    }

    private fun findChat() {
        if (!ready) { tv.text = "Сначала войди в аккаунт и нажми «Я вошёл»."; return }
        wv.evaluateJavascript(js.getString("find").replace("__Q__", JSONObject.quote(query()))) { v ->
            val o = try { JSONObject(unwrap(v)) } catch (e: Exception) { null }
            runOnUiThread {
                if (o != null && o.optBoolean("ok")) tv.text = "Открыт чат: " + o.optString("name") + " → жми «Читать»."
                else tv.text = "Не нашёл чат по «" + query() + "». Открой его руками в окне и жми «Читать». (Или задай точное имя в 🔑.)"
            }
        }
    }

    private fun readMsgs() {
        if (reading) return
        reading = true
        wv.evaluateJavascript(js.getString("read")) { v ->
            val arr = try { JSONArray(unwrap(v)) } catch (e: Exception) { JSONArray() }
            val day = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
            val out = JSONArray()
            for (i in 0 until arr.length()) {
                val t = arr.optString(i).trim()
                if (t.isNotEmpty() && t.length in 2..600) out.put(JSONObject().put("day", day).put("sender", "?").put("text", t))
            }
            if (out.length() > 0) Store.appendMax(out)
            reading = false
            runOnUiThread { tv.text = if (out.length() > 0) "Сохранено сообщений: ${out.length()}. Теперь чип «MAX» в чате." else "Не удалось прочитать (DOM не совпал). Нажми «Дамп» и пришли скрин." }
        }
    }

    private fun dump() {
        wv.evaluateJavascript(js.getString("dump")) { v ->
            val s = unwrap(v)
            runOnUiThread { Toast.makeText(this, s.take(400), Toast.LENGTH_LONG).show(); tv.text = "Дамп (первые 400 симв.): " + s.take(400) }
        }
    }

    companion object {
        fun unwrap(v: String?): String {
            if (v == null || v == "null" || v.isEmpty()) return ""
            return try { JSONArray("[$v]").getString(0) } catch (e: Exception) { v }
        }
    }
}
