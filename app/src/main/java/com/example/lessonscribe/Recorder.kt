package com.example.lessonscribe

import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AutomaticGainControl
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

class Recorder(val day: String, val idx: Int) {
    @Volatile var stop = false
    private val sr = 16000
    private val frame = 480

    fun run() {
        val minBuf = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) return
        val ar = try {
            AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, sr,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf * 2, sr * 2))
        } catch (e: Exception) { return }
        if (ar.state != AudioRecord.STATE_INITIALIZED) { ar.release(); return }
        try {
            if (AutomaticGainControl.isAvailable())
                AutomaticGainControl.create(ar.audioSessionId)?.enabled = true
        } catch (e: Exception) {}
        ar.startRecording()
        val buf = ShortArray(frame)
        var gain = 3.0; var floor = 300.0
        var active = false; var voiced = 0; var silence = 0; var segStart = 0L
        val seg = ArrayList<ShortArray>()
        val pre = ArrayDeque<ShortArray>()
        var carry = ArrayList<ShortArray>(); var carryStart = 0L

        fun flush(force: Boolean) {
            if (seg.isEmpty()) return
            if (seg.size * 0.03 < 6 && !force) { carry = ArrayList(seg); carryStart = segStart }
            else { writeWav(File(Store.queue(), "${day}_${idx}_${segStart}.wav"), seg) }
            seg.clear()
        }

        while (!stop) {
            val n = ar.read(buf, 0, frame)
            if (n <= 0) continue
            var sum = 0.0
            for (i in 0 until n) { val v = buf[i].toDouble(); sum += v * v }
            val rms = sqrt(sum / n)
            if (rms > 60) gain += 0.08 * ((2500.0 / rms).coerceIn(3.0, 15.0) - gain)
            val out = ShortArray(n) { i -> (buf[i] * gain).toInt().coerceIn(-32768, 32767).toShort() }
            var s2 = 0.0
            for (v in out) { val d = v.toDouble(); s2 += d * d }
            val rms2 = sqrt(s2 / n)
            val speech = rms2 > maxOf(floor * 3.5, 260.0)
            floor = if (!speech) 0.995 * floor + 0.005 * rms2 else floor + 0.0002 * (rms2 - floor)
            if (!active) {
                pre.addLast(out); if (pre.size > 5) pre.removeFirst()
                voiced = if (speech) voiced + 1 else 0
                if (voiced >= 4) {
                    active = true; silence = 0
                    if (carry.isNotEmpty()) { seg.addAll(carry); segStart = carryStart; carry = ArrayList() }
                    else segStart = System.currentTimeMillis() - pre.size * 30L
                    seg.addAll(pre); pre.clear()
                }
            } else {
                seg.add(out)
                silence = if (speech) 0 else silence + 1
                if (silence >= 50 || seg.size * 0.03 >= 150) { flush(false); active = false; voiced = 0 }
            }
        }
        if (active) flush(true)
        if (carry.isNotEmpty()) { seg.addAll(carry); segStart = carryStart; carry = ArrayList(); flush(true) }
        try { ar.stop() } catch (e: Exception) {}
        ar.release()
    }

    private fun writeWav(f: File, seg: List<ShortArray>) {
        val dataLen = seg.sumOf { it.size } * 2
        RandomAccessFile(f, "rw").use { r ->
            r.setLength(0)
            fun le(v: Int) { r.write(v and 0xff); r.write((v shr 8) and 0xff); r.write((v shr 16) and 0xff); r.write((v shr 24) and 0xff) }
            r.writeBytes("RIFF"); le(36 + dataLen); r.writeBytes("WAVE")
            r.writeBytes("fmt "); le(16)
            r.write(1); r.write(0); r.write(1); r.write(0)
            le(sr); le(sr * 2); r.write(2); r.write(0); r.write(16); r.write(0)
            r.writeBytes("data"); le(dataLen)
            val bb = ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN)
            for (a in seg) for (v in a) { bb.clear(); bb.putShort(v); r.write(bb.array()) }
        }
    }
}
