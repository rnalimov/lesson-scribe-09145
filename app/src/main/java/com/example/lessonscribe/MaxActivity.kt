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
    private val h = Handler(Looper.getMainLooper())
    private lateinit var wv: WebView
    private lateinit var tv: TextView
    private var ready = false
    private var reading = false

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
            override fun onPageFinished(view: WebView?, url: String?) { /* ждём ручного логина */ }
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
        val js = JS_FIND.replace("__Q__", JSONObject.quote(query()))
        wv.evaluateJavascript(js) { v ->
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
        wv.evaluateJavascript(JS_READ) { v ->
            val arr = try { JSONArray(unwrap(v)) } catch (e: Exception) { JSONArray() }
            val day = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
            val out = JSONArray()
            for (i in 0 until arr.length()) {
                val t = arr.optString(i).trim()
                if (t.isNotEmpty() && t.length in 2..600) out.put(JSONObject().put("day", day).put("sender", "?").put("text", t))
            }
            if (out.length() > 0) Store.appendMax(out)
            reading = false
            runOnUiThread { tv.text = if (out.length() > 0) "Сохранено сообщений: ${out.length()}. Теперь чип «MAX» в чате." else "Не удалось прочитать сообщения (DOM не совпал). Нажми «Дамп» и пришли скрин." }
        }
    }

    private fun dump() {
        wv.evaluateJavascript(JS_DUMP) { v ->
            val s = unwrap(v)
            runOnUiThread {
                Toast.makeText(this, s.take(400), Toast.LENGTH_LONG).show()
                tv.text = "Дамп (первые 400 симв.): " + s.take(400)
            }
        }
    }

    companion object {
        fun unwrap(v: String?): String {
            if (v == null || v == "null" || v.isEmpty()) return ""
            return try { JSONArray("[$v]").getString(0) } catch (e: Exception) { v }
        }
        val JS_FIND = r"""(function(){var Q=__Q__;function n(s){return (s||'').replace(/\s+/g,' ').trim();}var L=document.querySelectorAll('body *');for(var i=0;i<L.length;i++){if(L[i].children.length!==0)continue;var s=n(L[i].textContent);if(s.length>=2&&s.length<=60&&s.toLowerCase().indexOf(Q)>=0){var t=L[i];for(var k=0;k<6&&t;k++){var g=t.tagName;if(g==='A'||g==='BUTTON'||g==='LI'||t.onclick||t.getAttribute('role')==='button')break;t=t.parentElement;}try{(t||L[i]).click();return JSON.stringify({ok:true,name:s});}catch(e){}}}return JSON.stringify({ok:false});})()"""
        val JS_READ = r"""(function(){function n(s){return (s||'').replace(/\s+/g,' ').trim();}var W=window.innerWidth;var all=document.querySelectorAll('body *');var best=null,bestCount=0;for(var i=0;i<all.length;i++){var e=all[i];var st=window.getComputedStyle(e);if(st.overflowY!=='auto'&&st.overflowY!=='scroll')continue;var r=e.getBoundingClientRect();if(r.left<W*0.35||r.height<150)continue;var c=e.querySelectorAll('*').length;if(c>bestCount){bestCount=c;best=e;}}if(!best)return JSON.stringify([]);var kids=best.children;var out=[];for(var i=0;i<kids.length;i++){var txt=n(kids[i].innerText||kids[i].textContent);if(!txt)continue;var lines=txt.split('\n').map(function(x){return x.trim();}).filter(function(x){return x&&!/^\d{1,2}:\d{2}${'$'}/.test(x)&&!/^(сегодня|вчера|пн|вт|ср|чт|пт|сб|вс)/i.test(x);});var joined=lines.join(' ');if(joined.length>=2&&joined.length<=600)out.push(joined);}return JSON.stringify(out.slice(-100));})()"""
        val JS_DUMP = r"""(function(){function n(s){return (s||'').replace(/\s+/g,' ').trim();}var L=document.querySelectorAll('body *');var leaves=[];for(var i=0;i<L.length;i++){if(L[i].children.length===0){var s=n(L[i].textContent);if(s.length>=2&&s.length<=50)leaves.push(s);}}var scrollers=[];for(var i=0;i<L.length;i++){var st=window.getComputedStyle(L[i]);if((st.overflowY==='auto'||st.overflowY==='scroll')&&L[i].getBoundingClientRect().height>150)scrollers.push(L[i].tagName+'#'+L[i].children.length);}return JSON.stringify({url:location.href,leafCount:leaves.length,sample:leaves.slice(0,25),scrollers:scrollers.slice(0,10)});})()"""
    }
}
