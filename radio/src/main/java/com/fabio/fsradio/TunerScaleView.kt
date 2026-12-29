package com.fabio.fsradio

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Regua de sintonia: escala da banda com marcas das estacoes salvas e uma agulha na frequencia atual.
 * Arrastar a agulha escolhe a frequencia; ao soltar, ela e sintonizada. As cores vem do tema.
 * As marcas perto da agulha acendem na cor de destaque.
 */
class TunerScaleView(context: Context) : View(context) {
    var band = 0
        set(value) { if (field != value) { field = value; shown = -1f; invalidate() } }
    var marks: List<Int> = emptyList()
        set(value) { field = value; invalidate() }
    var interactive = true
    var onPreview: ((Int) -> Unit)? = null
    var onCommit: ((Int) -> Unit)? = null
    val isDragging: Boolean get() = dragging

    private val d = resources.displayMetrics.density
    private val sd = resources.displayMetrics.scaledDensity
    /** Fator de tamanho das marcas, numeros e agulha. */
    private val k = 1.4f
    private val pal = Theme.current
    private val accent = pal.accent
    private val glow = Color.argb(120, Color.red(pal.accent), Color.green(pal.accent), Color.blue(pal.accent))
    private val tick = pal.tick
    private val tickMajor = pal.tickMajor
    private val label = pal.muted
    private val markColor = pal.amber

    private var shown = -1f
    private var target = 0
    private var dragging = false
    private var dragF = 0
    private var holdUntil = 0L
    private var animator: ValueAnimator? = null

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    }
    private val tri = Path()

    fun setFrequency(kHz: Int) {
        if (dragging) return
        if (SystemClock.uptimeMillis() < holdUntil && kHz != dragF) return
        target = kHz
        if (shown < 0f || !isShown) {
            shown = kHz.toFloat()
            invalidate()
            return
        }
        animator?.cancel()
        val a = ValueAnimator.ofFloat(shown, kHz.toFloat()).setDuration(380)
        a.addUpdateListener { shown = it.animatedValue as Float; invalidate() }
        animator = a
        a.start()
    }

    private fun minF() = RadioClient.minKhz(band)
    private fun maxF() = RadioClient.maxKhz(band)

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val pad = 16f * d
        val min = minF()
        val max = maxF()
        val step = RadioClient.stepKhz(band)
        val span = (max - min).toFloat()
        val usable = w - 2f * pad
        fun xOf(f: Float) = pad + (f - min) / span * usable
        val top = h * 0.34f
        val am = band == RadioClient.BAND_AM

        val atNow = if (shown < 0f) target.toFloat() else shown
        val nxNow = if (atNow > 0f) xOf(atNow.coerceIn(min.toFloat(), max.toFloat())) else -1f

        val pxPerStep = usable * step / span
        val minor = pxPerStep >= 2.2f * d
        text.textSize = 12.5f * sd * 1.25f
        text.color = label
        var f = min
        while (f <= max) {
            val major = if (am) f % 100 == 0 else f % 1000 == 0
            val mid = if (am) f % 50 == 0 else f % 500 == 0
            if (major || mid || minor) {
                val len = (if (major) 24f * d else if (mid) 16f * d else 9f * d) * k
                val x = xOf(f.toFloat())
                val near = nxNow >= 0f && abs(x - nxNow) < 26f * d * k
                paint.color = if (near) accent else if (major) tickMajor else tick
                paint.strokeWidth = (if (major) 2f else 1.3f) * d * 1.2f
                c.drawLine(x, top, x, top + len, paint)
                val labelHere = if (am) f % 200 == 0 else f % 2000 == 0
                if (labelHere) c.drawText(if (am) f.toString() else (f / 1000).toString(), x, top + 24f * d * k + 16f * d * k, text)
            }
            f += step
        }

        paint.style = Paint.Style.FILL
        paint.color = markColor
        for (m in marks) {
            if (m < min || m > max) continue
            c.drawCircle(xOf(m.toFloat()), top - 9f * d * k, 3.6f * d * k, paint)
        }

        val at = if (shown < 0f) target.toFloat() else shown
        if (at > 0f) {
            val nx = xOf(at.coerceIn(min.toFloat(), max.toFloat()))
            paint.style = Paint.Style.STROKE
            paint.color = glow
            paint.strokeWidth = 13f * d * 1.2f
            c.drawLine(nx, top - 4f * d * k, nx, h - 2f * d, paint)
            paint.color = accent
            paint.strokeWidth = 2.6f * d * 1.2f
            c.drawLine(nx, top - 4f * d * k, nx, h - 2f * d, paint)
            paint.style = Paint.Style.FILL
            tri.reset()
            tri.moveTo(nx - 7f * d * k, top - 18f * d * k)
            tri.lineTo(nx + 7f * d * k, top - 18f * d * k)
            tri.lineTo(nx, top - 5f * d * k)
            tri.close()
            c.drawPath(tri, paint)
            paint.style = Paint.Style.STROKE
        }
    }

    private fun move(x: Float) {
        val pad = 16f * d
        val usable = width - 2f * pad
        val min = minF()
        val max = maxF()
        val step = RadioClient.stepKhz(band)
        val raw = min + ((x - pad) / usable).coerceIn(0f, 1f) * (max - min)
        val f = (min + ((raw - min) / step).roundToInt() * step).coerceIn(min, max)
        dragF = f
        shown = f.toFloat()
        invalidate()
        onPreview?.invoke(f)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!interactive) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                animator?.cancel()
                dragging = true
                move(e.x)
                return true
            }
            MotionEvent.ACTION_MOVE -> { move(e.x); return true }
            MotionEvent.ACTION_UP -> {
                move(e.x)
                dragging = false
                holdUntil = SystemClock.uptimeMillis() + 1800
                onCommit?.invoke(dragF)
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                dragging = false
                shown = target.toFloat()
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(e)
    }
}
