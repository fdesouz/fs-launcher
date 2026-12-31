package com.fabio.carlauncher

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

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

internal fun MainActivity.accentIndex(): Int = prefs.getInt("ui_accent_idx", 0).coerceIn(0, ACCENT_NAMES.size - 1)

/** Cor de destaque única: vale para o launcher e para o FS Rádio. */
internal fun MainActivity.showAccentChooser() {
    newDialog().setTitle("Cor de destaque")
        .setSingleChoiceItems(ACCENT_NAMES, accentIndex()) { d, which ->
            d.dismiss()
            prefs.edit().putInt("ui_accent_idx", which).apply()
            recreate()
        }
        .setNegativeButton("Cancelar", null)
        .show()
}

internal fun MainActivity.presetIndex(): Int = prefs.getInt("ui_preset", 0).coerceIn(0, PRESET_NAMES.size - 1)

/** Cores da miniatura do estilo: fundo, cartão, destaque e texto apagado. O Padrão usa as cores de hoje. */
private fun presetPreview(night: Boolean, i: Int): IntArray {
    val pv = (if (night) PRESET_NIGHT else PRESET_DAY)[i]
    return if (pv != null) intArrayOf(Color.parseColor(pv[0]), Color.parseColor(pv[1]), Color.parseColor(pv[4]), Color.parseColor(pv[6]))
    else if (night) intArrayOf(Color.parseColor("#111418"), Color.parseColor("#20252D"), Color.parseColor("#A8C7FA"), Color.parseColor("#A9B1BC"))
    else intArrayOf(Color.parseColor("#EDF0F5"), Color.parseColor("#FFFFFF"), Color.parseColor("#1A5FB4"), Color.parseColor("#556070"))
}

private fun MainActivity.presetRow(i: Int, selected: Boolean, onPick: () -> Unit): View {
    val c = presetPreview(isNight, i)
    val preview = FrameLayout(this).apply {
        background = GradientDrawable().apply {
            setColor(c[0])
            cornerRadius = dp(12).toFloat()
            setStroke(dp(1).coerceAtLeast(1), c[3])
        }
    }
    val inner = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(8), dp(8), dp(8), dp(8))
    }
    val card1 = FrameLayout(this).apply {
        background = GradientDrawable().apply { setColor(c[1]); cornerRadius = dp(8).toFloat() }
        addView(View(this@presetRow).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(c[2]) }
        }, FrameLayout.LayoutParams(dp(14), dp(14), Gravity.CENTER))
    }
    val card2 = FrameLayout(this).apply {
        background = GradientDrawable().apply { setColor(c[1]); cornerRadius = dp(8).toFloat() }
        addView(View(this@presetRow).apply {
            background = GradientDrawable().apply { setColor(c[3]); cornerRadius = dp(2).toFloat() }
        }, FrameLayout.LayoutParams(dp(24), dp(4), Gravity.CENTER))
    }
    inner.addView(card1, LinearLayout.LayoutParams(dp(40), dp(40)))
    inner.addView(card2, LinearLayout.LayoutParams(dp(40), dp(40)).apply { leftMargin = dp(8) })
    preview.addView(inner, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
    return LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(24), dp(10), dp(24), dp(10))
        background = pressable(Color.TRANSPARENT, colRipple, dp(8).toFloat())
        isClickable = true
        setOnClickListener { onPick() }
        addView(preview, LinearLayout.LayoutParams(dp(112), dp(56)))
        addView(TextView(this@presetRow).apply {
            text = PRESET_NAMES[i] + (if (selected) "  ✓" else "")
            textSize = 18f
            setTextColor(colText)
            setPadding(dp(16), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, -2, 1f))
    }
}

/** Estilo do launcher e do FS Rádio: lista com uma miniatura de cada um. */
internal fun MainActivity.showPresetChooser() {
    val holder = arrayOfNulls<AlertDialog>(1)
    val cur = presetIndex()
    val rows = PRESET_NAMES.indices.map { i ->
        presetRow(i, i == cur) {
            holder[0]?.dismiss()
            prefs.edit().putInt("ui_preset", i).apply()
            recreate()
        }
    }
    holder[0] = LauncherRows.show(this, isNight, "Estilo", null, rows)
}

internal fun MainActivity.showAppearance() {
    var changed = false
    val rows = listOf(
        LauncherRows.nav(this, isNight, "Tema claro/escuro", themeLabel()) { showThemeChooser() },
        LauncherRows.nav(this, isNight, "Estilo", PRESET_NAMES[presetIndex()]) { showPresetChooser() },
        LauncherRows.nav(this, isNight, "Cor de destaque", ACCENT_NAMES[accentIndex()]) { showAccentChooser() },
        LauncherRows.nav(this, isNight, "Fonte") { showFontChoices() },
        LauncherRows.nav(this, isNight, "Peso da fonte") {
            newDialog().setTitle("Peso da fonte")
                .setItems(arrayOf("Regular", "Médio", "Negrito")) { _, choice ->
                    prefs.edit().putInt("ui_weight", intArrayOf(400, 500, 700)[choice]).apply(); recreate()
                }.show()
        },
        LauncherRows.nav(this, isNight, "Tamanho dos textos") {
            newDialog().setTitle("Tamanho dos textos")
                .setItems(arrayOf("Compacto", "Padrão", "Grande")) { _, choice ->
                    prefs.edit().putFloat("ui_scale", floatArrayOf(0.9f, 1f, 1.1f)[choice]).apply(); recreate()
                }.show()
        },
        LauncherRows.toggle(this, isNight, "Usar ícones dos apps", null, prefs.getBoolean("ui_app_icons", false)) { on ->
            prefs.edit().putBoolean("ui_app_icons", on).apply()
            changed = true
            null
        },
        LauncherRows.toggle(this, isNight, "Nomes no dock", null, prefs.getBoolean("ui_dock_labels", true)) { on ->
            prefs.edit().putBoolean("ui_dock_labels", on).apply()
            changed = true
            null
        },
        LauncherRows.nav(this, isNight, "Escurecimento extra") { nightDimmer.showSettings() },
        LauncherRows.nav(this, isNight, "Papel de parede") { showWallpaperMenu() },
        LauncherRows.toggle(this, isNight, "Modo estacionado", "Relógio grande com o carro parado", extras.prefs.getBoolean("park_enabled", false)) { on ->
            extras.prefs.edit().putBoolean("park_enabled", on).apply()
            extras.interaction()
            null
        },
        LauncherRows.nav(this, isNight, "Tempo do modo estacionado", "${extras.prefs.getInt("park_minutes", 5)} minutos") { showParkTimeMenu() }
    )
    LauncherRows.show(this, isNight, "Aparência", null, rows) { if (changed) recreate() }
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
