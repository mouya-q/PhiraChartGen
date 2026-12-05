package com.phiragen.app.ui

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap

/**
 * 预览用的音符材质, 全部由代码绘制, 没有使用任何游戏的原版素材.
 * 以 4 倍于屏幕的精度绘制一次并缓存, 绘制时缩小, 边缘更平滑
 */
class NoteSprites {
    /** 位图中音符主体的宽度 (像素), 对应谱面中约 150 个单位 */
    val bodyWidth = 480f
    val padding = 48f

    class Sprite(val image: ImageBitmap, val bodyHeight: Float)

    val tap = body(64f, 0xFF8FE3FF.toInt(), 0xFF1F9BFF.toInt(), 0xFF3BB6FF.toInt(), 0)
    val tapChord = body(64f, 0xFFFFF0B8.toInt(), 0xFFF4B41A.toInt(), 0xFFFFC93C.toInt(), 0)
    val drag = body(30f, 0xFFFFF7B0.toInt(), 0xFFFFD43B.toInt(), 0xFFFFE066.toInt(), 0)
    val dragChord = body(30f, 0xFFFFF0B8.toInt(), 0xFFF4B41A.toInt(), 0xFFFFC93C.toInt(), 0)
    val flick = body(72f, 0xFFFF9C9C.toInt(), 0xFFFF3D3D.toInt(), 0xFFFF5A5A.toInt(), 2)
    val flickChord = body(72f, 0xFFFFF0B8.toInt(), 0xFFF4B41A.toInt(), 0xFFFFC93C.toInt(), 2)
    val holdHead = body(64f, 0xFF9AF0FF.toInt(), 0xFF20B8FF.toInt(), 0xFF3BC8FF.toInt(), 0)
    val holdHeadChord = body(64f, 0xFFFFF0B8.toInt(), 0xFFF4B41A.toInt(), 0xFFFFC93C.toInt(), 0)

    private fun body(h: Float, top: Int, bottom: Int, glow: Int, chevrons: Int): Sprite {
        val w = bodyWidth
        val pad = padding
        val bmp = Bitmap.createBitmap((w + 2 * pad).toInt(), (h + 2 * pad).toInt(), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val r = RectF(pad, pad, pad + w, pad + h)
        val radius = h * 0.28f

        // 外发光
        val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = (glow and 0x00FFFFFF) or 0x99000000.toInt()
            maskFilter = BlurMaskFilter(pad * 0.55f, BlurMaskFilter.Blur.NORMAL)
        }
        c.drawRoundRect(r, radius, radius, glowPaint)

        // 主体渐变
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(0f, r.top, 0f, r.bottom, top, bottom, Shader.TileMode.CLAMP)
        }
        c.drawRoundRect(r, radius, radius, fill)

        // 内侧暗边, 增加立体感
        val inner = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = h * 0.07f
            color = 0x33000000
        }
        c.drawRoundRect(RectF(r).apply { inset(h * 0.07f, h * 0.07f) }, radius * 0.8f, radius * 0.8f, inner)

        // 白色描边
        val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = h * 0.09f
            color = 0xF2FFFFFF.toInt()
        }
        c.drawRoundRect(RectF(r).apply { inset(h * 0.045f, h * 0.045f) }, radius, radius, border)

        // 顶部高光
        val shine = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x66FFFFFF }
        c.drawRoundRect(RectF(r.left + w * 0.04f, r.top + h * 0.14f, r.right - w * 0.04f, r.top + h * 0.40f), h * 0.14f, h * 0.14f, shine)

        // 滑动音符的上箭头
        if (chevrons > 0) {
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = h * 0.11f
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
                color = 0xFFFFFFFF.toInt()
            }
            val cx = r.centerX()
            for (k in 0 until chevrons) {
                val y = r.centerY() + h * (0.12f - 0.24f * k)
                val path = Path().apply {
                    moveTo(cx - h * 0.34f, y + h * 0.16f)
                    lineTo(cx, y - h * 0.16f)
                    lineTo(cx + h * 0.34f, y + h * 0.16f)
                }
                c.drawPath(path, p)
            }
        }
        return Sprite(bmp.asImageBitmap(), h)
    }
}
