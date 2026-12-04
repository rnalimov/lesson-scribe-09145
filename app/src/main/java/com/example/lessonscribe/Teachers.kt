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

class TeachersActivity : Activity() {
    private lateinit var wv: WebView
    private lateinit var tv: TextView
    private val h = Handler(Looper.getMainLooper())
    private var started = false
    private var stopped = false
    private var ticks = 0
    private var lastSig = ""
    private var stall = 0

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Store.init(this)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.parseColor("#0d1117")) }
        tv = TextView(this).apply { textSize = 14f; setTextColor(Color.parseColor("#e6edf3")); setPadding(24, 20, 24, 8); text = "загрузка сайта…" }
        root.addView(tv)
        wv = WebView(this)
        wv.settings.javaScriptEnabled = true
        wv.settings.domStorageEnabled = true
        wv.setBackgroundColor(Color.parseColor("#0d1117"))
        root.addView(wv, LinearLayout.LayoutParams(-1, 0, 1f))
        val stop = Button(this).apply { text = "Стоп / сохранить"; setOnClickListener { finishScrape(true) } }
        root.addView(stop)
        setContentView(root)
        wv.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                if (!started) { started = true; h.postDelayed(tick, 2000) }
            }
        }
        wv.loadUrl(Store.URL)
    }

    override fun onDestroy() { stopped = true; try { wv.destroy() } catch (e: Exception) {}; super.onDestroy() }

    private val tick = object : Runnable {
        override fun run() {
            if (stopped) return
            try {
                wv.evaluateJavascript(TICK) { v ->
                    if (stopped) return@evaluateJavascript
                    val s = try { if (v == null || v == "null") "" else JSONArray("[$v]").getString(0) } catch (e: Exception) { "" }
                    val o = try { JSONObject(s) } catch (e: Exception) { null }
                    if (o == null) { h.postDelayed(this, 1500); return@evaluateJavascript }
                    val prog = o.optString("prog"); val step = o.optString("step")
                    tv.text = "Сбор учителей… ($step) $prog   [${o.optJSONObject("out")?.length() ?: 0} уч.]"
                    val sig = step + "|" + prog
                    if (sig == lastSig) stall++ else { stall = 0; lastSig = sig }
                    ticks++
                    if (o.optBoolean("done") || ticks > 4000 || stall > 25) { finishScrape(false); return@evaluateJavascript }
                    h.postDelayed(this, 1400)
                }
            } catch (e: Exception) { h.postDelayed(this, 2000) }
        }
    }

    private fun finishScrape(manual: Boolean) {
        stopped = true
        try {
            wv.evaluateJavascript("(function(){return JSON.stringify(window.__T||{});})()") { v ->
                val s = try { if (v == null || v == "null") "" else JSONArray("[$v]").getString(0) } catch (e: Exception) { "" }
                val o = try { JSONObject(s) } catch (e: Exception) { JSONObject() }
                val out = o.optJSONObject("out") ?: JSONObject()
                Store.saveTeachersWeek(out)
                runOnUiThread { tv.text = if (out.length() > 0) "Сохранено учителей: ${out.length()}. Теперь в чате выбери чип «Учителя»." else "Ничего не собрано — попробуй ещё раз или проверь, открывается ли сайт." }
            }
        } catch (e: Exception) { runOnUiThread { tv.text = "Ошибка сохранения: " + (e.message ?: "") } }
    }

    companion object {
        val TICK = """
(function(){
 var T=window.__T; if(!T){T={step:'init',names:[],ni:0,day:0,lastWd:-1,out:{},prog:'',done:false};window.__T=T;}
 function norm(s){return (s||'').replace(/\s+/g,' ').trim();}
 function leaves(){var all=document.querySelectorAll('body *');var r=[];for(var i=0;i<all.length;i++){if(all[i].children.length===0)r.push(all[i]);}return r;}
 function hasTimes(){var L=leaves();for(var i=0;i<L.length;i++){if(/^\d{1,2}[.:]\d{2}$/.test(norm(L[i].textContent)))return true;}return false;}
 function clickEl(e){var t=e;for(var i=0;i<5&&t;i++){var g=t.tagName;if(g==='A'||g==='BUTTON'||t.onclick)break;t=t.parentElement;}try{(t||e).click();}catch(x){}}
 function findText(up){var L=leaves();for(var i=0;i<L.length;i++){if(norm(L[i].textContent).toUpperCase()===up)return L[i];}return null;}
 function wdIndex(){var L=leaves();var w=['воскресенье','понедельник','вторник','среда','четверг','пятница','суббота'];for(var i=0;i<L.length;i++){var s=norm(L[i].textContent).toLowerCase();for(var j=0;j<w.length;j++){if(s.indexOf(w[j])>=0)return j;}}return -1;}
 function extract(){var L=leaves();var t=[];for(var i=0;i<L.length;i++){var s=norm(L[i].textContent);if(/^\d{1,2}[.:]\d{2}$/.test(s))t.push(L[i]);}var res=[];var seen={};for(var i=0;i+1<t.length;i++){var a=t[i],b=t[i+1];if(a.parentElement!==b.parentElement)continue;var s1=norm(a).replace('.',':'),s2=norm(b).replace('.',':');var k=s1+'-'+s2;if(seen[k])continue;var row=a.parentElement;for(var q=0;q<4&&row;q++){if((row.innerText||'').length>s1.length+s2.length+10)break;row=row.parentElement;}if(!row)continue;var lines=(row.innerText||norm(row)).split('\n');var subj='',num=0;for(var j=0;j<lines.length;j++){var ln=norm(lines[j]);if(!ln)continue;if(/^\d{1,2}[.:]\d{2}$/.test(ln))continue;if(/^\d{1,2}$/.test(ln)){if(!num)num=parseInt(ln,10);continue;}if(/[А-ЯЁ]\.[А-ЯЁ]\./.test(ln)||/группа/i.test(ln))continue;subj=ln;break;}if(!subj)continue;seen[k]=1;res.push({n:num||(res.length+1),start:s1,end:s2,subject:subj});}return res;}
 function nextDay(){var L=leaves();var de=null;for(var i=0;i<L.length;i++){var s=norm(L[i].textContent);if(/,/.test(s)&&wdIndex()>=0&&s.length<60){de=L[i];break;}}if(!de)return false;var bar=de.parentElement;for(var i=0;i<3&&bar;i++){if(bar.querySelectorAll('a,button,img').length>=2)break;bar=bar.parentElement;}if(!bar)return false;var cand=[].slice.call(bar.querySelectorAll('a,button,img'));cand=cand.filter(function(e){var r=e.getBoundingClientRect();return r.width>0&&r.width<100&&r.height>0;});cand.sort(function(a,b){return a.getBoundingClientRect().left-b.getBoundingClientRect().left;});if(cand.length>=2){clickEl(cand[cand.length-1]);return true;}return false;}
 function teacherNames(){var L=leaves();var r=[];var seen={};for(var i=0;i<L.length;i++){var s=norm(L[i].textContent);if(/^[А-ЯЁ][а-яё]+ [А-ЯЁ]\.[А-ЯЁ]?\.$/.test(s)&&!seen[s]){seen[s]=1;r.push(s);}}return r;}
 if(T.step==='init'){
  if(!hasTimes()){var nm=teacherNames();if(nm.length>=3){T.names=nm;T.step='pick';T.prog='всего '+nm.length;return JSON.stringify(T);}}
  var btn=findText('УЧИТЕЛЯ');if(btn){clickEl(btn);T.prog='открываю учителей';}else{T.done=true;T.prog='нет кнопки УЧИТЕЛЯ';}
  return JSON.stringify(T);
 }
 if(T.step==='pick'){
  if(T.ni>=T.names.length){T.done=true;T.prog='готово';return JSON.stringify(T);}
  var name=T.names[T.ni];var el=findText(name.toUpperCase());
  if(el){clickEl(el);T.day=0;T.lastWd=-1;T.step='read';T.prog=name+' день1';}else{T.ni++;T.prog='пропуск '+name;}
  return JSON.stringify(T);
 }
 if(T.step==='read'){
  var name=T.names[T.ni];var wi=wdIndex();var les=extract();
  if(wi<0||les.length===0){T.prog=name+' жду…';if(++T.day>8){T.day=0;T.step='back';}return JSON.stringify(T);}
  T.day=0;
  if(!T.out[name])T.out[name]={};
  T.out[name][String(wi)]=les;
  if(wi===T.lastWd){T.step='back';return JSON.stringify(T);}
  T.lastWd=wi;
  if(!nextDay()){T.step='back';}else{T.prog=name+' день'+(wi+1);}
  return JSON.stringify(T);
 }
 if(T.step==='back'){
  var btn=findText('УЧИТЕЛЯ');if(btn)clickEl(btn);
  T.ni++;T.lastWd=-1;T.day=0;
  if(T.ni>=T.names.length){T.done=true;T.prog='готово';}else{T.step='pick';}
  return JSON.stringify(T);
 }
 T.done=true;return JSON.stringify(T);
})()
"""
    }
}
