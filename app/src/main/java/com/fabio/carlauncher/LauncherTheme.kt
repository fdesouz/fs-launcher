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
import android.text.TextUtils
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

// ------------------------------------------------------------------ tema claro / escuro

internal fun MainActivity.themeMode(): String = prefs.getString("ui_theme_mode", "auto") ?: "auto"

/** Auto: escuro entre o pôr e o nascer do sol (vindos da previsão); sem dados, das 18h às 6h. */
internal fun MainActivity.computeNight(): Boolean = when (themeMode()) {
    "day" -> false
    "night" -> true
    else -> {
        val cal = Calendar.getInstance()
        val now = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        val rise = prefs.getInt("sun_rise_min", 6 * 60)
        val set = prefs.getInt("sun_set_min", 18 * 60)
        now < rise || now >= set
    }
}

// Cores de destaque: as mesmas do FS Rádio. O índice fica em ui_accent_idx, nas preferências do launcher (o rádio lê a mesma chave).
// O primeiro item usa o destaque do estilo escolhido.
internal val ACCENT_NAMES = arrayOf("Padrão do estilo", "Verde", "Laranja", "Vermelho", "Roxo")
private val ACCENT_NIGHT_HEX = arrayOf<String?>(null, "#81C995", "#FFB74D", "#F28B82", "#D0BCFF")
private val ACCENT_DAY_HEX = arrayOf<String?>(null, "#1E7B34", "#C25E00", "#B3261E", "#6750A4")

// Estilos: o índice fica em ui_preset, nas preferências do launcher (o rádio lê a mesma chave e tem a mesma tabela).
// Ordem das cores: fundo, cartão, cartão apertado, borda (vazio = sem borda), destaque, texto, texto apagado, mídia, fundo do ícone, divisória.
internal val PRESET_NAMES = arrayOf("Padrão", "OEM sóbrio", "Android Auto", "Escuro com âmbar")
internal val PRESET_NIGHT = arrayOf<Array<String>?>(
    null,
    arrayOf("#15171A", "#1F2227", "#2E343C", "#2A2F36", "#9DB4D0", "#E6E8EB", "#9AA1AA", "#1B1E22", "#2B333D", "#30353C"),
    arrayOf("#121315", "#2A2D31", "#3A3E44", "", "#8AB4F8", "#E8EAED", "#9AA0A6", "#25282C", "#2F3C55", "#3C4043"),
    arrayOf("#0A0A0B", "#17171A", "#2A2418", "#26231F", "#FFB74D", "#ECE7DF", "#A8A196", "#131316", "#2A2216", "#2D2B28")
)
internal val PRESET_DAY = arrayOf<Array<String>?>(
    null,
    arrayOf("#ECEEF1", "#FFFFFF", "#E1E6EC", "#D9DDE2", "#3F5F8A", "#1B1F24", "#5A6470", "#FFFFFF", "#E6ECF3", "#D0D5DB"),
    arrayOf("#F1F3F4", "#FFFFFF", "#E8EAED", "#DADCE0", "#1A73E8", "#202124", "#5F6368", "#FFFFFF", "#E8F0FE", "#DADCE0"),
    arrayOf("#F6F1E8", "#FFFFFF", "#F0E6D5", "#E4DACB", "#C25E00", "#211C14", "#6B6254", "#FFFFFF", "#FBEBD3", "#E0D6C5")
)

private fun pc(s: String): Int = if (s.isEmpty()) Color.TRANSPARENT else Color.parseColor(s)

internal fun mixColors(a: Int, b: Int, t: Float): Int = Color.argb(
    (Color.alpha(a) + (Color.alpha(b) - Color.alpha(a)) * t).roundToInt(),
    (Color.red(a) + (Color.red(b) - Color.red(a)) * t).roundToInt(),
    (Color.green(a) + (Color.green(b) - Color.green(a)) * t).roundToInt(),
    (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).roundToInt()
)

internal fun MainActivity.applyPalette(night: Boolean) {
    if (night) {
        colBg = Color.parseColor("#111418")
        colTop = Color.parseColor("#20252D")
        colBottom = Color.parseColor("#20252D")
        colPressTop = Color.parseColor("#35475C")
        colPressBottom = Color.parseColor("#35475C")
        colBorder = Color.TRANSPARENT
        colAccent = Color.parseColor("#A8C7FA")
        colText = Color.parseColor("#E3E7ED")
        colMuted = Color.parseColor("#A9B1BC")
        colMedia = Color.parseColor("#242A32")
        colIconBg = Color.parseColor("#2C394B")
        colRipple = Color.argb(45, 168, 199, 250)
        colDivider = Color.parseColor("#37414F")
    } else {
        colBg = Color.parseColor("#EDF0F5")
        colTop = Color.parseColor("#FFFFFF")
        colBottom = Color.parseColor("#FFFFFF")
        colPressTop = Color.parseColor("#DCE6F4")
        colPressBottom = Color.parseColor("#DCE6F4")
        colBorder = Color.parseColor("#D7DEE8")
        colAccent = Color.parseColor("#1A5FB4")
        colText = Color.parseColor("#161B22")
        colMuted = Color.parseColor("#556070")
        colMedia = Color.parseColor("#FFFFFF")
        colIconBg = Color.parseColor("#E4EDF9")
        colRipple = Color.argb(40, 26, 95, 180)
        colDivider = Color.parseColor("#CBD4E0")
    }
    // Estilo escolhido (o Padrão mantém as cores acima).
    val pi = prefs.getInt("ui_preset", 0).coerceIn(0, PRESET_NAMES.size - 1)
    val pv = (if (night) PRESET_NIGHT else PRESET_DAY)[pi]
    if (pv != null) {
        colBg = pc(pv[0])
        colTop = pc(pv[1])
        colBottom = colTop
        colPressTop = pc(pv[2])
        colPressBottom = colPressTop
        colBorder = pc(pv[3])
        colAccent = pc(pv[4])
        colText = pc(pv[5])
        colMuted = pc(pv[6])
        colMedia = pc(pv[7])
        colIconBg = pc(pv[8])
        colDivider = pc(pv[9])
        colRipple = Color.argb(if (night) 45 else 40, Color.red(colAccent), Color.green(colAccent), Color.blue(colAccent))
    }
    // Cor de destaque escolhida (o primeiro item mantém o destaque do estilo).
    val idx = prefs.getInt("ui_accent_idx", 0).coerceIn(0, ACCENT_NAMES.size - 1)
    val hex = (if (night) ACCENT_NIGHT_HEX else ACCENT_DAY_HEX)[idx]
    if (hex != null) {
        val a = Color.parseColor(hex)
        colAccent = a
        colIconBg = mixColors(colTop, a, 0.22f)
        colRipple = Color.argb(if (night) 45 else 40, Color.red(a), Color.green(a), Color.blue(a))
    }
    // Cores ativas para os diálogos e as linhas de menu (objetos que não enxergam a MainActivity).
    LauncherColors.set(pv != null, colTop, colText, colMuted, colAccent)
}

/** Se o tema pedido (ou o horário, no modo Auto) mudou, recria a tela com as cores novas. */
internal fun MainActivity.checkTheme() {
    if (!themeRecreating && computeNight() != isNight && !LauncherDialogs.hasOpen(this)) {
        themeRecreating = true
        recreate()
    }
}

internal fun MainActivity.themeLabel(): String = when (themeMode()) {
    "day" -> "Tema: Claro"
    "night" -> "Tema: Escuro"
    else -> "Tema: Auto"
}

internal fun MainActivity.setThemeMode(mode: String) {
    prefs.edit().putString("ui_theme_mode", mode).apply()
    if (!themeRecreating) {
        themeRecreating = true
        recreate()
    }
}

internal fun MainActivity.cycleTheme() {
    setThemeMode(
        when (themeMode()) {
            "auto" -> "day"
            "day" -> "night"
            else -> "auto"
        }
    )
}

internal fun MainActivity.showThemeChooser() {
    val modes = arrayOf("auto", "day", "night")
    val names = arrayOf("Automático (nascer e pôr do sol)", "Sempre claro", "Sempre escuro")
    val current = modes.indexOf(themeMode()).coerceAtLeast(0)
    newDialog().setTitle("Tema")
        .setSingleChoiceItems(names, current) { d, which ->
            d.dismiss()
            setThemeMode(modes[which])
        }
        .setNegativeButton("Cancelar", null)
        .show()
}

internal fun MainActivity.floatButton(text: String, action: () -> Unit): TextView = TextView(this).apply {
    this.text = text
    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
    setTextColor(colMuted)
    setPadding(dp(14), dp(8), dp(14), dp(8))
    isClickable = true
    setOnClickListener { action() }
}

internal fun MainActivity.iconButton(view: View, action: () -> Unit): View = view.apply {
    layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
    background = pressable(Color.TRANSPARENT, colRipple, dp(20).toFloat())
    setPadding(dp(6), dp(6), dp(6), dp(6))
    isClickable = true
    setOnClickListener { action() }
}

internal fun MainActivity.newDialog(): AlertDialog.Builder = LauncherDialogs.builder(this, isNight)

// ------------------------------------------------------------------ utilidades

internal fun MainActivity.dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

internal fun MainActivity.toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

internal fun MainActivity.card(): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    gravity = Gravity.CENTER_HORIZONTAL
    background = cardBg(dp(22).toFloat())
    isClickable = true
}

internal fun MainActivity.cardBg(radius: Float): StateListDrawable {
    fun shape(top: Int, bottom: Int) =
        GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(top, bottom)).apply {
            cornerRadius = radius
            setStroke(dp(1).coerceAtLeast(1), colBorder)
        }
    return StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_pressed), shape(colPressTop, colPressBottom))
        addState(intArrayOf(), shape(colTop, colBottom))
    }
}

internal fun MainActivity.pressable(normal: Int, pressed: Int, radius: Float): StateListDrawable {
    fun shape(color: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius
    }
    return StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_pressed), shape(pressed))
        addState(intArrayOf(), shape(normal))
    }
}
