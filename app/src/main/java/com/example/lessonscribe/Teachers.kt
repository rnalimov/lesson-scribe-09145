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
import java.util.Calendar

class TeachersActivity : Activity() {
    private val h = Handler(Looper.getMainLooper())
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
        tv = TextView(this).apply { textSize = 13f; setTextColor(Color.parseColor("#e6edf3")); setPadding(20, 16, 20, 6); text = "загрузка…" }
        root.addView(tv)
        val pool = FrameLayout(this).apply { visibility = View.INVISIBLE }
        root.addView(pool, LinearLayout.LayoutParams(-1, 1))
        val stop = Button(this).apply { text = "Стоп / сохранить сейчас"; setOnClickListener { finishSave() } }
        root.addView(stop)
        setContentView(root)

        val n = Store.agentPool
        if (n > 10) tv.text = "пул $n — тяжело для телефона, при краше уменьши в 🔑"
        for (i in 0 until n) {
            val wv = WebView(this)
            wv.settings.javaScriptEnabled = true
            wv.settings.domStorageEnabled = true
            pool.addView(wv, FrameLayout.LayoutParams(-1, -1))
            val ag = Agent(wv, i)
            agents.add(ag)
            wv.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) { ag.onLoaded() }
            }
            ag.begin()
        }
        h.postDelayed(watchdog, 4000)
    }

    override fun onDestroy() { stopped = true; for (a in agents) a.destroy(); super.onDestroy() }

    private val watchdog = object : Runnable {
        override fun run() {
            if (stopped || saved) return
            val el = (System.currentTimeMillis() - startAt) / 1000
            if (!discovered && el > 150) { tv.text = "не нашёл список учителей (сайт не открылся?). Стоп."; finishSave(); return }
            if (el > 900) { finishSave(); return }
            updateProgress()
            h.postDelayed(this, 3000)
        }
    }

    private fun updateProgress() {
        val active = agents.count { it.state != AgentState.DEAD }
        tv.text = "Сбор (только сегодня)… агентов: $active · очередь: ${names.size} · сохранено: ${results.length()}"
    }

    private fun checkDone() { if (!saved && agents.all { it.state == AgentState.DEAD }) finishSave() }

    private fun finishSave() {
        if (saved) return
        saved = true; stopped = true
        try { Store.mergeTeachersDay(results) } catch (e: Exception) {}
        for (a in agents) a.destroy()
        runOnUiThread { tv.text = if (results.length() > 0)
            "Сохранено учителей: ${results.length()} за «${WDS[todayWd]}». Запускай 👥 каждый день — накопится неделя."
        else "Ничего не собрано. Проверь сайт в браузере и нажми 👥 ещё раз." }
    }

    enum class AgentState { LOADING, CLICK_T, WAIT_LIST, PICK, READ, BACK_T, DEAD }

    inner class Agent(val wv: WebView, val id: Int) {
        var state = AgentState.LOADING
        var current = ""
        var loadStall = 0
        fun begin() { state = AgentState.LOADING; try { wv.loadUrl(Store.URL) } catch (e: Exception) { die() } }
        fun destroy() { try { wv.destroy() } catch (e: Exception) {} }
        private fun die() { state = AgentState.DEAD; checkDone() }
        private fun go(s: AgentState, delay: Long = 1300) { state = s; h.postDelayed({ advance() }, delay) }
        fun onLoaded() { if (state == AgentState.LOADING) go(AgentState.CLICK_T, 1500) }

        fun advance() {
            if (stopped || state == AgentState.DEAD) return
            when (state) {
                AgentState.CLICK_T -> eval(js.getString("clickT")) { go(AgentState.WAIT_LIST) }
                AgentState.WAIT_LIST -> eval(js.getString("names")) { v ->
                    val o = obj(v)
                    val found = o != null && o.optBoolean("found")
                    if (found && !discovered) { discovered = true; val arr = o!!.optJSONArray("names")
                        for (i in 0 until (arr?.length() ?: 0)) names.addLast(arr!!.optString(i)) }
                    if (discovered && names.isNotEmpty()) go(AgentState.PICK, 200)
                    else if (discovered && names.isEmpty()) die()
                    else { loadStall++; if (loadStall > 20) die() else go(AgentState.WAIT_LIST, 1200) }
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
                        val arr = o.optJSONArray("lessons") ?: JSONArray()
                        val byWd = results.optJSONObject(current) ?: JSONObject()
                        byWd.put(wd.toString(), arr); results.put(current, byWd); back()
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
