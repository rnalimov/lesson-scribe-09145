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
import java.util.Calendar

class TeachersActivity : Activity() {
    private val h = Handler(Looper.getMainLooper())
    private lateinit var wv: WebView
    private lateinit var tv: TextView
    private val agents = ArrayList<Agent>()
    private val names = ArrayDeque<String>()
    private var discovered = false
    private val results = JSONObject()
    private var stopped = false
    private var saved = false
    private val startAt = System.currentTimeMillis()

    private val js by lazy { JSONObject(assets.open("teachers_js.json").bufferedReader().use { it.readText() }) }
    private val todayWd: Int get() = (Calendar.getInstance().get(Calendar.DAY_OF_WEEK) + 5) % 7

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Store.init(this)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.parseColor("#0d1117")) }
        tv = TextView(this).apply { textSize = 12f; setTextColor(Color.parseColor("#e6edf3")); setPadding(20, 14, 20, 6); text = "загрузка… (видно, где краулер)" }
        root.addView(tv)
        wv = WebView(this)
        wv.settings.javaScriptEnabled = true
        wv.settings.domStorageEnabled = true
        wv.setBackgroundColor(Color.parseColor("#0d1117"))
        root.addView(wv, LinearLayout.LayoutParams(-1, 0, 1f))
        val stop = Button(this).apply { text = "Стоп / сохранить сейчас"; setOnClickListener { finishSave() } }
        root.addView(stop)
        setContentView(root)

        val ag = Agent(wv)
        agents.add(ag)
        wv.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) { ag.onLoaded() }
        }
        ag.begin()
        h.postDelayed(watchdog, 4000)
    }

    override fun onDestroy() { stopped = true; for (a in agents) a.destroy(); super.onDestroy() }

    private val watchdog = object : Runnable {
        override fun run() {
            if (stopped || saved) return
            val el = (System.currentTimeMillis() - startAt) / 1000
            if (!discovered && el > 150) { diagnose(); return }
            if (el > 900) { finishSave(); return }
            updateProgress()
            h.postDelayed(this, 3000)
        }
    }

    private fun updateProgress() {
        val active = agents.count { it.state != AgentState.DEAD }
        tv.text = "Сбор (сегодня)… агентов: $active · очередь: ${names.size} · сохранено: ${results.length()}"
    }

    private fun checkDone() { if (!saved && agents.all { it.state == AgentState.DEAD }) finishSave() }

    private fun diagnose() {
        try {
            wv.evaluateJavascript(js.getString("diagnose")) { v ->
                val o = try { JSONObject(unwrap(v)) } catch (e: Exception) { JSONObject() }
                val txt = "URL=" + o.optString("url") + " head=" + o.optString("head") +
                    " classes=" + o.optBoolean("cls") + " teachers=" + o.optBoolean("tch") + "\n" +
                    (o.optJSONArray("leaves")?.let { (0 until it.length()).joinToString(" | ") { i -> it.optString(i) } } ?: "")
                try { File(Store.dir("teachers"), "diag.txt").writeText(txt) } catch (e: Exception) {}
                saved = true; stopped = true
                runOnUiThread { tv.text = "ДИАГНОСТИКА (0 учителей):\n$txt" }
            }
        } catch (e: Exception) { saved = true; stopped = true; runOnUiThread { tv.text = "ДИАГНОСТИКА fail" } }
    }

    private fun finishSave() {
        if (saved) return
        if (results.length() == 0) { diagnose(); return }
        saved = true; stopped = true
        try { Store.mergeTeachersDay(results) } catch (e: Exception) {}
        for (a in agents) a.destroy()
        runOnUiThread { tv.text = "Сохранено учителей: ${results.length()} за «${WDS[todayWd]}». Запускай 👥 каждый день — накопится неделя." }
    }

    enum class AgentState { LOADING, CLICK_T, WAIT_LIST, PICK, READ, BACK_T, DEAD }

    inner class Agent(val wv: WebView) {
        var state = AgentState.LOADING
        var current = ""
        var loadStall = 0
        fun begin() { state = AgentState.LOADING; try { wv.loadUrl(Store.URL) } catch (e: Exception) { die() } }
        fun destroy() { try { wv.destroy() } catch (e: Exception) {} }
        private fun die() { state = AgentState.DEAD; checkDone() }
        private fun go(s: AgentState, delay: Long = 1300) { state = s; h.postDelayed({ advance() }, delay) }
        fun onLoaded() { if (state == AgentState.LOADING) go(AgentState.CLICK_T, 1800) }

        fun advance() {
            if (stopped || state == AgentState.DEAD) return
            when (state) {
                AgentState.CLICK_T -> eval(js.getString("clickT")) { go(AgentState.WAIT_LIST) }
                AgentState.WAIT_LIST -> eval(js.getString("names")) { v ->
                    val o = obj(v)
                    val found = o != null && o.optBoolean("found")
                    if (found && !discovered) { discovered = true; val arr = o!!.optJSONArray("names")
                        for (i in 0 until (arr?.length() ?: 0)) names.addLast(arr!!.optString(i)) }
                    if (discovered && names.isNotEmpty()) go(AgentState.PICK, 250)
                    else if (discovered && names.isEmpty()) die()
                    else { loadStall++; if (loadStall > 25) die() else go(AgentState.WAIT_LIST, 1200) }
                }
                AgentState.PICK -> {
                    if (names.isEmpty()) { die(); return }
                    current = names.removeFirst(); loadStall = 0
                    eval(js.getString("clickName").replace("__N__", JSONObject.quote(current))) { go(AgentState.READ) }
                }
                AgentState.READ -> eval(js.getString("read")) { v ->
                    val o = obj(v)
                    if (o == null) { loadStall++; if (loadStall > 25) back() else go(AgentState.READ, 1200); return@eval }
                    if (!o.optBoolean("hasTimes")) { loadStall++; if (loadStall > 25) back() else go(AgentState.READ, 1200); return@eval }
                    if (o.optBoolean("isToday")) {
                        val wd = o.optInt("wd", todayWd)
                        val raw = o.optJSONArray("lessons") ?: JSONArray()
                        val keep = JSONArray()
                        for (i in 0 until raw.length()) { val x = raw.optJSONObject(i) ?: continue
                            if (!x.optBoolean("cancelled")) keep.put(x) }
                        if (keep.length() > 0) { val byWd = results.optJSONObject(current) ?: JSONObject(); byWd.put(wd.toString(), keep); results.put(current, byWd) }
                        back()
                    } else {
                        val wd = o.optInt("wd", -1)
                        val dir = if (wd in 0..6 && wd < todayWd) "next" else "prev"
                        loadStall++
                        if (loadStall > 12) back() else eval(js.getString("dir").replace("__D__", JSONObject.quote(dir))) { go(AgentState.READ, 1200) }
                    }
                }
                AgentState.BACK_T -> eval(js.getString("clickT")) { loadStall = 0; go(AgentState.WAIT_LIST) }
                else -> {}
            }
        }
        private fun back() { go(AgentState.BACK_T, 300) }
        private fun eval(code: String, cb: (String?) -> Unit) { try { wv.evaluateJavascript(code) { raw -> cb(raw) } } catch (e: Exception) { cb(null) } }
        private fun obj(v: String?): JSONObject? { val s = unwrap(v); return try { JSONObject(s) } catch (e: Exception) { null } }
    }

    companion object {
        val WDS = arrayOf("пн","вт","ср","чт","пт","сб","вс")
        fun unwrap(v: String?): String {
            if (v == null || v == "null" || v.isEmpty()) return ""
            return try { JSONArray("[$v]").getString(0) } catch (e: Exception) { v }
        }
    }
}
