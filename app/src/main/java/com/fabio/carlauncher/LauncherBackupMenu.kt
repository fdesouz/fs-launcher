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

internal fun MainActivity.exportBackup() {
    try {
        startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE); type = "application/json"
            putExtra(Intent.EXTRA_TITLE, "launcher-backup.json")
        }, 710)
    } catch (e: Exception) { toast("O sistema não oferece um seletor para salvar arquivos.") }
}

internal fun MainActivity.importBackup() {
    try {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE); type = "*/*"
        }, 711)
    } catch (e: Exception) { toast("O sistema não oferece um seletor de arquivos.") }
}

internal fun MainActivity.readLimited(uri: Uri, limit: Int): ByteArray {
    return contentResolver.openInputStream(uri)?.use { input ->
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            require(output.size() + count <= limit) { "Arquivo maior que o limite permitido." }
            output.write(buffer, 0, count)
        }
        output.toByteArray()
    } ?: error("Não foi possível abrir o arquivo.")
}

internal fun MainActivity.backupBytes(): ByteArray {
    val values = JSONObject()
    allTiles.forEach { t -> val key = "tile_" + t.key; if (prefs.contains(key)) values.put(key, prefs.getString(key, "")) }
    allTiles.forEach { t ->
        val key="tile_name_"+t.key
        if(prefs.contains(key))values.put(key,prefs.getString(key,""))
    }
    values.put("ui_font", prefs.getString("ui_font", "system"))
    values.put("ui_weight", prefs.getInt("ui_weight", 400))
    values.put("ui_scale", prefs.getFloat("ui_scale", 1f).toDouble())
    values.put("ui_app_icons", prefs.getBoolean("ui_app_icons", false))
    values.put("ui_dock_labels", prefs.getBoolean("ui_dock_labels", true))
    values.put("ui_altitude", prefs.getBoolean("ui_altitude", true))
    values.put("ui_theme_mode", themeMode())
    val fonts = JSONObject()
    fontSlots.forEach { slot ->
        val file = fontFile(slot)
        if (file.isFile) fonts.put(slot, android.util.Base64.encodeToString(file.readBytes(), android.util.Base64.NO_WRAP))
    }
    return JSONObject().put("format", "com.fabio.carlauncher.backup").put("version", 3)
        .put("settings", values).put("fonts", fonts)
        .put("modules", LauncherDataBackup.export(this, extras))
        .toString().toByteArray(Charsets.UTF_8)
}

internal fun MainActivity.restoreBackup(bytes: ByteArray) {
    require(!LauncherRadarService.running && !LauncherTripService.live) { "Pare os monitores de radar e viagem antes de restaurar." }
    LauncherDataBackup.validate(this, extras, JSONObject(String(bytes, Charsets.UTF_8)))
    val liveWallpaper=java.io.File(filesDir,"launcher-wallpaper.jpg")
    val recoveryWallpaper=java.io.File(filesDir,"before-restore-wallpaper.jpg")
    val hadWallpaper=liveWallpaper.isFile
    val wasWallpaperEnabled=extras.prefs.getBoolean("wall_enabled",false)
    if(hadWallpaper)liveWallpaper.copyTo(recoveryWallpaper,overwrite=true)
    else if(recoveryWallpaper.exists())require(recoveryWallpaper.delete()) { "Falha ao preparar recuperação" }
    val previous = backupBytes()
    java.io.File(filesDir, "before-restore.json").writeBytes(previous)
    try {
        restoreBackupValidated(bytes)
    } catch (failure: Exception) {
        try {
            restoreBackupValidated(previous)
            if(hadWallpaper)recoveryWallpaper.copyTo(liveWallpaper,overwrite=true)
            else if(liveWallpaper.exists())require(liveWallpaper.delete())
            require(extras.prefs.edit().putBoolean("wall_enabled",wasWallpaperEnabled).commit())
            extras.reloadWallpaper()
        } catch (rollback: Exception) {
            throw IllegalStateException("Falha ao restaurar e reverter. Cópia anterior em before-restore.json. ${rollback.message}", failure)
        }
        LauncherErrorLog.record(this,"Restauração do backup",failure)
        throw failure
    }
    toast("Backup restaurado. Monitores continuam parados.")
    recreate()
}

internal fun MainActivity.restoreBackupValidated(bytes: ByteArray) {
    val root = JSONObject(String(bytes, Charsets.UTF_8))
    require(root.getString("format") == "com.fabio.carlauncher.backup" && root.getInt("version") in listOf(1, 2, 3)) { "Formato de backup incompatível." }
    val settings = root.getJSONObject("settings")
    val restoredNames=mutableMapOf<String,String>()
    allTiles.forEach { tile ->
        val key="tile_name_"+tile.key
        if(settings.has(key)) {
            val name=settings.get(key)
            require(name is String && name.length <= 30 && name.none { Character.isISOControl(it) }) { "Nome de card inválido" }
            if(name.isNotBlank())restoredNames[key]=name.trim()
        }
    }
    val slot = settings.getString("ui_font")
    require(slot == "system" || slot in fontSlots) { "Fonte inválida." }
    val weight = settings.getInt("ui_weight")
    val scale = settings.getDouble("ui_scale").toFloat()
    require(weight in listOf(400, 500, 700) && scale.isFinite() && scale in 0.8f..1.2f) { "Tipografia inválida." }
    val themeMode = if (settings.has("ui_theme_mode")) settings.getString("ui_theme_mode") else null
    require(themeMode == null || themeMode in listOf("auto", "day", "night")) { "Tema inválido." }
    val fonts = root.getJSONObject("fonts")
    val staged = mutableMapOf<String, ByteArray>()
    val testFile = java.io.File(cacheDir, "font-validation.tmp")
    try {
        fontSlots.forEach { name ->
            if (fonts.has(name)) {
                val data = android.util.Base64.decode(fonts.getString(name), android.util.Base64.DEFAULT)
                require(data.isNotEmpty() && data.size <= 4 * 1024 * 1024) { "Fonte excede 4 MB." }
                testFile.writeBytes(data); Typeface.createFromFile(testFile)
                staged[name] = data
            }
        }
    } finally { testFile.delete() }
    require(slot == "system" || staged.containsKey(slot)) { "Backup não contém a fonte selecionada." }
    val edit = prefs.edit()
    allTiles.forEach { tile ->
        val nameKey="tile_name_"+tile.key
        val name=restoredNames[nameKey]
        if(name==null)edit.remove(nameKey) else edit.putString(nameKey,name)
    }
    allTiles.forEach { tile ->
        val key = "tile_" + tile.key
        if (settings.has(key)) {
            val value = settings.get(key)
            require(value is String && value.length <= 255) { "Atalho inválido." }
            edit.putString(key, value)
        } else edit.remove(key)
    }
    arrayOf("ui_app_icons", "ui_dock_labels", "ui_altitude").forEach { key ->
        val value = settings.get(key)
        require(value is Boolean) { "Configuração inválida." }
        edit.putBoolean(key, value)
    }
    if (themeMode != null) edit.putString("ui_theme_mode", themeMode)
    // Preserve the previous state before applying a validated backup.
    // Recovery snapshot is written once by restoreBackup().
    staged.forEach { (name, data) ->
        val file = fontFile(name); file.parentFile?.mkdirs(); file.writeBytes(data)
    }
    require(edit.putString("ui_font", slot).putInt("ui_weight", weight).putFloat("ui_scale", scale).commit()) { "Falha ao gravar configurações." }
    LauncherDataBackup.restore(this, extras, root)
    // Success feedback is handled only after all modules were restored.
}
