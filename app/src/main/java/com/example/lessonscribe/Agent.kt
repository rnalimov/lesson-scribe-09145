package com.example.lessonscribe

import org.json.JSONArray
import org.json.JSONObject

/** Цикл ассистента: модель сама вызывает инструменты, действия — только через подтверждение пользователя. */
object Agent {
    private const val MAX_ROUNDS = 6

    class Ask(val call: JSONObject, val messages: JSONArray, val title: String)
    class Res(val text: String, val ask: Ask?)

    fun saveAsk(a: Ask) { Store.pendingAgent = JSONObject().put("call", a.call).put("messages", a.messages).put("title", a.title).toString() }
    fun loadAsk(): Ask? = try {
        val s = Store.pendingAgent
        if (s.isEmpty()) null else { val j = JSONObject(s); Ask(j.getJSONObject("call"), j.getJSONArray("messages"), j.optString("title")) }
    } catch (e: Exception) { null }
    fun clearAsk() { Store.pendingAgent = "" }

    private fun rules(): String = """
ПРАВИЛА РАБОТЫ:
1. Отвечай по-русски, кратко и по делу. Опирайся только на данные приложения и вложения, ничего не выдумывай.
2. Данных в контексте мало — бери их инструментами: get_schedule, get_homework, get_lessons, get_transcript, search, list_recordings, get_max_messages, read_attachment и другими. Не угадывай.
3. НЕ САМОВОЛЬНИЧАЙ. Действия (send_max_message, start_recording, stop_recording, test_recording, refresh_schedule, delete_recording, set_setting) разрешены ТОЛЬКО если пользователь явно попросил это в своей последней реплике. По собственной инициативе ничего не запускай, не отправляй и не удаляй.
4. Перед действием одной фразой скажи, что собираешься сделать. Приложение само спросит подтверждение у пользователя — дождись его. Если действие отклонено, не повторяй его и не ищи обходных путей.
5. В MAX отправляй только текст, который одобрил пользователь. Не выдавай себя за учителя, не обещай ничего от чужого имени, не отправляй чужие личные данные.
6. Один инструмент за шаг, максимум 6 шагов. Если данных нет — честно скажи, каких именно.
7. Указывай источник: дата и номер урока, id фрагмента или имя файла.
""".trim()

    fun system(mode: String): String {
        val sb = StringBuilder()
        sb.append("Ты — ассистент школьника в приложении «Сводки уроков» (запись и расшифровка уроков).\n")
        sb.append("Сегодня ").append(Store.today()).append(", класс ").append(Store.cls).append(".\n\n")
        sb.append(rules()).append("\n\nДАННЫЕ:\n").append(pack(mode))
        val s = sb.toString()
        return if (s.length > 4500) s.take(3300) + "\n…(контекст сжат; детали бери инструментами)\n" + s.takeLast(1000) else s
    }

    private fun pack(mode: String): String {
        val sb = StringBuilder()
        val dayMode = mode != "all" && mode != "max" && mode != "teachers"
        sb.append(Store.scheduleText(if (dayMode) mode else Store.today()))
        sb.append("\nДЗ на сегодня:\n")
        val hw = Store.hwToday()
        for (i in 0 until hw.length()) {
            val x = hw.optJSONObject(i) ?: continue
            val items = x.optJSONArray("items") ?: JSONArray()
            sb.append("• ").append(x.optString("subject")).append(": ")
            if (items.length() == 0) sb.append("не задавали")
            else for (j in 0 until items.length()) sb.append(items.optString(j)).append("; ")
            sb.append("\n")
        }
        val ev = Store.eventsUpcoming()
        if (ev.length() > 0) {
            sb.append("\nБлижайшие события:\n")
            for (i in 0 until minOf(ev.length(), 10)) {
                val x = ev.optJSONObject(i) ?: continue
                sb.append("• ").append(x.optString("date")).append(" ").append(x.optString("text"))
                  .append(" (").append(x.optString("subject")).append(")\n")
            }
        }
        sb.append("\nДни с данными: ").append(Store.days().joinToString(", ")).append("\n")
        for (day in (if (dayMode) listOf(mode) else Store.days().take(3))) {
            val ls = Store.sum(day)?.optJSONObject("lessons") ?: continue
            sb.append("\nСводки за ").append(day).append(":\n")
            for (k in ls.keys().asSequence().sortedBy { it.toIntOrNull() ?: 0 }) {
                val x = ls.optJSONObject(k) ?: continue
                sb.append("#").append(k).append(" ").append(x.optString("subject")).append(": ")
                  .append(x.optString("summary").take(400)).append("\n")
            }
        }
        if (mode == "max") sb.append("\n").append(Store.maxContext().take(8000))
        if (mode == "teachers") sb.append("\n").append(Store.teacherContext().take(8000))
        val at = Store.attachments()
        if (at.length() > 0) {
            sb.append("\nВЛОЖЕНИЯ пользователя (целиком — через read_attachment):\n")
            var budget = 14000
            for (i in 0 until at.length()) {
                val x = at.optJSONObject(i) ?: continue
                val t = Store.attText(x.optString("file"))
                val take = minOf(budget, 5000, t.length)
                sb.append("--- ").append(x.optString("name")).append(" (").append(t.length).append(" симв., ")
                  .append(x.optString("note")).append(") ---\n").append(t.take(take))
                  .append(if (take < t.length) "\n…(обрезано)\n" else "\n")
                budget -= take
                if (budget <= 0) break
            }
        }
        sb.append("\nСостояние записи: ").append(RecordService.status).append("\n")
        return sb.toString()
    }

    fun startMessages(userText: String, mode: String): JSONArray {
        val msgs = JSONArray()
        msgs.put(JSONObject().put("role", "system").put("content", system(mode)))
        val hist = Store.loadChat()
        val items = ArrayList<JSONObject>()
        for (i in 0 until hist.length()) {
            val m = hist.optJSONObject(i) ?: continue
            val r = m.optString("role")
            if (r == "user" || r == "assistant") items.add(JSONObject().put("role", r).put("content", m.optString("content")))
        }
        if (items.isNotEmpty() && items.last().optString("role") == "user" && items.last().optString("content") == userText)
            items.removeAt(items.size - 1)
        var size = items.sumOf { it.optString("content").length }
        while (items.size > 8 || (size > 6000 && items.size > 2)) {
            val rm = items.removeAt(0); size -= rm.optString("content").length
        }
        for (m in items) msgs.put(m)
        msgs.put(JSONObject().put("role", "user").put("content", userText))
        return msgs
    }

    private fun jsonProtocol(): String {
        val sb = StringBuilder("РЕЖИМ JSON: отвечай СТРОГО одним JSON-объектом: {\"tool\":\"имя\",\"args\":{...}} или {\"answer\":\"текст\"}.\n")
        sb.append("Инструменты (args только нужные, коротко):\n")

        for (t in Tools.all.values) {
            val props = t.params.optJSONObject("properties")
            val req = t.params.optJSONArray("required")
            val keys = ArrayList<String>()

            if (props != null) {
                for (k in props.keys()) keys.add(k)
            }

            sb.append("- ").append(t.name)

            if (keys.isNotEmpty()) {
                sb.append(": ").append(keys.joinToString(","))
            }

            if (req != null && req.length() > 0) {
                val r = ArrayList<String>()
                for (i in 0 until req.length()) r.add(req.optString(i))
                sb.append(" (обязательно: ").append(r.joinToString(",")).append(")")
            }

            sb.append("\n")
        }

        sb.append("Правила: не выдумывай; действия только если пользователь явно попросил; максимум 6 шагов.")
        return sb.toString()
    }

    private fun shrinkSystem(msgs: JSONArray) {
        val sys = msgs.optJSONObject(0)
        if (sys != null && sys.optString("role") == "system") {
            val c = sys.optString("content")
            val keep = if (c.length > 2500) c.take(1200) + "\n…(контекст сжат из-за лимита; бери данные инструментами)\n" + c.takeLast(900) else c
            sys.put("content", keep)
        }

        while (msgs.length() > 8) msgs.remove(1)
    }

    fun run(msgs: JSONArray, log: (String) -> Unit): Res {
        var jsonMode = false
        var round = 0
        while (round < MAX_ROUNDS) {
            round++
            val msg: JSONObject = try { Groq.assistant(msgs, if (jsonMode) null else Tools.defs()) }
            catch (e: Exception) {
                val m = e.message ?: ""
                val rate = m.contains("429") || m.contains("rate limit", true) || m.contains("tokens per minute", true)

                if (!jsonMode && (m.contains("tool", true) || m.contains("400") || m.contains("404") || rate)) {
                    jsonMode = true
                    shrinkSystem(msgs)
                    msgs.put(JSONObject().put("role", "user").put("content", jsonProtocol()))
                    continue
                }

                if (rate) {
                    return Res("Лимит Groq (429). Подожди минуту, сократи запрос или выбери другую модель в 🔑. Детали: " + m.take(160), null)
                }

                return Res("Ошибка модели: " + m.take(220), null)
            }
            val content = msg.optString("content")
            var calls = msg.optJSONArray("tool_calls")
            if (calls == null || calls.length() == 0) {
                val j = parse(content)
                if (j != null && j.optString("tool").isNotEmpty()) {
                    msgs.put(JSONObject().put("role", "assistant").put("content", content))
                    calls = JSONArray().put(JSONObject().put("id", "call_" + System.currentTimeMillis()).put("type", "function")
                        .put("function", JSONObject().put("name", j.optString("tool"))
                            .put("arguments", (j.optJSONObject("args") ?: JSONObject()).toString())))
                } else {
                    val answer = if (j != null && j.optString("answer").isNotEmpty()) j.optString("answer") else content
                    msgs.put(JSONObject().put("role", "assistant").put("content", answer))
                    return Res(answer.ifEmpty { "Модель вернула пустой ответ." }, null)
                }
            } else msgs.put(msg)

            for (k in 0 until calls.length()) {
                val c = calls.optJSONObject(k) ?: continue
                val fn = c.optJSONObject("function") ?: continue
                val name = fn.optString("name")
                val args = try { JSONObject(fn.optString("arguments").ifEmpty { "{}" }) } catch (e: Exception) { JSONObject() }
                val t = Tools.get(name)
                if (t == null) { feed(msgs, c.optString("id"), "Неизвестный инструмент: $name"); continue }
                if (t.confirm && !Store.aiActions) { feed(msgs, c.optString("id"), "Действия ИИ выключены пользователем в настройках."); continue }
                if (t.confirm) {
                    for (j2 in k + 1 until calls.length()) {
                        val cj = calls.optJSONObject(j2) ?: continue
                        feed(msgs, cj.optString("id"), "Отложено: пользователь ещё не подтвердил действие $name")
                    }
                    return Res("", Ask(c, msgs, Tools.describe(name, args)))
                }
                val out = try { Tools.exec(name, args) } catch (e: Exception) { "Ошибка: " + (e.message ?: "") }
                log("🔧 " + name + (if (args.length() > 0) " " + args.toString().take(140) else "") + " → " + out.length + " симв.")

                // Навигационные команды не требуют второго запроса к модели.
                if (name == "open_screen" || name == "refresh_schedule") return Res(out, null)

                feed(msgs, c.optString("id"), out)
            }
        }
        return Res("Достигнут лимит шагов. Сузь запрос.", null)
    }

    fun resume(a: Ask, approved: Boolean, log: (String) -> Unit): Res {
        val fn = a.call.optJSONObject("function") ?: JSONObject()
        val name = fn.optString("name")
        val args = try { JSONObject(fn.optString("arguments").ifEmpty { "{}" }) } catch (e: Exception) { JSONObject() }
        val res = if (!approved) "Пользователь ОТКЛОНИЛ это действие. Не повторяй его и не ищи обходных путей."
                  else try { Tools.exec(name, args) } catch (e: Exception) { "Ошибка: " + (e.message ?: "") }
        log(if (approved) "✅ " + name + " — выполнено" else "⛔ " + name + " — отклонено")

        if (approved && (name == "refresh_schedule" || name == "open_screen")) return Res(res, null)

        feed(a.messages, a.call.optString("id"), res)
        return run(a.messages, log)
    }

    private fun feed(msgs: JSONArray, id: String, text: String) {
        var native = false
        for (i in msgs.length() - 1 downTo 0) {
            val m = msgs.optJSONObject(i) ?: continue
            if (m.optString("role") == "assistant") { native = m.optJSONArray("tool_calls") != null; break }
        }
        if (native && id.isNotEmpty()) msgs.put(JSONObject().put("role", "tool").put("tool_call_id", id).put("content", text))
        else msgs.put(JSONObject().put("role", "user").put("content", "РЕЗУЛЬТАТ ИНСТРУМЕНТА:\n" + text))
    }

    private fun parse(s: String): JSONObject? {
        val t = s.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        val a = t.indexOf('{'); val b = t.lastIndexOf('}')
        if (a < 0 || b <= a) return null
        return try { JSONObject(t.substring(a, b + 1)) } catch (e: Exception) { null }
    }
}
