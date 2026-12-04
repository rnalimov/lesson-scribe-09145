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

    private val todayWd: Int get() = (Calendar.getInstance().get(Calendar.DAY_OF_WEEK) + 5) % 7

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Store.init(this)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.parseColor("#0d1117")) }
        tv = TextView(this).apply { textSize = 13f; setTextColor(Color.parseColor("#e6edf3")); setPadding(20, 16, 20, 6); text = "загрузка…" }
        root.addView(tv)
        val pool = FrameLayout(this)
        root.addView(pool, LinearLayout.LayoutParams(-1, 0, 1f))
        val stop = Button(this).apply { text = "Стоп / сохранить сейчас"; setOnClickListener { finishSave() } }
        root.addView(stop)
        setContentView(root)

        val n = 3
        for (i in 0 until n) {
            val wv = WebView(this)
            wv.settings.javaScriptEnabled = true
            wv.settings.domStorageEnabled = true
            wv.setBackgroundColor(Color.parseColor("#0d1117"))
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
            if (!discovered && el > 150) { tv.text = "не удалось найти список учителей (сайт не открылся?). Нажми Стоп."; finishSave(); return }
            if (el > 900) { finishSave(); return }
            updateProgress()
            h.postDelayed(this, 3000)
        }
    }

    private fun updateProgress() {
        val active = agents.count { it.state != AgentState.DEAD }
        tv.text = "Сбор учителей (только сегодня)… агентов: $active · в очереди: ${names.size} · сохранено: ${results.length()}"
    }

    private fun checkDone() {
        if (saved) return
        if (agents.all { it.state == AgentState.DEAD }) finishSave()
    }

    private fun finishSave() {
        if (saved) return
        saved = true; stopped = true
        try { Store.mergeTeachersDay(results) } catch (e: Exception) {}
        for (a in agents) a.destroy()
        val wd = WDK[todayWd]
        runOnUiThread { tv.text = if (results.length() > 0)
            "Сохранено учителей: ${results.length()} за день «$wd». Запускай 👥 каждый учебный день — накопится неделя. Теперь в чате выбери чип «Учителя»."
        else "Ничего не собрано. Проверь, открывается ли сайт в браузере, и нажми 👥 ещё раз." }
    }

    enum class AgentState { LOADING, CLICK_T, WAIT_LIST, PICK, CLICK_N, READ, BACK_T, DEAD }

    inner class Agent(val wv: WebView, val id: Int) {
        var state = AgentState.LOADING
        var current = ""
        var loadStall = 0
        var navStall = 0

        fun begin() { state = AgentState.LOADING; try { wv.loadUrl(Store.URL) } catch (e: Exception) { die() } }
        fun destroy() { try { wv.destroy() } catch (e: Exception) {} }
        private fun die() { state = AgentState.DEAD; checkDone() }
        private fun go(s: AgentState, delay: Long = 1300) { state = s; h.postDelayed({ advance() }, delay) }

        fun onLoaded() { if (state == AgentState.LOADING) go(AgentState.CLICK_T, 1500) }

        fun advance() {
            if (stopped || state == AgentState.DEAD) return
            when (state) {
                AgentState.CLICK_T -> eval(JS_CLICK_T) { go(AgentState.WAIT_LIST) }
                AgentState.WAIT_LIST -> eval(JS_NAMES) { v ->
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
                    current = names.removeFirst(); loadStall = 0; navStall = 0
                    eval(JS_CLICK_NAME.replace("__N__", JSONObject.quote(current))) { go(AgentState.READ) }
                }
                AgentState.READ -> eval(JS_READ) { v ->
                    val o = obj(v)
                    if (o == null) { loadStall++; if (loadStall > 25) back() else go(AgentState.READ, 1200); return@eval }
                    val has = o.optBoolean("hasTimes")
                    if (!has) { loadStall++; if (loadStall > 25) back() else go(AgentState.READ, 1200); return@eval }
                    val isToday = o.optBoolean("isToday")
                    if (isToday) {
                        val wd = o.optInt("wd", todayWd)
                        val arr = o.optJSONArray("lessons") ?: JSONArray()
                        val byWd = results.optJSONObject(current) ?: JSONObject()
                        byWd.put(wd.toString(), arr); results.put(current, byWd)
                        back()
                    } else {
                        val wd = o.optInt("wd", -1)
                        val dir = if (wd in 0..6 && wd < todayWd) "next" else "prev"
                        navStall++
                        if (navStall > 12) { back() } else eval(JS_DIR.replace("__D__", JSONObject.quote(dir))) { go(AgentState.READ, 1200) }
                    }
                }
                AgentState.BACK_T -> eval(JS_CLICK_T) { loadStall = 0; go(AgentState.WAIT_LIST) }
                else -> {}
            }
        }
        private fun back() { go(AgentState.BACK_T, 300) }

        private fun eval(js: String, cb: (String?) -> Unit) {
            try { wv.evaluateJavascript(js) { raw -> cb(raw) } } catch (e: Exception) { cb(null) }
        }
        private fun obj(v: String?): JSONObject? {
            val s = unwrap(v)
            return try { JSONObject(s) } catch (e: Exception) { null }
        }
    }

    companion object {
        val WDK = arrayOf("пн","вт","ср","чт","пт","сб","вс")
        fun unwrap(v: String?): String {
            if (v == null || v == "null" || v.isEmpty()) return ""
            return try { JSONArray("[$v]").getString(0) } catch (e: Exception) { v }
        }
        val JS_CLICK_T = """(function(){function n(s){return (s||'').replace(/\s+/g,' ').trim();}var L=document.querySelectorAll('body *');for(var i=0;i<L.length;i++){if(L[i].children.length===0&&n(L[i].textContent).toUpperCase()==='УЧИТЕЛЯ'){var t=L[i];for(var k=0;k<5&&t;k++){var g=t.tagName;if(g==='A'||g==='BUTTON'||t.onclick)break;t=t.parentElement;}try{(t||L[i]).click();return JSON.stringify({ok:true});}catch(e){}}}return JSON.stringify({ok:false});})()"""
        val JS_NAMES = """(function(){function n(s){return (s||'').replace(/\s+/g,' ').trim();}var L=document.querySelectorAll('body *');var times=0,names=[],seen={};for(var i=0;i<L.length;i++){if(L[i].children.length!==0)continue;var s=n(L[i].textContent);if(/^\d{1,2}[.:]\d{2}$/.test(s)){times++;continue;}if(/^[А-ЯЁ][а-яё]+\s+[А-ЯЁ]\.[А-ЯЁ]?\.$/.test(s)&&!seen[s]){seen[s]=1;names.push(s);}}return JSON.stringify({found:(times===0&&names.length>=3),names:names});})()"""
        val JS_CLICK_NAME = """(function(){var NAME=__N__;function n(s){return (s||'').replace(/\s+/g,' ').trim();}var L=document.querySelectorAll('body *');for(var i=0;i<L.length;i++){if(L[i].children.length===0&&n(L[i].textContent).toUpperCase()===NAME.toUpperCase()){var t=L[i];for(var k=0;k<5&&t;k++){var g=t.tagName;if(g==='A'||g==='BUTTON'||t.onclick)break;t=t.parentElement;}try{(t||L[i]).click();return JSON.stringify({ok:true});}catch(e){}}}return JSON.stringify({ok:false});})()"""
        val JS_READ = """(function(){function n(s){return (s||'').replace(/\s+/g,' ').trim();}var MO=['января','февраля','марта','апреля','мая','июня','июля','августа','сентября','октября','ноября','декабря'];var W=['воскресенье','понедельник','вторник','среда','четверг','пятница','суббота'];var now=new Date();var L=document.querySelectorAll('body *');var leaves=[];for(var i=0;i<L.length;i++){if(L[i].children.length===0)leaves.push(L[i]);}var times=[];var dateEl=null;for(var i=0;i<leaves.length;i++){var s=n(leaves[i].textContent);if(/^\d{1,2}[.:]\d{2}$/.test(s))times.push(leaves[i]);if(!dateEl&&/,/.test(s)&&s.length<60){var low=s.toLowerCase();for(var j=1;j<W.length;j++){if(low.indexOf(W[j])>=0){dateEl=leaves[i];break;}}}}var wd=-1,isToday=false;if(dateEl){var low=n(dateEl.textContent).toLowerCase();for(var j=1;j<W.length;j++){if(low.indexOf(W[j])>=0){wd=j-1;break;}}var m=low.match(/(\d{1,2})\s+([а-яё]+)/);if(m){var d=parseInt(m[1],10),mi=MO.indexOf(m[2]);isToday=(mi===now.getMonth()&&d===now.getDate()&&wd===(now.getDay()+6)%7);}}var hasTimes=times.length>=2;var lessons=[];var seen={};for(var i=0;i+1<times.length;i++){var a=times[i],b=times[i+1];if(a.parentElement!==b.parentElement)continue;var s1=n(a).replace('.',':'),s2=n(b).replace('.',':');var k=s1+'-'+s2;if(seen[k])continue;var row=a.parentElement;for(var q=0;q<4&&row;q++){if((row.innerText||'').length>s1.length+s2.length+10)break;row=row.parentElement;}if(!row)continue;var lines=(row.innerText||n(row)).split('\n');var subj='',num=0;for(var j=0;j<lines.length;j++){var ln=n(lines[j]);if(!ln)continue;if(/^\d{1,2}[.:]\d{2}$/.test(ln))continue;if(/^\d{1,2}$/.test(ln)){if(!num)num=parseInt(ln,10);continue;}if(/[А-ЯЁ]\.[А-ЯЁ]\./.test(ln)||/группа/i.test(ln))continue;subj=ln;break;}if(!subj)continue;seen[k]=1;lessons.push({n:num||(lessons.length+1),start:s1,end:s2,subject:subj});}return JSON.stringify({wd:wd,isToday:isToday,hasTimes:hasTimes,lessons:lessons});})()"""
        val JS_DIR = """(function(){var DIR=__D__;function n(s){return (s||'').replace(/\s+/g,' ').trim();}var W=['воскресенье','понедельник','вторник','среда','четверг','пятница','суббота'];var L=document.querySelectorAll('body *');var dateEl=null;for(var i=0;i<L.length;i++){if(L[i].children.length!==0)continue;var s=n(L[i].textContent);if(/,/.test(s)&&s.length<60){var low=s.toLowerCase();for(var j=1;j<W.length;j++){if(low.indexOf(W[j])>=0){dateEl=L[i];break;}}if(dateEl)break;}}if(!dateEl)return JSON.stringify({ok:false});var bar=dateEl.parentElement;for(var i=0;i<3&&bar;i++){if(bar.querySelectorAll('a,button,img').length>=2)break;bar=bar.parentElement;}if(!bar)return JSON.stringify({ok:false});var cand=[].slice.call(bar.querySelectorAll('a,button,img'));cand=cand.filter(function(e){var r=e.getBoundingClientRect();return r.width>0&&r.width<100&&r.height>0;});cand.sort(function(a,b){return a.getBoundingClientRect().left-b.getBoundingClientRect().left;});if(cand.length<2)return JSON.stringify({ok:false});var t=(DIR==='next')?cand[cand.length-1]:cand[0];try{t.click();return JSON.stringify({ok:true});}catch(e){return JSON.stringify({ok:false});}})()"""
    }
}
