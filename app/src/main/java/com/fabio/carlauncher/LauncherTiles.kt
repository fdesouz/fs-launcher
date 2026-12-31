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

internal data class Tile(val key: String, val label: String, val defaultPkg: String?)
internal data class AppEntry(val label: String, val pkg: String)

internal fun MainActivity.refreshTiles() {
    cardsRow.removeAllViews()
    for (t in cardTiles) {
        cardsRow.addView(shortcutCard(t), LinearLayout.LayoutParams(0, -1, 1f).apply {
            setMargins(dp(6), 0, dp(6), 0)
        })
    }
    dockRow.removeAllViews()
    // Alvo de toque do dock: 76 dp de altura (80 dp da faixa menos 2 dp de margem em cima e embaixo) e 24 dp entre itens.
    dockRow.layoutParams.height = dp(80)
    dockRow.requestLayout()
    for (t in dockTiles) {
        dockRow.addView(dockItem(t), LinearLayout.LayoutParams(0, -1, 1f).apply {
            setMargins(dp(12), dp(2), dp(12), dp(2))
        })
    }
    // Depois de desinstalar um app, a gaveta aberta volta atualizada.
    try {
        if (drawerView.visibility == View.VISIBLE) refreshDrawer()
    } catch (_: UninitializedPropertyAccessException) {
    }
}

/**
 * App do card: o escolhido pelo usuário; sem escolha, o card Rádio abre o FS Rádio (deste app) e os demais
 * usam o padrão. Quem já trocou o card mantém a escolha (inclusive vazio, de "Limpar").
 */
internal fun MainActivity.assignedPackage(t: Tile): String? {
    val saved = prefs.getString("tile_" + t.key, null)
    val pkg = saved ?: (if (t.key == "radio") FS_RADIO else t.defaultPkg)
    return if (pkg.isNullOrEmpty()) null else pkg
}

internal fun MainActivity.iconFor(pkg: String?): Drawable? {
    if (pkg == null || pkg == APPS || pkg == CAR) return null
    if (internalApp(pkg) != null) return internalIcon(pkg)
    return try {
        packageManager.getApplicationIcon(pkg)
    } catch (e: Exception) {
        null
    }
}

internal fun MainActivity.appLabel(pkg: String): String? {
    internalApp(pkg)?.let { return it.label }
    return try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (e: Exception) {
        null
    }
}

internal fun MainActivity.automaticTileTitle(t: Tile, pkg: String?): String = when {
    pkg == APPS -> "Apps"
    pkg == CAR -> "Carro"
    pkg == null || pkg == t.defaultPkg -> t.label
    else -> appLabel(pkg) ?: t.label
}

internal fun MainActivity.tileTitle(t: Tile, pkg: String?): String =
    prefs.getString("tile_name_"+t.key,null)?.takeIf { it.isNotBlank() } ?: automaticTileTitle(t,pkg)

internal fun MainActivity.showTileOptions(t: Tile) {
    val pkg = assignedPackage(t)
    val items = arrayListOf("Trocar aplicativo", "Renomear", "Restaurar nome automático", "Trocar ícone")
    // Diagnóstico aparece quando o card aponta para o rádio da central ou para o FS Rádio.
    if (pkg == LauncherRadioProbeActivity.PKG || pkg == FS_RADIO) items.add("Diagnóstico do rádio")
    newDialog().setTitle(tileTitle(t,pkg))
        .setItems(items.toTypedArray()) { _, index ->
            when(index) {
                0 -> pickApp(t,false)
                1 -> renameTile(t)
                2 -> { prefs.edit().remove("tile_name_"+t.key).apply();refreshTiles() }
                3 -> showIconOptions(tileIconKey(t), tileTitle(t,assignedPackage(t)))
                4 -> try { startActivity(Intent(this, LauncherRadioProbeActivity::class.java)) } catch (e: Exception) {
                    Toast.makeText(this, "Não foi possível abrir o diagnóstico: " + e.message, Toast.LENGTH_LONG).show()
                }
            }
        }.show()
}

internal fun MainActivity.renameTile(t: Tile) {
    val input=LauncherDialogs.input(this,isNight).apply {
        setSingleLine(true)
        inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
        filters=arrayOf(android.text.InputFilter.LengthFilter(30))
        setText(prefs.getString("tile_name_"+t.key,"") ?: "")
        hint=automaticTileTitle(t,assignedPackage(t))
        selectAll()
    }
    val dialog=newDialog().setTitle("Nome do card")
        .setMessage("Até 30 caracteres. Deixe vazio para usar o nome automático. Não altera o nome do aplicativo no Android.")
        .setView(input).setPositiveButton("Salvar",null).setNegativeButton("Cancelar",null).create()
    dialog.setOnShowListener { dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        val name=input.text.toString().trim()
        if(name.any { Character.isISOControl(it) })input.error="Use um nome em uma linha"
        else {
            val e=prefs.edit()
            if(name.isEmpty())e.remove("tile_name_"+t.key) else e.putString("tile_name_"+t.key,name)
            e.apply();refreshTiles();dialog.dismiss()
        }
    } }
    dialog.show()
}

internal fun MainActivity.tileIcon(t: Tile, pkg: String?): Drawable {
    // Icone escolhido pelo usuario para este app/card (imagem, do launcher ou original) vence tudo.
    LauncherIcons.override(this, pkg ?: ("tile:" + t.key), colAccent) { p ->
        if (p.startsWith("@") || p.startsWith("tile:")) null else iconFor(p)
    }?.let { return it }
    if (pkg == CAR) return CarSymbol(colAccent)
    if (prefs.getBoolean("ui_app_icons", false)) iconFor(pkg)?.let { return it }
    // Apps internos (FS Rádio, FS Manutenção): desenho do conjunto do launcher.
    internalApp(pkg)?.let { return OemSymbol(it.glyph, colAccent) }
    // App trocado pelo usuário: usa o ícone real do app em vez do desenho do card original.
    if (pkg != null && pkg != APPS && pkg != t.defaultPkg) iconFor(pkg)?.let { return it }
    return OemSymbol(if (pkg == APPS) "apps" else t.key, colAccent)
}

internal fun MainActivity.activateTile(t: Tile) {
    val pkg = assignedPackage(t)
    when {
        pkg == APPS -> showDrawer()
        pkg == CAR -> carPage?.show()
        pkg == null -> pickApp(t, false)
        else -> if (!launchPackage(pkg)) pickApp(t, false)
    }
}

internal fun MainActivity.dockItem(t: Tile): View {
    val pkg = assignedPackage(t)
    return LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        background = pressable(Color.TRANSPARENT, colRipple, dp(24).toFloat())
        contentDescription = tileTitle(t, pkg)
        addView(ImageView(this@dockItem).apply {
            setImageDrawable(tileIcon(t, pkg))
            scaleType = ImageView.ScaleType.FIT_CENTER
        }, LinearLayout.LayoutParams(dp(36), dp(36)))
        if (prefs.getBoolean("ui_dock_labels", true)) addView(label(tileTitle(t, pkg), 12f, colMuted).apply {
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        setOnClickListener { activateTile(t) }
        setOnLongClickListener { showTileOptions(t); true }
    }
}

internal fun MainActivity.shortcutCard(t: Tile): View {
    val pkg = assignedPackage(t)
    return card().apply {
        setPadding(dp(8), dp(8), dp(8), dp(8))
        addView(View(this@shortcutCard), LinearLayout.LayoutParams(1, 0, 1f))
        addView(ImageView(this@shortcutCard).apply {
            setImageDrawable(tileIcon(t, pkg))
            scaleType = ImageView.ScaleType.FIT_CENTER
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(colIconBg) }
            setPadding(dp(13), dp(13), dp(13), dp(13))
        }, LinearLayout.LayoutParams(dp(72), dp(72)))
        addView(label(tileTitle(t, pkg), 18f, colText).apply {
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        addView(View(this@shortcutCard), LinearLayout.LayoutParams(1, 0, 1f))
        setOnClickListener { activateTile(t) }
        setOnLongClickListener { showTileOptions(t); true }
    }
}

// ------------------------------------------------------------------ gaveta de apps

internal fun MainActivity.buildDrawer() {
    drawerView = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(28), dp(34), dp(28), dp(12))
        visibility = View.GONE
    }

    val bar = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    bar.addView(TextView(this).apply {
        text = "Voltar"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
        setTextColor(colText)
        gravity = Gravity.CENTER
        setPadding(dp(24), dp(12), dp(24), dp(12))
        minimumHeight = dp(76)
        minimumWidth = dp(120)
        background = cardBg(dp(14).toFloat())
        isClickable = true
        setOnClickListener { showHome() }
    })
    bar.addView(TextView(this).apply {
        text = "Todos os apps"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
        setTextColor(colText)
        setPadding(dp(20), 0, 0, 0)
    })
    bar.addView(TextView(this).apply {
        text = "Segure um app para ver as opções"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setTextColor(colMuted)
        setPadding(dp(20), 0, 0, 0)
    })
    drawerView.addView(bar, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })

    drawerGrid = GridView(this).apply {
        numColumns = GridView.AUTO_FIT
        columnWidth = dp(150)
        stretchMode = GridView.STRETCH_COLUMN_WIDTH
        verticalSpacing = dp(10)
        horizontalSpacing = dp(10)
        selector = ColorDrawable(Color.TRANSPARENT)
        setOnItemClickListener { _, _, position, _ ->
            val a = adapter as? AppAdapter
            a?.let { launchPackage(it.apps[position].pkg) }
        }
        setOnItemLongClickListener { _, _, position, _ ->
            val a = adapter as? AppAdapter
            a?.let {
                val app = it.apps[position]
                if (internalApp(app.pkg) != null) showInternalOptions(app) else showAppOptions(app)
            }
            true
        }
    }
    drawerView.addView(drawerGrid, LinearLayout.LayoutParams(-1, 0, 1f))
}

internal fun MainActivity.showDrawer() {
    carPage?.hide()
    drawerGrid.adapter = newAppAdapter(loadApps(false))
    homeView.visibility = View.GONE
    floatingMenu.visibility = View.GONE
    drawerView.visibility = View.VISIBLE
}

internal fun MainActivity.showHome() {
    carPage?.hide()
    drawerView.visibility = View.GONE
    homeView.visibility = View.VISIBLE
    floatingMenu.visibility = View.VISIBLE
}

// ------------------------------------------------------------------ apps

internal fun MainActivity.loadApps(showAll: Boolean): List<AppEntry> {
    val pm = packageManager
    val list: List<AppEntry> = try {
        if (!showAll) {
            val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            pm.queryIntentActivities(i, 0).map {
                AppEntry(it.loadLabel(pm).toString(), it.activityInfo.packageName)
            }
        } else {
            pm.getInstalledPackages(PackageManager.GET_ACTIVITIES)
                .filter { p -> p.activities?.any { it.exported } == true }
                .map { p -> AppEntry(p.applicationInfo?.loadLabel(pm)?.toString() ?: p.packageName, p.packageName) }
        }
    } catch (e: Exception) {
        Toast.makeText(this, "Não consegui listar os apps: " + e.message, Toast.LENGTH_LONG).show()
        emptyList()
    }
    // O próprio pacote fica de fora; os apps internos (FS Rádio, FS Manutenção) entram pela lista INTERNAL_APPS.
    val others = list
        .filter { it.pkg != packageName }
        .distinctBy { it.pkg }
    val internals = INTERNAL_APPS.map { AppEntry(it.label, it.key) }
    return (others + internals)
        .map { AppEntry(appAlias(it.pkg) ?: it.label, it.pkg) }
        .sortedBy { it.label.lowercase() }
}

/** Abre um app pelo pacote. Tenta o ícone normal, depois qualquer tela MAIN, depois a primeira tela exportada. */
internal fun MainActivity.launchPackage(pkg: String): Boolean {
    if (pkg == APPS) {
        showDrawer()
        return true
    }
    if (pkg == CAR) {
        carPage?.show()
        return true
    }
    if (internalApp(pkg) != null) return launchInternal(pkg)
    val pm = packageManager
    var intent: Intent? = pm.getLaunchIntentForPackage(pkg)

    if (intent == null) {
        val ri = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).setPackage(pkg), 0).firstOrNull()
        if (ri != null) {
            intent = Intent(Intent.ACTION_MAIN).setClassName(pkg, ri.activityInfo.name)
        }
    }
    if (intent == null) {
        try {
            val info = pm.getPackageInfo(pkg, PackageManager.GET_ACTIVITIES)
            val act = info.activities?.firstOrNull { it.exported }
            if (act != null) intent = Intent().setClassName(pkg, act.name)
        } catch (e: Exception) {
        }
    }
    if (intent == null) {
        Toast.makeText(this, "Não achei uma tela para abrir em $pkg", Toast.LENGTH_LONG).show()
        return false
    }
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    return try {
        startActivity(intent)
        true
    } catch (e: Exception) {
        Toast.makeText(this, "Falhou ao abrir $pkg: " + e.message, Toast.LENGTH_LONG).show()
        false
    }
}

internal fun MainActivity.saveTile(t: Tile, pkg: String) {
    prefs.edit().putString("tile_" + t.key, pkg).apply()
    refreshTiles()
}

internal fun MainActivity.pickApp(t: Tile, showAll: Boolean) {
    val apps = listOf(AppEntry("Todos os apps (gaveta)", APPS)) + loadApps(showAll)
    val names = apps.map { if (it.pkg == APPS) it.label else if (internalApp(it.pkg) != null) it.label + "   (neste app)" else it.label + "   (" + it.pkg + ")" }.toTypedArray()
    newDialog()
        .setTitle("Escolher app para " + t.label)
        .setItems(names) { _, i -> saveTile(t, apps[i].pkg) }
        .setPositiveButton("Digitar pacote") { _, _ -> typePackage(t) }
        .setNeutralButton(if (showAll) "Só com ícone" else "Todos os pacotes") { _, _ -> pickApp(t, !showAll) }
        .setNegativeButton("Limpar") { _, _ -> saveTile(t, "") }
        .show()
}

internal fun MainActivity.typePackage(t: Tile) {
    val input = LauncherDialogs.input(this, isNight).apply {
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        hint = "ex.: com.hcn.autoradio"
        setSingleLine()
    }
    newDialog()
        .setTitle("Pacote para " + t.label)
        .setView(input)
        .setPositiveButton("Salvar") { _, _ ->
            val p = input.text.toString().trim()
            if (p.isNotEmpty()) saveTile(t, p)
        }
        .setNegativeButton("Cancelar", null)
        .show()
}
