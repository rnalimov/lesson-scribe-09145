package com.example.lessonscribe

import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject

/** Инструменты, которые ассистент может вызывать сам. Действия требуют подтверждения пользователя. */
object Tools {
    const val NAV = "com.example.lessonscribe.NAV"

    class T(val name: String, val desc: String, val params: JSONObject, val confirm: Boolean, val run: (JSONObject) -> String)

    private fun o(vararg kv: Pair<String, Any>): JSONObject { val j = JSONObject(); for ((k, v) in kv) j.put(k, v); return j }
    private fun prop(type: String, desc: String): JSONObject = o("type" to type, "description" to desc)
    private fun schema(props: JSONObject, req: List<String> = emptyList()): JSONObject =
        o("type" to "object", "properties" to props, "required" to JSONArray(req))

    val all: LinkedHashMap<String, T> by lazy { build() }
    fun get(n: String): T? = all[n]

    fun defs(): JSONArray {
        val a = JSONArray()
        for (t in all.values) {
            a.put(
                o(
                    "type" to "function",
                    "function" to o(
                        "name" to t.name,
                        "description" to t.desc.take(120),
                        "parameters" to compactSchema(t.params)
                    )
                )
            )
        }
        return a
    }

    private fun compactSchema(s: JSONObject): JSONObject {
        val props = s.optJSONObject("properties") ?: return s
        val cp = JSONObject()

        for (k in props.keys()) {
            val p = props.optJSONObject(k) ?: continue
            val type = p.optString("type", "string")
            val d = p.optString("description").take(45)

            if (d.isEmpty()) cp.put(k, o("type" to type))
            else cp.put(k, o("type" to type, "description" to d))
        }

        return o(
            "type" to "object",
            "properties" to cp,
            "required" to (s.optJSONArray("required") ?: JSONArray())
        )
    }

    fun exec(name: String, args: JSONObject): String {
        val t = all[name] ?: return "Неизвестный инструмент: $name"
        val s = try { t.run(args) } catch (e: Exception) { "Ошибка инструмента: " + (e.message ?: e.javaClass.simpleName) }
        return if (s.length > 12000) s.take(12000) + "\n…(обрезано)" else s
    }

    fun describe(name: String, a: JSONObject): String = when (name) {
        "send_max_message" -> "Отправить в чат MAX: «" + a.optString("text").take(300) + "»"
        "start_recording" -> "Начать запись вне расписания на " + a.optInt("minutes", 40) + " мин"
        "stop_recording" -> "Остановить текущую запись"
        "test_recording" -> "Записать тестовые 10 секунд"
        "refresh_schedule" -> "Обновить расписание на сегодня (откроется парсер)"
        "delete_recording" -> "Удалить фрагмент записи " + a.optString("id")
        "set_setting" -> "Изменить настройку " + a.optString("name") + " = " + a.optString("value")
        else -> name + " " + a.toString().take(200)
    }

    private fun d(a: JSONObject): String = a.optString("day").ifEmpty { Store.today() }

    private fun build(): LinkedHashMap<String, T> {
        val m = LinkedHashMap<String, T>()
        fun add(t: T) { m[t.name] = t }

        add(T("get_status", "Состояние приложения: идёт ли запись, очередь обработки, число фрагментов, класс, модель, вложения, готовность OCR.",
            schema(o()), false) {
            o("status" to RecordService.status, "queue" to (Store.queue().listFiles()?.size ?: 0),
              "fragments" to Store.frags().length(), "days" to JSONArray(Store.days()), "today" to Store.today(),
              "class" to Store.cls, "model" to Store.chatModel, "key_set" to Store.key.isNotEmpty(),
              "max_helper" to Store.chatHelper, "ai_actions" to Store.aiActions, "ocr_ready" to Ocr.ready(),
              "attachments" to Store.attachments(), "pending_summaries" to Store.loadPending().length(),
              "max_outbox" to Store.outbox().length()).toString()
        })

        add(T("get_schedule", "Расписание уроков на день (по умолчанию сегодня).",
            schema(o("day" to prop("string", "дата YYYY-MM-DD"))), false) { a -> Store.scheduleText(d(a)) })

        add(T("list_days", "Дни, по которым есть данные: сколько уроков и фрагментов, сводка дня.",
            schema(o()), false) {
            val out = JSONArray(); val fr = Store.frags()
            for (day in Store.days()) {
                var nf = 0
                for (i in 0 until fr.length()) if (fr.optJSONObject(i)?.optString("day") == day) nf++
                val s = Store.sum(day)
                out.put(o("day" to day, "lessons" to (s?.optJSONObject("lessons")?.length() ?: 0),
                    "fragments" to nf, "digest" to (s?.optString("digest") ?: "")))
            }
            out.toString()
        })

        add(T("get_lessons", "Сводки уроков за день: предмет, время, краткое содержание, ДЗ, важное, события, темы.",
            schema(o("day" to prop("string", "дата YYYY-MM-DD")), listOf("day")), false) { a ->
            val day = d(a); val ls = Store.sum(day)?.optJSONObject("lessons")
            if (ls == null) "За $day сводок нет." else {
                val out = JSONArray()
                for (k in ls.keys().asSequence().sortedBy { it.toIntOrNull() ?: 0 }) {
                    val x = ls.optJSONObject(k) ?: continue
                    val idx = k.toIntOrNull() ?: 0
                    out.put(o("idx" to idx, "kind" to Store.lessonKind(day, idx), "subject" to x.optString("subject"),
                        "start" to x.optString("start"), "end" to x.optString("end"), "summary" to x.optString("summary"),
                        "homework" to (x.optJSONArray("homework") ?: JSONArray()),
                        "important" to (x.optJSONArray("important") ?: JSONArray()),
                        "events" to (x.optJSONArray("events") ?: JSONArray()),
                        "topics" to (x.optJSONArray("topics") ?: JSONArray())))
                }
                out.toString()
            }
        })

        add(T("get_transcript", "Полная расшифровка урока или записи. Большие — частями через offset.",
            schema(o("day" to prop("string", "дата YYYY-MM-DD"), "lesson" to prop("integer", "номер урока/записи idx"),
                "offset" to prop("integer", "с какого символа, по умолчанию 0"),
                "limit" to prop("integer", "сколько символов, по умолчанию 6000")), listOf("day", "lesson")), false) { a ->
            val day = d(a); val i = a.optInt("lesson", 0)
            val t = try { Store.txt(day, i).readText() } catch (e: Exception) { "" }
            if (t.isEmpty()) "Расшифровки для $day #$i нет."
            else {
                val off = a.optInt("offset", 0).coerceIn(0, maxOf(0, t.length - 1))
                val lim = a.optInt("limit", 6000).coerceIn(200, 12000)
                val end = minOf(t.length, off + lim)
                "[$day #$i, символы $off–$end из ${t.length}]\n" + t.substring(off, end) +
                        (if (end < t.length) "\n…(продолжение: offset=$end)" else "")
            }
        })

        add(T("search", "Поиск по расшифровкам уроков и сообщениям MAX. Возвращает совпадения с контекстом.",
            schema(o("query" to prop("string", "что искать"), "day" to prop("string", "ограничить днём"),
                "limit" to prop("integer", "максимум совпадений, по умолчанию 8")), listOf("query")), false) { a ->
            val q = a.optString("query").trim().lowercase()
            val lim = a.optInt("limit", 8).coerceIn(1, 25)
            val out = JSONArray()
            if (q.length >= 2) {
                val days = if (a.optString("day").isNotEmpty()) listOf(a.optString("day")) else Store.days()
                for (day in days) {
                    val fs = Store.dir("txt").listFiles()?.filter { it.name.startsWith(day + "_") } ?: emptyList()
                    for (f in fs) {
                        val t = try { f.readText() } catch (e: Exception) { "" }
                        val low = t.lowercase(); var from = 0
                        while (out.length() < lim) {
                            val p = low.indexOf(q, from); if (p < 0) break
                            val s = maxOf(0, p - 120); val e = minOf(t.length, p + q.length + 160)
                            out.put(o("day" to day, "lesson" to (f.nameWithoutExtension.substringAfterLast("_").toIntOrNull() ?: 0),
                                "where" to "расшифровка", "text" to t.substring(s, e)))
                            from = p + q.length
                        }
                        if (out.length() >= lim) break
                    }
                    if (out.length() >= lim) break
                }
                if (out.length() < lim) {
                    val mx = Store.loadMax()
                    for (i in mx.length() - 1 downTo 0) {
                        val x = mx.optJSONObject(i) ?: continue
                        if (x.optString("text").lowercase().contains(q)) {
                            out.put(o("day" to x.optString("day"), "where" to "MAX", "sender" to x.optString("sender"), "text" to x.optString("text")))
                            if (out.length() >= lim) break
                        }
                    }
                }
            }
            if (out.length() == 0) "Ничего не найдено по «$q»." else out.toString()
        })

        add(T("get_homework", "Домашние задания на сегодня по всем предметам (агрегировано из последних уроков).",
            schema(o("subject" to prop("string", "фильтр по предмету"))), false) { a ->
            val f = a.optString("subject").lowercase()
            val hw = Store.hwToday(); val out = JSONArray()
            for (i in 0 until hw.length()) {
                val x = hw.optJSONObject(i) ?: continue
                if (f.isNotEmpty() && !x.optString("subject").lowercase().contains(f)) continue
                out.put(x)
            }
            out.toString()
        })

        add(T("get_events", "Ближайшие события (контрольные, поездки, дедлайны) из сводок уроков.",
            schema(o()), false) { Store.eventsUpcoming().toString() })

        add(T("list_recordings", "Список аудиофрагментов: id, время, длительность, тип (урок/вне расписания/тест), статус, начало текста.",
            schema(o("day" to prop("string", "фильтр по дню"), "limit" to prop("integer", "по умолчанию 30"))), false) { a ->
            val fr = Store.frags(); val lim = a.optInt("limit", 30).coerceIn(1, 100)
            val list = (0 until fr.length()).mapNotNull { fr.optJSONObject(it) }
                .filter { a.optString("day").isEmpty() || it.optString("day") == a.optString("day") }
                .sortedByDescending { it.optLong("start") }.take(lim)
            val out = JSONArray()
            for (x in list) out.put(o("id" to x.optString("id"), "day" to x.optString("day"), "idx" to x.optInt("idx"),
                "kind" to x.optString("kind").ifEmpty { Store.lessonKind(x.optString("day"), x.optInt("idx")) },
                "time" to java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US).format(java.util.Date(x.optLong("start"))),
                "dur" to x.optInt("dur"), "status" to x.optString("status"),
                "preview" to x.optString("text").take(160)))
            out.toString()
        })

        add(T("get_recording", "Полный текст конкретного фрагмента по его id.",
            schema(o("id" to prop("string", "id фрагмента")), listOf("id")), false) { a ->
            val fr = Store.frags()
            var res = "Фрагмент не найден."
            for (i in 0 until fr.length()) {
                val x = fr.optJSONObject(i) ?: continue
                if (x.optString("id") == a.optString("id")) {
                    res = o("id" to x.optString("id"), "day" to x.optString("day"), "idx" to x.optInt("idx"),
                        "status" to x.optString("status"), "text" to x.optString("text")).toString()
                    break
                }
            }
            res
        })

        add(T("get_max_messages", "Последние сообщения школьного чата MAX.",
            schema(o("limit" to prop("integer", "по умолчанию 40"))), false) { a ->
            val mx = Store.loadMax(); val n = a.optInt("limit", 40).coerceIn(1, 150)
            val out = JSONArray()
            for (i in maxOf(0, mx.length() - n) until mx.length()) out.put(mx.optJSONObject(i) ?: JSONObject())
            if (out.length() == 0) "Сообщений MAX нет. Открой 💬 MAX и нажми «Читать»." else out.toString()
        })

        add(T("get_teachers", "Расписание и свободные окна учителей за неделю (если данные собирались).",
            schema(o()), false) { Store.teacherContext() })

        add(T("list_attachments", "Файлы, прикреплённые пользователем к чату (PDF/Word/PPTX/фото).",
            schema(o()), false) { Store.attachments().toString() })

        add(T("read_attachment", "Текст прикреплённого файла (частями через offset).",
            schema(o("name" to prop("string", "имя файла из list_attachments"),
                "offset" to prop("integer", "с какого символа"), "limit" to prop("integer", "по умолчанию 8000")), listOf("name")), false) { a ->
            val at = Store.attachments(); var file = ""
            for (i in 0 until at.length()) {
                val x = at.optJSONObject(i) ?: continue
                if (x.optString("name") == a.optString("name") || x.optString("file") == a.optString("name")) { file = x.optString("file"); break }
            }
            if (file.isEmpty()) "Файл не найден среди вложений."
            else {
                val t = Store.attText(file)
                val off = a.optInt("offset", 0).coerceIn(0, maxOf(0, t.length - 1))
                val end = minOf(t.length, off + a.optInt("limit", 8000).coerceIn(200, 12000))
                "[символы $off–$end из ${t.length}]\n" + t.substring(off, end) + (if (end < t.length) "\n…(продолжение: offset=$end)" else "")
            }
        })

        // ---------- действия: только по явной просьбе и с подтверждением ----------

        add(T("send_max_message", "Отправить сообщение в школьный чат MAX. Вызывать ТОЛЬКО если пользователь явно попросил написать в чат, и только после его подтверждения.",
            schema(o("text" to prop("string", "текст сообщения")), listOf("text")), true) { a ->
            val t = a.optString("text").trim()
            if (t.isEmpty()) "Пустой текст — не отправлено."
            else if (t.length > 700) "Слишком длинно (>700 символов) — сократи текст."
            else if (!Store.canSendMax()) "Лимит отправки: не больше 5 сообщений в час. Не отправлено."
            else if (Store.queueMax(t)) { MaxService.kick(Store.app); "Поставлено в очередь отправки в MAX: «" + t.take(200) + "»" }
            else "Очередь отправки переполнена — попробуй позже."
        })

        add(T("start_recording", "Начать запись вне расписания на N минут. Только по явной просьбе пользователя.",
            schema(o("minutes" to prop("integer", "сколько минут, 1–120")), listOf("minutes")), true) { a ->
            val n = a.optInt("minutes", 40).coerceIn(1, 120)
            RecordService.start(Store.app, "FORCE_START", n); "Запущена запись на $n мин."
        })

        add(T("stop_recording", "Остановить текущую запись. Только по явной просьбе пользователя.",
            schema(o()), true) { RecordService.start(Store.app, "FORCE_STOP"); "Команда остановки отправлена." })

        add(T("test_recording", "Тестовая запись 10 секунд (проверка микрофона). Только по явной просьбе.",
            schema(o()), true) { RecordService.start(Store.app, "TEST_10"); "Запущен тест 10 секунд." })

        add(T("refresh_schedule", "Обновить расписание на сегодня: откроет парсер расписания. Только по явной просьбе.",
            schema(o()), true) {
            val c = Store.app
            c.startActivity(Intent(c, ScheduleActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            "Открываю парсер расписания."
        })

        add(T("delete_recording", "Удалить аудиофрагмент и его текст по id. Только по явной просьбе пользователя.",
            schema(o("id" to prop("string", "id фрагмента")), listOf("id")), true) { a ->
            val id = a.optString("id"); val fr = Store.frags(); var found = false
            for (i in 0 until fr.length()) {
                val x = fr.optJSONObject(i) ?: continue
                if (x.optString("id") == id) { try { Store.fragFile(x).delete() } catch (e: Exception) {}; found = true; break }
            }
            if (!found) "Фрагмент $id не найден." else { Store.deleteFrag(id); "Фрагмент $id удалён." }
        })

        add(T("open_screen", "Открыть экран приложения: today, days, records, chat, max, schedule.",
            schema(o("screen" to prop("string", "today|days|records|chat|max|schedule")), listOf("screen")), false) { a ->
            val c = Store.app
            when (val s = a.optString("screen")) {
                "max" -> { c.startActivity(Intent(c, MaxActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); "Открываю MAX." }
                "schedule" -> { c.startActivity(Intent(c, ScheduleActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); "Открываю расписание." }
                "today", "days", "records", "chat" -> { c.sendBroadcast(Intent(NAV).setPackage(c.packageName).putExtra("screen", s)); "Переключаю вкладку: $s" }
                else -> "Неизвестный экран: $s"
            }
        })

        add(T("set_setting", "Изменить настройку приложения: cls, maxquery, chathelper, debug, model. Только по явной просьбе.",
            schema(o("name" to prop("string", "имя настройки"), "value" to prop("string", "новое значение")), listOf("name", "value")), true) { a ->
            val v = a.optString("value"); val on = v == "true" || v == "1" || v == "да"
            when (a.optString("name")) {
                "cls" -> { Store.cls = v; "Класс: $v" }
                "maxquery" -> { Store.maxQuery = v; "Чат MAX: $v" }
                "chathelper" -> { Store.chatHelper = on; "Автопомощник MAX: $on" }
                "debug" -> { Store.debug = on; "Debug: $on" }
                "model" -> { Store.chatModel = v; "Модель: $v" }
                else -> "Эту настройку менять нельзя."
            }
        })
        return m
    }
}
