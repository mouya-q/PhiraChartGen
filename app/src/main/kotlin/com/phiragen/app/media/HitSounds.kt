package com.phiragen.app.media

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import com.phiragen.core.chart.NoteType
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * 预览用的打击音效.
 * 没有使用任何游戏的原版音频, 三种音效都由程序合成, 听感参考常见节奏游戏的清脆打击声:
 * 点击是短促的 "啪", 拖动更轻更高, 滑动带一个上扬的 "嗖" 尾音
 */
class HitSounds(context: Context) {
    private val pool: SoundPool = SoundPool.Builder()
        .setMaxStreams(24)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_GAME)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build(),
        )
        .build()
    private val ids = IntArray(3)
    private val ready = BooleanArray(3)

    var volume: Float = 0.9f

    init {
        val dir = File(context.cacheDir, "hitsounds").apply { mkdirs() }
        val files = listOf("tap" to synthTap(), "drag" to synthDrag(), "flick" to synthFlick())
        pool.setOnLoadCompleteListener { _, sampleId, status ->
            if (status == 0) for (i in ids.indices) if (ids[i] == sampleId) ready[i] = true
        }
        for ((i, f) in files.withIndex()) {
            val file = File(dir, f.first + "-v1.wav")
            if (!file.exists() || file.length() < 100) file.writeBytes(toWav(f.second))
            ids[i] = pool.load(file.absolutePath, 1)
        }
    }

    /** 播放一个音符的打击音, 长按只在头部发声 */
    fun play(type: NoteType, gain: Float = 1f) {
        val i = when (type) {
            NoteType.TAP, NoteType.HOLD -> 0
            NoteType.DRAG -> 1
            NoteType.FLICK -> 2
        }
        if (!ready[i]) return
        val v = (volume * gain).coerceIn(0f, 1f)
        pool.play(ids[i], v, v, 1, 0, 1f)
    }

    fun release() {
        pool.release()
    }

    companion object {
        private const val RATE = 44100

        /** 固定种子的噪声, 保证每次合成结果一致 */
        private class Noise {
            private var seed = 20260101
            fun next(): Double {
                seed = seed * 1664525 + 1013904223
                return ((seed ushr 8) / 8388608.0) - 1.0
            }
        }

        private fun synthTap(): ShortArray {
            val n = (0.13 * RATE).toInt()
            val noise = Noise()
            val out = DoubleArray(n)
            var prev = 0.0
            var phase = 0.0
            for (i in 0 until n) {
                val t = i.toDouble() / RATE
                val g = noise.next()
                val hp = g - prev
                prev = g
                // 高频噪声构成清脆的起音, 正弦扫频构成短促的 "啪", 低频一点点厚度
                val snap = 0.55 * hp * exp(-t * 70.0)
                phase += 2 * PI * (900.0 + 1100.0 * exp(-t * 55.0)) / RATE
                val body = 0.55 * sin(phase) * exp(-t * 38.0)
                val thump = 0.22 * sin(2 * PI * 210.0 * t) * exp(-t * 45.0)
                out[i] = (snap + body + thump) * min(1.0, t / 0.0006)
            }
            return normalize(out, 0.9)
        }

        private fun synthDrag(): ShortArray {
            val n = (0.085 * RATE).toInt()
            val noise = Noise()
            val out = DoubleArray(n)
            var prev = 0.0
            for (i in 0 until n) {
                val t = i.toDouble() / RATE
                val g = noise.next()
                val hp = g - prev
                prev = g
                val tick = 0.35 * hp * exp(-t * 110.0)
                val tone = 0.6 * sin(2 * PI * 2500.0 * t) * exp(-t * 60.0)
                out[i] = (tick + tone) * min(1.0, t / 0.0005)
            }
            return normalize(out, 0.6)
        }

        private fun synthFlick(): ShortArray {
            val n = (0.16 * RATE).toInt()
            val noise = Noise()
            val out = DoubleArray(n)
            var prev = 0.0
            var phase = 0.0
            var lp = 0.0
            for (i in 0 until n) {
                val t = i.toDouble() / RATE
                val g = noise.next()
                val hp = g - prev
                prev = g
                lp += 0.35 * (hp - lp)
                val slap = 0.6 * hp * exp(-t * 60.0)
                // 上扬的音高, 模拟 "嗖" 的一下
                phase += 2 * PI * (1300.0 + 1700.0 * (t / 0.16)) / RATE
                val swoosh = 0.45 * sin(phase) * exp(-t * 22.0)
                val air = 0.5 * lp * exp(-t * 30.0)
                val body = 0.4 * sin(2 * PI * 520.0 * t) * exp(-t * 50.0)
                out[i] = (slap + swoosh + air + body) * min(1.0, t / 0.0006)
            }
            return normalize(out, 0.9)
        }

        private fun normalize(x: DoubleArray, peak: Double): ShortArray {
            var m = 1e-9
            for (v in x) m = max(m, kotlin.math.abs(v))
            return ShortArray(x.size) { (x[it] / m * peak * 32767.0).toInt().coerceIn(-32768, 32767).toShort() }
        }

        private fun toWav(pcm: ShortArray): ByteArray {
            val data = ByteBuffer.allocate(pcm.size * 2).order(ByteOrder.LITTLE_ENDIAN)
            for (s in pcm) data.putShort(s)
            val bos = ByteArrayOutputStream()
            val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            h.put("RIFF".toByteArray()); h.putInt(36 + pcm.size * 2); h.put("WAVE".toByteArray())
            h.put("fmt ".toByteArray()); h.putInt(16); h.putShort(1); h.putShort(1)
            h.putInt(RATE); h.putInt(RATE * 2); h.putShort(2); h.putShort(16)
            h.put("data".toByteArray()); h.putInt(pcm.size * 2)
            bos.write(h.array())
            bos.write(data.array())
            return bos.toByteArray()
        }
    }
}
