package com.example.lessonscribe

import android.content.Context
import java.io.File
import java.util.concurrent.TimeUnit

object RnNoise {
    private var loaded = false
    private var failed = false
    private var bin: File? = null

    fun init(ctx: Context) {
        try {
            val nl = File(ctx.applicationInfo.nativeLibraryDir, "librnnoise.so")
            if (!nl.exists()) { loaded = false; return }
            if (!nl.canExecute()) nl.setExecutable(true)
            bin = nl; loaded = true; failed = false
        } catch (e: Exception) { loaded = false }
    }

    fun available(): Boolean = loaded && !failed

    fun enhance(src: File): File? {
        if (!loaded || failed) return null
        val b = bin ?: return null
        val out = File(src.parentFile, "rn_" + src.name)
        return try {
            val p = ProcessBuilder(listOf(b.absolutePath, src.absolutePath, out.absolutePath))
                .redirectOutput(ProcessBuilder.Redirect.to(File("/dev/null")))
                .redirectError(ProcessBuilder.Redirect.to(File("/dev/null")))
                .start()
            val done = p.waitFor(20, TimeUnit.SECONDS)
            if (!done) { p.destroyForcibly(); failed = true; return null }
            if (p.exitValue() != 0) { failed = true; return null }
            if (out.exists() && out.length() > 1000) out else { failed = true; null }
        } catch (e: Exception) { failed = true; null }
    }
}
