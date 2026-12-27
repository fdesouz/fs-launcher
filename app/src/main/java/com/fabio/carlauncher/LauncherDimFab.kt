package com.fabio.carlauncher

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Botao flutuante do escurecimento global: toque alterna dia/noite, segurar e arrastar ajusta a intensidade,
 * segurar parado por 5 segundos abre as configuracoes de escurecimento no launcher.
 */
class LauncherDimFab(
    c: Context,
    private val wm: WindowManager,
    private val lp: WindowManager.LayoutParams,
    private val cb: Callbacks
) : View(c) {

    interface Callbacks {
        fun onTap()
        fun onAdjustStart(): Int
        fun onAdjust(pct: Int)
        fun onAdjustEnd()
        fun onMoved(x: Int, y: Int)
        fun onMenu(x: Int, y: Int) {}
        fun onSettings() {}
    }

    var night = false
        set(v) { if (field != v) { field = v; invalidate() } }

    var baseAlpha = 0.9f
        set(v) { field = v; refreshAlpha(false) }

    private val d = resources.displayMetrics.density
    private val size = (72 * d).toInt()
    private val slop = ViewConfiguration.get(c).scaledTouchSlop

    private var label: String? = null
    private var docked = false
    private var autoDock = false
    private var homeX = 0
    private var xAnim: ValueAnimator? = null

    // 0 = aguardando, 1 = arrastando o botao, 2 = ajustando a intensidade, 3 = abriu as configuracoes
    private var mode = 0
    private var downX = 0f
    private var downY = 0f
    private var startX = 0
    private var startY = 0
    private var lastY = 0f
    private var refY = 0f
    private var adjStart = 0
    private var lastPct = 0

    private val idle = Runnable { dock() }
    private val longPress = Runnable { startAdjust() }
    private val settingsPress = Runnable { openSettings() }

    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE60F172A.toInt() }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = 0x55FFFFFF; strokeWidth = size * 0.03f
    }
    private val moon = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFE2E8F0.toInt() }
    private val sun = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFBBF24.toInt() }
    private val ray = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFBBF24.toInt(); style = Paint.Style.STROKE
        strokeWidth = size * 0.06f; strokeCap = Paint.Cap.ROUND
    }
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt(); textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD; textSize = size * 0.30f
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
        setMeasuredDimension(size, size)

    override fun onDraw(c: Canvas) {
        val cx = size / 2f
        val cy = size / 2f
        c.drawCircle(cx, cy, cx - edge.strokeWidth, bg)
        c.drawCircle(cx, cy, cx - edge.strokeWidth, edge)
        val l = label
        if (l != null) {
            c.drawText(l, cx, cy - (txt.descent() + txt.ascent()) / 2f, txt)
        } else if (night) {
            val a = Path().apply { addCircle(cx, cy, size * 0.24f, Path.Direction.CW) }
            val b = Path().apply { addCircle(cx + size * 0.10f, cy - size * 0.08f, size * 0.20f, Path.Direction.CW) }
            a.op(b, Path.Op.DIFFERENCE)
            c.drawPath(a, moon)
        } else {
            c.drawCircle(cx, cy, size * 0.15f, sun)
            for (i in 0 until 8) {
                val ang = Math.toRadians(i * 45.0)
                val x1 = cx + (cos(ang) * size * 0.23f).toFloat()
                val y1 = cy + (sin(ang) * size * 0.23f).toFloat()
                val x2 = cx + (cos(ang) * size * 0.31f).toFloat()
                val y2 = cy + (sin(ang) * size * 0.31f).toFloat()
                c.drawLine(x1, y1, x2, y2, ray)
            }
        }
    }

    fun setAutoDock(v: Boolean) {
        if (v == autoDock) return
        autoDock = v
        if (v) armIdle() else { removeCallbacks(idle); if (docked) undock() }
    }

    private fun armIdle() {
        removeCallbacks(idle)
        if (autoDock && !docked) postDelayed(idle, 5000)
    }

    private fun dock() {
        if (!autoDock || docked || mode != 0 || !isAttachedToWindow) return
        val w = resources.displayMetrics.widthPixels
        homeX = lp.x
        val left = lp.x + size / 2 < w / 2
        docked = true
        slideTo(if (left) (-size * 0.45f).toInt() else (w - size * 0.55f).toInt())
        refreshAlpha(true)
    }

    private fun undock() {
        if (!docked) return
        docked = false
        slideTo(homeX)
        refreshAlpha(true)
        armIdle()
    }

    private fun slideTo(x: Int) {
        xAnim?.cancel()
        xAnim = ValueAnimator.ofInt(lp.x, x).apply {
            duration = 250
            addUpdateListener {
                lp.x = it.animatedValue as Int
                try { wm.updateViewLayout(this@LauncherDimFab, lp) } catch (_: Exception) {}
            }
            start()
        }
    }

    private fun refreshAlpha(animate: Boolean) {
        val t = if (docked) baseAlpha * 0.35f else baseAlpha
        if (animate) animate().alpha(t).setDuration(250).start()
        else { animate().cancel(); alpha = t }
    }

    private fun startAdjust() {
        if (mode != 0) return
        mode = 2
        refY = lastY
        adjStart = cb.onAdjustStart()
        lastPct = adjStart
        label = "$adjStart%"
        invalidate()
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    }

    /** 5 s com o dedo parado no botao, sem arrastar e sem mudar a intensidade. */
    private fun openSettings() {
        if (mode != 0 && !(mode == 2 && lastPct == adjStart)) return
        val wasAdjusting = mode == 2
        mode = 3
        label = null
        invalidate()
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        if (wasAdjusting) cb.onAdjustEnd()
        cb.onSettings()
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val cx = width / 2f
        val cy = height / 2f
        val radius = minOf(width, height) / 2f * 0.92f
        val inside = hypot(e.x - cx, e.y - cy) <= radius

        if (!inside && e.actionMasked == MotionEvent.ACTION_DOWN) return false

        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                removeCallbacks(idle)
                xAnim?.cancel()
                startX = lp.x; startY = lp.y
                downX = e.rawX; downY = e.rawY; lastY = e.rawY
                mode = 0
                postDelayed(longPress, 500)
                postDelayed(settingsPress, 5000)
            }
            MotionEvent.ACTION_MOVE -> {
                lastY = e.rawY
                if (mode == 2) {
                    val steps = ((e.rawY - refY) / (12 * d)).toInt()
                    val pct = (adjStart + steps * 5).coerceIn(0, 90)
                    if (pct != lastPct) {
                        removeCallbacks(settingsPress)
                        lastPct = pct
                        label = "$pct%"
                        invalidate()
                        cb.onAdjust(pct)
                    }
                } else if (mode != 3) {
                    if (mode == 0 && hypot(e.rawX - downX, e.rawY - downY) > slop) {
                        removeCallbacks(longPress); removeCallbacks(settingsPress); mode = 1
                    }
                    if (mode == 1) {
                        val dm = resources.displayMetrics
                        lp.x = (startX + e.rawX - downX).toInt().coerceIn(0, maxOf(0, dm.widthPixels - size))
                        lp.y = (startY + e.rawY - downY).toInt().coerceIn(0, maxOf(0, dm.heightPixels - size))
                        try { wm.updateViewLayout(this, lp) } catch (_: Exception) {}
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPress)
                removeCallbacks(settingsPress)
                val up = e.actionMasked == MotionEvent.ACTION_UP
                when (mode) {
                    0 -> { if (up) cb.onTap(); if (docked) undock() else armIdle() }
                    1 -> {
                        if (docked) { docked = false; refreshAlpha(true) }
                        homeX = lp.x
                        cb.onMoved(lp.x, lp.y)
                        armIdle()
                    }
                    2 -> {
                        cb.onAdjustEnd()
                        val noChange = up && lastPct == adjStart
                        postDelayed({ label = null; invalidate() }, 700)
                        if (noChange) cb.onMenu(lp.x, lp.y)
                        if (docked) undock() else armIdle()
                    }
                    3 -> { if (docked) undock() else armIdle() }
                }
                mode = 0
            }
        }
        return true
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(idle); removeCallbacks(longPress); removeCallbacks(settingsPress)
        xAnim?.cancel()
        super.onDetachedFromWindow()
    }
}
