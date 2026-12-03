package com.example.lessonscribe

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object Store {
    lateinit var app: Context
    fun init(c: Context) { app = c.applicationContext }
    const val URL = "https://raspisanie.nikasoft.ru/63506790.html"

    val prefs by lazy { app.getSharedPreferences("cfg", Context.MODE_PRIVATE) }
    var key: String
        get() = prefs.getString("key", "") ?: ""
        set(v) { prefs.edit().putString("key", v).apply() }
    var cls: String
        get() = prefs.getString("cls", "6и") ?: "6и"
        set(v) { prefs.edit().putString("cls", v).apply() }

    fun today(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
    fun dir(n: String): File = File(app.filesDir, n).apply { mkdirs() }
    fun queue() = dir("queue")
    fun txt(day: String, idx: Int) = File(dir("txt"), "${day}_$idx.txt")
    private fun planFile(day: String) = File(dir("plans"), "$day.json")
    fun savePlan(day: String, l: JSONArray) { planFile(day).writeText(l.toString()) }
    fun plan(day: String): JSONArray? = try { JSONArray(planFile(day).readText()) } catch (e: Exception) { null }
    private fun sumFile(day: String) = File(dir("sum"), "$day.json")
    fun sum(day: String): JSONObject? = try { JSONObject(sumFile(day).readText()) } catch (e: Exception) { null }

    @Synchronized fun saveLesson(day: String, idx: Int, obj: JSONObject) {
        val root = sum(day) ?: JSONObject()
        val ls = root.optJSONObject("lessons") ?: JSONObject()
        ls.put(idx.toString(), obj); root.put("lessons", ls)
        sumFile(day).writeText(root.toString())
    }
    @Synchronized fun saveDigest(day: String, text: String) {
        val root = sum(day) ?: JSONObject()
        root.put("digest", text); sumFile(day).writeText(root.toString())
    }
    fun days(): List<String> =
        (dir("sum").listFiles()?.map { it.nameWithoutExtension } ?: emptyList()).sortedDescending().take(14)

    fun subjectKey(s: String): String =
        s.lowercase().replace(Regex("[^а-яёa-z0-9 ]"), "").replace(Regex("\\s+"), " ").trim()

    // ДЗ на сегодня: для каждого предмета сегодня берём последнее задание, данное ДО сегодня.
    // Если прошлый урок выпал — задание само "доживает" до следующего урока предмета.
    fun hwToday(): JSONArray {
        val out = JSONArray()
        val plan = plan(today()) ?: return out
        val seen = HashSet<String>()
        val ds = days().filter { it < today() }
        for (i in 0 until plan.length()) {
            val subj = plan.getJSONObject(i).optString("subject")
            val k = subjectKey(subj)
            if (k.isEmpty() || !seen.add(k)) continue
            var found: JSONObject? = null
            for (day in ds) {
                val ls = sum(day)?.optJSONObject("lessons") ?: continue
                for (idx in ls.keys().asSequence().sortedBy { it.toIntOrNull() ?: 0 }) {
                    val o = ls.optJSONObject(idx) ?: continue
                    if (subjectKey(o.optString("subject")) != k) continue
                    val hw = o.optJSONArray("homework")
                    if (hw != null && hw.length() > 0) { found = o; break }
                }
                if (found != null) break
            }
            if (found != null) {
                out.put(JSONObject().put("subject", subj).put("items", found!!.optJSONArray("homework"))
                    .put("assigned", found!!.optString("assignedDay", "")))
            } else {
                out.put(JSONObject().put("subject", subj).put("items", JSONArray()).put("assigned", ""))
            }
        }
        return out
    }

    fun eventsUpcoming(): JSONArray {
        val list = ArrayList<JSONObject>()
        val t = today()
        for (day in days()) {
            val ls = sum(day)?.optJSONObject("lessons") ?: continue
            for (idx in ls.keys()) {
                val o = ls.optJSONObject(idx) ?: continue
                val ev = o.optJSONArray("events") ?: continue
                for (j in 0 until ev.length()) {
                    val e = ev.optJSONObject(j) ?: continue
                    val date = e.optString("date", "")
                    if (date.isNotEmpty() && date < t) continue
                    list.add(JSONObject().put("date", date).put("text", e.optString("text"))
                        .put("subject", o.optString("subject")).put("day", day))
                }
            }
        }
        list.sortWith(compareBy({ it.optString("date").ifEmpty { "9999" } }))
        val out = JSONArray(); val seen = HashSet<String>()
        for (e in list) {
            val k = e.optString("date") + "|" + e.optString("text").lowercase()
            if (seen.add(k)) out.put(e)
        }
        return out
    }

    private fun chatFile() = File(app.filesDir, "chat.json")
    fun loadChat(): JSONArray = try { JSONArray(chatFile().readText()) } catch (e: Exception) { JSONArray() }
    @Synchronized fun appendChat(role: String, content: String) {
        val a = loadChat(); a.put(JSONObject().put("role", role).put("content", content))
        chatFile().writeText(a.toString())
    }

    fun dataJson(): JSONObject {
        val root = JSONObject()
        root.put("today", today()).put("status", RecordService.status).put("running", RecordService.running)
        root.put("hwToday", hwToday()).put("events", eventsUpcoming()).put("chat", loadChat())
        val daysArr = JSONArray()
        for (day in days()) {
            val s = sum(day) ?: continue
            val d = JSONObject().put("day", day).put("digest", s.optString("digest"))
            val ls = s.optJSONObject("lessons") ?: JSONObject()
            val arr = JSONArray()
            for (k in ls.keys().asSequence().sortedBy { it.toIntOrNull() ?: 0 }) {
                val o = ls.optJSONObject(k) ?: continue
                val tr = try { txt(day, k.toInt()).readText().take(8000) } catch (e: Exception) { "" }
                arr.put(JSONObject().put("idx", k).put("subject", o.optString("subject"))
                    .put("start", o.optString("start")).put("end", o.optString("end"))
                    .put("homework", o.optJSONArray("homework") ?: JSONArray())
                    .put("important", o.optJSONArray("important") ?: JSONArray())
                    .put("topics", o.optJSONArray("topics") ?: JSONArray())
                    .put("events", o.optJSONArray("events") ?: JSONArray())
                    .put("summary", o.optString("summary")).put("transcript", tr))
            }
            d.put("lessons", arr); daysArr.put(d)
        }
        root.put("days", daysArr)
        return root
    }

    fun buildHtml(): String {
        val data = dataJson().toString().replace("</", "<\\/")
        return HTML.replace("__DATA__", data)
    }

    private val HTML = """<!doctype html><html><head><meta charset='utf-8'>
<meta name='viewport' content='width=device-width,initial-scale=1,user-scalable=no'>
<style>
*{box-sizing:border-box;-webkit-tap-highlight-color:transparent}
body{margin:0;background:#0d1117;color:#e6edf3;font:15px/1.5 system-ui,sans-serif;padding-bottom:64px}
header{position:sticky;top:0;z-index:5;background:#161b22;border-bottom:1px solid #21262d;padding:10px 14px;display:flex;align-items:center;gap:8px}
header h1{font-size:16px;margin:0;flex:1}
.dot{width:9px;height:9px;border-radius:50%;background:#f85149;display:inline-block;margin-right:6px}
.dot.on{background:#3fb950}
.ibtn{background:#21262d;border:1px solid #30363d;color:#e6edf3;border-radius:9px;padding:6px 9px;font-size:14px}
.ibtn:active{background:#30363d}
#status{font-size:12px;color:#8b949e;padding:6px 14px}
main{padding:12px 14px}
.card{background:#161b22;border:1px solid #21262d;border-radius:14px;padding:14px;margin-bottom:14px}
.card h2{font-size:15px;margin:0 0 10px;display:flex;align-items:center;gap:8px}
.hw{border-left:3px solid #3fb950}
.ev{border-left:3px solid #a371f7}
.subj{font-weight:600;color:#58a6ff;margin:8px 0 4px}
ul{margin:4px 0;padding-left:20px}
li{margin:3px 0}
.muted{color:#8b949e;font-size:13px}
.badge{display:inline-block;background:#21262d;border-radius:8px;padding:1px 8px;font-size:12px;color:#8b949e;margin-left:6px}
.date{display:inline-block;background:#a371f722;color:#a371f7;border-radius:8px;padding:1px 8px;font-size:12px;margin-right:8px}
.tag{display:inline-block;background:#21262d;border-radius:14px;padding:2px 10px;margin:3px 4px 0 0;font-size:12px}
details{margin-top:8px}summary{color:#58a6ff;font-size:13px;cursor:pointer}
pre{white-space:pre-wrap;font-size:12px;background:#0d1117;padding:10px;border-radius:8px;max-height:260px;overflow:auto}
.daybtn{display:block;width:100%;text-align:left;background:#161b22;border:1px solid #21262d;color:#e6edf3;border-radius:10px;padding:10px 12px;margin-bottom:8px;font-size:14px}
.daybtn.active{border-color:#58a6ff}
nav{position:fixed;bottom:0;left:0;right:0;display:flex;background:#161b22;border-top:1px solid #21262d;z-index:6}
nav button{flex:1;background:none;border:none;color:#8b949e;padding:12px 0;font-size:13px}
nav button.active{color:#58a6ff;font-weight:600}
#chatwrap{display:flex;flex-direction:column;height:calc(100vh - 150px)}
#ctx{display:flex;gap:6px;overflow-x:auto;padding-bottom:8px}
.chip{white-space:nowrap;background:#21262d;border:1px solid #30363d;color:#8b949e;border-radius:16px;padding:4px 12px;font-size:12px}
.chip.active{background:#58a6ff22;color:#58a6ff;border-color:#58a6ff}
#msgs{flex:1;overflow-y:auto;padding:8px 0}
.msg{max-width:85%;border-radius:14px;padding:9px 12px;margin:6px 0;font-size:14px;white-space:pre-wrap}
.msg.user{background:#1f6feb;color:#fff;margin-left:auto}
.msg.ai{background:#21262d;color:#e6edf3}
#inputrow{display:flex;gap:8px;padding-top:8px}
#q{flex:1;background:#0d1117;border:1px solid #30363d;color:#e6edf3;border-radius:12px;padding:10px 12px;font-size:14px}
#send{background:#1f6feb;border:none;color:#fff;border-radius:12px;padding:0 18px;font-size:16px}
.empty{color:#8b949e;font-size:13px;padding:8px 0}
</style></head><body>
<header><h1><span class='dot' id='dot'></span>Сводки уроков</h1>
<button class='ibtn' onclick="Android.start()">▶</button>
<button class='ibtn' onclick="Android.stop()">⏹</button>
<button class='ibtn' onclick="Android.schedule()">🗓</button>
<button class='ibtn' onclick="Android.settings()">🔑</button>
<button class='ibtn' onclick="Android.battery()">🔋</button></header>
<div id='status'></div>
<main>
<div id='tab-today'></div>
<div id='tab-days' style='display:none'></div>
<div id='tab-chat' style='display:none'>
<div id='chatwrap'><div id='ctx'></div><div id='msgs'></div>
<div id='inputrow'><input id='q' placeholder='Спроси про уроки…'><button id='send' onclick='sendChat()'>➤</button></div></div>
</div>
</main>
<nav>
<button id='nav-today' class='active' onclick="switchTab('today')">Сегодня</button>
<button id='nav-days' onclick="switchTab('days')">Дни</button>
<button id='nav-chat' onclick="switchTab('chat')">Чат</button>
</nav>
<script>
var D=__DATA__;
var tab='today', selDay=D.today, chatCtx='all', pending=false;
function esc(s){return String(s==null?'':s).replace(/&/g,'&amp;').replace(/</g,'&lt;').replace(/>/g,'&gt;')}
function fd(d){if(!d)return 'без даты';var p=d.split('-');return p[2]+'.'+p[1]}
function list(a){if(!a||!a.length)return '';var h='<ul>';for(var i=0;i<a.length;i++)h+='<li>'+esc(a[i])+'</li>';return h+'</ul>'}
function setStatus(s){document.getElementById('status').textContent=s||''}
function render(){
 document.getElementById('dot').className='dot'+(D.running?' on':'');
 setStatus(D.status);
 document.getElementById('tab-today').style.display=tab==='today'?'':'none';
 document.getElementById('tab-days').style.display=tab==='days'?'':'none';
 document.getElementById('tab-chat').style.display=tab==='chat'?'':'none';
 document.getElementById('nav-today').className=tab==='today'?'active':'';
 document.getElementById('nav-days').className=tab==='days'?'active':'';
 document.getElementById('nav-chat').className=tab==='chat'?'active':'';
 if(tab==='today')renderToday();else if(tab==='days')renderDays();else renderChat();
}
function renderToday(){
 var h='';
 h+='<div class="card hw"><h2>📚 ДЗ на сегодня</h2>';
 var hw=D.hwToday||[];var any=false;
 for(var i=0;i<hw.length;i++){var it=hw[i];
  h+='<div class="subj">'+esc(it.subject)+'</div>';
  if(it.items&&it.items.length){any=true;h+=list(it.items);if(it.assigned)h+='<div class="muted">задано '+fd(it.assigned)+'</div>';}
  else h+='<div class="empty">пока не задавали</div>';}
 if(!hw.length)h+='<div class="empty">нет расписания на сегодня — нажми 🗓</div>';
 h+='</div>';
 var today=null;for(var d=0;d<D.days.length;d++)if(D.days[d].day===D.today)today=D.days[d];
 h+='<div class="card"><h2>📝 Сводка дня</h2>';
 if(today&&today.digest)h+='<div>'+esc(today.digest).replace(/\n/g,'<br>')+'</div>';
 else h+='<div class="empty">сводка появится после уроков</div>';
 if(today){for(var l=0;l<today.lessons.length;l++){var L=today.lessons[l];
  h+='<details><summary>'+esc(L.idx)+'. '+esc(L.subject)+' <span class="badge">'+esc(L.start)+'–'+esc(L.end)+'</span></summary>';
  if(L.summary)h+='<div class="muted">'+esc(L.summary)+'</div>';
  if(L.topics&&L.topics.length){h+='<div>';for(var t=0;t<L.topics.length;t++)h+='<span class="tag">'+esc(L.topics[t])+'</span>';h+='</div>';}
  if(L.transcript)h+='<details><summary>расшифровка</summary><pre>'+esc(L.transcript)+'</pre></details>';
  h+='</details>';}}
 h+='</div>';
 h+='<div class="card ev"><h2>📅 События</h2>';
 var ev=D.events||[];
 if(!ev.length)h+='<div class="empty">пока нет событий</div>';
 for(var e=0;e<ev.length;e++){var E=ev[e];
  h+='<div style="margin:6px 0"><span class="date">'+fd(E.date)+'</span>'+esc(E.text)+'<div class="muted">'+esc(E.subject)+'</div></div>';}
 h+='</div>';
 document.getElementById('tab-today').innerHTML=h;
}
function renderDays(){
 var h='<div>';
 for(var d=0;d<D.days.length;d++){var day=D.days[d];
  h+='<button class="daybtn'+(day.day===selDay?' active':'')+'" onclick="selDay=\''+day.day+'\';renderDays()">'+esc(day.day)+'</button>';}
 h+='</div>';
 var sel=null;for(var s=0;s<D.days.length;s++)if(D.days[s].day===selDay)sel=D.days[s];
 if(sel){
  if(sel.digest)h+='<div class="card">'+esc(sel.digest).replace(/\n/g,'<br>')+'</div>';
  for(var l=0;l<sel.lessons.length;l++){var L=sel.lessons[l];
   h+='<div class="card"><b>'+esc(L.idx)+'. '+esc(L.subject)+'</b> <span class="badge">'+esc(L.start)+'–'+esc(L.end)+'</span>';
   if(L.summary)h+='<div class="muted">'+esc(L.summary)+'</div>';
   if(L.homework&&L.homework.length)h+='<div class="subj">📚 ДЗ</div>'+list(L.homework);
   if(L.important&&L.important.length)h+='<div class="subj">⚠️ Важное</div>'+list(L.important);
   if(L.events&&L.events.length){h+='<div class="subj">📅 События</div>';for(var e=0;e<L.events.length;e++)h+='<div><span class="date">'+fd(L.events[e].date)+'</span>'+esc(L.events[e].text)+'</div>';}
   if(L.transcript)h+='<details><summary>расшифровка</summary><pre>'+esc(L.transcript)+'</pre></details>';
   h+='</div>';}}
 document.getElementById('tab-days').innerHTML=h;
}
function renderChat(){
 var c='<button class="chip'+(chatCtx==='all'?' active':'')+'" onclick="chatCtx=\'all\';renderChat()">Все дни</button>';
 for(var d=0;d<D.days.length;d++)c+='<button class="chip'+(chatCtx===D.days[d].day?' active':'')+'" onclick="chatCtx=\''+D.days[d].day+'\';renderChat()">'+esc(D.days[d].day)+'</button>';
 document.getElementById('ctx').innerHTML=c;
 var m='';var ch=D.chat||[];
 for(var i=0;i<ch.length;i++)m+='<div class="msg '+(ch[i].role==='user'?'user':'ai')+'">'+esc(ch[i].content)+'</div>';
 if(pending)m+='<div class="msg ai">думаю…</div>';
 var box=document.getElementById('msgs');box.innerHTML=m;box.scrollTop=box.scrollHeight;
}
function sendChat(){
 var q=document.getElementById('q');var v=q.value.trim();if(!v||pending)return;
 q.value='';D.chat.push({role:'user',content:v});pending=true;renderChat();
 Android.chat(v,chatCtx);
}
window.chatReply=function(t){pending=false;D.chat.push({role:'assistant',content:t});renderChat();};
window.setStatus=function(s){D.status=s;setStatus(s);document.getElementById('dot').className='dot'+(D.running?' on':'');};
window.updateData=function(d){var keep=D.chat;D=d;if(tab==='chat')D.chat=keep;render();};
function switchTab(t){tab=t;render();}
render();
</script></body></html>"""
}
