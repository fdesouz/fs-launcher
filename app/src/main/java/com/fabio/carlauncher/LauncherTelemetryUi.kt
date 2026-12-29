package com.fabio.carlauncher

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

class LauncherTelemetryUi(
    private val host: Activity,
    private val root: FrameLayout,
    private val getObdManager: () -> LauncherObdManager?,
    private val isNight: () -> Boolean
) {
    private var container: View? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val versionTag = "v" + LauncherErrorLog.version(host).substringBefore(" (")
    private var baseTextColor: Int = Color.WHITE

    private var tvSpeedTitle: TextView? = null
    private var tvSpeedVal: TextView? = null
    private var tvSpeedUnit: TextView? = null
    private var tvRpmVal: TextView? = null
    private var tvLoadVal: TextView? = null
    private var tvThrottleVal: TextView? = null
    private var tvCoolantVal: TextView? = null
    private var tvBatteryVal: TextView? = null
    private var tvCvtTempVal: TextView? = null
    private var tvRatioVal: TextView? = null
    private var tvPriVal: TextView? = null
    private var tvSecVal: TextView? = null
    private var tvCounterVal: TextView? = null
    private var tvStatus: TextView? = null
    private var tvDebug: TextView? = null
    private var tvCvtRaw: TextView? = null

    private fun dp(v: Int): Int = (v * host.resources.displayMetrics.density + 0.5f).toInt()

    fun isOpen(): Boolean = container != null

    private fun shareReport(text: String) {
        try {
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "FS-Launcher relatório CVT")
                putExtra(Intent.EXTRA_TEXT, text)
            }
            host.startActivity(Intent.createChooser(send, "Enviar relatório"))
        } catch (e: Exception) {
            Toast.makeText(host, "Não foi possível enviar: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun exportReport() {
        val mgr = getObdManager()
        if (mgr == null) {
            Toast.makeText(host, "OBD2 indisponível", Toast.LENGTH_SHORT).show()
            return
        }
        shareReport(mgr.buildReport())
    }

    private fun saveReport() {
        val mgr = getObdManager()
        if (mgr == null) {
            Toast.makeText(host, "OBD2 indisponível", Toast.LENGTH_SHORT).show()
            return
        }
        val text = mgr.buildReport()
        if (Build.VERSION.SDK_INT < 29) {
            shareReport(text)
            return
        }
        val name = "FS-Launcher-CVT-" +
            SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".txt"
        try {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/FS-Launcher")
            }
            val uri = host.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("não foi possível criar o arquivo")
            val stream = host.contentResolver.openOutputStream(uri)
                ?: throw IllegalStateException("não foi possível gravar o arquivo")
            stream.use { it.write(text.toByteArray(Charsets.UTF_8)) }
            Toast.makeText(host, "Salvo em Download/FS-Launcher/$name", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(host, "Não foi possível salvar: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun topButton(label: String, textColor: Int, bg: Int, action: () -> Unit): TextView =
        TextView(host).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(textColor)
            setPadding(dp(14), dp(8), dp(14), dp(8))
            background = GradientDrawable().apply {
                setColor(bg)
                cornerRadius = dp(12).toFloat()
            }
            isClickable = true
            setOnClickListener { action() }
        }

    private fun column(title: String, titleColor: Int, rows: List<List<View?>>): LinearLayout {
        val col = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(host).apply {
            text = title
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(titleColor)
            setTypeface(typeface, Typeface.BOLD)
            letterSpacing = 0.1f
            setPadding(dp(4), 0, 0, dp(6))
        })
        rows.forEachIndexed { r, cells ->
            val line = LinearLayout(host).apply { orientation = LinearLayout.HORIZONTAL }
            cells.forEachIndexed { i, v ->
                val child: View = v ?: View(host)
                line.addView(child, LinearLayout.LayoutParams(0, dp(104), 1f).apply {
                    if (i < cells.size - 1) rightMargin = dp(8)
                })
            }
            col.addView(line, LinearLayout.LayoutParams(-1, -2).apply {
                if (r < rows.size - 1) bottomMargin = dp(8)
            })
        }
        return col
    }

    fun show() {
        if (container != null) return
        val night = isNight()

        val bgColor = if (night) Color.parseColor("#111418") else Color.parseColor("#EDF0F5")
        val cardColor = if (night) Color.parseColor("#20252D") else Color.parseColor("#FFFFFF")
        val textColor = if (night) Color.parseColor("#E3E7ED") else Color.parseColor("#161B22")
        val mutedColor = if (night) Color.parseColor("#A9B1BC") else Color.parseColor("#556070")
        val accentColor = if (night) Color.parseColor("#A8C7FA") else Color.parseColor("#1A5FB4")
        baseTextColor = textColor

        val panel = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bgColor)
            isClickable = true
            setPadding(dp(20), dp(16), dp(20), dp(16))
        }

        val topBar = LinearLayout(host).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val btnBack = TextView(host).apply {
            text = "← Voltar"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setTextColor(textColor)
            setPadding(dp(16), dp(8), dp(16), dp(8))
            background = GradientDrawable().apply {
                setColor(cardColor)
                cornerRadius = dp(12).toFloat()
            }
            isClickable = true
            setOnClickListener { hide() }
        }
        topBar.addView(btnBack)

        val titleBox = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), 0, 0, 0)
        }
        titleBox.addView(TextView(host).apply {
            text = "Telemetria & Câmbio CVT (JF011E)"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            setTextColor(textColor)
            setTypeface(typeface, Typeface.BOLD)
        })
        titleBox.addView(TextView(host).apply {
            text = versionTag
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(mutedColor)
        })
        topBar.addView(titleBox, LinearLayout.LayoutParams(0, -2, 1f))

        topBar.addView(
            topButton("Salvar .txt", accentColor, cardColor) { saveReport() },
            LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(8) }
        )
        topBar.addView(
            topButton("Enviar", accentColor, cardColor) { exportReport() },
            LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(12) }
        )

        tvStatus = TextView(host).apply {
            text = "OBD2: Aguardando..."
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(mutedColor)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.END
        }
        topBar.addView(tvStatus, LinearLayout.LayoutParams(dp(150), -2))
        panel.addView(topBar, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) })

        val scroll = ScrollView(host).apply { isFillViewport = true }
        val content = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
        }

        val cardSpeed = createGaugeCard("Velocidade", "--", "km/h", cardColor, textColor, mutedColor)
        tvSpeedVal = cardSpeed.second
        tvSpeedTitle = (cardSpeed.first as LinearLayout).getChildAt(0) as TextView
        tvSpeedUnit = (cardSpeed.first as LinearLayout).getChildAt(2) as TextView
        val cardRpm = createGaugeCard("Rotação", "--", "RPM", cardColor, textColor, mutedColor)
        tvRpmVal = cardRpm.second
        val cardLoad = createGaugeCard("Carga do motor", "--", "%", cardColor, textColor, mutedColor)
        tvLoadVal = cardLoad.second
        val cardThr = createGaugeCard("Acelerador", "--", "%", cardColor, textColor, mutedColor)
        tvThrottleVal = cardThr.second
        val cardCoolant = createGaugeCard("Líquido do motor", "--", "°C", cardColor, textColor, mutedColor)
        tvCoolantVal = cardCoolant.second
        val cardVolt = createGaugeCard("Bateria", "--", "Volts", cardColor, textColor, mutedColor)
        tvBatteryVal = cardVolt.second

        val cardCvtTemp = createGaugeCard("Fluido CVT", "--", "°C · estimado", cardColor, accentColor, mutedColor)
        tvCvtTempVal = cardCvtTemp.second
        val cardRatio = createGaugeCard("Relação", "--", "primária ÷ secundária", cardColor, textColor, mutedColor)
        tvRatioVal = cardRatio.second
        val cardPri = createGaugeCard("Polia primária", "--", "rpm", cardColor, textColor, mutedColor)
        tvPriVal = cardPri.second
        val cardSec = createGaugeCard("Polia secundária", "--", "rpm", cardColor, textColor, mutedColor)
        tvSecVal = cardSec.second
        val cardCounter = createGaugeCard("Valor fixo 2103", "--", "sem significado confirmado", cardColor, textColor, mutedColor)
        tvCounterVal = cardCounter.second

        val colMotor = column(
            "MOTOR", mutedColor,
            listOf(
                listOf(cardSpeed.first, cardRpm.first),
                listOf(cardLoad.first, cardThr.first),
                listOf(cardCoolant.first, cardVolt.first)
            )
        )
        val colCvt = column(
            "CÂMBIO CVT", accentColor,
            listOf(
                listOf(cardCvtTemp.first, cardRatio.first),
                listOf(cardPri.first, cardSec.first),
                listOf(cardCounter.first, null)
            )
        )
        val columns = LinearLayout(host).apply { orientation = LinearLayout.HORIZONTAL }
        columns.addView(colMotor, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(8) })
        columns.addView(colCvt, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(8) })
        content.addView(columns, LinearLayout.LayoutParams(-1, -2))

        tvCvtRaw = TextView(host).apply {
            typeface = Typeface.MONOSPACE
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(accentColor)
            setTextIsSelectable(true)
            setPadding(dp(4), dp(12), dp(4), 0)
        }
        content.addView(tvCvtRaw, LinearLayout.LayoutParams(-1, -2))

        tvDebug = TextView(host).apply {
            typeface = Typeface.MONOSPACE
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(mutedColor)
            setPadding(dp(4), dp(12), dp(4), 0)
        }
        content.addView(tvDebug, LinearLayout.LayoutParams(-1, -2))

        scroll.addView(content, ViewGroup.LayoutParams(-1, -1))
        panel.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        root.addView(panel, FrameLayout.LayoutParams(-1, -1))
        container = panel

        updateValues()
    }

    fun hide() {
        container?.let {
            root.removeView(it)
            container = null
            tvSpeedTitle = null
            tvSpeedVal = null
            tvSpeedUnit = null
            tvRpmVal = null
            tvLoadVal = null
            tvThrottleVal = null
            tvCoolantVal = null
            tvBatteryVal = null
            tvCvtTempVal = null
            tvRatioVal = null
            tvPriVal = null
            tvSecVal = null
            tvCounterVal = null
            tvStatus = null
            tvDebug = null
            tvCvtRaw = null
        }
    }

    fun updateValues() {
        val mgr = getObdManager() ?: return
        val data = mgr.latestData

        mainHandler.post {
            tvStatus?.text = when (mgr.state) {
                LauncherObdManager.ConnectionState.CONNECTED ->
                    if (mgr.lastError != null) "OBD2 Conectado, ${mgr.lastError}" else "OBD2 Conectado"
                LauncherObdManager.ConnectionState.CONNECTING -> "OBD2 Conectando..."
                LauncherObdManager.ConnectionState.ERROR -> "OBD2 Erro: ${mgr.lastError ?: "leitura"}"
                else -> "OBD2 Desconectado"
            }
            tvCvtRaw?.text = mgr.cvtRaw
            tvDebug?.text = mgr.debugSnapshot()

            val speed = (host as? MainActivity)?.currentSpeed()
            if (speed != null) {
                tvSpeedVal?.text = if (speed.kmh >= 0f) speed.kmh.roundToInt().toString() else "--"
                tvSpeedUnit?.text = if (speed.source.isEmpty()) "km/h" else "km/h · " + speed.source
                tvSpeedTitle?.text = if (speed.source.isEmpty()) "Velocidade" else "Velocidade · " + speed.source
            } else if (data.speedKmh >= 0) {
                tvSpeedVal?.text = data.speedKmh.toString()
                tvSpeedTitle?.text = "Velocidade · OBD"
            }
            if (data.rpm >= 0) {
                tvRpmVal?.text = data.rpm.toString()
            }
            if (data.loadPct >= 0) {
                tvLoadVal?.text = data.loadPct.toString()
            }
            if (data.throttlePct >= 0) {
                tvThrottleVal?.text = data.throttlePct.toString()
            }
            if (data.coolantTempC >= 0) {
                tvCoolantVal?.text = "${data.coolantTempC}°"
                tvCoolantVal?.setTextColor(coolantTempColor(data.coolantTempC))
            }
            if (data.batteryVoltage > 0f) {
                tvBatteryVal?.text = String.format(java.util.Locale.US, "%.1f", data.batteryVoltage)
                tvBatteryVal?.setTextColor(batteryColor(data.batteryVoltage, data.rpm) ?: baseTextColor)
            }

            if (data.cvtFluidTempC >= 0) {
                tvCvtTempVal?.text = "${data.cvtFluidTempC}°"
                tvCvtTempVal?.setTextColor(cvtTempColor(data.cvtFluidTempC))
            }

            tvRatioVal?.text = if (data.ratio > 0f) String.format(Locale.US, "%.2f", data.ratio) else "--"
            if (data.priRpm >= 0) {
                tvPriVal?.text = data.priRpm.toString()
            }
            if (data.secRpm >= 0) {
                tvSecVal?.text = data.secRpm.toString()
            }
            if (data.cvtCounter >= 0) {
                tvCounterVal?.text = data.cvtCounter.toString()
            }
        }
    }

    private fun createGaugeCard(
        title: String,
        initVal: String,
        unit: String,
        cardBg: Int,
        textCol: Int,
        mutedCol: Int
    ): Pair<View, TextView> {
        val box = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = GradientDrawable().apply {
                setColor(cardBg)
                cornerRadius = dp(14).toFloat()
            }
        }

        val tvTitle = TextView(host).apply {
            text = title
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(mutedCol)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        box.addView(tvTitle)

        val tvVal = TextView(host).apply {
            text = initVal
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f)
            setTextColor(textCol)
            setTypeface(typeface, Typeface.BOLD)
            includeFontPadding = false
        }
        box.addView(tvVal)

        val tvUnit = TextView(host).apply {
            text = unit
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(mutedCol)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        box.addView(tvUnit)

        return Pair(box, tvVal)
    }
}
