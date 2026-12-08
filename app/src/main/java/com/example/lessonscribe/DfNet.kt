package com.example.lessonscribe

import android.content.Context
import java.io.File
import java.util.concurrent.TimeUnit

object DfNet {
    private var loaded = false
    private var bin: File? = null
    private var modelDir: File? = null
    private var failed = false

    fun init(ctx: Context) {
        try {
            val nl = File(ctx.applicationInfo.nativeLibraryDir, "libdfnet.so")
            if (!nl.exists()) { loaded = false; return }
            val md = File(ctx.filesDir, "dfmodel")
            val has = (ctx.assets.list("dfmodel") ?: emptyArray()).isNotEmpty()
            if (!has) { loaded = false; return }
            if (!md.exists()) copyAssets(ctx, "dfmodel", md)
            bin = nl; modelDir = md; loaded = true
        } catch (e: Exception) { loaded = false }
    }

    fun available(): Boolean = loaded

    private fun copyAssets(ctx: Context, path: String, dst: File) {
        val list = ctx.assets.list(path) ?: return
        if (list.isEmpty()) {
            dst.parentFile?.mkdirs()
            ctx.assets.open(path).use { ins -> dst.outputStream().use { ins.copyTo(it) } }
        } else {
            dst.mkdirs()
            for (n in list) copyAssets(ctx, "$path/$n", File(dst, n))
        }
    }

    fun enhance(src: File): File? {
        if (!loaded || failed) return null
        val b = bin ?: return null
        val md = modelDir ?: return null
        val outDir = File(src.parentFile, "df"); outDir.mkdirs()
        val variants = listOf(
            listOf(b.absolutePath, "--model-base-dir", md.absolutePath, src.absolutePath, "-o", outDir.absolutePath),
            listOf(b.absolutePath, "-m", md.absolutePath, src.absolutePath, "-o", outDir.absolutePath),
            listOf(b.absolutePath, src.absolutePath, "-o", outDir.absolutePath)
        )
        for (cmd in variants) {
            try {
                val p = ProcessBuilder(cmd).redirectErrorStream(true).start()
                val done = p.waitFor(60, TimeUnit.SECONDS)
                if (!done || p.exitValue() != 0) { p.destroyForcibly(); continue }
                val produced = outDir.listFiles()?.firstOrNull { it.name.endsWith(".wav") && it.length() > 1000 }
                if (produced != null) return produced
            } catch (e: Exception) { continue }
        }
        failed = true
        return null
    }
}
