package com.example.lessonscribe

import android.content.Context
import java.io.File
import java.util.concurrent.TimeUnit

object RnNoise {
    private var loaded = false
    private var bin: File? = null
    private var failed = false

    fun init(ctx: Context) {
        try {
            val nl = File(ctx.applicationInfo.nativeLibraryDir, "librnnoise.so")
            loaded = nl.exists()
            if (loaded) bin = nl
        } catch (e: Exception) { loaded = false }
    }

    fun available(): Boolean = loaded

    fun enhance(src: File): File? {
        if (!loaded || failed) return null
        val b = bin ?: return null
        val out = File(src.parentFile, "rn_" + src.name)
        return try {
            val p = ProcessBuilder(listOf(b.absolutePath, src.absolutePath, out.absolutePath))
                .redirectErrorStream(true).start()
            val done = p.waitFor(45, TimeUnit.SECONDS)
            if (!done || p.exitValue() != 0) { p.destroyForcibly(); failed = true; return null }
            if (out.exists() && out.length() > 1000) out else null
        } catch (e: Exception) { null }
    }
}
