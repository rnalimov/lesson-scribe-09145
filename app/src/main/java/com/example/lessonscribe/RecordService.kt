package com.example.lessonscribe

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.Executors

class RecordService : Service() {
    companion object {
        const val UPD = "com.example.lessonscribe.UPD"
        var status = "готов"
        fun start(c: Context, action: String, idx: Int = 0, fragId: String = "") {
            try {
                c.startForegroundService(
                    Intent(c, RecordService::class.java)
                        .putExtra("act", action)
                        .putExtra("idx", idx)
                        .putExtra("fragId", fragId)
                )
            } catch (e: Exception) {}
        }
    }
    private val h = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r).apply { isDaemon = true; name = "lessonscribe-worker" } }
    private var recorder: Recorder? = null
    private var recThread: Thread? = null
    private var wake: PowerManager.WakeLock? = null
    private var curIdx = -1
    @Volatile private var alive = true
    @Volatile private var processing = false

    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Store.init(this)
        try { DfNet.init(this) } catch (e: Exception) {}
        try { RnNoise.init(this) } catch (e: Exception) {}
        try {
            val nm = getSystemService(NotificationManager::class.java)
            val ch = NotificationChannel("rec", "Запись", NotificationManager.IMPORTANCE_LOW)
            nm.createNotificationChannel(ch)
            val n = Notification.Builder(this, "rec").setContentTitle("Сводки уроков").setContentText("работает").setSmallIcon(android.R.drawable.ic_dialog_info).build()
            startForeground(99, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } catch (e: Exception) {}
        h.postDelayed(tick, 2000)
    }

    override fun onStartCommand(i: Intent?, f: Int, s: Int): Int {
        val act = i?.getStringExtra("act") ?: return START_STICKY
        when (act) {
            "BOOT" -> boot()
            "START" -> startLesson(i.getIntExtra("idx", 0))
            "END" -> stopLesson()
            "FORCE_START" -> startForce(i.getIntExtra("idx", 40))
            "TEST_10" -> startTest10()
            "FORCE_STOP" -> stopForce()
            "TRANSCRIBE" -> transcribeOne(i?.getStringExtra("fragId").orEmpty())
            "STOP" -> { shutdown(); stopSelf() }
        }
        return START_STICKY
    }

    private fun say(s: String) {
        status = s
        try { sendBroadcast(Intent(UPD).setPackage(packageName)) } catch (e: Exception) {}
    }

    private fun boot() {
        say("готов. 🗓 — расписание")
        scheduleAlarms()
    }

    private fun scheduleAlarms() {
        val plan = Store.plan(Store.today()) ?: return
        val now = System.currentTimeMillis()
        for (i in 0 until plan.length()) {
            val o = plan.getJSONObject(i)
            val t = parseTime(o.optString("start"))
            if (t > now) {
                val intent = Intent(this, AlarmReceiver::class.java).putExtra("idx", i)
                val pi = android.app.PendingIntent.getBroadcast(this, 1000 + i, intent,
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE)
                val am = getSystemService(android.app.AlarmManager::class.java)
                try { am.setExactAndAllowWhileIdle(android.app.AlarmManager.RTC_WAKEUP, t, pi) } catch (e: Exception) {}
            }
        }
    }

    private fun parseTime(hm: String): Long {
        val p = hm.split(":"); if (p.size != 2) return 0L
        val c = Calendar.getInstance(); c.set(Calendar.HOUR_OF_DAY, p[0].toInt()); c.set(Calendar.MINUTE, p[1].toInt()); c.set(Calendar.SECOND, 0)
        return c.timeInMillis
    }

    private fun startLesson(idx: Int) {
        if (recorder != null) {
            stopLesson()
            h.postDelayed({ startLessonNow(idx) }, 2500)
            return
        }
        startLessonNow(idx)
    }

    private fun startLessonNow(idx: Int) {
        if (recorder != null) return
        curIdx = idx
        val day = Store.today()
        val r = Recorder(day, idx, "lesson"); recorder = r
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "lessonscribe:rec")
        wake?.acquire(60 * 60 * 1000)
        recThread = Thread { r.run() }.apply { isDaemon = true; start() }
        say("запись урока #${idx + 1}")

        // Будильника на END нет — сами останавливаем урок по времени конца из плана.
        try {
            val plan = Store.plan(day)
            if (plan != null && idx >= 0 && idx < plan.length()) {
                val endT = parseTime(plan.getJSONObject(idx).optString("end"))
                val delay = endT - System.currentTimeMillis()
                if (delay > 5000 && delay < 8 * 60 * 60 * 1000) {
                    h.postDelayed({
                        if (curIdx == idx && recorder != null) stopLesson()
                    }, delay + 8000)
                }
            }
        } catch (e: Exception) {}
    }

    private fun startForce(mins: Int) {
        stopLesson()
        val day = Store.today()
        val n = Store.allocIdx(day, 90)
        curIdx = n
        val r = Recorder(day, n, "force"); recorder = r
        val startM = System.currentTimeMillis()
        val endM = startM + mins * 60_000L
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "lessonscribe:force")
        wake?.acquire((endM - startM) + 120_000)
        recThread = Thread { r.run() }.apply { isDaemon = true; start() }
        Store.addPending(JSONObject().put("day", day).put("idx", n).put("kind", "force")
            .put("subject", "Вне расписания").put("start", fmtHM(startM)).put("end", fmtHM(endM)).put("endMillis", endM))
        say("force-запись $mins мин (урок #$n)")
        h.postDelayed({ if (curIdx == n) stopLesson() }, mins * 60_000L)
    }

    private fun startTest10() {
        stopLesson()
        val day = Store.today()
        val n = Store.allocIdx(day, 990)
        curIdx = n
        val r = Recorder(day, n, "test"); recorder = r
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "lessonscribe:test")
        wake?.acquire(30_000)
        recThread = Thread { r.run() }.apply { isDaemon = true; start() }
        say("ТЕСТ: запись 10с…")
        h.postDelayed({ if (curIdx == n) { stopLesson(); say("ТЕСТ: запись готова, обрабатываю…") } }, 10_000L)
    }

    private fun stopForce() {
        if (recorder != null) stopLesson() else say("force-запись не идёт")
    }

    private fun stopLesson() {
        recorder?.stop = true; recorder = null
        try { wake?.release() } catch (e: Exception) {}
        wake = null
        if (curIdx >= 0) say("обработка записи…")
    }

    private fun fmtHM(ms: Long): String {
        val c = Calendar.getInstance(); c.timeInMillis = ms
        return String.format("%02d:%02d", c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE))
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!alive) return
            // Только лёгкие проверки в главном потоке
            try { checkSummaries() } catch (e: Exception) {}
            try { updateLiveStatus() } catch (e: Exception) {}
            // Тяжёлая работа в рабочем потоке
            if (!processing) {
                processing = true
                worker.execute {
                    try { checkQueue() } catch (e: Exception) { say("ошибка: ${e.message ?: "queue"}") }
                    processing = false
                }
            }
            h.postDelayed(this, 3000)
        }
    }

    private fun updateLiveStatus() {
        if (recorder != null && curIdx >= 0) {
            val day = Store.today()
            val queued = Store.queue().listFiles()?.filter { it.name.startsWith("${day}_${curIdx}_") } ?: emptyList()
            val total = queued.size
            if (total > 0) {
                val s0 = status
                if (!s0.startsWith("запись ") && !s0.startsWith("force-") && !s0.startsWith("ТЕСТ"))
                    say("запись: $total сегм.")
            }
        }
    }

    private fun fragStatus(id: String): String {
        val a = Store.frags()
        for (i in 0 until a.length()) {
            val o = a.optJSONObject(i) ?: continue
            if (o.optString("id") == id) return o.optString("status")
        }
        return ""
    }

    private fun checkQueue() {
        val queued = Store.queue().listFiles()
            ?.filter { it.name.endsWith(".wav") }
            ?.sortedBy { it.name }
            ?: emptyList()

        if (queued.isEmpty()) return

        val f = queued.firstOrNull { file ->
            val id = file.nameWithoutExtension
            val parts = id.split("_")
            parts.size >= 3 &&
                fragStatus(id) != "ожидает сети"
        } ?: return

        val id = f.nameWithoutExtension
        val parts = id.split("_")

        if (parts.size < 3) {
            try { f.delete() } catch (e: Exception) {}
            return
        }

        if (!Online.isAvailable()) {
            try { Store.updateFrag(id, "status", "ожидает сети", "pct", 0) } catch (e: Exception) {}
            if (!status.startsWith("нет сети")) say("нет сети: записи ждут ручной расшифровки")
            return
        }

        processQueueFile(f)
    }

    private fun processQueueFile(f: File) {
        val id = f.nameWithoutExtension
        val parts = id.split("_")
        if (parts.size < 3) {
            try { f.delete() } catch (e: Exception) {}
            return
        }
        processAudioFile(f, id, parts, true)
    }

    private fun transcribeOne(id: String) {
        if (id.isEmpty()) return

        val frags = Store.frags()
        var found: JSONObject? = null

        for (i in 0 until frags.length()) {
            val x = frags.optJSONObject(i) ?: continue
            if (x.optString("id") == id) {
                found = x
                break
            }
        }

        val o = found
        if (o == null) {
            say("фрагмент не найден")
            return
        }

        if (o.optString("status") == "готово") {
            say("уже расшифровано")
            return
        }

        val q = File(Store.queue(), id + ".wav")
        if (q.isFile && q.length() > 44) {
            if (!Online.isAvailable()) {
                try { Store.updateFrag(id, "status", "ожидает сети", "pct", 0) } catch (e: Exception) {}
                say("нет сети: запись не отправлена")
                return
            }
            processQueueFile(q)
            return
        }

        val audio = Store.fragFile(o)
        if (!audio.isFile || audio.length() <= 44) {
            try { Store.updateFrag(id, "status", "ошибка", "text", "Нет аудиофайла для расшифровки") } catch (e: Exception) {}
            say("нет аудио: $id")
            return
        }

        if (!Online.isAvailable()) {
            try { Store.updateFrag(id, "status", "ожидает сети", "pct", 0) } catch (e: Exception) {}
            say("нет сети: запись не отправлена")
            return
        }

        val parts = id.split("_")
        processAudioFile(audio, id, parts, false)
    }

    private fun processAudioFile(src: File, id: String, parts: List<String>, deleteSrc: Boolean) {
        say("шумодав: ${src.name}")

        val ef: File? = try {
            val d = DfNet.enhance(src)
            if (d != null) d else try { RnNoise.enhance(src) } catch (e: Exception) { null }
        } catch (e: Exception) { null }

        val keep = ef ?: src
        val fragFile = File(Store.dir("frag"), id + ".wav")

        var copied = false
        try {
            if (keep != fragFile) keep.copyTo(fragFile, overwrite = true)
            copied = fragFile.isFile && fragFile.length() > 44
        } catch (e: Exception) {}

        val pct = if (ef != null) try { AudioUtil.noisePct(src, ef) } catch (e: Exception) { 0 } else 0
        val day = parts.getOrElse(0) { Store.today() }
        val idx = parts.getOrNull(1)?.toIntOrNull() ?: 0
        val startMs = parts.getOrNull(2)?.toLongOrNull() ?: 0L
        val durSec = if (copied) ((fragFile.length() - 44) / 96000L).toInt() else 0

        Store.addFrag(JSONObject().put("id", id).put("day", day)
            .put("idx", idx).put("start", startMs).put("dur", durSec)
            .put("status", "расшифровка").put("pct", pct).put("text", "").put("file", fragFile.name)
            .put("kind", Store.lessonKind(day, idx)))

        try { Store.updateFrag(id, "file", fragFile.name, "pct", pct, "status", "расшифровка") } catch (e: Exception) {}
        if (!copied) say("не удалось сохранить аудио: ${fragFile.name}")

        say("расшифровка: ${src.name}")

        var text = ""
        try {
            val prepared = AudioUtil.to16k(fragFile)
            if (prepared.length() > 24L * 1024 * 1024) {
                throw RuntimeException("сегмент ${prepared.length() / 1048576} МиБ > лимита Groq 25 МиБ")
            }

            text = Groq.stt(prepared)

            if (prepared != fragFile) try { prepared.delete() } catch (e: Exception) {}
        } catch (e: Exception) {
            val msg = e.message ?: ""
            val noNet = !Online.isAvailable() ||
                msg.contains("network", true) ||
                msg.contains("timeout", true) ||
                msg.contains("connect", true) ||
                msg.contains("unable to resolve", true)

            val st = if (noNet) "ожидает сети" else "ошибка"
            val tx = if (noNet) "Нет сети. Нажми «расшифровать», когда появится интернет." else "Ошибка распознавания: ${msg.take(200)}"

            try { Store.updateFrag(id, "status", st, "text", tx, "file", fragFile.name) } catch (e: Exception) {}
            try { if (ef != null) ef.delete() } catch (e: Exception) {}
            if (deleteSrc) try { src.delete() } catch (e: Exception) {}

            say(if (noNet) "нет сети: запись оставлена" else "ошибка stt: ${msg.take(80)}")
            return
        }

        try { if (ef != null) ef.delete() } catch (e: Exception) {}

        if (text.isNotBlank()) try { Store.txt(day, idx).appendText(text.trim() + "\n") } catch (e: Exception) {}
        try { Store.updateFrag(id, "text", if (text.isBlank()) "(тишина — речь не распознана)" else text.trim(), "status", "готово", "file", fragFile.name, "pct", pct) } catch (e: Exception) {}

        say("готово: ${src.name} (${text.length} симв)")

        if (deleteSrc) try { src.delete() } catch (e: Exception) {}
    }

    private fun checkSummaries() {
        val day = Store.today()
        val now = System.currentTimeMillis()
        val plan = Store.plan(day) ?: return
        val busy = recorder != null
        val after = Store.sum(day)?.optJSONObject("lessons") ?: JSONObject()
        for (i in 0 until plan.length()) {
            if (after.has(i.toString())) continue
            val o = plan.getJSONObject(i)
            val endT = parseTime(o.optString("end"))
            if (now < endT + 60_000 || (busy && curIdx == i)) continue
            val txt = try { Store.txt(day, i).readText() } catch (e: Exception) { "" }
            if (txt.length < 80) {
                Store.saveLesson(day, i, JSONObject().put("subject", o.optString("subject"))
                    .put("start", o.optString("start")).put("end", o.optString("end"))
                    .put("summary", "Речь не распознана (тишина или очень тихо).")
                    .put("assignedDay", day))
                continue
            }
            // Суммаризация в рабочем потоке
            worker.execute { summarize(day, i, txt, o) }
        }
        // записи вне расписания (переживают перезапуск сервиса)
        val pe = Store.loadPending()
        for (i in 0 until pe.length()) {
            val pf = pe.optJSONObject(i) ?: continue
            val pd = pf.optString("day").ifEmpty { day }
            val fn = pf.optInt("idx")
            val fbusy = queuedForFn(pd, fn) || (curIdx == fn && recThread?.isAlive == true)
            if (now < pf.optLong("endMillis") || fbusy) continue
            val ftext = try { Store.txt(pd, fn).readText() } catch (e: Exception) { "" }
            Store.removePending(pd, fn)
            worker.execute { summarizeForce(pf, ftext) }
        }
    }

    private fun summarize(day: String, i: Int, txt: String, o: JSONObject) {
        val obj = summarizeText(txt, o.optString("subject"), day)
        obj.put("subject", o.optString("subject"))
            .put("start", o.optString("start")).put("end", o.optString("end"))
            .put("assignedDay", day)
        Store.saveLesson(day, i, obj)
    }

    private fun summarizeForce(pf: JSONObject, ftext: String) {
        val pd = pf.optString("day").ifEmpty { Store.today() }
        val fobj = if (ftext.length < 80) JSONObject().put("summary", "Речь не распознана (тишина).")
                   else summarizeText(ftext, pf.optString("subject"), pd)
        fobj.put("subject", pf.optString("subject")).put("start", pf.optString("start"))
            .put("end", pf.optString("end")).put("assignedDay", pd).put("kind", pf.optString("kind").ifEmpty { "force" })
        Store.saveLesson(pd, pf.optInt("idx"), fobj)
        say("сводка вне расписания готова (#${pf.optInt("idx")})")
    }

    private fun queuedForFn(day: String, fn: Int): Boolean {
        val qs = Store.queue().listFiles() ?: return false
        return qs.any { it.name.startsWith("${day}_${fn}_") }
    }

    private fun summarizeText(text: String, subject: String, day: String): JSONObject {
        val prompt = """Ты конспектируешь урок "$subject" (${SimpleDateFormat("dd.MM", Locale.US).format(Date())}).
Извлеки из расшифровки:
- summary: краткое содержание 2-4 предложениями
- homework: массив строк — конкретно что задали (номер, страница, упражнение). Если ничего — пустой массив
- important: массив строк — что учитель подчеркнул (контрольная, принести, обязательно)
- events: массив {date:"YYYY-MM-DD", text:"..."} — предстоящие события (дату выводи в ISO-формате). Если даты нет — пустой массив
- topics: массив строк — ключевые темы урока
Если чего-то не было — пустой массив/пустая строка. Если сомневаешься в формулировке или номере — НЕ включай в список: лучше меньше, чем выдуманное. Ответь строго JSON:
{ "summary":"...", "homework":[...], "important":[...], "events":[...], "topics":[...] }

РАСШИФРОВКА:
$text"""
        return try {
            val r = Groq.chat(prompt, true)
            JSONObject(r)
        } catch (e: Exception) {
            JSONObject().put("summary", "Не удалось сделать сводку: ${e.message?.take(80)}")
                .put("homework", JSONArray()).put("important", JSONArray())
                .put("events", JSONArray()).put("topics", JSONArray())
        }
    }

    private fun shutdown() {
        alive = false
        h.removeCallbacksAndMessages(null)
        worker.shutdown()
        stopLesson()
        try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (e: Exception) {}
    }

    override fun onDestroy() { shutdown(); super.onDestroy() }
}
