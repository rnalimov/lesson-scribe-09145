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
        (dir("sum").listFiles()?.map { it.nameWithoutExtension } ?: emptyList()).sortedDescending().take(10)

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    fun buildHtml(): String {
        val sb = StringBuilder()
        sb.append("<html><head><meta charset='utf-8'><meta name='viewport' content='width=device-width,initial-scale=1'><style>")
        sb.append("body{background:#0f1218;color:#dbe2ee;font:15px/1.5 system-ui,sans-serif;margin:12px}")
        sb.append("summary{font-size:17px;font-weight:600;color:#4da3ff;margin:8px 0}")
        sb.append(".card{background:#171c26;border-radius:12px;padding:12px;margin:10px 0}")
        sb.append(".hw{background:#1c2b22;border-left:4px solid #43c473;padding:8px 10px;border-radius:8px;margin:8px 0}")
        sb.append(".imp{background:#2c2417;border-left:4px solid #e0a63a;padding:8px 10px;border-radius:8px;margin:8px 0}")
        sb.append(".t{color:#7c8aa0;font-size:12px}.tag{display:inline-block;background:#222a3a;border-radius:14px;padding:2px 9px;margin:2px;font-size:12px}")
        sb.append("pre{white-space:pre-wrap;font-size:11px;background:#10141c;padding:8px;border-radius:8px;max-height:260px;overflow:auto}")
        sb.append(".dg{background:#141a28;border:1px solid #26314a;border-radius:12px;padding:10px;margin:8px 0}ul{margin:4px 0;padding-left:20px}")
        sb.append("</style></head><body>")
        val ds = days()
        if (ds.isEmpty()) sb.append("<p class='t'>Пока нет сводок. Задай ключ 🔑, обнови расписание 🗓 и нажми ▶ Старт.</p>")
        for (day in ds) {
            val s = sum(day) ?: continue
            sb.append("<details ").append(if (day == today()) "open" else "").append("><summary>").append(day).append("</summary>")
            val dg = s.optString("digest")
            if (dg.isNotEmpty()) sb.append("<div class='dg'>").append(esc(dg).replace("\n", "<br>")).append("</div>")
            val ls = s.optJSONObject("lessons") ?: JSONObject()
            for (k in ls.keys().asSequence().sortedBy { it.toIntOrNull() ?: 0 }) {
                val o = ls.optJSONObject(k) ?: continue
                sb.append("<div class='card'><b>").append(k).append(". ").append(esc(o.optString("subject", "урок")))
                  .append("</b> <span class='t'>").append(o.optString("start")).append("–").append(o.optString("end")).append("</span>")
                val sm = o.optString("summary")
                if (sm.isNotEmpty()) sb.append("<div class='t'>").append(esc(sm)).append("</div>")
                fun list(name: String, cls2: String, title: String) {
                    val a = o.optJSONArray(name) ?: return
                    if (a.length() == 0) return
                    sb.append("<div class='").append(cls2).append("'><b>").append(title).append("</b><ul>")
                    for (i in 0 until a.length()) sb.append("<li>").append(esc(a.optString(i))).append("</li>")
                    sb.append("</ul></div>")
                }
                list("homework", "hw", "📚 Домашнее задание")
                list("important", "imp", "⚠️ Важное")
                val tp = o.optJSONArray("topics")
                if (tp != null && tp.length() > 0) {
                    sb.append("<div>")
                    for (i in 0 until tp.length()) sb.append("<span class='tag'>").append(esc(tp.optString(i))).append("</span>")
                    sb.append("</div>")
                }
                val tr = try { txt(day, k.toInt()).readText().take(20000) } catch (e: Exception) { "" }
                if (tr.isNotEmpty()) sb.append("<details><summary class='t'>расшифровка</summary><pre>").append(esc(tr)).append("</pre></details>")
                sb.append("</div>")
            }
            sb.append("</details>")
        }
        sb.append("</body></html>")
        return sb.toString()
    }
}
