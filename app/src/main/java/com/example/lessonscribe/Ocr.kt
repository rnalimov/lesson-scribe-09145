package com.example.lessonscribe

import android.graphics.Bitmap
import com.googlecode.tesseract.android.TessBaseAPI
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

/** Оффлайн-OCR (Tesseract). Модели rus+eng скачиваются один раз в приватный каталог. */
object Ocr {
    private const val LANGS = "rus+eng"
    private val MIRRORS = listOf(
        "https://raw.githubusercontent.com/tesseract-ocr/tessdata_fast/main/",
        "https://cdn.jsdelivr.net/gh/tesseract-ocr/tessdata_fast@main/",
        "https://fastly.jsdelivr.net/gh/tesseract-ocr/tessdata_fast@main/")

    fun dataDir(): File = File(Store.app.filesDir, "tesseract").apply { mkdirs() }
    private fun tessdata(): File = File(dataDir(), "tessdata").apply { mkdirs() }
    fun ready(): Boolean = File(tessdata(), "rus.traineddata").length() > 100000 &&
            File(tessdata(), "eng.traineddata").length() > 100000

    fun ensureData(log: (String) -> Unit): Boolean {
        if (ready()) return true
        for (lang in listOf("rus", "eng")) {
            val f = File(tessdata(), "$lang.traineddata")
            if (f.length() > 100000) continue
            var ok = false
            for (m in MIRRORS) {
                try {
                    log("скачиваю OCR-модель $lang…")
                    val c = URL(m + lang + ".traineddata").openConnection() as HttpURLConnection
                    c.connectTimeout = 20000; c.readTimeout = 90000; c.instanceFollowRedirects = true
                    c.setRequestProperty("User-Agent", "LessonScribe")
                    if (c.responseCode != 200) { c.disconnect(); continue }
                    val tmp = File(tessdata(), "$lang.part")
                    c.inputStream.use { ins -> FileOutputStream(tmp).use { out -> ins.copyTo(out, 65536) } }
                    c.disconnect()
                    if (tmp.length() > 100000) { tmp.renameTo(f); ok = true; break }
                    tmp.delete()
                } catch (e: Exception) { }
            }
            if (!ok) { log("OCR-модель $lang не скачалась — распознавание недоступно"); return false }
        }
        return ready()
    }

    fun recognize(bmp: Bitmap, log: (String) -> Unit): String {
        if (!ensureData(log)) return ""
        val api = try { TessBaseAPI() } catch (e: Throwable) { log("OCR init: " + e.toString().take(160)); return "" }
        return try {
            if (!api.init(dataDir().absolutePath, LANGS)) { log("OCR: модель не инициализируется"); "" }
            else { api.setImage(prepare(bmp)); (api.getUTF8Text() ?: "").trim() }
        } catch (e: Throwable) { log("OCR: " + e.toString().take(160)); "" }
        finally { try { api.recycle() } catch (_: Throwable) {} }
    }

    private fun prepare(b: Bitmap): Bitmap {
        val maxSide = 2200
        val m = maxOf(b.width, b.height)
        var out = b
        if (m > maxSide) {
            val k = maxSide.toFloat() / m
            out = Bitmap.createScaledBitmap(b, maxOf(1, (b.width * k).toInt()), maxOf(1, (b.height * k).toInt()), true)
        }
        if (out.config != Bitmap.Config.ARGB_8888) { val c = out.copy(Bitmap.Config.ARGB_8888, false); if (c != null) out = c }
        return out
    }
}
