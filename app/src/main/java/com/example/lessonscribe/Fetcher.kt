package com.example.lessonscribe

import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONArray
import org.json.JSONObject

class Fetcher(private val wv: WebView, private val cb: (JSONArray?, String) -> Unit, private val target: String = Store.cls) {
    private val h = Handler(Looper.getMainLooper())
    private var tries = 0; private var reloads = 0; private var finished = false

    fun start() {
        wv.settings.javaScriptEnabled = true
        wv.settings.domStorageEnabled = true
        wv.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) { h.postDelayed({ poll() }, 1200) }
        }
        tries = 0; reloads = 0; finished = false
        wv.loadUrl(Store.URL)
        h.postDelayed({ if (!finished && tries == 0) poll() }, 8000)
    }

    private fun poll() {
        if (finished) return
        tries++
        if (tries > 80) {
            if (reloads < 2) { reloads++; tries = 0; wv.loadUrl(Store.URL); h.postDelayed({ poll() }, 6000) }
            else { finished = true; cb(null, "таймаут парсинга") }
            return
        }
        try {
            wv.evaluateJavascript(JS.replace("__CLS__", JSONObject.quote(target))) { v ->
                if (finished) return@evaluateJavascript
                val s = try { if (v == null || v == "null") "" else JSONArray("[$v]").getString(0) } catch (e: Exception) { "" }
                val o = try { JSONObject(s) } catch (e: Exception) { null }
                if (o != null && o.optString("s") == "done") {
                    finished = true
                    cb(o.optJSONArray("lessons") ?: JSONArray(), o.optString("date"))
                } else h.postDelayed({ poll() }, 900)
            }
        } catch (e: Exception) { h.postDelayed({ poll() }, 900) }
    }

    fun destroy() { finished = true; try { wv.destroy() } catch (e: Exception) {} }

    companion object { val JS = """
(function(){
var CLS=__CLS__;
var MO=["января","февраля","марта","апреля","мая","июня","июля","августа","сентября","октября","ноября","декабря"];
var WD=["воскресенье","понедельник","вторник","среда","четверг","пятница","суббота"];
var now=new Date();
function txt(e){return (e.textContent||"").replace(/\s+/g," ").trim();}
function click(e){var t=e;for(var i=0;i<5&&t;i++){var tg=t.tagName;if(tg=="A"||tg=="BUTTON"||t.onclick){break;}t=t.parentElement;}try{(t||e).click();}catch(err){}}
var all=[].slice.call(document.querySelectorAll("body *"));
var leaves=all.filter(function(e){return e.children.length==0;});
var hdr=leaves.filter(function(e){var t=txt(e).toUpperCase();return t.indexOf("РАСПИСАНИЕ")>=0&&t.indexOf(CLS.toUpperCase())>=0;});
if(!hdr.length){
 var item=leaves.filter(function(e){return txt(e).toUpperCase()==CLS.toUpperCase();});
 if(item.length){click(item[0]);return JSON.stringify({s:"clicked"});}
 var btn=leaves.filter(function(e){return txt(e).toUpperCase()=="КЛАССЫ";});
 if(btn.length){click(btn[0]);return JSON.stringify({s:"clicked"});}
 return JSON.stringify({s:"wait"});
}
var dateEl=leaves.filter(function(e){return /(понедельник|вторник|среда|четверг|пятница|суббота|воскресенье),/i.test(txt(e));})[0];
if(!dateEl)return JSON.stringify({s:"wait"});
var dt=txt(dateEl).toLowerCase();
var m0=dt.match(/(\d{1,2})\s+([а-яё]+)/);
var isToday=m0&&parseInt(m0[1],10)==now.getDate()&&m0[2]==MO[now.getMonth()]&&dt.indexOf(WD[now.getDay()])>=0;
if(!isToday){
 var next=true;
 if(m0){var mi=MO.indexOf(m0[2]);var d=parseInt(m0[1],10);next=(mi>=0)&&(mi<now.getMonth()||(mi==now.getMonth()&&d<now.getDate()));}
 var bar=dateEl.parentElement;
 for(var i=0;i<3&&bar;i++){if(bar.querySelectorAll("a,button,img,[onclick]").length>=2)break;bar=bar.parentElement;}
 var cand=bar?[].slice.call(bar.querySelectorAll("a,button,img,[onclick]")):[];
 cand=cand.filter(function(e){var r=e.getBoundingClientRect();return r.width>0&&r.width<100&&r.height>0;});
 cand.sort(function(a,b){return a.getBoundingClientRect().left-b.getBoundingClientRect().left;});
 if(cand.length>=2){click(next?cand[cand.length-1]:cand[0]);return JSON.stringify({s:"nav"});}
 return JSON.stringify({s:"wait"});
}
var tEls=leaves.filter(function(e){return /^\d{1,2}[:.]\d{2}$/.test(txt(e));});
var lessons=[],seen={};
for(var i=0;i+1<tEls.length;i++){
 var a=tEls[i],b=tEls[i+1];
 if(a.parentElement!=b.parentElement)continue;
 var t1=txt(a).replace(".",":"),t2=txt(b).replace(".",":");
 var key=t1+"-"+t2;if(seen[key])continue;
 var row=a.parentElement;
 for(var k=0;k<4&&row;k++){if((row.innerText||"").length>t1.length+t2.length+10)break;row=row.parentElement;}
 if(!row)continue;
 var lines=(row.innerText||txt(row)).split("\n").map(function(s){return s.trim();}).filter(function(s){return s;});
 var num=0,subj="",teacher="";
 for(var j=0;j<lines.length;j++){
  var L=lines[j];
  if(/^\d{1,2}[:.]\d{2}$/.test(L))continue;
  if(/^\d{1,2}$/.test(L)){if(!num)num=parseInt(L,10);continue;}
  if(/[А-ЯЁ]\.[А-ЯЁ]\./.test(L)){if(!teacher)teacher=L;continue;}if(/группа/i.test(L))continue;
  subj=L;break;
 }
 if(!subj)continue;
 seen[key]=1;
 var cancelled=false;
 var els=row.querySelectorAll("*");
 for(var q=0;q<els.length;q++){
  var e=els[q],st=window.getComputedStyle(e);
  var dec=(st.textDecorationLine||st.textDecoration||"");
  if(dec.indexOf("line-through")>=0||e.tagName=="S"||e.tagName=="STRIKE"||e.tagName=="DEL"){
   if(txt(e).indexOf(subj)>=0){cancelled=true;break;}
  }
 }
 lessons.push({n:num||(lessons.length+1),start:t1,end:t2,subject:subj,teacher:teacher,cancelled:cancelled});
}
lessons.sort(function(x,y){return x.start<y.start?-1:1;});
if(!lessons.length)return JSON.stringify({s:"wait"});
return JSON.stringify({s:"done",date:txt(dateEl),lessons:lessons});
})()
""" }
}
