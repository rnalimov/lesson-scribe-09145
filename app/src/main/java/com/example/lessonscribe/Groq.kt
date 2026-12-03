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
    private var modelsCache: List<String>? = null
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

    private fun fetchModels(): List<String> {
        val req = Request.Builder().url("https://api.groq.com/openai/v1/models")
            .header("Authorization", "Bearer " + Store.key).get().build()
        return try {
            val resp = http.newCall(req).execute()
            try {
                if (!resp.isSuccessful) {
                    listOf<String>()
                } else {
                    val arr = JSONObject(resp.body?.string() ?: "{}").optJSONArray("data")
                    val out = ArrayList<String>()
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            val jo = arr.optJSONObject(i)
                            val id = if (jo != null) jo.optString("id") else ""
                            val low = id.lowercase()
                            if (id.isEmpty() || low.contains("whisper") || low.contains("tts") ||
                                low.contains("embed") || low.contains("audio") || low.contains("image")) continue
                            out.add(id)
                        }
                    }
                    out
                }
            } finally { resp.close() }
        } catch (e: Exception) { listOf<String>() }
    }

    private fun available(): List<String> {
        val now = System.currentTimeMillis()
        val c = modelsCache
        if (c != null && now - modelsAt < 600_000) return c
        val list = fetchModels()
        if (list.isNotEmpty()) { modelsCache = list; modelsAt = now }
        return list
    }

    private fun pickBest(avail: List<String>): String {
        val pref = listOf("versatile", "maverick", "scout", "llama-4", "llama-3.3", "70b", "32b", "instant", "8b")
        for (p in pref) { val f = avail.firstOrNull { it.lowercase().contains(p) }; if (f != null) return f }
        return if (avail.isNotEmpty()) avail[0] else "llama-3.1-8b-instant"
    }

    private fun ensureModel() {
        val avail = available()
        if (avail.isEmpty()) return
        if (Store.chatModel.isEmpty() || !avail.contains(Store.chatModel)) Store.chatModel = pickBest(avail)
    }

    private fun postChat(o: JSONObject): String {
        val req = Request.Builder().url("https://api.groq.com/openai/v1/chat/completions")
            .header("Authorization", "Bearer " + Store.key)
            .post(o.toString().toRequestBody("application/json".toMediaType())).build()
        http.newCall(req).execute().use { r ->
            val s = r.body?.string() ?: ""
            if (!r.isSuccessful) throw RuntimeException("LLM HTTP ${r.code}: ${s.take(200)}")
            JSONObject(s).getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
        }
    }

    private fun build(prompt: String, jsonMode: Boolean, msgs: JSONArray?): JSONObject {
        val o = JSONObject()
        o.put("model", Store.chatModel).put("temperature", 0.2)
        o.put("max_completion_tokens", 1500)
        o.put("messages", msgs ?: JSONArray().put(JSONObject().put("role", "user").put("content", prompt)))
        if (jsonMode) o.put("response_format", JSONObject().put("type", "json_object"))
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

    fun chat(prompt: String, jsonMode: Boolean): String = runChat(build(prompt, jsonMode, null))
    fun chatMessages(messages: JSONArray): String = runChat(build("", false, messages).apply { put("temperature", 0.3) })
}
