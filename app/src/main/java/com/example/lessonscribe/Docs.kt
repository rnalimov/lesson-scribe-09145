package com.example.lessonscribe

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.media.ExifInterface
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream

/** Извлечение текста из PDF / DOCX / PPTX / TXT и OCR фотографий. */
object Docs {
    class Res(val name: String, val text: String, val note: String)

    fun displayName(c: Context, uri: Uri): String {
        try {
            c.contentResolver.query(uri, null, null, null, null)?.use { cur ->
                val i = cur.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (i >= 0 && cur.moveToFirst()) { val n = cur.getString(i); if (!n.isNullOrEmpty()) return n }
            }
        } catch (e: Exception) { }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "файл"
    }

    fun extract(c: Context, uri: Uri, log: (String) -> Unit): Res {
        val name = displayName(c, uri)
        val mime = (c.contentResolver.getType(uri) ?: "").lowercase()
        val low = name.lowercase()
        val bytes = try { c.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: ByteArray(0) } catch (e: Exception) { ByteArray(0) }
        if (bytes.isEmpty()) return Res(name, "", "файл пуст или недоступен")
        if (bytes.size > 25 * 1024 * 1024) return Res(name, "", "файл больше 25 МБ")
        return try {
            when {
                low.endsWith(".pdf") || mime == "application/pdf" -> pdf(c, uri, bytes, name, log)
                low.endsWith(".docx") -> Res(name, docx(bytes), "Word")
                low.endsWith(".pptx") -> Res(name, pptx(bytes), "PowerPoint")
                low.endsWith(".doc") || low.endsWith(".ppt") -> Res(name, "", "старый формат .doc/.ppt не читается — пересохрани в .docx/.pptx")
                mime.startsWith("image/") || low.endsWith(".jpg") || low.endsWith(".jpeg") || low.endsWith(".png") || low.endsWith(".webp") -> image(c, uri, name, log)
                mime.startsWith("text/") || low.endsWith(".txt") || low.endsWith(".md") || low.endsWith(".csv") -> Res(name, String(bytes, Charsets.UTF_8).trim(), "текст")
                else -> Res(name, "", "формат не поддерживается ($mime)")
            }
        } catch (e: Exception) { Res(name, "", "ошибка чтения: " + (e.message ?: e.javaClass.simpleName)) }
    }

    private fun pdf(c: Context, uri: Uri, bytes: ByteArray, name: String, log: (String) -> Unit): Res {
        var text = ""
        try {
            val doc = PDDocument.load(bytes)
            try { val st = PDFTextStripper(); st.sortByPosition = true; text = st.getText(doc) } finally { try { doc.close() } catch (_: Exception) {} }
        } catch (e: Exception) { log("PDF: " + (e.message ?: e.javaClass.simpleName)) }
        if (text.trim().length >= 40) return Res(name, text.trim(), "PDF, текстовый слой")
        log("PDF без текста — распознаю страницы…")
        val sb = StringBuilder()
        var pfd: ParcelFileDescriptor? = null
        try {
            pfd = c.contentResolver.openFileDescriptor(uri, "r")
            if (pfd != null) {
                val r = PdfRenderer(pfd)
                val n = minOf(r.pageCount, 8)
                for (i in 0 until n) {
                    val page = r.openPage(i)
                    val k = minOf(3f, 2000f / maxOf(page.width, page.height))
                    val bmp = Bitmap.createBitmap(maxOf(1, (page.width * k).toInt()), maxOf(1, (page.height * k).toInt()), Bitmap.Config.ARGB_8888)
                    bmp.eraseColor(Color.WHITE)
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    page.close()
                    val t = Ocr.recognize(bmp, log)
                    bmp.recycle()
                    if (t.isNotEmpty()) sb.append("--- стр. ").append(i + 1).append(" ---\n").append(t).append("\n")
                    log("OCR страницы " + (i + 1) + "/" + n)
                }
                r.close()
            }
        } catch (e: Exception) { log("PDF OCR: " + (e.message ?: e.javaClass.simpleName)) }
        finally { try { pfd?.close() } catch (_: Exception) {} }
        return Res(name, sb.toString().trim(), "PDF, OCR")
    }

    private fun unzip(bytes: ByteArray): Map<String, ByteArray> {
        val out = HashMap<String, ByteArray>()
        ZipInputStream(bytes.inputStream()).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                if (!e.isDirectory) { val bos = ByteArrayOutputStream(); z.copyTo(bos, 65536); out[e.name] = bos.toByteArray() }
                z.closeEntry()
            }
        }
        return out
    }

    private fun unesc(s: String): String = s.replace("&lt;", "<").replace("&gt;", ">")
        .replace("&quot;", "\"").replace("&apos;", "'").replace("&#10;", "\n").replace("&amp;", "&")

    private fun runs(xml: String, tag: String): String {
        val re = Regex("<" + tag + "(?:\\s[^>]*)?>(.*?)</" + tag + ">", RegexOption.DOT_MATCHES_ALL)
        return re.findAll(xml).map { unesc(it.groupValues[1]) }.joinToString("")
    }

    private fun docx(bytes: ByteArray): String {
        val xml = unzip(bytes)["word/document.xml"]?.toString(Charsets.UTF_8) ?: return ""
        val sb = StringBuilder()
        for (para in xml.split("</w:p>")) { val t = runs(para, "w:t"); if (t.isNotBlank()) sb.append(t.trim()).append("\n") }
        return sb.toString().trim()
    }

    private fun pptx(bytes: ByteArray): String {
        val files = unzip(bytes)
        val slides = files.keys.filter { it.matches(Regex("ppt/slides/slide\\d+\\.xml")) }
            .sortedBy { it.substringAfterLast('/').filter { ch -> ch.isDigit() }.toIntOrNull() ?: 0 }
        val sb = StringBuilder()
        for ((i, s) in slides.withIndex()) {
            val xml = files[s]?.toString(Charsets.UTF_8) ?: continue
            sb.append("--- слайд ").append(i + 1).append(" ---\n")
            for (p in xml.split("</a:p>")) { val t = runs(p, "a:t"); if (t.isNotBlank()) sb.append(t.trim()).append("\n") }
            sb.append("\n")
        }
        return sb.toString().trim()
    }

    private fun image(c: Context, uri: Uri, name: String, log: (String) -> Unit): Res {
        val bmp = decode(c, uri) ?: return Res(name, "", "не удалось открыть изображение")
        log("распознаю фото…")
        val t = Ocr.recognize(bmp, log)
        try { bmp.recycle() } catch (_: Exception) {}
        return Res(name, t, if (t.isEmpty()) "фото: текст не распознан" else "фото → OCR")
    }

    fun decode(c: Context, uri: Uri): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        try { c.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) } } catch (e: Exception) { }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 3000) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 }
        val b = try { c.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) } } catch (e: Exception) { null } ?: return null
        return try {
            val ex = c.contentResolver.openInputStream(uri)?.use { ExifInterface(it) }
            val o = ex?.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) ?: ExifInterface.ORIENTATION_NORMAL
            val deg = when (o) { ExifInterface.ORIENTATION_ROTATE_90 -> 90f; ExifInterface.ORIENTATION_ROTATE_180 -> 180f; ExifInterface.ORIENTATION_ROTATE_270 -> 270f; else -> 0f }
            if (deg == 0f) b else {
                val m = Matrix(); m.postRotate(deg)
                val r = Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true)
                if (r != b) b.recycle()
                r
            }
        } catch (e: Exception) { b }
    }
}
