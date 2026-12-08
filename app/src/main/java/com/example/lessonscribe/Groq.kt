package com.example.lessonscribe

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

object Groq {
    private val http = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS).readTimeout(300, TimeUnit.SECONDS)
        .writeTimeout(300, TimeUnit.SECONDS).build()
    private var lastStt = 0L
    private var modelsCache: List<Pair<String, Int>>? = null
    private var modelsAt = 0L
    private val badModels = HashSet<String>()
    private val BAD_SUB = listOf("whisper", "tts", "embed", "audio", "image", "safeguard",
        "guard", "moderation", "safety", "rerank", "classif", "translat", "vision", "ocr",
        "distil")
    private val WHISPER_PROMPT = "Школьный урок. Русский язык. Учитель объясняет тему, ученики отвечают."

    private fun <T> netRetry(f: () -> T): T {
        for (i in 0 until 6) {
            try { return f() } catch (e: Exception) {
                val m = e.message ?: ""
                if (m.contains("401") || m.contains("400") || m.contains("404") || m.contains("413") || i == 5) throw e
                Thread.sleep(if (i < 2) 15_000L else 30_000L)
            }
        }
        throw IllegalStateException()
    }

    fun stt(wav: File): String {
        val wait = 3200 - (System.currentTimeMillis() - lastStt)
        if (wait > 0) Thread.sleep(wait)
        lastStt = System.currentTimeMillis()
        return netRetry {
            val body = MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("file", wav.name, wav.asRequestBody("audio/wav".toMediaType()))
                .addFormDataPart("model", "whisper-large-v3")
                .addFormDataPart("language", "ru")
                .addFormDataPart("prompt", WHISPER_PROMPT)
                .addFormDataPart("response_format", "json")
                .addFormDataPart("temperature", "0").build()
            val req = Request.Builder().url("https://api.groq.com/openai/v1/audio/transcriptions")
                .header("Authorization", "Bearer " + Store.key).post(body).build()
            http.newCall(req).execute().use { r ->
                val s = r.body?.string() ?: ""
                if (!r.isSuccessful) throw RuntimeException("STT HTTP ${r.code}: ${s.take(200)}")
                JSONObject(s).optString("text")
            }
        }
    }

    private fun fetchModels(): List<Pair<String, Int>> {
        val req = Request.Builder().url("https://api.groq.com/openai/v1/models")
            .header("Authorization", "Bearer " + Store.key).get().build()
        val out = ArrayList<Pair<String, Int>>()
        try {
            val resp = http.newCall(req).execute()
            try {
                if (resp.isSuccessful) {
                    val arr = JSONObject(resp.body?.string() ?: "{}").optJSONArray("data")
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            val jo = arr.optJSONObject(i) ?: continue
                            val id = jo.optString("id")
                            val low = id.lowercase()
                            if (id.isEmpty()) continue
                            if (BAD_SUB.any { low.contains(it) }) continue
                            out.add(Pair(id, jo.optInt("context_window", 0)))
                        }
                    }
                }
            } finally { resp.close() }
        } catch (e: Exception) { }
        return out
    }

    private fun available(): List<Pair<String, Int>> {
        val now = System.currentTimeMillis()
        val c = modelsCache
        if (c != null && now - modelsAt < 600_000) return c
        val list = fetchModels()
        if (list.isNotEmpty()) { modelsCache = list; modelsAt = now }
        return list
    }

    private fun pickBest(avail: List<Pair<String, Int>>): String {
        val pool = avail.filter { it.first !in badModels }
        val use = if (pool.isNotEmpty()) pool else avail
        if (use.isEmpty()) return "llama-3.3-70b-versatile"
        val maxCtx = use.maxOf { it.second }
        val top = use.filter { it.second == maxCtx }
        val pref = listOf("versatile", "maverick", "llama-4", "scout", "llama-3.3", "70b", "32b", "instant", "8b")
        for (p in pref) { val f = top.firstOrNull { it.first.lowercase().contains(p) }; if (f != null) return f.first }
        return top[0].first
    }

    private fun ensureModel() {
        val avail = available().filter { it.first !in badModels }
        if (avail.isEmpty()) return
        val ids = avail.map { it.first }
        if (Store.chatModel.isEmpty() || !ids.contains(Store.chatModel) || Store.chatModel in badModels)
            Store.chatModel = pickBest(avail)
    }

    private fun postChat(o: JSONObject): String {
        val req = Request.Builder().url("https://api.groq.com/openai/v1/chat/completions")
            .header("Authorization", "Bearer " + Store.key)
            .post(o.toString().toRequestBody("application/json".toMediaType())).build()
        return http.newCall(req).execute().use { r ->
            val s = r.body?.string() ?: ""
            if (!r.isSuccessful) throw RuntimeException("LLM HTTP ${r.code}: ${s.take(200)}")
            JSONObject(s).getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
        }
    }

    private fun chatObj(msgs: JSONArray, json: Boolean): JSONObject {
        val o = JSONObject()
        o.put("model", Store.chatModel)
        o.put("temperature", if (json) 0.45 else 1.0)
        o.put("top_p", 0.95)
        o.put("frequency_penalty", if (json) 0.2 else 0.3)
        o.put("presence_penalty", if (json) 0.0 else 0.2)
        o.put("max_completion_tokens", if (json) 1500 else 900)
        o.put("messages", msgs)
        if (json) o.put("response_format", JSONObject().put("type", "json_object"))
        return o
    }

    private fun dropBad() { badModels.add(Store.chatModel); modelsCache = null; ensureModel() }

    private fun runChat(o: JSONObject): String {
        ensureModel(); o.put("model", Store.chatModel)
        return try {
            netRetry { postChat(o) }
        } catch (e: Exception) {
            val msg = e.message ?: ""
            when {
                msg.contains("404") -> { modelsCache = null; ensureModel(); o.put("model", Store.chatModel); netRetry { postChat(o) } }
                msg.contains("413") -> { dropBad(); o.put("model", Store.chatModel); netRetry { postChat(o) } }
                else -> throw e
            }
        }
    }

    private val badToolModels = HashSet<String>()
    private val modelCooldown = HashMap<String, Long>()

    private fun cooled(model: String): Boolean = (modelCooldown[model] ?: 0L) > System.currentTimeMillis()
    private fun cool(model: String, ms: Long) { modelCooldown[model] = System.currentTimeMillis() + ms }

    fun toolModel(): String {
        val selected = Store.chatModel.trim()
        val avail = available().map { it.first }
        val usable = avail.filter { it !in badToolModels && !cooled(it) }

        // Главное: если пользователь выбрал модель — идём через неё,
        // если она не в cooldown и не помечена как битая для tools.
        if (selected.isNotEmpty()) {
            if (!badToolModels.contains(selected) && !cooled(selected)) return selected
            // Если выбранная модель временно ограничена, но альтернатив нет — всё равно пробуем её.
            if (usable.isEmpty()) return selected
        }

        // Fallback: не ставим gpt-oss-120b выше выбранных пользователем моделей.
        val pref = listOf(
            "llama-3.3-70b-versatile",
            "llama-4-maverick",
            "llama-4-scout",
            "kimi-k2",
            "qwen",
            "gpt-oss-120b",
            "llama-3.1-8b"
        )

        for (p in pref) {
            val f = usable.firstOrNull { it.lowercase().contains(p) }
            if (f != null) return f
        }

        return usable.firstOrNull() ?: selected.ifEmpty { "llama-3.3-70b-versatile" }
    }

    private fun postChatMsg(o: JSONObject): JSONObject {
        val req = Request.Builder().url("https://api.groq.com/openai/v1/chat/completions")
            .header("Authorization", "Bearer " + Store.key)
            .post(o.toString().toRequestBody("application/json".toMediaType())).build()
        return http.newCall(req).execute().use { r ->
            val s = r.body?.string() ?: ""
            if (!r.isSuccessful) throw RuntimeException("LLM HTTP ${r.code}: ${s.take(300)}")
            JSONObject(s).getJSONArray("choices").getJSONObject(0).getJSONObject("message")
        }
    }

    private fun trimHistory(msgs: JSONArray) {
        val cut = maxOf(1, msgs.length() / 3)
        repeat(cut) { if (msgs.length() > 3) msgs.remove(1) }
        while (msgs.length() > 2 && msgs.optJSONObject(1)?.optString("role") == "tool") msgs.remove(1)
    }

    /** Один шага диалога с инструментами: возвращает сообщение ассистента (content и/или tool_calls). */
    fun assistant(msgs: JSONArray, tools: JSONArray?): JSONObject {
        val useTools = tools != null && tools.length() > 0
        var attempt = 0
        var rateAttempts = 0

        while (true) {
            val model = if (useTools) toolModel() else { ensureModel(); Store.chatModel }

            val o = JSONObject()
                .put("model", model)
                .put("messages", msgs)
                .put("temperature", 0.3)
                .put("top_p", 0.9)
                .put("max_completion_tokens", 900)

            if (useTools) {
                o.put("tools", tools)
                o.put("tool_choice", "auto")
            }

            try {
                return postChatMsg(o)
            } catch (e: Exception) {
                val m = e.message ?: ""

                val rate =
                    m.contains("429") ||
                    m.contains("rate limit", true) ||
                    m.contains("tokens per minute", true) ||
                    m.contains("requests per minute", true)

                if (rate) {
                    cool(model, if (rateAttempts < 2) 25000 else 90000)
                    rateAttempts++

                    if (msgs.length() > 3) trimHistory(msgs)

                    if (rateAttempts <= 4) {
                        Thread.sleep(if (rateAttempts < 2) 4000L else 12000L)
                        continue
                    }

                    // Если нативные tools не пролезают в лимит — отдаём управление Agent,
                    // он переключится на компактный JSON-режим.
                    if (useTools) throw RuntimeException("LLM HTTP 429: rate limit — tool fallback")

                    throw e
                }

                if (useTools && attempt < 3 && (m.contains("tool", true) || m.contains("400") || m.contains("404"))) {
                    badToolModels.add(model)
                    attempt++
                    continue
                }

                if ((m.contains("413") || m.contains("context") || m.contains("reduce")) && attempt < 5 && msgs.length() > 3) {
                    trimHistory(msgs)
                    attempt++
                    continue
                }

                throw e
            }
        }
    }

    fun chat(prompt: String, jsonMode: Boolean): String =
        runChat(chatObj(JSONArray().put(JSONObject().put("role", "user").put("content", prompt)), jsonMode))

    fun chatWithContext(system: String, history: JSONArray): String {
        ensureModel()
        val sys = JSONObject().put("role", "system").put("content", system)
        val items = ArrayList<JSONObject>()
        for (i in 0 until history.length()) { val m = history.optJSONObject(i) ?: continue; items.add(m) }
        fun sizeOf(list: List<JSONObject>): Int = list.sumOf { it.optString("content").length }
        while (items.size > 1 && sizeOf(items) > 24000) items.removeAt(0)
        var attempt = 0
        while (true) {
            val msgs = JSONArray().put(sys)
            for (m in items) msgs.put(m)
            val o = chatObj(msgs, false)
            try { return netRetry { postChat(o) } }
            catch (e: Exception) {
                val msg = e.message ?: ""
                if (msg.contains("404") && attempt < 2) { modelsCache = null; ensureModel(); o.put("model", Store.chatModel); attempt++; continue }
                if (msg.contains("413")) {
                    if (items.isNotEmpty()) { val cut = maxOf(1, items.size / 2); repeat(cut) { if (items.isNotEmpty()) items.removeAt(0) }; attempt++; continue }
                    dropBad(); o.put("model", Store.chatModel); attempt++; continue
                }
                if ((msg.contains("context") || msg.contains("length") || msg.contains("reduce")) && items.isNotEmpty() && attempt < 5) {
                    val cut = maxOf(1, items.size / 2); repeat(cut) { if (items.isNotEmpty()) items.removeAt(0) }; attempt++; continue
                }
                throw e
            }
        }
    }
}
