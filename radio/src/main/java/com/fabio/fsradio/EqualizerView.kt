package com.fabio.fsradio

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.view.View
import kotlin.math.sin

/** Cinco barras de equalizador. Mexem enquanto playing for verdadeiro; paradas ficam baixas e esmaecidas. */
class EqualizerView(context: Context, private val tint: Int) : View(context) {
    var playing = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rect = RectF()
    private val phases = floatArrayOf(0f, 1.3f, 2.6f, 0.7f, 2.0f)
    private val speeds = floatArrayOf(5.2f, 6.8f, 4.4f, 7.5f, 5.9f)

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val n = phases.size
        val gap = w * 0.09f
        val barW = (w - gap * (n - 1)) / n
        val t = SystemClock.uptimeMillis() / 1000f
        paint.color = tint
        paint.alpha = if (playing) 255 else 90
        for (i in 0 until n) {
            val level = if (playing) 0.22f + 0.78f * (0.5f + 0.5f * sin(t * speeds[i] + phases[i])) else 0.18f
            val bh = h * level
            val x = i * (barW + gap)
            rect.set(x, h - bh, x + barW, h)
            c.drawRoundRect(rect, barW / 2f, barW / 2f, paint)
        }
        if (playing) postInvalidateOnAnimation()
    }
}
