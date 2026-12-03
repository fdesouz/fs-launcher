package com.fabio.carlauncher

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.Locale

/**
 * Página "Carro": cartões ao vivo do OBD2 e atalhos do que é do carro.
 * Abre pelo atalho Carro do dock ou deslizando a Home para a esquerda.
 */
internal class LauncherCarPage(private val host: MainActivity, private val root: FrameLayout) {
    private var container: View? = null
    private val handler = Handler(Looper.getMainLooper())

    private var tvStatus: TextView? = null
    private var tvCvt: TextView? = null
    private var tvCoolant: TextView? = null
    private var tvBattery: TextView? = null
    private var tvSpeed: TextView? = null
    private var tvRpm: TextView? = null
    private var tvDeg: TextView? = null

    private val tick = object : Runnable {
        override fun run() {
            if (container == null) return
            update()
            handler.postDelayed(this, 1000L)
        }
    }

    fun isOpen(): Boolean = container != null

    fun pause() {
        handler.removeCallbacks(tick)
    }

    fun resume() {
        if (container != null) {
            handler.removeCallbacks(tick)
            handler.post(tick)
        }
    }

    private fun gauge(title: String, unit: String): Pair<View, TextView> {
        val box = host.card().apply {
            gravity = Gravity.CENTER
            setPadding(host.dp(10), host.dp(8), host.dp(10), host.dp(8))
            setOnClickListener { host.telemetryUi.show() }
        }
        box.addView(host.label(title, 13f, host.colMuted).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        val value = host.label("--", 34f, host.colText, bold = true)
        box.addView(value, LinearLayout.LayoutParams(-2, -2).apply { topMargin = host.dp(2) })
        box.addView(host.label(unit, 12f, host.colMuted))
        return Pair(box, value)
    }

    private fun row(cells: List<View>, height: Int): LinearLayout = LinearLayout(host).apply {
        orientation = LinearLayout.HORIZONTAL
        cells.forEachIndexed { i, v ->
            addView(v, LinearLayout.LayoutParams(0, height, 1f).apply {
                if (i < cells.size - 1) rightMargin = host.dp(8)
            })
        }
    }

    private fun chip(text: String, action: () -> Unit): View =
        host.label(text, 14f, host.colText).apply {
            setPadding(host.dp(8), host.dp(10), host.dp(8), host.dp(10))
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            background = host.cardBg(host.dp(14).toFloat())
            isClickable = true
            setOnClickListener { action() }
        }

    fun show() {
        if (container != null) return

        val panel = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(host.colBg)
            isClickable = true
            setPadding(host.dp(24), host.dp(14), host.dp(24), host.dp(10))
        }

        val bar = LinearLayout(host).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        bar.addView(host.label("← Home", 18f, host.colText).apply {
            setPadding(host.dp(20), host.dp(10), host.dp(20), host.dp(10))
            background = host.cardBg(host.dp(14).toFloat())
            isClickable = true
            setOnClickListener { hide() }
        })
        bar.addView(host.label("Carro", 24f, host.colText).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setPadding(host.dp(18), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        val status = host.label("OBD2", 13f, host.colMuted).apply {
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        tvStatus = status
        bar.addView(status, LinearLayout.LayoutParams(-2, -2))
        panel.addView(bar, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = host.dp(10) })

        val scroll = ScrollView(host).apply { isFillViewport = true }
        val content = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }

        val cvt = gauge("Fluido CVT", "°C")
        val coolant = gauge("Líquido do motor", "°C")
        val battery = gauge("Bateria", "V")
        val speed = gauge("Velocidade", "km/h")
        val rpm = gauge("Rotação", "RPM")
        val deg = gauge("Degradação do fluido", "pontos")
        tvCvt = cvt.second
        tvCoolant = coolant.second
        tvBattery = battery.second
        tvSpeed = speed.second
        tvRpm = rpm.second
        tvDeg = deg.second

        content.addView(
            row(listOf(cvt.first, coolant.first, battery.first), host.dp(98)),
            LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = host.dp(8) }
        )
        content.addView(
            row(listOf(speed.first, rpm.first, deg.first), host.dp(98)),
            LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = host.dp(12) }
        )
        content.addView(
            row(
                listOf(
                    chip("Telemetria completa") { host.telemetryUi.show() },
                    chip("Viagem GPS") { host.extras.showSettings() },
                    chip("Radares") { host.radarUi.showMenu() }
                ),
                host.dp(48)
            ),
            LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = host.dp(8) }
        )
        content.addView(
            row(
                listOf(
                    chip("Scanner OBD2") { host.showObdMenu() },
                    chip("Sistema e diagnóstico") { host.showSystemMenu() },
                    chip("Registro de erros") { host.showErrorLog() }
                ),
                host.dp(48)
            ),
            LinearLayout.LayoutParams(-1, -2)
        )

        scroll.addView(content)
        panel.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        root.addView(panel, FrameLayout.LayoutParams(-1, -1))
        container = panel

        update()
        handler.removeCallbacks(tick)
        handler.postDelayed(tick, 1000L)
    }

    fun hide() {
        handler.removeCallbacks(tick)
        container?.let {
            root.removeView(it)
            container = null
        }
        tvStatus = null
        tvCvt = null
        tvCoolant = null
        tvBattery = null
        tvSpeed = null
        tvRpm = null
        tvDeg = null
    }

    private fun update() {
        val mgr = host.obdManager
        val d = mgr?.latestData
        val state = mgr?.state
        val live = state == LauncherObdManager.ConnectionState.CONNECTED

        tvStatus?.text = when (state) {
            LauncherObdManager.ConnectionState.CONNECTED -> "OBD2 conectado"
            LauncherObdManager.ConnectionState.CONNECTING -> "OBD2 conectando..."
            LauncherObdManager.ConnectionState.ERROR -> "OBD2 com erro"
            else -> "OBD2 desconectado"
        }

        val cvt = d?.cvtFluidTempC ?: -1
        if (live && cvt >= 0) {
            tvCvt?.text = "$cvt°"
            tvCvt?.setTextColor(
                when {
                    cvt < 50 -> Color.parseColor("#60A5FA")
                    cvt <= 90 -> Color.parseColor("#4ADE80")
                    cvt <= 105 -> Color.parseColor("#FBBF24")
                    else -> Color.parseColor("#EF4444")
                }
            )
        } else {
            tvCvt?.text = "--"
            tvCvt?.setTextColor(host.colText)
        }

        val coolant = d?.coolantTempC ?: -1
        tvCoolant?.text = if (live && coolant >= 0) "$coolant°" else "--"

        val volts = d?.batteryVoltage ?: -1f
        tvBattery?.text = if (live && volts > 0f) String.format(Locale.US, "%.1f", volts) else "--"

        val speed = d?.speedKmh ?: -1
        tvSpeed?.text = if (live && speed >= 0) speed.toString() else "--"

        val rpm = d?.rpm ?: -1
        tvRpm?.text = if (live && rpm >= 0) rpm.toString() else "--"

        val deg = d?.cvtDegradation ?: -1
        tvDeg?.text = if (live && deg >= 0) deg.toString() else "--"
    }
}

/** Ícone de carro (vista lateral) no mesmo traço dos demais símbolos do dock. */
internal class CarSymbol(tint: Int) : Drawable() {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = tint
        style = Paint.Style.STROKE
        strokeWidth = 4.5f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    override fun draw(c: Canvas) {
        val size = minOf(bounds.width(), bounds.height()).toFloat()
        if (size <= 0f) return
        val save = c.save()
        c.translate(
            bounds.left + (bounds.width() - size) / 2f,
            bounds.top + (bounds.height() - size) / 2f
        )
        c.scale(size / 100f, size / 100f)
        c.drawRoundRect(RectF(12f, 48f, 88f, 70f), 6f, 6f, p)
        c.drawPath(Path().apply {
            moveTo(24f, 48f)
            lineTo(34f, 30f)
            lineTo(66f, 30f)
            lineTo(78f, 48f)
        }, p)
        c.drawCircle(30f, 72f, 8f, p)
        c.drawCircle(70f, 72f, 8f, p)
        c.restoreToCount(save)
    }

    override fun setAlpha(alpha: Int) {
        p.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(filter: ColorFilter?) {
        p.colorFilter = filter
        invalidateSelf()
    }

    @Suppress("DEPRECATION")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
