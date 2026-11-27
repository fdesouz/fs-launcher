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

internal fun MainActivity.selectedTypeface(): Typeface {
    loadedTypeface?.let { return it }
    val slot = prefs.getString("ui_font", "system") ?: "system"
    val file = java.io.File(filesDir, "launcher_fonts/$slot.ttf")
    val face = try {
        if (slot != "system" && file.isFile) Typeface.createFromFile(file) else Typeface.SANS_SERIF
    } catch (e: Exception) { Typeface.SANS_SERIF }
    loadedTypeface = face
    return face
}

internal fun MainActivity.label(text: String, sp: Float, color: Int, light: Boolean = false, bold: Boolean = false): TextView =
    TextView(this).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp * prefs.getFloat("ui_scale", 1f))
        setTextColor(color)
        gravity = Gravity.CENTER
        includeFontPadding = false
        val weight = prefs.getInt("ui_weight", 400)
        typeface = if (Build.VERSION.SDK_INT >= 28) Typeface.create(selectedTypeface(), weight, false)
        else Typeface.create(selectedTypeface(), if (weight >= 600) Typeface.BOLD else Typeface.NORMAL)
    }

internal fun MainActivity.applyTypography(view: View) {
    if (view is TextView) {
        val weight = prefs.getInt("ui_weight", 400)
        view.typeface = if (Build.VERSION.SDK_INT >= 28) Typeface.create(selectedTypeface(), weight, false)
        else Typeface.create(selectedTypeface(), if (weight >= 600) Typeface.BOLD else Typeface.NORMAL)
    }
    if (view is ViewGroup) for (i in 0 until view.childCount) applyTypography(view.getChildAt(i))
}

internal fun MainActivity.showAppearance() {
    val names = arrayOf("Tema claro/escuro", "Fonte", "Peso da fonte", "Tamanho dos textos", "Ícones e informações", "Escurecimento extra")
    newDialog().setTitle("Aparência").setItems(names) { _, i ->
        when (i) {
            5 -> nightDimmer.showSettings()
            0 -> showThemeChooser()
            1 -> showFontChoices()
            2 -> newDialog().setTitle("Peso da fonte")
                .setItems(arrayOf("Regular", "Médio", "Negrito")) { _, choice ->
                    prefs.edit().putInt("ui_weight", intArrayOf(400, 500, 700)[choice]).apply(); recreate()
                }.show()
            3 -> newDialog().setTitle("Tamanho dos textos")
                .setItems(arrayOf("Compacto", "Padrão", "Grande")) { _, choice ->
                    prefs.edit().putFloat("ui_scale", floatArrayOf(0.9f, 1f, 1.1f)[choice]).apply(); recreate()
                }.show()
            4 -> {
                val keys = arrayOf("ui_app_icons", "ui_dock_labels")
                val checked = booleanArrayOf(prefs.getBoolean(keys[0], false), prefs.getBoolean(keys[1], true))
                newDialog().setTitle("Ícones e informações")
                    .setMultiChoiceItems(arrayOf("Usar ícones dos apps", "Nomes no dock"), checked) { _, index, enabled ->
                        checked[index] = enabled
                    }.setPositiveButton("Aplicar") { _, _ ->
                        val edit = prefs.edit()
                        keys.forEachIndexed { index, key -> edit.putBoolean(key, checked[index]) }
                        edit.apply(); recreate()
                    }.setNegativeButton("Cancelar", null).show()
            }
        }
    }.show()
}

internal fun MainActivity.fontFile(slot: String) = java.io.File(filesDir, "launcher_fonts/$slot.ttf")

internal fun MainActivity.showFontChoices() {
    val names = arrayOf("Padrão do Android", "Google Sans", "Samsung Sans", "Fonte personalizada")
    val labels = names.mapIndexed { index, name ->
        if (index == 0 || fontFile(fontSlots[index - 1]).isFile) name else "$name — importar arquivo"
    }.toTypedArray()
    newDialog().setTitle("Escolher fonte").setItems(labels) { _, index ->
        if (index == 0) { prefs.edit().putString("ui_font", "system").apply(); recreate() }
        else {
            val slot = fontSlots[index - 1]
            if (fontFile(slot).isFile) {
                newDialog().setTitle(names[index]).setItems(arrayOf("Usar fonte", "Substituir arquivo")) { _, choice ->
                    if (choice == 0) { prefs.edit().putString("ui_font", slot).apply(); recreate() }
                    else pickFont(index - 1)
                }.show()
            } else pickFont(index - 1)
        }
    }.show()
}

internal fun MainActivity.pickFont(index: Int) {
    try {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE); type = "*/*"
        }, 720 + index)
    } catch (e: Exception) { toast("O sistema não oferece um seletor de arquivos.") }
}
