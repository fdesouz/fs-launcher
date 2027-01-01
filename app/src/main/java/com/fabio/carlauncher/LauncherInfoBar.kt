package com.fabio.carlauncher

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.location.Geocoder
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.text.InputType
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.style.RelativeSizeSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextClock
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Calendar
import java.util.Locale
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

// Parte da MainActivity separada em arquivo próprio (funções de extensão).

/** Legenda sob a placa de velocidade: "km/h", "km/h · OBD" ou "km/h · GPS". */
internal var speedUnitLabel: TextView? = null

/** Temperatura do carro (sensor CAN), na linha "C" do bloco do tempo. */
internal var tvCarTemp: TextView? = null

// ------------------------------------------------------------------ home

internal fun MainActivity.buildHome() {
    homeView = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL

        // Menos espaço nas bordas superior e inferior.
        // Mantém o recuo horizontal usado pelo cabeçalho.
        setPadding(dp(24), dp(28), dp(24), dp(6))
    }

    // A faixa superior fica com 92 dp para acomodar o velocímetro maior.
    homeView.addView(
        buildInfoBar().apply { minimumHeight = dp(104) },
        LinearLayout.LayoutParams(-1, -2).apply {
            leftMargin = dp(6)
            rightMargin = dp(6)
        }
    )

    // Uma única linha de cartões, ocupando a altura restante.
    cardsRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
    }

    homeView.addView(
        cardsRow,
        LinearLayout.LayoutParams(-1, 0, 1f).apply {
            topMargin = dp(6)
            bottomMargin = dp(6)
        }
    )

    // Dock inferior mais compacto.
    dockRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    homeView.addView(
        dockRow,
        LinearLayout.LayoutParams(-1, dp(56))
    )
}

/** Esquerda: relógio e velocidade. Centro: mídia e Bluetooth. Direita: tempo, temperatura e cidade. */
internal fun MainActivity.buildInfoBar(): View {
    // Escuta a temperatura externa que a central recebe do carro (CAN).
    LauncherCarTemp.start(applicationContext)

    val bar = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setBaselineAligned(false)
        // fs-header-three-blocks-0151
    }

    val left = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        isClickable = true
        setOnClickListener { showWeatherDetails() }
        setOnLongClickListener {
            showDiagnostics()
            true
        }
    }
    weatherIcon = WeatherGlyphView(this)
    weatherIcon.night = isNight
    left.addView(weatherIcon, LinearLayout.LayoutParams(dp(44), dp(44)))

    // Textos do clima alinhados pela borda direita. Largura do bloco = linha mais larga.
    val info = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(6), 0, 0, 0)
    }
    // Linha 1: "C" = sensor do carro e "P" = previsão, lado a lado. A letra é pequena e o número maior.
    fun tempGroup(tag: String, value: TextView): LinearLayout {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.BOTTOM
        row.addView(label(tag, 11f, colMuted).apply { setPadding(0, 0, dp(4), dp(4)) })
        row.addView(value)
        return row
    }
    val carTemp = label("--°", 22f, colMuted, light = true)
    carTemp.contentDescription = "Temperatura externa do carro"
    tvCarTemp = carTemp
    tvTemp = label("--°", 22f, colText, light = true)
    tvCond = label("", 11f, colMuted).apply { maxLines = 1; maxWidth = dp(120); ellipsize = TextUtils.TruncateAt.END }
    val temps = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.BOTTOM
    }
    temps.addView(tempGroup("C", carTemp))
    temps.addView(tempGroup("P", tvTemp), LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(16) })
    info.addView(temps, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.END })
    // Linha 2: condição e cidade.
    tvCity = label("", 12f, colMuted).apply {
        maxLines = 1
        maxWidth = dp(90)
        ellipsize = TextUtils.TruncateAt.END
        setPadding(dp(10), 0, 0, 0)
    }
    val place = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.END or Gravity.CENTER_VERTICAL
    }
    place.addView(tvCond)
    place.addView(tvCity)
    info.addView(place, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.END })
    tvWeatherRisk = label("Chuva — · UV —", 11f, colMuted).apply {
        setSingleLine(true)
        maxWidth = dp(150)
        ellipsize = TextUtils.TruncateAt.END
    }
    info.addView(tvWeatherRisk, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.END })
    left.addView(info)

    val right = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        isClickable = true
        setOnClickListener { if (!hasLocationPermission()) openAppDetails() }
    }
    val speedCol = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
    }
    tvSpeed = SpeedPlateView(this).apply {
        text = "--"
        maxLines = 1
        gravity = Gravity.CENTER
        includeFontPadding = false
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 34f)
        setTextColor(Color.BLACK)
        typeface = selectedTypeface()
        contentDescription = "Velocidade atual"
    }
    speedCol.addView(tvSpeed, LinearLayout.LayoutParams(dp(84), dp(84)))
    // fs-speed-unit-fit-0141
    val unitLabel = label("km/h", 11f, colMuted).apply {
        includeFontPadding = true
        gravity = Gravity.CENTER
        setSingleLine(true)
        minimumHeight = dp(18)
        setPadding(0, dp(2), 0, dp(2))
    }
    speedUnitLabel = unitLabel
    speedCol.addView(unitLabel, LinearLayout.LayoutParams(dp(84), -2))
    right.addView(speedCol)
    // placa-click-011b
    tvSpeed.isClickable = true
    tvSpeed.setOnClickListener { chooseSpeedLimit() }
    speedCol.isClickable = true
    speedCol.setOnClickListener { chooseSpeedLimit() }

    right.addView(
        View(this).apply { setBackgroundColor(Color.TRANSPARENT) },
        LinearLayout.LayoutParams(dp(1), dp(38)).apply {
            leftMargin = dp(8)
            rightMargin = dp(8)
        }
    )

    val altCol = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        visibility = if (prefs.getBoolean("ui_altitude", true)) View.VISIBLE else View.GONE
        isClickable = true
        setOnClickListener { openDateSettings() }
        contentDescription = "Abrir configurações de data e hora"
    }
    tvAlt = label("--", 26f, colText, light = true)
    tvAltLabel = label("altitude (m)", 13f, colMuted)
    // Relógio e data no lugar da altitude.
    altCol.visibility = View.VISIBLE
    altCol.gravity = Gravity.CENTER

    val clock = TextClock(this).apply {
        format12Hour = "HH:mm"
        format24Hour = "HH:mm"

        setTextSize(TypedValue.COMPLEX_UNIT_SP, 28f)
        setTextColor(colText)
        gravity = Gravity.CENTER
        includeFontPadding = false
        typeface = tvSpeed.typeface
    }

    altCol.addView(
        clock,
        LinearLayout.LayoutParams(dp(104), -2)
    )

    // Divisória discreta, seguindo a ideia do bloco Bluetooth.
    altCol.addView(
        View(this).apply {
            setBackgroundColor(colDivider)
        },
        LinearLayout.LayoutParams(dp(80), dp(1)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = dp(5)
            bottomMargin = dp(5)
        }
    )

    val dateClock = TextClock(this).apply {
        format12Hour = "dd/MM"
        format24Hour = "dd/MM"

        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        setTextColor(colMuted)
        gravity = Gravity.CENTER
        includeFontPadding = false
        typeface = tvSpeed.typeface
    }

    altCol.addView(
        dateClock,
        LinearLayout.LayoutParams(dp(104), -2)
    )
    right.addView(altCol)
    // Three sibling containers share the full measured height of the row.
    // Their contents are centered as groups, not aligned individually.
    val speedAndDate = FrameLayout(this).apply {
        addView(right, FrameLayout.LayoutParams(-2, -2, Gravity.START or Gravity.CENTER_VERTICAL))
    }
    val brightnessAndMedia = FrameLayout(this).apply {
        addView(buildMediaWidget(), FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
    }
    val connectionAndWeather = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setBaselineAligned(false)
        addView(LauncherBluetoothPanel(this@buildInfoBar, isNight),
            LinearLayout.LayoutParams(dp(128), -2).apply { rightMargin = dp(8) })
        // O bloco do tempo desce um pouco para não ficar sob os botões do topo (tema e engrenagem).
        addView(left, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(26) })
    }
    val connectionAndWeatherBlock = FrameLayout(this).apply {
        addView(connectionAndWeather, FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.CENTER_VERTICAL))
    }
    bar.addView(speedAndDate, LinearLayout.LayoutParams(-2, -1))
    bar.addView(brightnessAndMedia, LinearLayout.LayoutParams(0, -1, 1f).apply {
        leftMargin = dp(24)
        rightMargin = dp(24)
    })
    bar.addView(connectionAndWeatherBlock, LinearLayout.LayoutParams(-2, -1))
    return bar
}

// ------------------------------------------------------------------ tempo

internal fun MainActivity.maybeFetchWeather() {
    // Chamada a cada 2 s pelo ticker: aproveita para atualizar a temperatura do carro.
    updateWeatherViews()
    val a = anyLoc ?: return
    val now = SystemClock.elapsedRealtime()
    val stale = weatherAt == 0L || now - weatherAt > (if (weatherFailed) 60_000L else 20 * 60_000L)
    if (weatherLoading || !stale) return
    if (weatherFailed && weatherAt != 0L && now - weatherAt < 60_000L) return
    weatherLoading = true
    Thread {
        val w = requestWeather(a.latitude, a.longitude)
        runOnUiThread {
            weatherLoading = false
            weatherAt = SystemClock.elapsedRealtime()
            if (w != null) {
                weather = w
                weatherFailed = false
                MainActivity.cachedWeather = w
                MainActivity.cachedWeatherAt = weatherAt
                if (w.sunriseMin in 0 until w.sunsetMin) {
                    prefs.edit().putInt("sun_rise_min", w.sunriseMin).putInt("sun_set_min", w.sunsetMin).apply()
                }
            } else {
                weatherFailed = true
            }
            updateWeatherViews()
        }
    }.start()
    updateWeatherViews()
}

internal fun MainActivity.requestWeather(lat: Double, lon: Double): Weather? = LauncherWeather.request(lat, lon)

internal fun MainActivity.weatherKind(code: Int): Int = LauncherWeather.kind(code)

/**
 * Duas temperaturas: "C" = sensor do carro (sempre mostra a ultima leitura, em cor normal;
 * fica esmaecida so se tiver mais de 6 h) e "P" = previsão.
 */
internal fun MainActivity.showTemperature(forecast: Double?) {
    val p = if (forecast != null) forecast.roundToInt().toString() + "°" else "--°"
    if (tvTemp.text.toString() != p) tvTemp.text = p
    tvTemp.contentDescription = "Temperatura da previsão"

    val car = tvCarTemp ?: return
    val last = LauncherCarTemp.last()
    val c = if (last != null) last.roundToInt().toString() + "°" else "--°"
    if (car.text.toString() != c) car.text = c
    car.setTextColor(if (last != null) colText else colMuted)
    car.alpha = if (last != null && LauncherCarTemp.ageMs() > 6L * 3_600_000L) 0.55f else 1f
}

/** Linha do diálogo "Chuva e UV" com a temperatura do carro e há quanto tempo ela chegou. */
internal fun carTempLine(): String {
    val t = LauncherCarTemp.last()
        ?: return "Temperatura do carro: ainda sem leitura. A central só avisa quando o valor muda."
    val min = LauncherCarTemp.ageMs() / 60_000L
    val ago = when {
        min < 1L -> "agora"
        min < 60L -> "há $min min"
        else -> "há ${min / 60L} h"
    }
    return "Temperatura do carro: ${t.roundToInt()}° (lida $ago)"
}

internal fun MainActivity.updateWeatherViews() {
    val w = weather
    if (w == null) {
        tvWeatherRisk.text = "Chuva — · UV —"
        weatherIcon.kind = 6
        showTemperature(null)
        tvCond.text = when {
            anyLoc == null -> "Aguardando localização"
            weatherFailed -> "Sem internet para a previsão"
            else -> "Buscando previsão..."
        }
    } else {
        weatherIcon.kind = weatherKind(w.code)
        showTemperature(w.temp)
        tvCond.text = LauncherWeather.text(w.code) + if (LauncherWeather.isStale(w, weatherFailed)) " · antiga" else ""
        tvWeatherRisk.text = LauncherWeather.riskLine(w, weatherFailed)
    }
}

internal fun MainActivity.showWeatherDetails() {
    newDialog().setTitle("Chuva e UV")
        .setMessage(LauncherWeather.details(weather, weatherFailed) + "\n\n" + carTempLine())
        .setPositiveButton("Atualizar") { _, _ ->
            weatherAt = 0L
            weatherFailed = false
            maybeFetchWeather()
        }
        .setNegativeButton("Fechar", null)
        .show()
}
