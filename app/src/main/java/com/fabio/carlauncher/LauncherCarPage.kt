package com.fabio.carlauncher

import android.app.AlertDialog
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
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

/** Cor do líquido de arrefecimento: azul aquecendo (abaixo de 80), verde trabalho (80 a 100), âmbar atenção (101 a 110), vermelho acima disso. */
internal fun coolantTempColor(c: Int): Int = when {
    c < 80 -> Color.parseColor("#60A5FA")
    c <= 100 -> Color.parseColor("#4ADE80")
    c <= 110 -> Color.parseColor("#FBBF24")
    else -> Color.parseColor("#EF4444")
}

/** Cor do fluido do CVT (estimativa): azul abaixo de 50, verde 50 a 90, âmbar 91 a 105, vermelho acima de 105. */
internal fun cvtTempColor(c: Int): Int = when {
    c < 50 -> Color.parseColor("#60A5FA")
    c <= 90 -> Color.parseColor("#4ADE80")
    c <= 105 -> Color.parseColor("#FBBF24")
    else -> Color.parseColor("#EF4444")
}

/**
 * Cor da bateria, só com o motor ligado (rotação de 700 ou mais): verde de 13,0 a 14,8 V,
 * âmbar até 13,0 V ou a partir de 14,8 V, vermelho em 12,0 V ou menos e em 15,2 V ou mais.
 * Mesmos limites dos avisos (LauncherAdvisor). Motor desligado: null, sem julgamento (12,2 V parado é normal).
 */
internal fun batteryColor(volts: Float, rpm: Int): Int? = when {
    rpm < 700 || volts <= 5f -> null
    volts <= 12.0f || volts >= 15.2f -> Color.parseColor("#EF4444")
    volts <= 13.0f || volts >= 14.8f -> Color.parseColor("#FBBF24")
    else -> Color.parseColor("#4ADE80")
}

/**
 * Página "Carro": cartões ao vivo do OBD2 e atalhos do que é do carro.
 * Abre pelo atalho Carro do dock ou deslizando a Home para a esquerda.
 * Segurar um cartão: mover (trocar de lugar dentro do grupo), renomear ou restaurar.
 */
internal class LauncherCarPage(private val host: MainActivity, private val root: FrameLayout) {
    private class Gauge(val id: String, val group: String, val view: View, val title: TextView, val value: TextView, val unit: TextView)

    private val motorIds = listOf("rpm", "speed", "load", "thr", "coolant", "battery")
    private val cvtIds = listOf("cvt", "ratio", "pri", "sec")
    private val gauges = HashMap<String, Gauge>()
    private var moveFrom: String? = null
    private var fitKey = 0

    private var container: View? = null
    private val handler = Handler(Looper.getMainLooper())
    private val versionTag = "v" + LauncherErrorLog.version(host).substringBefore(" (")

    private var tvStatus: TextView? = null
    private var tvRec: TextView? = null
    private var tvCvt: TextView? = null
    private var tvCvtUnit: TextView? = null
    private var tvRatio: TextView? = null
    private var tvPri: TextView? = null
    private var tvSec: TextView? = null
    private var tvRpm: TextView? = null
    private var tvLoad: TextView? = null
    private var tvSpeed: TextView? = null
    private var tvThrottle: TextView? = null
    private var tvCoolant: TextView? = null
    private var tvBattery: TextView? = null
    private var tvInfo: TextView? = null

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

    private fun defaultTitle(id: String): String = when (id) {
        "rpm" -> "Rotação"
        "speed" -> "Velocidade"
        "load" -> "Carga do motor"
        "thr" -> "Acelerador"
        "coolant" -> "Líquido do motor"
        "battery" -> "Bateria"
        "cvt" -> "Fluido CVT"
        "ratio" -> "Relação (prov.)"
        "pri" -> "Polia primária"
        else -> "Polia secundária"
    }

    private fun unitOf(id: String): String = when (id) {
        "rpm" -> "RPM"
        "speed" -> "km/h"
        "load", "thr" -> "%"
        "coolant", "cvt" -> "°C"
        "battery" -> "V"
        "ratio" -> "primária / secundária"
        else -> "rpm (prov.)"
    }

    private fun title(id: String): String =
        host.prefs.getString("car_name_$id", null)?.takeIf { it.isNotBlank() } ?: defaultTitle(id)

    private fun order(group: String, defaults: List<String>): List<String> {
        val saved = host.prefs.getString("car_order_$group", null)
            ?.split(",")?.filter { it.isNotBlank() } ?: return defaults
        return if (saved.size == defaults.size && saved.toSet() == defaults.toSet()) saved else defaults
    }

    private fun editLocked(): Boolean = host.currentSpeed().kmh > 5f

    private fun rebuild() {
        hide()
        show()
    }

    private fun gauge(id: String, group: String): Gauge {
        val box = host.card().apply {
            gravity = Gravity.CENTER
            minimumHeight = host.dp(88)
            setPadding(host.dp(6), host.dp(8), host.dp(6), host.dp(8))
            setOnClickListener { onGaugeTap(id) }
            setOnLongClickListener {
                showCardOptions(id)
                true
            }
        }
        val titleView = host.label(title(id), 12f, host.colMuted).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        box.addView(titleView)
        val value = host.label("--", 28f, host.colText, bold = true)
        box.addView(value, LinearLayout.LayoutParams(-2, -2).apply { topMargin = host.dp(2) })
        val unitView = host.label(unitOf(id), 11f, host.colMuted).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        box.addView(unitView)
        val g = Gauge(id, group, box, titleView, value, unitView)
        gauges[id] = g
        return g
    }

    private fun onGaugeTap(id: String) {
        val from = moveFrom
        if (from == null) {
            host.telemetryUi.show()
            return
        }
        val a = gauges[from]
        val b = gauges[id]
        if (a == null || b == null) {
            moveFrom = null
            return
        }
        if (from == id) {
            moveFrom = null
            a.view.alpha = 1f
            update()
            return
        }
        if (a.group != b.group) {
            Toast.makeText(host, "Só é possível trocar dentro do mesmo grupo.", Toast.LENGTH_SHORT).show()
            return
        }
        if (editLocked()) {
            Toast.makeText(host, "Edição bloqueada com o carro em movimento.", Toast.LENGTH_SHORT).show()
            return
        }
        val group = a.group
        val defaults = if (group == "motor") motorIds else cvtIds
        val ids = order(group, defaults).toMutableList()
        val i = ids.indexOf(from)
        val j = ids.indexOf(id)
        if (i >= 0 && j >= 0) {
            ids[i] = id
            ids[j] = from
            host.prefs.edit().putString("car_order_$group", ids.joinToString(",")).apply()
        }
        moveFrom = null
        rebuild()
    }

    private fun showCardOptions(id: String) {
        if (editLocked()) {
            Toast.makeText(host, "Edição bloqueada com o carro em movimento.", Toast.LENGTH_SHORT).show()
            return
        }
        val group = gauges[id]?.group ?: return
        host.newDialog().setTitle(title(id))
            .setItems(arrayOf("Mover", "Renomear", "Restaurar nome", "Restaurar ordem do grupo")) { _, index ->
                when (index) {
                    0 -> startMove(id)
                    1 -> renameCard(id)
                    2 -> {
                        host.prefs.edit().remove("car_name_$id").apply()
                        rebuild()
                    }
                    3 -> {
                        host.prefs.edit().remove("car_order_$group").apply()
                        rebuild()
                    }
                }
            }.show()
    }

    private fun startMove(id: String) {
        moveFrom = id
        gauges[id]?.view?.alpha = 0.5f
        update()
    }

    private fun renameCard(id: String) {
        val input = LauncherDialogs.input(host, host.isNight).apply {
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            filters = arrayOf(android.text.InputFilter.LengthFilter(24))
            setText(host.prefs.getString("car_name_$id", "") ?: "")
            hint = defaultTitle(id)
            selectAll()
        }
        val dialog = host.newDialog().setTitle("Nome do cartão")
            .setMessage("Até 24 caracteres. Deixe vazio para usar o nome original.")
            .setView(input).setPositiveButton("Salvar", null).setNegativeButton("Cancelar", null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val name = input.text.toString().trim()
                if (name.any { Character.isISOControl(it) }) {
                    input.error = "Use um nome em uma linha"
                } else {
                    val e = host.prefs.edit()
                    if (name.isEmpty()) e.remove("car_name_$id") else e.putString("car_name_$id", name)
                    e.apply()
                    dialog.dismiss()
                    rebuild()
                }
            }
        }
        dialog.show()
    }

    /** Linha de células de mesma largura. height = -1 preenche a altura que a linha recebe. */
    private fun row(cells: List<View>, height: Int): LinearLayout = LinearLayout(host).apply {
        orientation = LinearLayout.HORIZONTAL
        cells.forEachIndexed { i, v ->
            addView(v, LinearLayout.LayoutParams(0, height, 1f).apply {
                if (i < cells.size - 1) rightMargin = host.dp(8)
            })
        }
    }

    /** Grupo de cartões: as linhas dividem a altura disponível do grupo. */
    private fun group(title: String, titleColor: Int, rows: List<List<View>>): LinearLayout {
        val g = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }
        g.addView(host.label(title, 12f, titleColor).apply {
            gravity = Gravity.START
            setPadding(host.dp(4), 0, 0, host.dp(4))
        }, LinearLayout.LayoutParams(-2, -2))
        rows.forEachIndexed { r, cells ->
            g.addView(row(cells, -1), LinearLayout.LayoutParams(-1, 0, 1f).apply {
                if (r < rows.size - 1) bottomMargin = host.dp(8)
            })
        }
        return g
    }

    private fun chip(text: String, action: () -> Unit): View =
        host.label(text, 16f, host.colText).apply {
            setPadding(host.dp(8), host.dp(14), host.dp(8), host.dp(14))
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            background = host.cardBg(host.dp(14).toFloat())
            isClickable = true
            setOnClickListener { action() }
        }

    /** Ajusta o tamanho do número, do título e da unidade ao tamanho real dos cartões (altura e largura). */
    private fun fitText() {
        val list = gauges.values.toList()
        if (list.isEmpty()) return
        val d = host.resources.displayMetrics.density
        val h = list.minOf { it.view.height }
        val w = list.minOf { it.view.width }
        if (h <= 0 || w <= 0) return
        val hdp = h / d
        val wdp = w / d
        val valueSp = minOf(hdp * 0.34f, wdp * 0.30f).coerceIn(28f, 72f)
        val titleSp = minOf(hdp * 0.14f, wdp * 0.12f).coerceIn(12f, 22f)
        val unitSp = (titleSp * 0.8f).coerceIn(11f, 18f)
        val key = (valueSp * 10).toInt() * 1000 + (titleSp * 10).toInt()
        if (key == fitKey) return
        fitKey = key
        val s = host.prefs.getFloat("ui_scale", 1f)
        list.forEach { g ->
            g.value.setTextSize(TypedValue.COMPLEX_UNIT_SP, valueSp * s)
            g.title.setTextSize(TypedValue.COMPLEX_UNIT_SP, titleSp * s)
            g.unit.setTextSize(TypedValue.COMPLEX_UNIT_SP, unitSp * s)
        }
    }

    fun show() {
        if (container != null) return
        gauges.clear()
        moveFrom = null
        fitKey = 0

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
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        tvStatus = status
        bar.addView(status, LinearLayout.LayoutParams(-2, -2))
        panel.addView(bar, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = host.dp(10) })

        val scroll = ScrollView(host).apply { isFillViewport = true }
        val content = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }

        val motor = order("motor", motorIds).map { gauge(it, "motor") }
        val cvtGroup = order("cvt", cvtIds).map { gauge(it, "cvt") }
        tvRpm = gauges["rpm"]?.value
        tvSpeed = gauges["speed"]?.value
        tvLoad = gauges["load"]?.value
        tvThrottle = gauges["thr"]?.value
        tvCoolant = gauges["coolant"]?.value
        tvBattery = gauges["battery"]?.value
        tvCvt = gauges["cvt"]?.value
        tvCvtUnit = gauges["cvt"]?.unit
        tvRatio = gauges["ratio"]?.value
        tvPri = gauges["pri"]?.value
        tvSec = gauges["sec"]?.value

        // Os grupos ficam com toda a altura que sobra; as linhas de cartões dividem essa altura.
        val groups = LinearLayout(host).apply { orientation = LinearLayout.HORIZONTAL }
        groups.addView(
            group("MOTOR", host.colMuted, motor.map { it.view }.chunked(3)),
            LinearLayout.LayoutParams(0, -1, 3f).apply { rightMargin = host.dp(12) }
        )
        groups.addView(
            group("CÂMBIO CVT", host.colAccent, cvtGroup.map { it.view }.chunked(2)),
            LinearLayout.LayoutParams(0, -1, 2f)
        )
        groups.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> fitText() }
        content.addView(groups, LinearLayout.LayoutParams(-1, 0, 1f).apply { bottomMargin = host.dp(6) })

        val info = host.label("Contador 2103: --", 12f, host.colMuted).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(host.dp(6), 0, host.dp(6), 0)
        }
        tvInfo = info
        content.addView(info, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = host.dp(8) })
        content.addView(
            row(
                listOf(
                    chip("Telemetria completa") { host.telemetryUi.show() },
                    chip("Viagem GPS") { host.extras.showSettings() },
                    chip("Radares") { host.radarUi.showMenu() }
                ),
                host.dp(56)
            ),
            LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = host.dp(8) }
        )
        val recChip = chip("● Gravar dados") { LauncherRecordService.toggle(host, host.obdManager) }
        tvRec = recChip as? TextView
        content.addView(
            row(
                listOf(
                    chip("Scanner OBD2") { host.showObdMenu() },
                    chip("Sistema e diagnóstico") { host.showSystemMenu() },
                    chip("Registro de erros") { host.showErrorLog() },
                    recChip
                ),
                host.dp(56)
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
        moveFrom = null
        gauges.clear()
        tvStatus = null
        tvRec = null
        tvCvt = null
        tvCvtUnit = null
        tvRatio = null
        tvPri = null
        tvSec = null
        tvRpm = null
        tvLoad = null
        tvSpeed = null
        tvThrottle = null
        tvCoolant = null
        tvBattery = null
        tvInfo = null
    }

    private fun update() {
        val mgr = host.obdManager
        val d = mgr?.latestData
        val state = mgr?.state
        val live = state == LauncherObdManager.ConnectionState.CONNECTED

        val statusText = when (state) {
            LauncherObdManager.ConnectionState.CONNECTED -> "OBD2 conectado"
            LauncherObdManager.ConnectionState.CONNECTING -> "OBD2 conectando..."
            LauncherObdManager.ConnectionState.ERROR -> "OBD2 com erro"
            else -> "OBD2 desconectado"
        }
        val rec = LauncherRecordService.live
        tvStatus?.text = statusText + "\n" + versionTag + (if (rec) " · ● REC" else "")
        tvRec?.text = if (rec) "■ Parar gravação" else "● Gravar dados"

        val cvt = d?.cvtFluidTempC ?: -1
        if (live && cvt >= 0) {
            tvCvt?.text = "$cvt°"
            tvCvt?.setTextColor(cvtTempColor(cvt))
            tvCvtUnit?.text = when {
                cvt > 105 -> "°C · muito quente"
                cvt > 90 -> "°C · quente"
                else -> "°C"
            }
        } else {
            tvCvt?.text = "--"
            tvCvt?.setTextColor(host.colText)
            tvCvtUnit?.text = "°C"
        }

        val ratio = d?.ratio ?: -1f
        tvRatio?.text = if (live && ratio > 0f) String.format(Locale.US, "%.2f", ratio) else "--"

        val pri = d?.priRpm ?: -1
        tvPri?.text = if (live && pri >= 0) pri.toString() else "--"

        val sec = d?.secRpm ?: -1
        tvSec?.text = if (live && sec >= 0) sec.toString() else "--"

        val rpm = d?.rpm ?: -1
        tvRpm?.text = if (live && rpm >= 0) rpm.toString() else "--"

        val load = d?.loadPct ?: -1
        tvLoad?.text = if (live && load >= 0) load.toString() else "--"

        val speed = d?.speedKmh ?: -1
        tvSpeed?.text = if (live && speed >= 0) speed.toString() else "--"

        val thr = d?.throttlePct ?: -1
        tvThrottle?.text = if (live && thr >= 0) thr.toString() else "--"

        val coolant = d?.coolantTempC ?: -1
        if (live && coolant >= 0) {
            tvCoolant?.text = "$coolant°"
            tvCoolant?.setTextColor(coolantTempColor(coolant))
        } else {
            tvCoolant?.text = "--"
            tvCoolant?.setTextColor(host.colText)
        }

        val volts = d?.batteryVoltage ?: -1f
        tvBattery?.text = if (live && volts > 0f) String.format(Locale.US, "%.1f", volts) else "--"
        tvBattery?.setTextColor((if (live && volts > 0f) batteryColor(volts, rpm) else null) ?: host.colText)

        val cnt = d?.cvtCounter ?: -1
        tvInfo?.text = if (moveFrom != null) {
            "Toque em outro cartão do mesmo grupo para trocar de lugar. Toque no mesmo cartão para cancelar."
        } else {
            "Contador 2103: " + (if (live && cnt >= 0) cnt.toString() else "--") +
                " (a confirmar) · polias e relação provisórias"
        }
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
