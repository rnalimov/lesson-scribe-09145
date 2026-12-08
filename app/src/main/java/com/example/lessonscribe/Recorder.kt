package com.example.lessonscribe

import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import java.io.File
import org.json.JSONObject
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

class Recorder(val day: String, val idx: Int, val kind: String = "lesson") {
    @Volatile var stop = false
    private val sr = 48000
    private val frame = 1440             // 30 мс кадр
    private val segMaxSec = 240.0       // потолок: 23 МиБ в 48 кГц (< 25 МиБ Groq), после to16k ~7 МиБ
    private val segMinSec = 100.0       // по паузе не режем раньше — Whisper видит 1–5 минут
    private val segHardMinSec = 25.0    // короче — только при принудительной остановке
    private val closeSilentFrames = 100 // 3 с паузы — кандидат на закрытие
    private val longSilentFrames = 600  // 18 с тишины — закрываем даже короткий сегмент
    private val segMaxBytes = 22L * 1024 * 1024
    private val silenceRms = 25.0      // ниже — тишина/гул, не пишем
    private val speechRmsOn = 70.0     // выше — началась речь
    private val speechRmsOff = 40.0    // ниже 1.5 с — конец фразы
    private val preGain = 3.0
    private val preMillis = 240         // предбуфер, чтобы не тершать начало фразы

    fun run() {
        val minBuf = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) return
        val ar = try {
            AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, sr,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf * 2, sr * 2))
        } catch (e: Exception) { return }
        if (ar.state != AudioRecord.STATE_INITIALIZED) { ar.release(); return }

        // встроенные шумодавы Android (работают на уровне аудиосистемы, не жрут батарею)
        val sid = ar.audioSessionId
        try { if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(sid)?.enabled = true } catch (e: Exception) {}
        try { if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(sid)?.enabled = true } catch (e: Exception) {}
        try { if (AutomaticGainControl.isAvailable()) AutomaticGainControl.create(sid)?.enabled = true } catch (e: Exception) {}

        ar.startRecording()
        val buf = ShortArray(frame)
        val preFrames = preMillis / (frame * 1000 / sr)
        val pre = ArrayDeque<Pair<ShortArray, Boolean>>(preFrames + 2)
        val seg = ArrayList<ShortArray>()
        var recording = false
        var silentFrames = 0
        var segStart = 0L
        val noiseFloor = doubleArrayOf(100.0)
        val rmsHist = ArrayDeque<Double>(50)      // 1.5 с окно для RMS-тренда

        fun flush(force: Boolean) {
            if (seg.isEmpty()) return
            val dur = seg.size * 0.03
            if (dur < segHardMinSec && !force) return          // копить дальше, не теряя начало
            if (dur < 2.0) { seg.clear(); return }             // совсем мусор — даже при остановке
            writeWav(File(Store.queue(), "${day}_${idx}_${segStart}.wav"), seg)
            Store.addFrag(JSONObject().put("id", "${day}_${idx}_${segStart}").put("day", day)
                .put("idx", idx).put("start", segStart).put("dur", Math.round(dur).toInt())
                .put("status", "шумоподавление").put("pct", 0).put("text", "").put("file", "").put("kind", kind))
            seg.clear()
        }

        var hpIn = 0.0; var hpOut = 0.0
        while (!stop) {
            val n = ar.read(buf, 0, frame)
            if (n <= 0) continue
            for (i in 0 until n) {
                var v = buf[i].toDouble() * preGain
                val hp = 0.96 * (hpOut + v - hpIn); hpIn = v; hpOut = hp
                v = 32767.0 * Math.tanh(hp / 32767.0)
                buf[i] = v.toInt().coerceIn(-32768, 32767).toShort()
            }
            var sum = 0.0
            for (i in 0 until n) { val v = buf[i].toDouble(); sum += v * v }
            val rms = sqrt(sum / n)

            // адаптивный порог: следим за «полом» шума класса
            if (rms < noiseFloor[0] * 3) {
                noiseFloor[0] = 0.995 * noiseFloor[0] + 0.005 * rms
            }
            rmsHist.addLast(rms)
            if (rmsHist.size > 50) rmsHist.removeFirst()
            val trendAvg = if (rmsHist.isEmpty()) 0.0 else rmsHist.sum() / rmsHist.size
            val isVoice = rms > maxOf(speechRmsOn, noiseFloor[0] * 1.5) ||
                         (rms > speechRmsOff && trendAvg > maxOf(noiseFloor[0] * 1.2, speechRmsOff * 0.6))

            if (!recording) {
                pre.addLast(Pair(buf.copyOf(), isVoice))
                if (pre.size > preFrames) pre.removeFirst()
                if (isVoice) {
                    recording = true
                    segStart = System.currentTimeMillis() - pre.size * (frame * 1000 / sr)
                    for (p in pre) seg.add(p.first)
                    pre.clear()
                    silentFrames = 0
                }
            } else {
                seg.add(buf.copyOf())
                silentFrames = if (isVoice) 0 else silentFrames + 1
                val segDur = seg.size * 0.03
                val segBytes = seg.size.toLong() * frame * 2
                if (segDur >= segMaxSec || segBytes >= segMaxBytes) {
                    flush(true)                                 // потолок по времени/размеру
                    recording = false; silentFrames = 0
                } else if (silentFrames >= closeSilentFrames) {
                    if (segDur >= segMinSec ||
                        (silentFrames >= longSilentFrames && segDur >= segHardMinSec)) {
                        flush(false)                            // пауза достаточная, сегмент накоплен
                        recording = false; silentFrames = 0
                    }
                    // иначе: короткая фраза в паузе — просто ждём продолжения
                }
            }
        }

        if (recording) flush(true)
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
            var peak = 0
            for (a in seg) for (v in a) { val av = if (v < 0) -v.toInt() else v.toInt(); if (av > peak) peak = av }
            val norm = if (peak > 0) minOf(8.0, 30000.0 / peak) else 1.0
            for (a in seg) for (v in a) { bb.clear(); bb.putShort((v * norm).toInt().coerceIn(-32768, 32767).toShort()); r.write(bb.array()) }
        }
    }
}
