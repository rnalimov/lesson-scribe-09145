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
    fun init(c: Context) {
        app = c.applicationContext
        try { com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(app) } catch (_: Throwable) { }
    }
    var URL: String
        get() = prefs.getString("schedurl", "https://raspisanie.nikasoft.ru/63506790.html")
            ?: "https://raspisanie.nikasoft.ru/63506790.html"
        set(v) { prefs.edit().putString("schedurl", v).apply() }
    val WDS = arrayOf("пн","вт","ср","чт","пт","сб","вс")

    val prefs by lazy { app.getSharedPreferences("cfg", Context.MODE_PRIVATE) }
    var key: String
        get() = prefs.getString("key", "") ?: ""
        set(v) { prefs.edit().putString("key", v).apply() }
    var cls: String
        get() = prefs.getString("cls", "6и") ?: "6и"
        set(v) { prefs.edit().putString("cls", v).apply() }
    var chatModel: String
        get() = prefs.getString("model", "") ?: ""
        set(v) { prefs.edit().putString("model", v).apply() }
    var agentPool: Int
        get() = prefs.getInt("pool", 8)
        set(v) { prefs.edit().putInt("pool", v.coerceIn(1, 100)).apply() }
    var debug: Boolean
        get() = prefs.getBoolean("debug", false)
        set(v) { prefs.edit().putBoolean("debug", v).apply() }
    var maxUrl: String
        get() = prefs.getString("maxurl", "https://web.max.ru") ?: "https://web.max.ru"
        set(v) { prefs.edit().putString("maxurl", v).apply() }
    var maxQuery: String
        get() = prefs.getString("maxq", "") ?: ""
        set(v) { prefs.edit().putString("maxq", v).apply() }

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

    fun hwToday(): JSONArray {
        val out = JSONArray()
        val plan = plan(today()) ?: return out
        val seen = HashSet<String>()
        val ds = days().filter { it <= today() }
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
            if (found != null)
                out.put(JSONObject().put("subject", subj).put("items", found!!.optJSONArray("homework"))
                    .put("assigned", found!!.optString("assignedDay", "")))
            else
                out.put(JSONObject().put("subject", subj).put("items", JSONArray()).put("assigned", ""))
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

    // ---------- чат ----------
    private fun chatFile() = File(app.filesDir, "chat.json")
    fun loadChat(): JSONArray = try { JSONArray(chatFile().readText()) } catch (e: Exception) { JSONArray() }
    @Synchronized fun appendChat(role: String, content: String) {
        val a = loadChat(); a.put(JSONObject().put("role", role).put("content", content))
        chatFile().writeText(a.toString())
    }
    fun clearChat() { chatFile().delete() }

    // анти-спам: схлопываем повторы, режем длину, ловим цикл
    fun sanitize(raw: String): String {
        val t = raw.trim()
        if (t.isEmpty()) return ""
        val parts = Regex("(?<=[.!?])\\s+").split(t).map { it.trim() }.filter { it.isNotEmpty() }
        val out = ArrayList<String>(); var prev = ""
        for (p in parts) {
            val pn = p.lowercase().replace(Regex("\\s+"), " ").trim()
            if (pn == prev) continue
            out.add(p); prev = pn
        }
        var res = out.joinToString(" ")
        if (parts.size >= 6) {
            val uniq = parts.map { it.lowercase().replace(Regex("\\s+"), " ").trim() }.distinct().size
            if (uniq * 3 < parts.size)
                return "Модель зациклилась (повторяющийся мусор). Нажми 🧹 «Очистить чат» и повтори вопрос."
        }
        if (res.length > 1800) res = res.substring(0, 1800) + "…"
        return res
    }

    // ---------- фрагменты ----------
    private fun fragsFile() = File(app.filesDir, "frags.json")
    fun frags(): JSONArray = try { JSONArray(fragsFile().readText()) } catch (e: Exception) { JSONArray() }

    // Реальный аудиофайл фрагмента. У старых записей поле "file" пустое —
    // тогда берём <id>.wav, а если сегмент ещё не обработан — файл из очереди.
    fun fragFile(o: JSONObject): File {
        val id = o.optString("id")
        val d = dir("frag")
        val n = o.optString("file")
        if (n.isNotEmpty()) { val f = File(d, n); if (f.isFile && f.length() > 44) return f }
        val byId = File(d, "$id.wav")
        if (byId.isFile && byId.length() > 44) {
            if (n != byId.name) { try { updateFrag(id, "file", byId.name) } catch (e: Exception) {} }
            return byId
        }
        val q = File(queue(), "$id.wav")
        if (q.isFile && q.length() > 44) return q
        return byId
    }
    @Synchronized fun addFrag(o: JSONObject) {
        val a = frags(); val id = o.optString("id")
        for (i in 0 until a.length()) if (a.getJSONObject(i).optString("id") == id) return
        a.put(o); fragsFile().writeText(a.toString())
    }
    @Synchronized fun deleteFrag(id: String) {
        val a = frags(); val out = JSONArray()
        for (i in 0 until a.length()) { val o = a.getJSONObject(i); if (o.optString("id") != id) out.put(o) }
        fragsFile().writeText(out.toString())
    }
    @Synchronized fun deleteLessonFrags(day: String, idx: Int): Int {
        val a = frags(); val out = JSONArray(); var removed = 0
        for (i in 0 until a.length()) {
            val o = a.getJSONObject(i)
            if (o.optString("day") == day && o.optInt("idx") == idx) {
                removed++
                val id = o.optString("id")
                try { File(dir("frag"), "$id.wav").delete() } catch (e: Exception) {}
                try { File(queue(), "$id.wav").delete() } catch (e: Exception) {}
                try { fragFile(o).delete() } catch (e: Exception) {}
            } else out.put(o)
        }
        fragsFile().writeText(out.toString())
        try { txt(day, idx).delete() } catch (e: Exception) {}
        return removed
    }
    @Synchronized fun updateFrag(id: String, vararg kv: Any) {
        val a = frags()
        for (i in 0 until a.length()) {
            val o = a.getJSONObject(i)
            if (o.optString("id") == id) {
                var k = 0
                while (k + 1 < kv.size) { o.put(kv[k].toString(), kv[k + 1]); k += 2 }
                fragsFile().writeText(a.toString()); return
            }
        }
    }

    // ---------- слоты записей (уникальные номера) ----------
    private fun slotsFile(day: String) = File(dir("slots"), "$day.json")
    fun slots(day: String): JSONArray = try { JSONArray(slotsFile(day).readText()) } catch (e: Exception) { JSONArray() }
    fun usedIdx(day: String): HashSet<Int> {
        val s = HashSet<Int>()
        val sl = slots(day); for (i in 0 until sl.length()) s.add(sl.optInt(i))
        val ls = sum(day)?.optJSONObject("lessons")
        if (ls != null) for (k in ls.keys()) k.toIntOrNull()?.let { s.add(it) }
        val fr = frags()
        for (i in 0 until fr.length()) { val o = fr.optJSONObject(i) ?: continue; if (o.optString("day") == day) s.add(o.optInt("idx")) }
        for (d in listOf("queue", "frag")) dir(d).listFiles()?.forEach { f ->
            val p = f.nameWithoutExtension.split("_"); if (p.size >= 3 && p[0] == day) p[1].toIntOrNull()?.let { s.add(it) } }
        dir("txt").listFiles()?.forEach { f ->
            val p = f.nameWithoutExtension.split("_"); if (p.size >= 2 && p[0] == day) p[1].toIntOrNull()?.let { s.add(it) } }
        val pe = loadPending()
        for (i in 0 until pe.length()) { val o = pe.optJSONObject(i) ?: continue; if (o.optString("day") == day) s.add(o.optInt("idx")) }
        return s
    }
    @Synchronized fun allocIdx(day: String, base: Int): Int {
        val used = usedIdx(day); var n = base
        while (used.contains(n)) n++
        val sl = slots(day); sl.put(n); slotsFile(day).writeText(sl.toString())
        return n
    }

    // ---------- отложенные сводки вне расписания ----------
    private fun pendingFile() = File(app.filesDir, "pending.json")
    fun loadPending(): JSONArray = try { JSONArray(pendingFile().readText()) } catch (e: Exception) { JSONArray() }
    @Synchronized fun savePending(a: JSONArray) { pendingFile().writeText(a.toString()) }
    @Synchronized fun addPending(o: JSONObject) { val a = loadPending(); a.put(o); savePending(a) }
    @Synchronized fun removePending(day: String, idx: Int) {
        val a = loadPending(); val out = JSONArray()
        for (i in 0 until a.length()) { val o = a.optJSONObject(i) ?: continue
            if (o.optString("day") == day && o.optInt("idx") == idx) continue
            out.put(o) }
        savePending(out)
    }
    fun lessonTitle(day: String, idx: Int): String {
        plan(day)?.optJSONObject(idx)?.optString("subject")?.let { if (it.isNotEmpty()) return it }
        sum(day)?.optJSONObject("lessons")?.optJSONObject(idx.toString())?.optString("subject")?.let { if (it.isNotEmpty()) return it }
        val pe = loadPending()
        for (i in 0 until pe.length()) { val o = pe.optJSONObject(i) ?: continue
            if (o.optString("day") == day && o.optInt("idx") == idx) return o.optString("subject") }
        return ""
    }
    fun lessonKind(day: String, idx: Int): String {
        sum(day)?.optJSONObject("lessons")?.optJSONObject(idx.toString())?.optString("kind")?.let { if (it.isNotEmpty()) return it }
        val pe = loadPending()
        for (i in 0 until pe.length()) { val o = pe.optJSONObject(i) ?: continue
            if (o.optString("day") == day && o.optInt("idx") == idx) return o.optString("kind") }
        return if (idx >= 990) "test" else if (idx >= 90) "force" else "lesson"
    }

    // ---------- вложения чата ----------
    private fun attFile() = File(app.filesDir, "att.json")
    fun attDir(): File = dir("att")
    fun attachments(): JSONArray = try { JSONArray(attFile().readText()) } catch (e: Exception) { JSONArray() }
    fun attText(file: String): String = try { File(attDir(), file).readText() } catch (e: Exception) { "" }
    @Synchronized fun addAttachment(name: String, note: String, text: String) {
        val safe = name.replace(Regex("[^A-Za-zА-Яа-яЁё0-9._-]"), "_").take(70) + ".txt"
        File(attDir(), safe).writeText(text)
        val a = attachments(); val out = JSONArray()
        for (i in 0 until a.length()) { val o = a.optJSONObject(i) ?: continue; if (o.optString("file") != safe) out.put(o) }
        out.put(JSONObject().put("name", name).put("file", safe).put("chars", text.length).put("note", note).put("ts", System.currentTimeMillis()))
        attFile().writeText(out.toString())
    }
    @Synchronized fun removeAttachment(file: String) {
        val a = attachments(); val out = JSONArray()
        for (i in 0 until a.length()) { val o = a.optJSONObject(i) ?: continue; if (o.optString("file") != file) out.put(o) }
        attFile().writeText(out.toString())
        try { File(attDir(), file).delete() } catch (e: Exception) {}
    }

    // ---------- очередь отправки в MAX ----------
    private fun outboxFile() = File(app.filesDir, "max_outbox.json")
    fun outbox(): JSONArray = try { JSONArray(outboxFile().readText()) } catch (e: Exception) { JSONArray() }
    @Synchronized fun queueMax(text: String): Boolean {
        val a = outbox(); if (a.length() >= 5) return false
        a.put(JSONObject().put("id", System.currentTimeMillis().toString()).put("text", text).put("ts", System.currentTimeMillis()))
        outboxFile().writeText(a.toString()); return true
    }
    @Synchronized fun bumpOutbox(id: String): Int {
        val a = outbox(); var n = 0
        for (i in 0 until a.length()) { val o = a.optJSONObject(i) ?: continue
            if (o.optString("id") == id) { n = o.optInt("tries") + 1; o.put("tries", n) } }
        outboxFile().writeText(a.toString()); return n
    }
    @Synchronized fun dropOutbox(id: String) {
        val a = outbox(); val out = JSONArray()
        for (i in 0 until a.length()) { val o = a.optJSONObject(i) ?: continue; if (o.optString("id") != id) out.put(o) }
        outboxFile().writeText(out.toString())
    }
    fun canSendMax(): Boolean {
        val now = System.currentTimeMillis()
        val a = try { JSONArray(prefs.getString("maxsent", "[]") ?: "[]") } catch (e: Exception) { JSONArray() }
        var n = 0
        for (i in 0 until a.length()) if (now - a.optLong(i) < 3600000) n++
        return n < 5
    }
    @Synchronized fun markMaxSent() {
        val now = System.currentTimeMillis()
        val a = try { JSONArray(prefs.getString("maxsent", "[]") ?: "[]") } catch (e: Exception) { JSONArray() }
        val out = JSONArray()
        for (i in 0 until a.length()) if (now - a.optLong(i) < 3600000) out.put(a.optLong(i))
        out.put(now); prefs.edit().putString("maxsent", out.toString()).apply()
    }
    var aiActions: Boolean
        get() = prefs.getBoolean("aiactions", true)
        set(v) { prefs.edit().putBoolean("aiactions", v).apply() }
    var pendingAgent: String
        get() = prefs.getString("agent_pending", "") ?: ""
        set(v) { prefs.edit().putString("agent_pending", v).apply() }
    var maxSendError: String
        get() = prefs.getString("maxsenderr", "") ?: ""
        set(v) { prefs.edit().putString("maxsenderr", v).apply() }

    fun scheduleText(day: String): String {
        val p = plan(day) ?: return "РАСПИСАНИЕ НА $day: нет данных.\n"
        val sb = StringBuilder("РАСПИСАНИЕ НА $day:\n")
        for (i in 0 until p.length()) {
            val o = p.getJSONObject(i)
            sb.append(i).append(". ").append(o.optString("subject")).append(" ")
              .append(o.optString("start")).append("–").append(o.optString("end"))
            if (o.optBoolean("cancelled")) sb.append(" [ОТМЕНЁН]")
            sb.append("\n")
        }
        return sb.toString()
    }

    // ---------- учителя ----------
    private fun tFile(n: String) = File(dir("teachers"), n)
    fun teachersWeek(): JSONObject? = try { JSONObject(tFile("week.json").readText()) } catch (e: Exception) { null }
    @Synchronized fun mergeTeachersDay(res: JSONObject) {
        val week = teachersWeek() ?: JSONObject()
        for (name in res.keys()) {
            val byWd = res.optJSONObject(name) ?: continue
            val wb = week.optJSONObject(name) ?: JSONObject()
            for (wd in byWd.keys()) wb.put(wd, byWd.getJSONArray(wd))
            week.put(name, wb)
        }
        tFile("week.json").writeText(week.toString())
    }
    private fun mins(s: String): Int {
        val p = s.split(":"); if (p.size != 2) return -1
        val h = p[0].toIntOrNull() ?: return -1; val m = p[1].toIntOrNull() ?: return -1
        return h * 60 + m
    }
    private fun hm(m: Int): String = String.format("%02d:%02d", m / 60, m % 60)

    fun teacherContext(): String {
        val wk = teachersWeek()
        if (wk == null || wk.length() == 0)
            return "Данных по учителям нет. Нажми 👥 и дождись сбора (текущий день). Запускай 👥 каждый учебный день — накопится неделя."
        val busy = HashMap<String, HashMap<Int, MutableList<IntArray>>>()
        val subj = HashMap<String, LinkedHashSet<String>>()
        val envS = IntArray(7) { Int.MAX_VALUE }
        val envE = IntArray(7) { -1 }
        for (name in wk.keys()) {
            val byWd = wk.optJSONObject(name) ?: continue
            val m = HashMap<Int, MutableList<IntArray>>()
            for (wdStr in byWd.keys()) {
                val wd = wdStr.toIntOrNull() ?: continue
                val arr = byWd.optJSONArray(wdStr) ?: continue
                val lst = ArrayList<IntArray>()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val a = mins(o.optString("start")); val b = mins(o.optString("end"))
                    if (a < 0 || b <= a) continue
                    lst.add(intArrayOf(a, b))
                    if (a < envS[wd]) envS[wd] = a
                    if (b > envE[wd]) envE[wd] = b
                    val sj = o.optString("subject"); if (sj.isNotEmpty())
                        subj.getOrPut(name) { LinkedHashSet() }.add(sj)
                }
                if (lst.isNotEmpty()) m[wd] = lst
            }
            if (m.isNotEmpty()) busy[name] = m
        }
        val sb = StringBuilder()
        sb.append("Доступность учителей (свободные окна внутри учебного дня). Формат: ФИО [уроки/классы]: пн своб HH:MM-HH:MM · вт своб ...\n")
        for (name in busy.keys.sorted()) {
            val m = busy[name]!!
            val parts = ArrayList<String>()
            for (wd in 0..5) {
                val lst = m[wd] ?: continue
                if (envE[wd] <= envS[wd]) continue
                val sorted = lst.sortedBy { it[0] }
                val merged = ArrayList<IntArray>()
                for (iv in sorted) {
                    if (merged.isNotEmpty() && iv[0] <= merged.last()[1]) merged.last()[1] = maxOf(merged.last()[1], iv[1])
                    else merged.add(intArrayOf(iv[0], iv[1]))
                }
                val free = ArrayList<String>()
                var cur = envS[wd]
                for (iv in merged) {
                    if (iv[0] - cur >= 5) free.add(hm(cur) + "-" + hm(iv[0]))
                    cur = maxOf(cur, iv[1])
                }
                if (envE[wd] - cur >= 5) free.add(hm(cur) + "-" + hm(envE[wd]))
                parts.add(WDS[wd] + " своб " + (if (free.isEmpty()) "занят весь день" else free.joinToString(", ")))
            }
            if (parts.isEmpty()) continue
            val sj = subj[name]
            val head = name + (if (sj != null && sj.isNotEmpty()) " [" + sj.joinToString(", ") + "]" else "")
            sb.append(head).append(": ").append(parts.joinToString(" · ")).append("\n")
        }
        val res = sb.toString()
        return if (res.length > 26000) res.substring(0, 26000) + "\n…(обрезано)" else res
    }

    // ---------- MAX ----------
    private fun maxFile() = File(app.filesDir, "max.json")
    fun loadMax(): JSONArray = try { JSONArray(maxFile().readText()) } catch (e: Exception) { JSONArray() }
    var chatHelper: Boolean
        get() = prefs.getBoolean("chathelper", false)
        set(v) { prefs.edit().putBoolean("chathelper", v).apply() }
    var lastMaxDay: String
        get() = prefs.getString("lastmaxday", "") ?: ""
        set(v) { prefs.edit().putString("lastmaxday", v).apply() }
    var answered: String
        get() = prefs.getString("answered", "") ?: ""
        set(v) { prefs.edit().putString("answered", v).apply() }
    @Synchronized fun replaceMax(arr: JSONArray) { maxFile().writeText(arr.toString()) }
    @Synchronized fun appendMax(arr: JSONArray) {
        val cur = loadMax()
        for (i in 0 until arr.length()) cur.put(arr.getJSONObject(i))
        while (cur.length() > 300) cur.remove(0)
        maxFile().writeText(cur.toString())
    }
    fun maxContext(): String {
        val a = loadMax()
        if (a.length() == 0) return "Сообщений из чата MAX нет. Открой 💬 MAX, войди в аккаунт, найди чат класса и нажми «Читать»."
        val sb = StringBuilder("Сообщения из школьного чата MAX (последние):\n")
        val from = maxOf(0, a.length() - 150)
        for (i in from until a.length()) {
            val o = a.getJSONObject(i)
            sb.append(o.optString("day")).append(" ").append(o.optString("sender")).append(": ")
              .append(o.optString("text")).append("\n")
        }
        val res = sb.toString()
        return if (res.length > 24000) res.substring(res.length - 24000) else res
    }

    // ---------- HTML ----------
    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    private fun fd(d: String): String {
        if (d.isEmpty()) return "без даты"
        val p = d.split("-"); return if (p.size == 3) p[2] + "." + p[1] else d
    }
    private fun ul(a: JSONArray?): String {
        if (a == null || a.length() == 0) return ""
        val sb = StringBuilder("<ul>")
        for (i in 0 until a.length()) sb.append("<li>").append(esc(a.optString(i))).append("</li>")
        return sb.append("</ul>").toString()
    }
    private fun head(): String = """<!doctype html><html><head><meta charset='utf-8'>
<meta name='viewport' content='width=device-width,initial-scale=1'>
<style>
*{box-sizing:border-box}
body{margin:0;background:linear-gradient(180deg,#0b0e14,#0d1117);color:#e6edf3;font:15px/1.55 -apple-system,'Segoe UI',Roboto,sans-serif;padding:14px}
.card{background:#151a23;border:1px solid #232a36;border-radius:18px;padding:16px;margin-bottom:14px;box-shadow:0 2px 10px rgba(0,0,0,.25)}
.card h2{font-size:16px;margin:0 0 10px}
.hw{border-left:4px solid #3fb950}.ev{border-left:4px solid #a371f7}
.subj{font-weight:600;color:#58a6ff;margin:10px 0 4px}
ul{margin:6px 0;padding-left:20px}li{margin:4px 0}
.muted{color:#8b949e;font-size:13px}
.badge{display:inline-block;background:#21262d;border-radius:10px;padding:2px 9px;font-size:12px;color:#8b949e;margin-left:6px}
.date{display:inline-block;background:rgba(163,113,247,.15);color:#a371f7;border-radius:10px;padding:2px 9px;font-size:12px;margin-right:8px}
.tag{display:inline-block;background:#21262d;border-radius:14px;padding:3px 11px;margin:3px 4px 0 0;font-size:12px}
details{margin-top:10px}summary{color:#58a6ff;font-size:13px}
pre{white-space:pre-wrap;font-size:12px;background:#0b0e14;padding:12px;border-radius:12px;max-height:300px;overflow:auto}
.empty{color:#8b949e;font-size:13px;padding:8px 0}
.day{font-size:17px;font-weight:700;color:#58a6ff;margin:16px 0 8px}
.msg{max-width:88%;border-radius:16px;padding:10px 13px;margin:8px 0;font-size:14px;white-space:pre-wrap}
.msg.user{background:linear-gradient(135deg,#1f6feb,#388bfd);color:#fff;margin-left:auto}
.msg.ai{background:#1a2130;color:#e6edf3}
.tool{color:#8b949e;font-size:12px;margin:4px 0;padding:4px 8px;border-left:2px solid #2d333b;white-space:pre-wrap}
</style></head><body>"""

    private fun lessonBlock(day: String, k: String, o: JSONObject): String {
        val sb = StringBuilder()
        sb.append("<div class='card'><b>").append(k).append(". ").append(esc(o.optString("subject")))
          .append("</b> <span class='badge'>").append(o.optString("start")).append("–").append(o.optString("end")).append("</span>")
        if (o.optString("summary").isNotEmpty()) sb.append("<div class='muted'>").append(esc(o.optString("summary"))).append("</div>")
        val hw = o.optJSONArray("homework"); if (hw != null && hw.length() > 0) sb.append("<div class='subj'>📚 ДЗ</div>").append(ul(hw))
        val im = o.optJSONArray("important"); if (im != null && im.length() > 0) sb.append("<div class='subj'>⚠️ Важное</div>").append(ul(im))
        val ev = o.optJSONArray("events")
        if (ev != null && ev.length() > 0) {
            sb.append("<div class='subj'>📅 События</div>")
            for (j in 0 until ev.length()) { val e = ev.optJSONObject(j) ?: continue
                sb.append("<div><span class='date'>").append(fd(e.optString("date"))).append("</span>").append(esc(e.optString("text"))).append("</div>") }
        }
        val tp = o.optJSONArray("topics")
        if (tp != null && tp.length() > 0) { sb.append("<div>"); for (j in 0 until tp.length()) sb.append("<span class='tag'>").append(esc(tp.optString(j))).append("</span>"); sb.append("</div>") }
        val tr = try { txt(day, k.toInt()).readText().take(200000) } catch (e: Exception) { "" }
        if (tr.isNotEmpty()) sb.append("<details><summary>расшифровка</summary><pre>").append(esc(tr)).append("</pre></details>")
        return sb.append("</div>").toString()
    }

    fun htmlToday(): String {
        val sb = StringBuilder(head())
        sb.append("<div class='card hw'><h2>📚 ДЗ на сегодня</h2>")
        val hw = hwToday()
        if (hw.length() == 0) sb.append("<div class='empty'>нет расписания на сегодня — нажми 🗓</div>")
        for (i in 0 until hw.length()) {
            val it = hw.getJSONObject(i)
            sb.append("<div class='subj'>").append(esc(it.optString("subject"))).append("</div>")
            val items = it.optJSONArray("items")
            if (items != null && items.length() > 0) {
                sb.append(ul(items))
                val a = it.optString("assigned"); if (a.isNotEmpty()) sb.append("<div class='muted'>задано ").append(fd(a)).append("</div>")
            } else sb.append("<div class='empty'>пока не задавали</div>")
        }
        sb.append("</div>")
        val s = sum(today())
        sb.append("<div class='card'><h2>📝 Сводка дня</h2>")
        val dg = s?.optString("digest") ?: ""
        if (dg.isNotEmpty()) sb.append("<div>").append(esc(dg).replace("\n", "<br>")).append("</div>")
        else sb.append("<div class='empty'>сводка появится после уроков</div>")
        val ls = s?.optJSONObject("lessons")
        if (ls != null) for (k in ls.keys().asSequence().sortedBy { it.toIntOrNull() ?: 0 })
            sb.append(lessonBlock(today(), k, ls.getJSONObject(k)))
        sb.append("</div>")
        sb.append("<div class='card ev'><h2>📅 События</h2>")
        val ev = eventsUpcoming()
        if (ev.length() == 0) sb.append("<div class='empty'>пока нет событий</div>")
        for (i in 0 until ev.length()) { val e = ev.getJSONObject(i)
            sb.append("<div style='margin:6px 0'><span class='date'>").append(fd(e.optString("date"))).append("</span>")
              .append(esc(e.optString("text"))).append("<div class='muted'>").append(esc(e.optString("subject"))).append("</div></div>") }
        sb.append("</div></body></html>")
        return sb.toString()
    }

    fun htmlDays(): String {
        val sb = StringBuilder(head())
        val ds = days()
        if (ds.isEmpty()) sb.append("<div class='empty'>пока нет сводок</div>")
        for (day in ds) {
            val s = sum(day) ?: continue
            sb.append("<div class='day'>").append(day).append("</div>")
            val dg = s.optString("digest")
            if (dg.isNotEmpty()) sb.append("<div class='card'>").append(esc(dg).replace("\n", "<br>")).append("</div>")
            val ls = s.optJSONObject("lessons") ?: continue
            for (k in ls.keys().asSequence().sortedBy { it.toIntOrNull() ?: 0 })
                sb.append(lessonBlock(day, k, ls.getJSONObject(k)))
        }
        sb.append("</body></html>")
        return sb.toString()
    }

    fun htmlChat(busyNow: Boolean = false): String {
        val sb = StringBuilder(head())
        val ch = loadChat()
        if (ch.length() == 0) sb.append("<div class='empty'>Спрашивай про уроки, ДЗ, записи и чат MAX. Ассистент сам вызывает инструменты (🔧 в ленте) и просит подтверждение перед действиями. Кнопка 📎 — прикрепить PDF, Word, PPTX или фото (OCR). 🧹 очищает историю.</div>")
        for (i in 0 until ch.length()) {
            val m = ch.getJSONObject(i)
            val role = m.optString("role")
            if (role == "tool") { sb.append("<div class='tool'>").append(esc(m.optString("content"))).append("</div>"); continue }
            sb.append("<div class='msg ").append(if (role == "user") "user" else "ai").append("'>")
              .append(esc(m.optString("content"))).append("</div>")
        }
        if (busyNow) sb.append("<div class='msg ai'>думаю…</div>")
        sb.append("</body></html>")
        return sb.toString()
    }
}
