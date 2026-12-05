package com.phiragen.app.ui

import android.content.Context
import android.graphics.Paint
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.phiragen.app.UiState
import com.phiragen.app.media.HitSounds
import com.phiragen.core.chart.Chart
import com.phiragen.core.chart.NoteType
import kotlinx.coroutines.isActive
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

// ---------------------------------------------------------------- 数据

/** 把谱面整理成便于逐帧查询的数组, 只构建一次 */
internal class PreviewData(val chart: Chart) {
    val count = chart.notes.size
    val time = DoubleArray(count) { chart.notes[it].time }
    val endTime = DoubleArray(count) { chart.notes[it].endTime }
    val x = FloatArray(count) { chart.notes[it].x.toFloat() }
    val type = Array(count) { chart.notes[it].type }
    val lineOf = IntArray(count) { chart.notes[it].line }
    val above = BooleanArray(count) { chart.notes[it].above }
    val chord = BooleanArray(count)
    val byLine: Array<IntArray>
    var maxHold = 0.0
        private set

    init {
        for (i in 1 until count) {
            if (abs(time[i] - time[i - 1]) < 1e-6) { chord[i] = true; chord[i - 1] = true }
        }
        for (i in 0 until count) if (type[i] == NoteType.HOLD) maxHold = max(maxHold, endTime[i] - time[i])
        byLine = Array(chart.lineCount) { li -> (0 until count).filter { lineOf[it] == li }.toIntArray() }
    }

    /** 第一个时间不小于 t 的音符序号 */
    fun lowerBound(t: Double): Int {
        var lo = 0
        var hi = count
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (time[mid] < t) lo = mid + 1 else hi = mid
        }
        return lo
    }

    /** 时间不大于 t 的音符数量, 即理想命中下的连击数 */
    fun countUpTo(t: Double): Int {
        var lo = 0
        var hi = count
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (time[mid] <= t) lo = mid + 1 else hi = mid
        }
        return lo
    }
}

// ---------------------------------------------------------------- 时钟与播放

/**
 * 平滑时钟: 以系统帧时间推进, 每隔一段时间用播放器的位置校准.
 * MediaPlayer.currentPosition 只有毫秒级的粗更新, 直接使用会让音符抖动
 */
private class SmoothClock {
    private var anchorNanos = 0L
    private var anchorPos = 0.0
    private var running = false

    fun positionAt(now: Long): Double = if (running) anchorPos + (now - anchorNanos) / 1e9 else anchorPos

    fun set(pos: Double, now: Long) { anchorPos = pos; anchorNanos = now }

    fun start(pos: Double, now: Long) { anchorPos = pos; anchorNanos = now; running = true }

    fun stop(now: Long) { anchorPos = positionAt(now); anchorNanos = now; running = false }

    /** 偏差较小时只缓慢拉回, 偏差很大 (例如缓冲) 时直接对齐 */
    fun sync(measured: Double, now: Long) {
        val predicted = positionAt(now)
        val drift = measured - predicted
        anchorPos = if (abs(drift) > 0.12) measured else predicted + drift * 0.15
        anchorNanos = now
    }
}

private class PreviewController(context: Context, val data: PreviewData, uri: Uri, val totalSec: Double) {
    var pos by mutableDoubleStateOf(0.0)
    var playing by mutableStateOf(false)
    var ready by mutableStateOf(false)
    var failed by mutableStateOf(false)
    var soundsOn by mutableStateOf(true)

    private val clock = SmoothClock()
    private var player: MediaPlayer? = null
    private var seeking = false
    private var lastSync = 0L
    private var soundIndex = 0
    private var lastT = 0.0
    private var hit: HitSounds? = null

    init {
        try { hit = HitSounds(context) } catch (_: Exception) { hit = null }
        val mp = MediaPlayer()
        mp.setOnPreparedListener { ready = true; failed = false }
        mp.setOnErrorListener { _, _, _ -> failed = true; playing = false; true }
        mp.setOnCompletionListener { finish() }
        mp.setOnSeekCompleteListener {
            seeking = false
            val now = System.nanoTime()
            clock.set(it.currentPosition / 1000.0, now)
            if (playing) clock.start(it.currentPosition / 1000.0, now)
        }
        try {
            mp.setDataSource(context, uri)
            mp.prepareAsync()
            player = mp
        } catch (_: Exception) {
            failed = true
            mp.release()
        }
    }

    private fun finish() {
        playing = false
        clock.stop(System.nanoTime())
        pos = totalSec
    }

    fun play() {
        val mp = player ?: return
        if (!ready) return
        if (pos >= totalSec - 0.05) seekTo(0.0)
        try { mp.start() } catch (_: IllegalStateException) { return }
        val now = System.nanoTime()
        clock.start(pos, now)
        lastSync = now
        playing = true
    }

    fun pause() {
        try { player?.takeIf { it.isPlaying }?.pause() } catch (_: IllegalStateException) {}
        clock.stop(System.nanoTime())
        playing = false
    }

    fun toggle() { if (playing) pause() else play() }

    /** 拖动进度时只更新显示, 松手后才真正跳转 */
    fun scrub(sec: Double) {
        pos = sec.coerceIn(0.0, totalSec)
        clock.set(pos, System.nanoTime())
        soundIndex = data.lowerBound(pos)
        lastT = pos
    }

    fun seekTo(sec: Double) {
        scrub(sec)
        val mp = player ?: return
        seeking = true
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) mp.seekTo((pos * 1000).toLong(), MediaPlayer.SEEK_CLOSEST)
            else mp.seekTo((pos * 1000).toInt())
        } catch (_: IllegalStateException) { seeking = false }
    }

    /** 每帧调用: 推进时钟, 触发打击音 */
    fun tick(now: Long) {
        if (!playing || seeking) return
        if (now - lastSync > 200_000_000L) {
            val mp = player
            if (mp != null) try { clock.sync(mp.currentPosition / 1000.0, now) } catch (_: IllegalStateException) {}
            lastSync = now
        }
        val t = min(totalSec, clock.positionAt(now))
        pos = t
        // 提前一点触发, 抵消输出延迟
        val target = t + 0.035
        if (target < lastT || target - lastT > 0.3) {
            soundIndex = data.lowerBound(target)
        } else {
            var tapGain = 0f
            var dragGain = 0f
            var flickGain = 0f
            while (soundIndex < data.count && data.time[soundIndex] <= target) {
                when (data.type[soundIndex]) {
                    NoteType.TAP, NoteType.HOLD -> tapGain += 1f
                    NoteType.DRAG -> dragGain += 1f
                    NoteType.FLICK -> flickGain += 1f
                }
                soundIndex++
            }
            // 同一帧的多个音符合并成一次, 同时按键稍响
            if (soundsOn) {
                if (tapGain > 0) hit?.play(NoteType.TAP, if (tapGain > 1) 1f else 0.85f)
                if (dragGain > 0) hit?.play(NoteType.DRAG, 0.7f)
                if (flickGain > 0) hit?.play(NoteType.FLICK, 1f)
            }
        }
        lastT = target
        if (t >= totalSec) finish()
    }

    fun release() {
        try { player?.release() } catch (_: Exception) {}
        player = null
        hit?.release()
        hit = null
    }
}

// ---------------------------------------------------------------- 界面

@Composable
fun PreviewScreen(
    st: UiState,
    index: Int,
    dark: Boolean,
    onBack: () -> Unit,
    playbackEnabled: Boolean = true,
) {
    val chart = st.charts.getOrNull(index)
    val audio = st.audio
    PScaffold(topBar = { PTopBar("谱面预览", onBack) }) { pad ->
        Box(Modifier.fillMaxSize()) {
            PageBackground(dark)
            if (chart == null || audio == null) {
                Box(Modifier.fillMaxSize().padding(pad), contentAlignment = Alignment.Center) { Summary("谱面不存在") }
            } else {
                PreviewContent(chart, audio.uri, audio.durationMs / 1000.0, audio.cover?.asImageBitmap(), dark, playbackEnabled, Modifier.padding(pad))
            }
        }
    }
}

@Composable
private fun PreviewContent(
    chart: Chart, uri: Uri, totalSec: Double, cover: ImageBitmap?, dark: Boolean, playbackEnabled: Boolean, modifier: Modifier,
) {
    val context = LocalContext.current
    val data = remember(chart) { PreviewData(chart) }
    val sprites = remember { NoteSprites() }
    val controller = remember(chart, uri) { PreviewController(context, data, uri, max(1.0, totalSec)) }
    DisposableEffect(controller) { onDispose { controller.release() } }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { controller.pause() }
    LaunchedEffect(playbackEnabled) { if (!playbackEnabled) controller.pause() }
    // 只在播放时逐帧推进, 暂停时不消耗电量
    LaunchedEffect(controller.playing) {
        if (controller.playing) {
            while (isActive) withFrameNanos { controller.tick(it) }
        }
    }

    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Txt(chart.levelText, Modifier.weight(1f), MiuixTheme.textStyles.title3, diffColor(chart.profile.difficulty))
            ComboLabel(controller, data)
        }
        Box(
            Modifier.fillMaxWidth().aspectRatio(1.5f).clip(RoundedCornerShape(18.dp)).background(Color(0xFF080B14))
                .pointerInput(controller) { detectTapGestures { controller.toggle() } },
        ) {
            Canvas(Modifier.fillMaxSize()) { drawPreview(data, sprites, cover, controller.pos) }
            if (controller.failed) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Banner("无法播放该音频, 仍可拖动进度查看谱面", Palette.warn) }
            } else if (!controller.ready) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Summary("正在载入音频") }
            }
        }
        TimeRow(controller)
        ScrubBar(controller)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            PlayButton(controller, Modifier.weight(1f))
            PButton("回到开头", { controller.seekTo(0.0) }, Modifier.weight(1f), primary = false)
        }
        SurfaceCard(dark, Modifier.fillMaxWidth()) {
            Column(Modifier.padding(vertical = 4.dp)) {
                PSwitchRow("打击音效", "程序合成的点击, 拖动, 滑动音效", controller.soundsOn) { controller.soundsOn = it }
            }
        }
        Summary("预览按谱面的实际时间与判定线运动绘制, 音符材质为自绘, 打击音效为合成音, 与 Phira 的原版素材不同")
        Spacer(Modifier.height(20.dp))
    }
}

@Composable
private fun PlayButton(c: PreviewController, modifier: Modifier) {
    PButton(if (c.playing) "暂停" else "播放", { c.toggle() }, modifier, enabled = c.ready)
}

/** 只有这个小组件会随连击数重组 */
@Composable
private fun ComboLabel(c: PreviewController, data: PreviewData) {
    val combo = data.countUpTo(c.pos)
    Summary("$combo / ${data.count}")
}

@Composable
private fun TimeRow(c: PreviewController) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Summary(fmtTime(c.pos))
        Summary(fmtTime(c.totalSec))
    }
}

/** 自绘的进度条: 拖动时只更新显示, 松手才跳转, 不与播放循环抢位置 */
@Composable
private fun ScrubBar(c: PreviewController) {
    val track = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.12f)
    val fill = MiuixTheme.colorScheme.primary
    Canvas(
        Modifier.fillMaxWidth().height(36.dp)
            .pointerInput(c) {
                detectTapGestures { o -> c.seekTo(o.x / size.width * c.totalSec) }
            }
            .pointerInput(c) {
                detectDragGestures(
                    onDragStart = { o -> c.scrub(o.x / size.width * c.totalSec) },
                    onDragEnd = { c.seekTo(c.pos) },
                    onDragCancel = { c.seekTo(c.pos) },
                ) { change, _ -> c.scrub(change.position.x / size.width * c.totalSec) }
            },
    ) {
        val h = 5.dp.toPx()
        val y = size.height / 2
        drawRoundRect(track, Offset(0f, y - h / 2), Size(size.width, h), CornerRadius(h / 2))
        val p = (c.pos / c.totalSec).toFloat().coerceIn(0f, 1f)
        drawRoundRect(fill, Offset(0f, y - h / 2), Size(size.width * p, h), CornerRadius(h / 2))
        drawCircle(Color.White, 9.dp.toPx(), Offset(size.width * p, y))
        drawCircle(fill, 6.dp.toPx(), Offset(size.width * p, y))
    }
}

// ---------------------------------------------------------------- 绘制

private val lineColor = Color(0xFFFFF4B8)
private val holdBody = Color(0xFF3BC8FF)
private val hitGold = Color(0xFFFFE9A0)
private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt(); isFakeBoldText = true }

private class Pose(val x: Float, val y: Float, val rot: Double, val alpha: Float)

private fun poseOf(chart: Chart, line: Int, t: Double): Pose {
    val tr = chart.choreography.tracks[line]
    val beat = chart.beatOf(t)
    return Pose(tr.x.at(beat).toFloat(), tr.y.at(beat).toFloat(), tr.rotation.at(beat), (tr.alpha.at(beat) / 255.0).toFloat().coerceIn(0f, 1f))
}

private fun DrawScope.drawPreview(data: PreviewData, sprites: NoteSprites, cover: ImageBitmap?, t: Double) {
    val chart = data.chart
    val w = size.width
    val h = size.height
    val scale = w / 1350f
    val cx = w / 2
    val cy = h / 2

    // 背景: 封面压暗, 再叠一层暗角
    if (cover != null) {
        val s = max(w / cover.width, h / cover.height)
        val dw = (cover.width * s).toInt()
        val dh = (cover.height * s).toInt()
        drawImage(cover, dstOffset = IntOffset(((w - dw) / 2).toInt(), ((h - dh) / 2).toInt()), dstSize = IntSize(dw, dh), alpha = 0.32f, filterQuality = FilterQuality.Medium)
    }
    drawRect(Brush.verticalGradient(listOf(Color(0x66000000), Color(0x22000000), Color(0x88000000))))

    val unitsPerSec = chart.noteSpeed.toFloat() * 120f
    val pxPerSec = unitsPerSec * scale
    val lookahead = (h * 1.35f) / pxPerSec

    for (li in 0 until chart.lineCount) {
        val pose = poseOf(chart, li, t)
        val rad = pose.rot * PI / 180.0
        val dx = cos(rad).toFloat()
        val dy = -sin(rad).toFloat()
        val ux = -sin(rad).toFloat()
        val uy = -cos(rad).toFloat()
        val px = cx + pose.x * scale
        val py = cy - pose.y * scale

        // 判定线: 两端渐隐, 带光晕
        if (pose.alpha > 0.01f) {
            val half = w * 0.95f
            withTransform({
                translate(px, py)
                rotate(-pose.rot.toFloat(), Offset.Zero)
            }) {
                val fade = listOf(Color.Transparent, lineColor.copy(alpha = 0.9f * pose.alpha), lineColor.copy(alpha = 0.9f * pose.alpha), Color.Transparent)
                drawRect(Brush.horizontalGradient(fade, startX = -half, endX = half), Offset(-half, -6f), Size(2 * half, 12f), alpha = 0.22f)
                drawRect(Brush.horizontalGradient(fade, startX = -half, endX = half), Offset(-half, -1.8f), Size(2 * half, 3.6f))
            }
        }

        // 音符
        val list = data.byLine[li]
        if (list.isEmpty()) continue
        var lo = 0
        var hi = list.size
        val from = t - data.maxHold - 0.05
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (data.time[list[mid]] < from) lo = mid + 1 else hi = mid
        }
        var k = lo
        while (k < list.size) {
            val i = list[k]
            k++
            val nt = data.time[i]
            if (nt > t + lookahead) break
            val type = data.type[i]
            val end = data.endTime[i]
            val isHold = type == NoteType.HOLD
            if (!isHold && nt < t) continue
            if (isHold && end < t) continue
            val side = if (data.above[i]) 1f else -1f
            val lateral = data.x[i] * scale
            val headDist = max(0f, ((nt - t).toFloat()) * pxPerSec)
            val hx = px + dx * lateral + ux * side * headDist
            val hy = py + dy * lateral + uy * side * headDist
            val chord = data.chord[i]
            val noteW = 150f * scale
            val deg = -pose.rot.toFloat() + (if (side < 0) 180f else 0f)
            if (isHold) {
                val tailDist = ((end - t).toFloat()) * pxPerSec
                val bw = noteW * 0.78f
                withTransform({
                    translate(hx, hy)
                    rotate(deg, Offset.Zero)
                }) {
                    val len = (tailDist - headDist).coerceAtLeast(0f)
                    // 长条主体向远端延伸, 半透明渐变加亮边
                    drawRect(Brush.verticalGradient(listOf(holdBody.copy(alpha = 0.18f), holdBody.copy(alpha = 0.55f)), startY = -len, endY = 0f), Offset(-bw / 2, -len), Size(bw, len))
                    drawRect(Color.White.copy(alpha = 0.55f), Offset(-bw / 2, -len), Size(3f, len))
                    drawRect(Color.White.copy(alpha = 0.55f), Offset(bw / 2 - 3f, -len), Size(3f, len))
                    drawRect(Color.White.copy(alpha = 0.8f), Offset(-bw / 2, -len - 3f), Size(bw, 6f))
                }
                drawSprite(if (chord) sprites.holdHeadChord else sprites.holdHead, sprites, hx, hy, noteW, deg)
            } else {
                val sprite = when (type) {
                    NoteType.TAP -> if (chord) sprites.tapChord else sprites.tap
                    NoteType.DRAG -> if (chord) sprites.dragChord else sprites.drag
                    NoteType.FLICK -> if (chord) sprites.flickChord else sprites.flick
                    NoteType.HOLD -> sprites.holdHead
                }
                drawSprite(sprite, sprites, hx, hy, if (type == NoteType.DRAG) noteW * 0.86f else noteW, deg)
            }
        }
    }

    // 命中特效: 金色方环扩散并淡出, 附带四个飞散的碎片 (自绘, 非原版素材)
    var i = data.lowerBound(t - 0.5)
    while (i < data.count && data.time[i] <= t) {
        val nt = data.time[i]
        val age = (t - nt).toFloat()
        if (age <= 0.5f) {
            val pose = poseOf(chart, data.lineOf[i], nt)
            val rad = pose.rot * PI / 180.0
            val ex = cx + pose.x * scale + cos(rad).toFloat() * data.x[i] * scale
            val ey = cy - pose.y * scale - sin(rad).toFloat() * data.x[i] * scale
            val u = age / 0.5f
            val fade = (1f - u) * (1f - u)
            val color = if (data.type[i] == NoteType.FLICK) Color(0xFFFFB0A8) else hitGold
            val radius = (28f + 70f * (1f - (1f - u) * (1f - u))) * scale * 1.4f
            withTransform({ translate(ex, ey); rotate(-pose.rot.toFloat() + 45f, Offset.Zero) }) {
                drawRect(color.copy(alpha = 0.85f * fade), Offset(-radius / 2, -radius / 2), Size(radius, radius), style = Stroke(width = 5f * scale * 1.4f * (1f - u * 0.6f)))
            }
            for (s in 0 until 4) {
                val a = (s * 90 + 45) * PI / 180.0 + nt * 7
                val dist = (20f + 95f * u) * scale * 1.4f
                val sx = ex + cos(a).toFloat() * dist
                val sy = ey + sin(a).toFloat() * dist
                val sz = (12f * (1f - u) + 3f) * scale * 1.4f
                drawRect(color.copy(alpha = 0.9f * fade), Offset(sx - sz / 2, sy - sz / 2), Size(sz, sz))
            }
        }
        i++
    }

    // 界面信息: 连击数, 进度条, 等级
    val combo = data.countUpTo(t)
    drawIntoCanvas { canvas ->
        val native = canvas.nativeCanvas
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.alpha = 255
        textPaint.textSize = h * 0.075f
        native.drawText(combo.toString(), cx, h * 0.095f, textPaint)
        textPaint.textSize = h * 0.032f
        textPaint.alpha = 190
        native.drawText("AUTOPLAY", cx, h * 0.145f, textPaint)
        textPaint.textAlign = Paint.Align.LEFT
        textPaint.textSize = h * 0.034f
        textPaint.alpha = 210
        native.drawText(chart.levelText, w * 0.03f, h * 0.965f, textPaint)
    }
    val total = max(1.0, chart.durationSec)
    drawRect(Color.White.copy(alpha = 0.2f), Offset(0f, 0f), Size(w, 3f * scale * 1.5f))
    drawRect(Color.White.copy(alpha = 0.85f), Offset(0f, 0f), Size((w * (t / total)).toFloat().coerceIn(0f, w), 3f * scale * 1.5f))
}

private fun DrawScope.drawSprite(sprite: NoteSprites.Sprite, sprites: NoteSprites, cx: Float, cy: Float, noteWidthPx: Float, degrees: Float) {
    val s = noteWidthPx / sprites.bodyWidth
    val dw = (sprite.image.width * s).toInt().coerceAtLeast(1)
    val dh = (sprite.image.height * s).toInt().coerceAtLeast(1)
    withTransform({
        translate(cx, cy)
        rotate(degrees, Offset.Zero)
    }) {
        drawImage(sprite.image, dstOffset = IntOffset(-dw / 2, -dh / 2), dstSize = IntSize(dw, dh), filterQuality = FilterQuality.High)
    }
}
