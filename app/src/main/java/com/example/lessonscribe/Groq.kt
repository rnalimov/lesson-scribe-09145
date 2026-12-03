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

    private fun <T> retry(f: () -> T): T {
        var delay = 15_000L
        for (i in 0 until 6) {
            try { return f() } catch (e: Exception) {
                val m = e.message ?: ""
                if (m.contains("401") || m.contains("400") || i == 5) throw e
                Thread.sleep(delay); delay = (delay * 2).coerceAtMost(120_000L)
            }
        }
        throw IllegalStateException()
    }

    fun stt(wav: File): String {
        val wait = 3200 - (System.currentTimeMillis() - lastStt)
        if (wait > 0) Thread.sleep(wait)
        lastStt = System.currentTimeMillis()
        return retry {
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

    private fun postChat(o: JSONObject): String = retry {
        val req = Request.Builder().url("https://api.groq.com/openai/v1/chat/completions")
            .header("Authorization", "Bearer " + Store.key)
            .post(o.toString().toRequestBody("application/json".toMediaType())).build()
        http.newCall(req).execute().use { r ->
            val s = r.body?.string() ?: ""
            if (!r.isSuccessful) throw RuntimeException("LLM HTTP ${r.code}: ${s.take(200)}")
            JSONObject(s).getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
        }
    }

    fun chat(prompt: String, jsonMode: Boolean): String {
        val o = JSONObject()
        o.put("model", "llama-3.3-70b-versatile").put("temperature", 0.2)
        o.put("max_completion_tokens", 1500)
        o.put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", prompt)))
        if (jsonMode) o.put("response_format", JSONObject().put("type", "json_object"))
        return postChat(o)
    }

    fun chatMessages(messages: JSONArray): String {
        val o = JSONObject()
        o.put("model", "llama-3.3-70b-versatile").put("temperature", 0.3)
        o.put("max_completion_tokens", 1500).put("messages", messages)
        return postChat(o)
    }
}
