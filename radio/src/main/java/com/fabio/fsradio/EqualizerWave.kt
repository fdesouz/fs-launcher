package com.fabio.fsradio

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import kotlin.math.sin

/**
 * Equalizador largo, para ficar atras da frequencia. Barras finas com degrade de c1 para c2 e pouca opacidade.
 * Com playing = true as barras ondulam; parado, descem devagar para uma linha baixa (nao some).
 */
class EqualizerWave(context: Context, private val c1: Int, private val c2: Int, private val alpha: Int) : View(context) {
    var playing = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    private val bars = 40
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rect = RectF()
    private var amp = 0f

    private fun withAlpha(c: Int) = Color.argb(alpha, Color.red(c), Color.green(c), Color.blue(c))

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        paint.shader = LinearGradient(0f, 0f, w.toFloat(), 0f, withAlpha(c1), withAlpha(c2), Shader.TileMode.CLAMP)
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val t = SystemClock.uptimeMillis() / 1000f
        val target = if (playing) 1f else 0f
        amp += (target - amp) * 0.08f
        val gap = w * 0.006f
        val barW = (w - gap * (bars - 1)) / bars
        for (i in 0 until bars) {
            val v = (sin(t * 2.3f + i * 0.45f) + sin(t * 3.7f + i * 0.9f + 1.3f) + sin(t * 1.7f - i * 0.3f)) / 3f
            val lvl = 0.5f + 0.5f * v
            val bh = h * (0.08f + 0.82f * amp * lvl)
            val x = i * (barW + gap)
            rect.set(x, h - bh, x + barW, h)
            c.drawRoundRect(rect, barW / 2f, barW / 2f, paint)
        }
        if (playing || amp > 0.02f) postInvalidateOnAnimation()
    }
}
