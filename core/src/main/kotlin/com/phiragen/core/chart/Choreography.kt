package com.phiragen.core.chart

import com.phiragen.core.audio.AnalysisResult
import com.phiragen.core.audio.Stats
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** 一段连续的参数变化, 位置以谱面拍为单位 */
class Seg(val start: Double, val end: Double, val from: Double, val to: Double, val easing: Int)

object Ease {
    /** 缓动编号与 RPE 一致: 1 线性, 2 正弦出, 3 正弦入, 4 二次出, 6 正弦入出, 8 三次出, 9 三次入, 18 圆形出, 20 回弹出, 24 弹性出, 26 弹跳出 */
    fun apply(type: Int, u: Double): Double = when (type) {
        2 -> sin(u * PI / 2)
        3 -> 1 - cos(u * PI / 2)
        4 -> 1 - (1 - u) * (1 - u)
        6 -> 0.5 - cos(PI * u) / 2
        8 -> 1 - (1 - u) * (1 - u) * (1 - u)
        9 -> u * u * u
        18 -> sqrt(max(0.0, 1 - (u - 1) * (u - 1)))
        20 -> 1 + 2.70158 * (u - 1) * (u - 1) * (u - 1) + 1.70158 * (u - 1) * (u - 1)
        24 -> if (u <= 0) 0.0 else if (u >= 1) 1.0 else Math.pow(2.0, -10 * u) * sin((u * 10 - 0.75) * (2 * PI / 3)) + 1
        26 -> outBounce(u)
        else -> u
    }

    private fun outBounce(x: Double): Double {
        val n1 = 7.5625
        val d1 = 2.75
        var u = x
        return if (u < 1 / d1) n1 * u * u
        else if (u < 2 / d1) { u -= 1.5 / d1; n1 * u * u + 0.75 }
        else if (u < 2.5 / d1) { u -= 2.25 / d1; n1 * u * u + 0.9375 }
        else { u -= 2.625 / d1; n1 * u * u + 0.984375 }
    }
}

/** 单个参数的随时间变化, 由首尾相接的 Seg 组成 */
class Channel(initial: Double) {
    val segs = ArrayList<Seg>()
    var cursor = 0.0
        private set
    var value = initial
        private set

    fun to(beat: Double, v: Double, easing: Int = 6) {
        if (beat <= cursor + 1e-9) return
        segs.add(Seg(cursor, beat, value, v, easing))
        cursor = beat
        value = v
    }

    fun hold(beat: Double) = to(beat, value, 1)

    fun finish(end: Double) {
        if (cursor < end) hold(end)
    }

    fun at(beat: Double): Double {
        if (segs.isEmpty()) return value
        if (beat <= segs.first().start) return segs.first().from
        if (beat >= segs.last().end) return segs.last().to
        // 各段首尾相接, 二分查找第一个结束位置大于 beat 的段
        var lo = 0
        var hi = segs.size - 1
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (segs[mid].end <= beat) lo = mid + 1 else hi = mid
        }
        val s = segs[lo]
        val u = (beat - s.start) / (s.end - s.start)
        return s.from + (s.to - s.from) * Ease.apply(s.easing, u)
    }
}

/** 一条判定线的位置, 旋转, 透明度. 装饰线不承载音符, 只提供视觉效果 */
class Track(x0: Double, y0: Double, alpha0: Double, val carriesNotes: Boolean) {
    val x = Channel(x0)
    val y = Channel(y0)
    val rotation = Channel(0.0)
    val alpha = Channel(alpha0)
    /** 装饰线当前占用到的拍, 用于复用空闲的线 */
    var busyUntil = 0.0

    fun holdAll(beat: Double) {
        if (x.cursor < beat - 1e-9) x.hold(beat)
        if (y.cursor < beat - 1e-9) y.hold(beat)
        if (rotation.cursor < beat - 1e-9) rotation.hold(beat)
        if (alpha.cursor < beat - 1e-9) alpha.hold(beat)
    }
}

enum class PhraseStyle { STEADY, PULSE, SPLIT, SPIN, FLIP90, FLIP180, REVERSE }

/** 乐句最后两拍的小花样 */
enum class Accent { HOP, TILT, SHAKE, MINIFLIP }

/** 某个时间窗口内临时压缩轨道, 用于判定线竖直时避免音符出屏 */
class ScaleWindow(val start: Double, val end: Double, val scale: Double)

/** 8 拍一个乐句, 记录该乐句内承载音符的判定线, 运动风格, 是否反向 (音符从判定线下方来) 与小花样 */
class Phrase(
    val startBeat: Double, val endBeat: Double, val active: List<Int>,
    val style: PhraseStyle, val laneScale: Double, val energy: Double,
    val reverse: Boolean = false,
    val scaleWindows: List<ScaleWindow> = emptyList(),
    val accent: Accent? = null,
) {
    fun scaleAt(beat: Double): Double {
        for (w in scaleWindows) if (beat >= w.start && beat < w.end) return w.scale
        return laneScale
    }
}

class Choreography(val tracks: List<Track>, val phrases: List<Phrase>, val endBeat: Double) {
    val lineCount: Int get() = tracks.size

    fun phraseAt(beat: Double): Phrase {
        val i = if (beat >= 1.0) ((beat - 1.0) / 8.0).toInt() else 0
        return phrases[i.coerceIn(0, phrases.size - 1)]
    }

    /** 轨道按顺序平均分给当前可见的判定线, 保证同一乐句内每条线负责连续的几条轨道 */
    fun lineFor(beat: Double, lane: Int, laneCount: Int): Int {
        val ph = phraseAt(beat)
        return ph.active[lane * ph.active.size / laneCount]
    }

    /** 该线在整个区间内是否都可见 */
    fun activeThrough(line: Int, b0: Double, b1: Double): Boolean {
        val i0 = ((maxOf(b0, 1.0) - 1.0) / 8.0).toInt()
        val i1 = ((maxOf(b1, 1.0) - 1.0) / 8.0).toInt()
        for (i in i0..minOf(i1, phrases.size - 1)) if (line !in phrases[i].active) return false
        return true
    }
}

/** 主线入场方式 */
internal enum class Entrance { FADE, DROP, RISE, SLIDE, SPINIT }

/** 主线离场方式 */
internal enum class Departure { FADE, LIFT, FALL, SLIDE, SPIN }

private class Boundary(val beat: Double, val enter: Boolean, val entrance: Entrance?, val departure: Departure?, val deadline: Double)

/**
 * 判定线编排. 依据玩家谱的统计与手法设计:
 * 一条主线承载绝大多数音符并保持稳定 (每 2 拍倾斜回弹与小幅下沉),
 * 在此基础上穿插真人常用的花样: 入场 (落入, 升起, 滑入, 旋转进入) 与离场, 弹性抖动,
 * 乐句末尾的小花样 (跳起, 倾斜, 抖动, 90 度翻转), 高潮段的大动作 (拆线, 旋转, 90 度与 180 度翻转, 反向),
 * 以及不带音符的装饰线 (节拍闪烁扫线, 呼啸扫线, 回声线, 风车)
 */
object ChoreographyBuilder {
    private const val BASE_Y = -260.0

    private fun tilt(d: Difficulty) = when (d) { Difficulty.EZ -> 1.5; Difficulty.HD -> 2.5; else -> 3.0 }
    private fun dip(d: Difficulty) = when (d) { Difficulty.EZ -> 0.0; Difficulty.HD -> 12.0; Difficulty.IN -> 20.0; Difficulty.AT -> 24.0 }
    private fun decorBudget(d: Difficulty) = when (d) { Difficulty.EZ -> 0; Difficulty.HD -> 2; Difficulty.IN -> 6; Difficulty.AT -> 10 }
    private fun accentChance(d: Difficulty) = when (d) { Difficulty.EZ -> 0.0; Difficulty.HD -> 0.25; Difficulty.IN -> 0.35; Difficulty.AT -> 0.5 }
    private fun accents(d: Difficulty): List<Accent> = when (d) {
        Difficulty.EZ -> emptyList()
        Difficulty.HD -> listOf(Accent.HOP)
        Difficulty.IN -> listOf(Accent.HOP, Accent.TILT, Accent.SHAKE)
        Difficulty.AT -> listOf(Accent.HOP, Accent.TILT, Accent.SHAKE, Accent.MINIFLIP)
    }
    private fun entrances(d: Difficulty): List<Entrance> = when (d) {
        Difficulty.EZ -> listOf(Entrance.FADE)
        Difficulty.HD -> listOf(Entrance.FADE, Entrance.RISE)
        else -> Entrance.values().toList()
    }
    private fun departures(d: Difficulty): List<Departure> = when (d) {
        Difficulty.EZ -> listOf(Departure.FADE)
        Difficulty.HD -> listOf(Departure.FADE, Departure.LIFT)
        else -> Departure.values().toList()
    }
    private val BIG = listOf(PhraseStyle.SPLIT, PhraseStyle.SPIN, PhraseStyle.FLIP90, PhraseStyle.FLIP180, PhraseStyle.REVERSE)

    /** 以整圈为基准的朝向, 避免旋转角度在多个乐句间漂移 */
    private fun baseRot(v: Double) = Math.round(v / 360.0) * 360.0

    /** 主线的基础动作: 每 2 拍倾斜回弹加小幅下沉; 能量高时每拍下沉并带弹性横向抖动. 可只填充 [t0, t1) 的一部分 */
    private fun steady(tr: Track, t0Raw: Double, t1: Double, d: Difficulty, pulse: Boolean) {
        val t0 = max(t0Raw, tr.x.cursor)
        if (t1 <= t0 + 1e-6) return
        val rb = baseRot(tr.rotation.value)
        tr.x.to(t0 + 1, 0.0)
        if (abs(tr.y.value - BASE_Y) > 1.0) tr.y.to(t0 + 1.0, BASE_Y)
        val amp = tilt(d)
        val depth = dip(d) * (if (pulse) 1.25 else 1.0)
        val stride = if (pulse) 1.0 else 2.0
        if (pulse && (d == Difficulty.IN || d == Difficulty.AT)) {
            val w = if (d == Difficulty.IN) 18.0 else 26.0
            var sg = 1.0
            var k = max(t0 + 1.0, tr.x.cursor)
            while (k + 1.0 <= t1 + 1e-9) {
                tr.x.hold(k)
                tr.x.to(k + 0.02, w * sg, 1)
                tr.x.to(k + 0.62, 0.0, 24)
                sg = -sg
                k += 1.0
            }
        }
        tr.x.hold(t1)
        var sgn = 1.0
        var k = max(t0, tr.rotation.cursor)
        while (k + 2.0 <= t1 + 1e-9) {
            // 2 拍一组: 1 拍摆出, 过冲回弹, 归零
            tr.rotation.hold(k)
            tr.rotation.to(k + 1.0, rb + sgn * amp, 4)
            tr.rotation.to(k + 1.625, rb - sgn * amp / 3, 20)
            tr.rotation.to(k + 2.0, rb, 4)
            sgn = -sgn
            k += 2.0
        }
        if (depth > 0) {
            k = max(t0, tr.y.cursor)
            while (k + stride <= t1 + 1e-9) {
                tr.y.hold(k)
                tr.y.to(k + 0.25, BASE_Y - depth, 4)
                tr.y.to(if (pulse) k + stride - 0.1 else k + 1.5, BASE_Y, 4)
                k += stride
            }
        }
        tr.y.hold(t1)
        tr.rotation.hold(t1)
    }

    /** 从屏幕外或透明状态进入基准位置, 入场动作在首个音符前完成 */
    private fun applyEntrance(tr: Track, e: Double, kind: Entrance, rng: Random, deadline: Double): Double {
        val sg = if (rng.nextDouble() < 0.5) 1.0 else -1.0
        val rb = baseRot(tr.rotation.value)
        var sx = 0.0
        var sy = BASE_Y
        var sr = rb
        var motionWhich = ' '
        var motionTarget = 0.0
        var motionEase = 1
        var motionDur = 0.0
        when (kind) {
            Entrance.DROP -> { sy = 700.0; motionWhich = 'y'; motionTarget = BASE_Y; motionEase = 26; motionDur = 2.0 }
            Entrance.RISE -> { sy = -700.0; motionWhich = 'y'; motionTarget = BASE_Y; motionEase = 8; motionDur = 1.5 }
            Entrance.SLIDE -> { sx = sg * 450.0; motionWhich = 'x'; motionTarget = 0.0; motionEase = 2; motionDur = 1.5 }
            Entrance.SPINIT -> { sr = rb + sg * 180.0; motionWhich = 'r'; motionTarget = rb; motionEase = 2; motionDur = 2.0 }
            Entrance.FADE -> Unit
        }
        for ((chan, v) in listOf(tr.x to sx, tr.y to sy, tr.rotation to sr)) {
            chan.hold(max(chan.cursor, e - 0.06))
            chan.to(e, v, 1)
        }
        val a = tr.alpha
        a.hold(max(a.cursor, e))
        if (kind == Entrance.FADE) a.to(e + max(0.4, min(2.0, deadline - e - 0.25)), 255.0, 3) else a.to(e + 0.25, 255.0, 2)
        var end = e
        if (motionWhich != ' ') {
            val chan = when (motionWhich) { 'x' -> tr.x; 'y' -> tr.y; else -> tr.rotation }
            chan.to(e + motionDur, motionTarget, motionEase)
            end = e + motionDur
        }
        end = max(end, a.cursor)
        tr.x.hold(end); tr.y.hold(end); tr.rotation.hold(end)
        a.hold(end)
        return end
    }

    private fun applyDeparture(tr: Track, x: Double, kind: Departure, rng: Random): Double {
        val sg = if (rng.nextDouble() < 0.5) 1.0 else -1.0
        val a = tr.alpha
        tr.x.hold(max(tr.x.cursor, x)); tr.y.hold(max(tr.y.cursor, x)); tr.rotation.hold(max(tr.rotation.cursor, x))
        a.hold(max(a.cursor, x))
        val end: Double
        if (kind == Departure.FADE) {
            end = x + 2.0
            a.to(end, 0.0, 2)
        } else {
            end = x + 2.5
            when (kind) {
                Departure.LIFT -> tr.y.to(end, 700.0, 9)
                Departure.FALL -> tr.y.to(end, -700.0, 9)
                Departure.SLIDE -> tr.x.to(end, sg * 900.0, 9)
                else -> tr.rotation.to(end, tr.rotation.value + sg * 180.0, 9)
            }
            a.hold(end - 0.3)
            a.to(end, 0.0, 2)
        }
        tr.x.hold(end); tr.y.hold(end); tr.rotation.hold(end)
        a.hold(end)
        return end
    }

    /** 乐句最后两拍的小花样, 结束时所有通道回到基准位置. 返回需要压缩轨道的时间窗口 (若有) */
    private fun applyAccent(tr: Track, kind: Accent, b: Double, rng: Random): ScaleWindow? {
        val sg = if (rng.nextDouble() < 0.5) 1.0 else -1.0
        val rb = baseRot(tr.rotation.value)
        tr.x.hold(max(tr.x.cursor, b)); tr.y.hold(max(tr.y.cursor, b)); tr.rotation.hold(max(tr.rotation.cursor, b))
        when (kind) {
            Accent.HOP -> {
                tr.y.to(b + 0.4, BASE_Y + 140.0, 4); tr.y.to(b + 2.0, BASE_Y, 26)
                tr.x.hold(b + 2.0); tr.rotation.hold(b + 2.0)
            }
            Accent.TILT -> {
                tr.rotation.to(b + 0.3, rb + sg * 24.0, 20); tr.rotation.to(b + 2.0, rb, 24)
                tr.x.hold(b + 2.0); tr.y.hold(b + 2.0)
            }
            Accent.SHAKE -> {
                val amp = 24.0
                for (k in 0 until 7) {
                    val f = 1.0 - k / 7.0
                    tr.x.to(b + 0.25 * (k + 1), if (k % 2 == 0) amp * f else -amp * f, 4)
                    tr.y.to(b + 0.25 * (k + 1), BASE_Y + (if (k % 2 == 1) 10.0 * f else -10.0 * f), 4)
                }
                tr.x.to(b + 2.0, 0.0, 4); tr.y.to(b + 2.0, BASE_Y, 4); tr.rotation.hold(b + 2.0)
            }
            Accent.MINIFLIP -> {
                tr.rotation.to(b + 0.3, rb + sg * 90.0, 20); tr.rotation.hold(b + 1.25); tr.rotation.to(b + 2.0, rb, 8)
                tr.y.to(b + 0.3, -40.0, 20); tr.y.hold(b + 1.25); tr.y.to(b + 2.0, BASE_Y, 8)
                tr.x.to(b + 0.3, 0.0, 20); tr.x.hold(b + 2.0)
                return ScaleWindow(b + 0.2, b + 1.8, 0.7)
            }
        }
        return null
    }

    fun build(
        a: AnalysisResult, p: DifficultyProfile, phi: Double, beatSec: Double, durationSec: Double,
        bpm: Double, rng: Random, toBeat: (Double) -> Double, noteBeats: DoubleArray,
        guidance: Guidance = Guidance.NONE,
    ): Choreography {
        val d = p.difficulty
        val endBeat0 = toBeat(durationSec) + 8.0
        val n = ceil((endBeat0 - 1.0) / 8.0).toInt().coerceAtLeast(1)
        val p90 = Stats.percentile(a.rms, 90.0) + 1e-9
        val energies = DoubleArray(n) { i ->
            val s = phi + 8 * i * beatSec
            val f0 = a.frameAt(s)
            val f1 = maxOf(f0 + 1, minOf(a.frameCount, ((s + 8 * beatSec) * a.fps).toInt()))
            var sum = 0.0
            for (f in f0 until f1) sum += a.rms[f]
            (sum / (f1 - f0)) / p90
        }
        val main = Track(0.0, BASE_Y, 0.0, true)
        val split = Track(0.0, BASE_Y, 0.0, true)
        val phrases = ArrayList<Phrase>()

        // 音符分组 (间隔不少于 10 拍视为一组) 与入场, 离场安排
        val nb = noteBeats.sortedArray()
        val groups = ArrayList<DoubleArray>()
        for (b in nb) {
            if (groups.isNotEmpty() && b - groups.last()[1] < 10.0) groups.last()[1] = b else groups.add(doubleArrayOf(b, b))
        }
        val boundary = ArrayList<Boundary>()
        val enterKinds = entrances(d)
        val leaveKinds = departures(d)
        for (g in groups) {
            val e = g[0] - 4.0
            if (e >= 1.5) boundary.add(Boundary(e, true, enterKinds[rng.nextInt(enterKinds.size)], null, g[0]))
            else boundary.add(Boundary(max(1.0, g[0] - 2.5), true, Entrance.FADE, null, g[0]))
            boundary.add(Boundary(g[1] + 1.0, false, null, leaveKinds[rng.nextInt(leaveKinds.size)], 0.0))
        }
        boundary.sortBy { it.beat }

        var bag = ArrayList<PhraseStyle>()
        var sincePiece = 9
        var dir = 1.0
        val high = d == Difficulty.IN || d == Difficulty.AT
        for (i in 0 until n) {
            val t0 = 1.0 + 8 * i
            val t1 = t0 + 8
            val e = energies[i]
            val cue = guidance.phrases[i]
            val evs = boundary.filter { it.beat >= t0 && it.beat < t1 }
            var style = PhraseStyle.STEADY
            var active = listOf(0)
            var scale = 1.0
            var reverse = false
            val windows = ArrayList<ScaleWindow>()
            var accent: Accent? = null
            val eligible = (high || (d == Difficulty.HD && e > 0.9)) && sincePiece >= (if (d == Difficulty.AT) 2 else 3) && evs.isEmpty()
            val wanted = cue?.style
            if (wanted != null) {
                style = when {
                    wanted in BIG -> if (eligible && (high || wanted == PhraseStyle.FLIP90)) wanted else if (d != Difficulty.EZ) PhraseStyle.PULSE else PhraseStyle.STEADY
                    wanted == PhraseStyle.PULSE -> if (d != Difficulty.EZ) PhraseStyle.PULSE else PhraseStyle.STEADY
                    else -> PhraseStyle.STEADY
                }
            } else if (eligible && e > 0.75 && rng.nextDouble() < 0.7) {
                if (bag.isEmpty()) {
                    bag = ArrayList(BIG.filter { high || it == PhraseStyle.FLIP90 })
                    bag.shuffle(rng)
                }
                style = bag.removeAt(bag.size - 1)
            } else if (e > 0.6 && d != Difficulty.EZ) {
                style = PhraseStyle.PULSE
            }
            if (style == PhraseStyle.REVERSE && e < 0.7 && wanted == null) style = PhraseStyle.PULSE
            dir = -dir
            when (style) {
                PhraseStyle.STEADY, PhraseStyle.PULSE -> {
                    var cur = t0
                    for (ev in evs) {
                        steady(main, cur, if (ev.enter) ev.beat - 0.06 else ev.beat, d, style == PhraseStyle.PULSE)
                        cur = if (ev.enter) applyEntrance(main, ev.beat, ev.entrance!!, rng, ev.deadline) else applyDeparture(main, ev.beat, ev.departure!!, rng)
                    }
                    if (evs.isEmpty() && d != Difficulty.EZ && e > 0.5 && t1 - cur >= 4.0 && rng.nextDouble() < accentChance(d)) {
                        val list = accents(d)
                        accent = list[rng.nextInt(list.size)]
                    }
                    if (accent != null) {
                        steady(main, cur, t1 - 2.0, d, style == PhraseStyle.PULSE)
                        applyAccent(main, accent, t1 - 2.0, rng)?.let { windows.add(it) }
                    } else {
                        steady(main, cur, t1, d, style == PhraseStyle.PULSE)
                    }
                    sincePiece++
                }
                PhraseStyle.SPLIT -> {
                    active = listOf(0, 1)
                    val off = if (d == Difficulty.AT) 300.0 else 260.0
                    val tiltDeg = if (d == Difficulty.IN) 16.0 else 22.0
                    for ((j, sgn) in listOf(0 to -1.0, 1 to 1.0)) {
                        val t = if (j == 0) main else split
                        val rb = baseRot(t.rotation.value)
                        t.x.to(t0 + 1, sgn * off); t.x.hold(t1)
                        t.y.to(t0 + 1, BASE_Y + 10.0 * -sgn); t.y.to(t1, BASE_Y - 20.0 * -sgn)
                        t.rotation.to(t0 + 1, rb - sgn * tiltDeg); t.rotation.to(t1, rb - sgn * (tiltDeg - 5.0))
                    }
                    sincePiece = 0
                }
                PhraseStyle.SPIN -> {
                    scale = 0.7
                    val rb = baseRot(main.rotation.value)
                    main.x.to(t0 + 1, 0.0); main.x.hold(t1)
                    main.y.to(t0 + 1, -40.0); main.y.hold(t1)
                    if (d == Difficulty.IN) {
                        // 摆到 60 度再摆回, 结束时回到基准朝向
                        main.rotation.to(t0 + 4.5, rb + dir * 60.0); main.rotation.to(t1, rb)
                    } else {
                        // 整圈旋转, 结束时恰好转满 360 度
                        main.rotation.to(t1, rb + dir * 360.0)
                    }
                    sincePiece = 0
                }
                PhraseStyle.FLIP90 -> {
                    // 突然翻转 90 度: 0.4 拍内弹到竖直 (回弹缓动), 保持, 最后 2 拍甩回水平
                    scale = 0.7
                    val rb = baseRot(main.rotation.value)
                    main.x.to(t0 + 0.4, 0.0, 20); main.x.hold(t1)
                    main.y.to(t0 + 0.4, -40.0, 20); main.y.hold(t1 - 2.0); main.y.to(t1, BASE_Y, 8)
                    main.rotation.to(t0 + 0.4, rb + dir * 90.0, 20); main.rotation.hold(t1 - 2.0); main.rotation.to(t1, rb, 8)
                    sincePiece = 0
                }
                PhraseStyle.FLIP180 -> {
                    // 整条线翻转 180 度并移到上方, 音符从下方升起
                    scale = 0.8
                    val rb = baseRot(main.rotation.value)
                    main.x.to(t0 + 0.6, 0.0, 24); main.x.hold(t1)
                    main.y.to(t0 + 0.6, 260.0, 20); main.y.hold(t1 - 1.5); main.y.to(t1, BASE_Y, 8)
                    main.rotation.to(t0 + 0.6, rb + dir * 180.0, 20); main.rotation.hold(t1 - 1.5); main.rotation.to(t1, rb + dir * 360.0, 8)
                    sincePiece = 0
                }
                PhraseStyle.REVERSE -> {
                    // 音符改为从判定线下方来, 判定线移到上方留出下落空间
                    reverse = true
                    val rb = baseRot(main.rotation.value)
                    main.x.to(t0 + 1, 0.0); main.x.hold(t1)
                    main.y.to(t0 + 1.0, 260.0, 8); main.y.hold(t1 - 1.0); main.y.to(t1, BASE_Y, 8)
                    main.rotation.to(t0 + 4, rb + dir * tilt(d), 4); main.rotation.to(t1, rb, 4)
                    sincePiece = 0
                }
            }
            if (1 !in active) {
                split.x.hold(t1); split.y.hold(t1); split.rotation.hold(t1)
            }
            phrases.add(Phrase(t0, t1, active, style, scale, e, reverse, windows, accent))
        }

        // 分线透明度: 仅在使用它的乐句可见
        val sa = split.alpha
        for ((i, ph) in phrases.withIndex()) {
            val cur = 1 in ph.active
            val nxt = if (i + 1 < phrases.size) 1 in phrases[i + 1].active else false
            val prv = if (i > 0) 1 in phrases[i - 1].active else false
            if (cur && !prv) { sa.hold(ph.startBeat - 1.0); sa.to(ph.startBeat, 255.0, 6) }
            if (cur && !nxt) { sa.hold(ph.endBeat); sa.to(ph.endBeat + 1.0, 0.0, 6) }
        }
        val usedSplit = phrases.any { 1 in it.active }

        val decor = decorations(phrases, d, rng, guidance)
        val out = ArrayList<Track>()
        out.add(main)
        if (usedSplit) out.add(split)
        out.addAll(decor)
        // 所有通道统一结束在乐句对齐的位置之后, 保证覆盖全曲且长度一致
        var endBeat = 1.0 + 8 * n
        for (t in out) for (c in listOf(t.x, t.y, t.rotation, t.alpha)) endBeat = maxOf(endBeat, c.cursor)
        for (t in out) for (c in listOf(t.x, t.y, t.rotation, t.alpha)) c.finish(endBeat)
        return Choreography(out, phrases, endBeat)
    }

    /** 有 AI 指定的特效列表时以它为准, 否则使用离线规则 */
    private fun wants(cue: Set<EffectType>?, type: EffectType, auto: Boolean): Boolean =
        if (cue != null) type in cue else auto

    /** 不带音符的装饰线: 只有位置, 旋转, 透明度事件, 空闲的线会被复用 */
    private fun decorations(phrases: List<Phrase>, d: Difficulty, rng: Random, guidance: Guidance): List<Track> {
        val decor = ArrayList<Track>()
        val budget = decorBudget(d)
        if (budget == 0) return decor
        fun getLine(b: Double, dur: Double): Track? {
            for (t in decor) {
                if (t.busyUntil <= b - 0.01) { t.busyUntil = b + dur; t.holdAll(b); return t }
            }
            if (decor.size < budget) {
                val t = Track(0.0, 0.0, 0.0, false)
                t.busyUntil = b + dur
                t.holdAll(b)
                decor.add(t)
                return t
            }
            return null
        }
        /** 在透明状态下移到起点, 避免事件之间的数值跳变 */
        fun settle(t: Track, b: Double, x: Double, y: Double, r: Double) {
            t.x.to(b, x, 1); t.y.to(b, y, 1); t.rotation.to(b, r, 1)
        }
        val high = d == Difficulty.IN || d == Difficulty.AT
        var mirror = 1.0
        var lastBurst = -9
        for ((i, ph) in phrases.withIndex()) {
            val e = ph.energy
            val prevE = if (i > 0) phrases[i - 1].energy else 0.0
            val t0 = ph.startBeat
            val ce = guidance.phrases[i]?.effects
            if (wants(ce, EffectType.SWEEPERS, i < 2 || (e > 0.9 && high && i % 2 == 0))) {
                // 节拍闪烁扫线: 近竖直的线每 2 拍从一侧扫入, 透明度每拍脉冲一次
                for (side in doubleArrayOf(1.0, -1.0)) {
                    val t = getLine(t0 - 0.06, 8.06) ?: break
                    for (k in 0 until 4) {
                        val b = t0 + 2 * k
                        val s2 = side * (if (k % 2 == 0) 1.0 else -1.0)
                        t.holdAll(b - 0.06)
                        settle(t, b, s2 * 600.0, 0.0, 80.0 * s2)
                        t.x.to(b + 2.0, s2 * 400.0, 2); t.y.hold(b + 2.0); t.rotation.to(b + 2.0, 85.0 * s2, 2)
                        t.alpha.to(b + 1.0, 120.0, 2); t.alpha.to(b + 2.0, 0.0, 3)
                    }
                    t.busyUntil = t0 + 8.0
                }
            }
            if (wants(ce, EffectType.WHOOSH, (e - prevE > 0.25 || e > 0.9) && i - lastBurst >= 2 && i > 0)) {
                // 段落开头的对称呼啸扫线
                for (side in doubleArrayOf(1.0, -1.0)) {
                    val t = getLine(t0 - 0.06, 1.81) ?: break
                    t.holdAll(t0 - 0.06)
                    settle(t, t0, side * 350.0 * mirror, side * 200.0, -315.0 * side * mirror)
                    t.x.to(t0 + 1.75, side * 700.0 * mirror, 8)
                    t.y.to(t0 + 1.75, side * 600.0, 8)
                    t.rotation.to(t0 + 1.75, -360.0 * side * mirror, 2)
                    t.alpha.to(t0 + 0.5, 120.0, 2); t.alpha.to(t0 + 1.75, 0.0, 2)
                }
                mirror = -mirror
                lastBurst = i
            }
            if (wants(ce, EffectType.ECHO, e > 0.75 && high)) {
                // 回声线: 从主线位置向下扩散并淡出, 每 1.5 拍一次
                val t = getLine(t0 - 0.06, 7.56)
                if (t != null) {
                    for (k in 0 until 5) {
                        val b = t0 + 1.5 * k
                        t.holdAll(b - 0.06)
                        settle(t, b, 0.0, BASE_Y, 0.0)
                        t.alpha.to(b + 0.02, 200.0, 1)
                        t.y.to(b + 1.5, BASE_Y - 200.0, 2); t.alpha.to(b + 1.5, 0.0, 2)
                        t.x.hold(b + 1.5); t.rotation.hold(b + 1.5)
                    }
                    t.busyUntil = t0 + 7.5
                }
            }
            if (wants(ce, EffectType.WINDMILL, e > 0.95 && d == Difficulty.AT && i % 3 == 0)) {
                // 风车: 三条线绕屏幕中心匀速旋转, 透明度较低不抢音符
                val lines = ArrayList<Track>()
                for (k in 0 until 3) lines.add(getLine(t0 - 0.06, 8.06) ?: break)
                for ((k, t) in lines.withIndex()) {
                    t.holdAll(t0 - 0.06)
                    settle(t, t0, 0.0, 0.0, 60.0 * k)
                    t.rotation.to(t0 + 8.0, 60.0 * k + 360.0 * (if (i % 2 == 0) 1 else -1), 1)
                    t.alpha.to(t0 + 1.0, 90.0, 2); t.alpha.hold(t0 + 7.0); t.alpha.to(t0 + 8.0, 0.0, 3)
                    t.x.hold(t0 + 8.0); t.y.hold(t0 + 8.0)
                    t.busyUntil = t0 + 8.0
                }
            }
        }
        return decor
    }
}