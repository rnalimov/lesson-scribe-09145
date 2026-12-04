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
        .connectTimeout(30, TimeUnit.SECONDS).readTimeout(180, TimeUnit.SECONDS)
        .writeTimeout(180, TimeUnit.SECONDS).build()
    private var lastStt = 0L
    private var modelsCache: List<Pair<String, Int>>? = null
    private var modelsAt = 0L

    private fun <T> netRetry(f: () -> T): T {
        for (i in 0 until 6) {
            try { return f() } catch (e: Exception) {
                val m = e.message ?: ""
                if (m.contains("401") || m.contains("400") || m.contains("404") || i == 5) throw e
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
                .addFormDataPart("model", "whisper-large-v3-turbo")
                .addFormDataPart("language", "ru")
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
                            if (id.isEmpty() || low.contains("whisper") || low.contains("tts") ||
                                low.contains("embed") || low.contains("audio") || low.contains("image")) continue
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

    // самая длинная контекстная окно; при равенстве — приоритет по имени
    private fun pickBest(avail: List<Pair<String, Int>>): String {
        if (avail.isEmpty()) return "llama-3.3-70b-versatile"
        val pref = listOf("versatile", "maverick", "llama-4", "scout", "70b", "32b", "instant", "8b")
        val maxCtx = avail.maxOf { it.second }
        val top = avail.filter { it.second == maxCtx }
        for (p in pref) { val f = top.firstOrNull { it.first.lowercase().contains(p) }; if (f != null) return f.first }
        return top[0].first
    }

    private fun ensureModel() {
        val avail = available()
        if (avail.isEmpty()) return
        val ids = avail.map { it.first }
        if (Store.chatModel.isEmpty() || !ids.contains(Store.chatModel)) Store.chatModel = pickBest(avail)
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
        // чат: высокая температура — на малой модели низкая = цикл повторов
        o.put("temperature", if (json) 0.45 else 0.7)
        o.put("top_p", 0.95)
        o.put("frequency_penalty", if (json) 0.2 else 0.3)
        o.put("presence_penalty", if (json) 0.0 else 0.2)
        o.put("max_completion_tokens", if (json) 1500 else 900)
        o.put("messages", msgs)
        if (json) o.put("response_format", JSONObject().put("type", "json_object"))
        return o
    }

    private fun runChat(o: JSONObject): String {
        ensureModel(); o.put("model", Store.chatModel)
        return try {
            netRetry { postChat(o) }
        } catch (e: Exception) {
            if ((e.message ?: "").contains("404")) {
                modelsCache = null; ensureModel(); o.put("model", Store.chatModel)
                netRetry { postChat(o) }
            } else throw e
        }
    }

    fun chat(prompt: String, jsonMode: Boolean): String =
        runChat(chatObj(JSONArray().put(JSONObject().put("role", "user").put("content", prompt)), jsonMode))

    // чат с урезанием истории + восстановлением после переполнения контекста
    fun chatWithContext(system: String, history: JSONArray): String {
        ensureModel()
        val sys = JSONObject().put("role", "system").put("content", system)
        val items = ArrayList<JSONObject>()
        for (i in 0 until history.length()) { val m = history.optJSONObject(i) ?: continue; items.add(m) }
        fun sizeOf(list: List<JSONObject>): Int = system.length + list.sumOf { it.optString("content").length }
        while (items.isNotEmpty() && sizeOf(items) > 24000) items.removeAt(0)
        var attempt = 0
        while (true) {
            val msgs = JSONArray().put(sys)
            for (m in items) msgs.put(m)
            val o = chatObj(msgs, false)
            try { return netRetry { postChat(o) } }
            catch (e: Exception) {
                val msg = e.message ?: ""
                if (msg.contains("404") && attempt < 2) { modelsCache = null; ensureModel(); attempt++; continue }
                if ((msg.contains("context") || msg.contains("length") || msg.contains("reduce")) && items.isNotEmpty() && attempt < 5) {
                    val cut = maxOf(1, items.size / 2); repeat(cut) { if (items.isNotEmpty()) items.removeAt(0) }; attempt++; continue
                }
                throw e
            }
        }
    }
}
