package com.example.lessonscribe

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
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
            text = "Войди в MAX в окне ниже (телефон + код). Потом: «Я вошёл» → «Найти чат» (или открой чат руками) → «Читать»." }
        root.addView(tv)
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(8, 0, 8, 6) }
        fun bt(t: String, f: () -> Unit) = Button(this).apply { text = t; textSize = 12f; setOnClickListener { f() } }
        bar.addView(bt("Я вошёл") { ready = true; tv.text = "Готово. Открой чат и жми «Читать»." })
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
        wv.webViewClient = object : WebViewClient() { override fun onPageFinished(view: WebView?, url: String?) {} }
        wv.loadUrl(Store.maxUrl)
    }

    override fun onDestroy() { try { wv.destroy() } catch (e: Exception) {}; super.onDestroy() }

    private fun query(): String {
        val q = Store.maxQuery.trim()
        if (q.isNotEmpty()) return q.lowercase()
        return Store.cls.lowercase().replace(Regex("\\s+"), "")
    }

    private fun findChat() {
        if (!ready) { tv.text = "Сначала войди и нажми «Я вошёл»."; return }
        wv.evaluateJavascript(js.getString("find").replace("__Q__", JSONObject.quote(query()))) { v ->
            val o = try { JSONObject(unwrap(v)) } catch (e: Exception) { null }
            if (o != null && o.optBoolean("ok")) tv.text = "Открыт чат: " + o.optString("name") + " → жми «Читать»."
            else tv.text = "Не нашёл по «" + query() + "». Открой чат руками и жми «Читать»."
        }
    }

    private fun readMsgs() {
        if (reading) return
        reading = true
        wv.evaluateJavascript(js.getString("read")) { v ->
            val raw = unwrap(v)
            val day = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
            if (raw.length > 50) {
                val arr = JSONArray()
                arr.put(JSONObject().put("day", day).put("sender", "").put("text", raw.take(20000)))
                Store.appendMax(arr)
                tv.text = "Сохранено символов: ${raw.length}. Чип «MAX» в чате теперь видит переписку целиком (имена и время внутри)."
            } else {
                tv.text = "Текста мало (${raw.length}). Открой именно ленту сообщений и нажми «Читать» ещё раз."
            }
            reading = false
        }
    }

    private fun dump() {
        wv.evaluateJavascript(js.getString("dump")) { v ->
            val s = unwrap(v)
            Toast.makeText(this, s.take(300), Toast.LENGTH_LONG).show()
            tv.text = "Дамп: " + s.take(300)
        }
    }

    companion object {
        fun unwrap(v: String?): String {
            if (v == null || v == "null" || v.isEmpty()) return ""
            return try { JSONArray("[$v]").getString(0) } catch (e: Exception) { v }
        }
    }
}
