package com.example.lessonscribe

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

object AudioUtil {
    fun to16k(src: File): File {
        val bytes = src.readBytes()
        if (bytes.size < 44) return src
        val sr = ByteBuffer.wrap(bytes, 24, 4).order(ByteOrder.LITTLE_ENDIAN).int
        if (sr == 16000) return src
        val factor = sr / 16000
        if (factor < 1) return src
        val n = (bytes.size - 44) / 2
        val inS = ShortArray(n) { ByteBuffer.wrap(bytes, 44 + it * 2, 2).order(ByteOrder.LITTLE_ENDIAN).short }
        val m = n / factor
        val outS = ShortArray(m) { i ->
            var s = 0
            for (k in 0 until factor) s += inS[i * factor + k]
            (s / factor).toShort()
        }
        val dst = File(src.parentFile, "16k_" + src.name)
        RandomAccessFile(dst, "rw").use { w ->
            w.setLength(0)
            fun le(v: Int) { w.write(v and 0xff); w.write((v shr 8) and 0xff); w.write((v shr 16) and 0xff); w.write((v shr 24) and 0xff) }
            val dl = outS.size * 2
            w.writeBytes("RIFF"); le(36 + dl); w.writeBytes("WAVE")
            w.writeBytes("fmt "); le(16); w.write(1); w.write(0); w.write(1); w.write(0)
            le(16000); le(32000); w.write(2); w.write(0); w.write(16); w.write(0)
            w.writeBytes("data"); le(dl)
            val bb = ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN)
            for (v in outS) { bb.clear(); bb.putShort(v); w.write(bb.array()) }
        }
        return dst
    }
}
