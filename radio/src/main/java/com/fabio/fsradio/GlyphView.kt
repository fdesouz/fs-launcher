package com.fabio.fsradio

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** Icones simples desenhados no proprio app (setas, mais, estrela, menu), no mesmo traço fino do launcher. */
class GlyphView(context: Context, private val kind: Int, color: Int) : View(context) {
    companion object {
        const val SEEK_PREV = 0
        const val STEP_PREV = 1
        const val STEP_NEXT = 2
        const val SEEK_NEXT = 3
        const val PLUS = 4
        const val STAR = 5
        const val MENU = 6
    }

    var tint: Int = color
        set(value) { field = value; invalidate() }

    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private fun chevron(c: Canvas, cx: Float, right: Boolean) {
        val path = Path()
        if (right) {
            path.moveTo(cx - 13f, 22f); path.lineTo(cx + 13f, 50f); path.lineTo(cx - 13f, 78f)
        } else {
            path.moveTo(cx + 13f, 22f); path.lineTo(cx - 13f, 50f); path.lineTo(cx + 13f, 78f)
        }
        c.drawPath(path, p)
    }

    override fun onDraw(c: Canvas) {
        val s = min(width, height).toFloat()
        if (s <= 0f) return
        val save = c.save()
        c.translate((width - s) / 2f, (height - s) / 2f)
        c.scale(s / 100f, s / 100f)
        p.color = tint
        p.style = Paint.Style.STROKE
        p.strokeWidth = 8f
        when (kind) {
            SEEK_PREV -> { chevron(c, 64f, false); chevron(c, 36f, false) }
            STEP_PREV -> chevron(c, 50f, false)
            STEP_NEXT -> chevron(c, 50f, true)
            SEEK_NEXT -> { chevron(c, 36f, true); chevron(c, 64f, true) }
            PLUS -> { c.drawLine(50f, 20f, 50f, 80f, p); c.drawLine(20f, 50f, 80f, 50f, p) }
            MENU -> {
                c.drawLine(22f, 30f, 78f, 30f, p)
                c.drawLine(22f, 50f, 78f, 50f, p)
                c.drawLine(22f, 70f, 78f, 70f, p)
            }
            STAR -> {
                p.style = Paint.Style.FILL
                val path = Path()
                for (i in 0 until 10) {
                    val r = if (i % 2 == 0) 40f else 17f
                    val a = Math.toRadians(-90.0 + i * 36.0)
                    val x = 50f + (r * cos(a)).toFloat()
                    val y = 52f + (r * sin(a)).toFloat()
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                path.close()
                c.drawPath(path, p)
            }
        }
        c.restoreToCount(save)
    }
}
