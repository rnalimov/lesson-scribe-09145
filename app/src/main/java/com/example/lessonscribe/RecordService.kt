package com.example.lessonscribe

import android.app.*
import android.content.Context
import android.content.Intent
import android.os.*
import android.webkit.WebView
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

class RecordService : Service() {
    companion object {
        const val CH = "lessonscribe"
        const val UPD = "com.example.lessonscribe.UPDATE"
        @Volatile var running = false
        @Volatile var status = "служба не запущена"
        fun start(c: Context, action: String, idx: Int = -1) {
            val i = Intent(c, RecordService::class.java).setAction(action).putExtra("idx", idx)
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i) else c.startService(i)
        }
        val WD = arrayOf("понедельник","вторник","среда","четверг","пятница","суббота","воскресенье")
        const val LESSON_PROMPT = """Ты — ассистент школьника. Предмет урока: __SUBJ__. Дата урока: __DAY__ (__WD__).
Ниже автоматическая расшифровка урока (Whisper, возможны ошибки и обрывки фраз, посторонние разговоры игнорируй).
Извлеки ТОЛЬКО то, что реально прозвучало, не выдумывай:
homework — домашнее задание (ищи "задаю","дома","упражнение","параграф","к следующему уроку","выучить","решить"), конкретные номера/страницы;
important — важное от учителя (контрольные, даты, зачёты, требования, изменения расписания);
topics — темы урока (3-6 коротких пунктов);
summary — 2-3 предложения о чём урок;
events — события НЕ про ДЗ: олимпиады, конкурсы, внеурочные занятия, экскурсии, родительские собрания, мероприятия. Каждый объект: {"date":"YYYY-MM-DD или пусто","text":"что за событие"}. Переводи относительные даты ("в пятницу","12 декабря") в ISO, отсчитывая от даты урока. Если год не ясен — бери текущий. ДЗ сюда НЕ включай.
Если чего-то не было — пустой список. Если сомневаешься в формулировке или номере — НЕ включай в список: лучше меньше, чем выдуманное. Ответь строго JSON: {"homework":[],"important":[],"topics":[],"summary":"","events":[]}

РАСШИФРОВКА:
"""
        const val DIGEST_PROMPT = "Вот JSON со сводками уроков за день. Сделай краткую сводку дня на русском: сначала '📚 Домашние задания:' списком по предметам, потом '⚠️ Важное:', потом '🧠 Темы дня:'. Ничего не выдумывай, если пусто — 'не зафиксировано'.\n\n"
    }

    private val h = Handler(Looper.getMainLooper())
    private var recorder: Recorder? = null
    private var recThread: Thread? = null
    private var curIdx = -1
    private var wake: PowerManager.WakeLock? = null
    private var fetcher: Fetcher? = null
    private val pendingForce = ArrayList<JSONObject>()
    @Volatile private var alive = true

    override fun onBind(i: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        Store.init(this); DfNet.init(this); RnNoise.init(this); running = true
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CH, "Запись уроков", NotificationManager.IMPORTANCE_LOW))
        Thread { workLoop() }.apply { isDaemon = true }.start()
    }

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        startForeground(1, notif(status))
        when (i?.action) {
            "BOOT", "REFRESH" -> { scheduleRefresh(); refreshPlan() }
            "PLAN" -> { scheduleRefresh(); scheduleLessons() }
            "START" -> startLesson(i.getIntExtra("idx", -1))
            "END" -> stopLesson()
            "FORCE_START" -> startForce(i.getIntExtra("idx", 40))
            "FORCE_STOP" -> stopForce()
            "STOP" -> { shutdown(); stopSelf() }
        }
        return START_STICKY
    }

    override fun onDestroy() { alive = false; recorder?.stop = true; running = false; super.onDestroy() }

    private fun notif(text: String): Notification {
        val pi = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CH).setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Сводки уроков").setContentText(text).setOngoing(true).setContentIntent(pi).build()
    }

    private fun say(s: String) {
        status = s
        getSystemService(NotificationManager::class.java).notify(1, notif(s))
        sendBroadcast(Intent(UPD).setPackage(packageName))
    }

    private fun todayAt(hh: Int, mm: Int, off: Int = 0): Long {
        val c = Calendar.getInstance()
        c.add(Calendar.DAY_OF_YEAR, off)
        c.set(Calendar.HOUR_OF_DAY, hh); c.set(Calendar.MINUTE, mm)
        c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0)
        return c.timeInMillis
    }
    private fun parseToday(hm: String): Long {
        val p = hm.split(":"); if (p.size != 2) return 0
        return todayAt(p[0].toIntOrNull() ?: 0, p[1].toIntOrNull() ?: 0)
    }
    private fun alarm(action: String, idx: Int, at: Long, req: Int) {
        if (at <= 0) return
        val am = getSystemService(AlarmManager::class.java)
        val pi = PendingIntent.getBroadcast(this, req,
            Intent(this, AlarmReceiver::class.java).setAction(action).putExtra("idx", idx),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        try { am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi) }
        catch (e: Exception) { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi) }
    }
    private fun scheduleRefresh() {
        val now = System.currentTimeMillis()
        for (hh in listOf(6 to 30, 12 to 0)) {
            var at = todayAt(hh.first, hh.second)
            if (at <= now) at = todayAt(hh.first, hh.second, 1)
            alarm("REFRESH", -1, at, 900 + hh.first)
        }
    }

    private fun refreshPlan() {
        if (Calendar.getInstance().get(Calendar.DAY_OF_WEEK) == Calendar.SUNDAY) { say("выходной"); return }
        val day = Store.today()
        val cached = Store.plan(day)
        if (cached != null) scheduleLessons()
        say("обновляю расписание…")
        h.post {
            try {
                fetcher = Fetcher(WebView(this)) { lessons, info ->
                    if (lessons != null && lessons.length() > 0) {
                        Store.savePlan(day, lessons)
                        scheduleLessons()
                    } else say(if (cached != null) "сайт не ответил — кэш ($info)" else "нет расписания: $info")
                    fetcher?.destroy(); fetcher = null
                }
                fetcher?.start()
            } catch (e: Exception) { say("WebView: ${e.message?.take(60)}") }
        }
    }

    private fun lessonsToday(): JSONArray = Store.plan(Store.today()) ?: JSONArray()
    private fun lastEnd(ls: JSONArray): Long {
        var m = 0L
        for (i in 0 until ls.length()) { val o = ls.getJSONObject(i)
            if (!o.optBoolean("cancelled")) m = maxOf(m, parseToday(o.optString("end"))) }
        return m
    }

    private fun scheduleLessons() {
        val ls = lessonsToday(); val now = System.currentTimeMillis()
        var next = ""
        for (i in 0 until ls.length()) {
            val o = ls.getJSONObject(i)
            if (o.optBoolean("cancelled")) continue
            val n = o.optInt("n", i + 1)
            val st = parseToday(o.optString("start")); val en = parseToday(o.optString("end"))
            if (en <= now) continue
            alarm("START", n, st, n * 2); alarm("END", n, en, n * 2 + 1)
            if (now in st..en && recorder == null) startLesson(n)
            else if (next.isEmpty()) next = o.optString("start")
        }
        if (recorder == null)
            say(if (now > lastEnd(ls) && ls.length() > 0) "уроки на сегодня закончены"
                else if (next.isNotEmpty()) "ожидание урока в $next" else "на сегодня уроков нет")
    }

    private fun startLesson(n: Int) {
        if (n < 0) return
        stopLesson()
        val ls = lessonsToday(); var o: JSONObject? = null
        for (i in 0 until ls.length()) { val x = ls.getJSONObject(i); if (x.optInt("n", i + 1) == n) { o = x; break } }
        if (o == null || o.optBoolean("cancelled")) return
        curIdx = n
        val subj = o.optString("subject")
        val r = Recorder(Store.today(), n); recorder = r
        val en = parseToday(o.optString("end"))
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "lessonscribe:rec")
        wake?.acquire((en - System.currentTimeMillis() + 120_000).coerceAtLeast(60_000))
        recThread = Thread { r.run() }.apply { isDaemon = true; start() }
        say("запись: $subj (${o.optString("start")}–${o.optString("end")})")
        h.postDelayed({ if (curIdx == n) stopLesson() }, (en - System.currentTimeMillis() + 5000).coerceAtLeast(1000))
    }

    private fun stopLesson() {
        recorder?.stop = true; recorder = null
        try { wake?.release() } catch (e: Exception) {}
        wake = null
        if (curIdx >= 0) say("обработка записи…")
    }

    private fun startForce(mins: Int) {
        stopLesson()
        val day = Store.today()
        var n = 90
        val existing = Store.sum(day)?.optJSONObject("lessons") ?: JSONObject()
        while (existing.has(n.toString())) n++
        curIdx = n
        val subj = "Вне расписания (force)"
        val r = Recorder(day, n); recorder = r
        val startM = System.currentTimeMillis()
        val endM = startM + mins * 60_000L
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "lessonscribe:force")
        wake?.acquire((endM - startM) + 120_000)
        recThread = Thread { r.run() }.apply { isDaemon = true; start() }
        pendingForce.add(JSONObject().put("idx", n).put("subject", subj)
            .put("start", fmtHM(startM)).put("end", fmtHM(endM)).put("endMillis", endM))
        say("force-запись $mins мин (урок #$n)")
        h.postDelayed({ if (curIdx == n) stopLesson() }, mins * 60_000L)
    }

    private fun stopForce() {
        if (recorder != null) stopLesson() else say("force-запись не идёт")
    }

    private fun fmtHM(ms: Long): String {
        val c = java.util.Calendar.getInstance(); c.timeInMillis = ms
        return String.format("%02d:%02d", c.get(java.util.Calendar.HOUR_OF_DAY), c.get(java.util.Calendar.MINUTE))
    }

    private fun shutdown() {
        stopLesson(); alive = false; fetcher?.destroy()
        running = false; status = "остановлено"
    }

    private fun workLoop() {
        while (alive) {
            try {
                val files = Store.queue().listFiles()?.filter { it.name.endsWith(".wav") }?.sortedBy { it.name } ?: emptyList()
                if (files.isEmpty()) { checkSummaries(); Thread.sleep(3000); continue }
                if (Store.key.isEmpty()) { say("нет API-ключа — открой приложение 🔑"); Thread.sleep(30_000); continue }
                val f = files[0]
                say("расшифровка (${files.size} в очереди)…")
                val id = f.nameWithoutExtension
                Store.updateFrag(id, "status", "шумоподавление")
                val ef = DfNet.enhance(f) ?: RnNoise.enhance(f)
                val keep = ef ?: f
                val pct = if (ef != null) AudioUtil.noisePct(f, keep) else 0
                val fragFile = File(Store.dir("frag"), id + ".wav")
                keep.copyTo(fragFile, overwrite = true)
                Store.updateFrag(id, "pct", pct, "file", fragFile.name, "status", "расшифровка")
                say("расшифровка фрагмента…")
                val prepared = AudioUtil.to16k(keep)
                val text = Groq.stt(prepared)
                if (prepared != keep) { try { prepared.delete() } catch (_: Exception) {} }
                if (ef != null) { try { ef.delete() } catch (_: Exception) {} }
                val p = id.split("_")
                if (text.isNotBlank()) Store.txt(p[0], p[1].toInt()).appendText(text.trim() + "\n")
                Store.updateFrag(id, "text", text.trim(), "status", "готово")
                f.delete()
                checkSummaries()
            } catch (e: Exception) { say("ошибка: ${e.message?.take(80)}"); Thread.sleep(30_000) }
        }
    }

    private fun checkSummaries() {
        val day = Store.today(); val ls = Store.plan(day) ?: return
        val now = System.currentTimeMillis()
        val queued = Store.queue().listFiles()?.map { it.name } ?: emptyList()
        for (i in 0 until ls.length()) {
            val o = ls.getJSONObject(i); val n = o.optInt("n", i + 1)
            if (o.optBoolean("cancelled")) continue
            if ((Store.sum(day)?.optJSONObject("lessons") ?: JSONObject()).has(n.toString())) continue
            val busy = queued.any { it.startsWith("${day}_${n}_") } || (curIdx == n && recThread?.isAlive == true)
            if (now < parseToday(o.optString("end")) || busy) continue
            val text = try { Store.txt(day, n).readText() } catch (e: Exception) { "" }
            val obj = if (text.length < 80) JSONObject().put("summary", "Речь не распознана (тишина).")
                      else summarize(text, o.optString("subject"), day)
            obj.put("subject", o.optString("subject")).put("start", o.optString("start"))
               .put("end", o.optString("end")).put("assignedDay", day)
            Store.saveLesson(day, n, obj)
            say("сводка готова: ${o.optString("subject")}")
        }
        val fit = pendingForce.iterator()
        while (fit.hasNext()) {
            val pf = fit.next()
            val fn = pf.optInt("idx")
            val fbusy = queued.any { it.startsWith("${day}_${fn}_") } || (curIdx == fn && recThread?.isAlive == true)
            if (now < pf.optLong("endMillis") || fbusy) continue
            val ftext = try { Store.txt(day, fn).readText() } catch (e: Exception) { "" }
            val fobj = if (ftext.length < 80) JSONObject().put("summary", "Речь не распознана (тишина).")
                       else summarize(ftext, pf.optString("subject"), day)
            fobj.put("subject", pf.optString("subject")).put("start", pf.optString("start"))
                .put("end", pf.optString("end")).put("assignedDay", day)
            Store.saveLesson(day, fn, fobj)
            fit.remove()
            say("force-сводка готова (#$fn)")
        }
        val after = Store.sum(day)?.optJSONObject("lessons") ?: JSONObject()
        val pending = (0 until ls.length()).any { i ->
            val o = ls.getJSONObject(i); !o.optBoolean("cancelled") && !after.has(o.optInt("n", i + 1).toString()) }
        if (!pending && ls.length() > 0 && now > lastEnd(ls) && (Store.sum(day)?.optString("digest") ?: "").isEmpty()) {
            val compact = JSONArray()
            for (k in after.keys()) { val x = after.getJSONObject(k)
                compact.put(JSONObject().put("урок", k).put("предмет", x.optString("subject"))
                    .put("дз", x.optJSONArray("homework") ?: JSONArray())
                    .put("важное", x.optJSONArray("important") ?: JSONArray())
                    .put("темы", x.optJSONArray("topics") ?: JSONArray())) }
            try { Store.saveDigest(day, Groq.chat(DIGEST_PROMPT + compact.toString(), false)); say("сводка дня готова ✅") }
            catch (e: Exception) { Store.saveDigest(day, "Сводка дня не получена (ошибка API). Смотри уроки ниже.") }
        }
    }

    private fun summarize(text: String, subject: String, day: String): JSONObject {
        val hw = LinkedHashSet<String>(); val im = LinkedHashSet<String>(); val tp = LinkedHashSet<String>()
        val ev = ArrayList<JSONObject>(); val sm = StringBuilder()
        val wd = try { WD[java.time.LocalDate.parse(day).dayOfWeek.value - 1] } catch (e: Exception) { "" }
        var i = 0
        while (i < text.length) {
            val chunk = text.substring(i, minOf(i + 14000, text.length)); i += 14000
            try {
                val r = Groq.chat(LESSON_PROMPT.replace("__SUBJ__", subject).replace("__DAY__", day).replace("__WD__", wd) + chunk, true)
                val c = r.substring(r.indexOf('{'), r.lastIndexOf('}') + 1)
                val o = JSONObject(c)
                for (j in 0 until (o.optJSONArray("homework")?.length() ?: 0)) hw.add(o.getJSONArray("homework").optString(j))
                for (j in 0 until (o.optJSONArray("important")?.length() ?: 0)) im.add(o.getJSONArray("important").optString(j))
                for (j in 0 until (o.optJSONArray("topics")?.length() ?: 0)) tp.add(o.getJSONArray("topics").optString(j))
                val ea = o.optJSONArray("events")
                for (j in 0 until (ea?.length() ?: 0)) { val e = ea!!.optJSONObject(j)
                    if (e != null && e.optString("text").isNotEmpty()) ev.add(e) }
                val s = o.optString("summary"); if (s.isNotEmpty()) { if (sm.isNotEmpty()) sm.append(" "); sm.append(s) }
            } catch (e: Exception) {}
        }
        return JSONObject().put("homework", JSONArray(hw.toList())).put("important", JSONArray(im.toList()))
            .put("topics", JSONArray(tp.toList())).put("events", JSONArray(ev)).put("summary", sm.toString())
    }
}
