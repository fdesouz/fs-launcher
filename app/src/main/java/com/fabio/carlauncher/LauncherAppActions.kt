package com.fabio.carlauncher

import android.app.AlertDialog
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import android.text.InputType
import android.widget.Toast
import java.io.File

// Acoes ao segurar um app na gaveta: abrir, colocar em card/atalho, renomear, informacoes, exportar APK e desinstalar.

internal fun MainActivity.appAlias(pkg: String): String? =
    prefs.getString("app_name_$pkg", null)?.takeIf { it.isNotBlank() }

internal fun MainActivity.isSystemApp(pkg: String): Boolean = try {
    val f = packageManager.getApplicationInfo(pkg, 0).flags
    (f and ApplicationInfo.FLAG_SYSTEM) != 0 && (f and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
} catch (e: Exception) {
    false
}

internal fun MainActivity.refreshDrawer() {
    drawerGrid.adapter = newAppAdapter(loadApps(false))
}

internal fun MainActivity.showAppOptions(app: AppEntry) {
    val original = appLabel(app.pkg) ?: app.label
    val system = isSystemApp(app.pkg)
    val options = ArrayList<String>()
    val actions = ArrayList<() -> Unit>()
    options.add("Abrir"); actions.add { launchPackage(app.pkg) }
    options.add("Colocar em um card ou atalho"); actions.add { chooseTileFor(app) }
    options.add("Renomear na gaveta"); actions.add { renameApp(app, original) }
    if (appAlias(app.pkg) != null) {
        options.add("Restaurar nome original ($original)")
        actions.add { prefs.edit().remove("app_name_" + app.pkg).apply(); refreshDrawer() }
    }
    options.add("Informações do app"); actions.add { openAppInfo(app.pkg) }
    options.add("Exportar APK"); actions.add { exportApk(app) }
    options.add(if (system) "Desinstalar (app do sistema)" else "Desinstalar")
    actions.add {
        if (system) {
            Toast.makeText(this, "App do sistema: o Android não deixa desinstalar. Em Informações do app dá para desativar.", Toast.LENGTH_LONG).show()
        } else {
            confirmUninstall(app, original)
        }
    }
    newDialog().setTitle(app.label)
        .setItems(options.toTypedArray()) { _, i -> actions[i]() }
        .setNegativeButton("Fechar", null)
        .show()
}

/** Copia o APK instalado para Download/FS-Launcher, para consulta ou backup pessoal. */
internal fun MainActivity.exportApk(app: AppEntry) {
    val info = try {
        packageManager.getApplicationInfo(app.pkg, 0)
    } catch (e: Exception) {
        Toast.makeText(this, "Não achei o app: " + e.message, Toast.LENGTH_LONG).show()
        return
    }
    val src = File(info.sourceDir)
    val version = try { packageManager.getPackageInfo(app.pkg, 0).versionName ?: "" } catch (_: Exception) { "" }
    val name = (app.pkg + (if (version.isNotEmpty()) "-$version" else "") + ".apk").replace(Regex("[^A-Za-z0-9._-]"), "_")
    Toast.makeText(this, "Exportando $name...", Toast.LENGTH_SHORT).show()
    Thread {
        try {
            val where: String
            if (Build.VERSION.SDK_INT >= 29) {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, "application/vnd.android.package-archive")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/FS-Launcher")
                }
                val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: throw IllegalStateException("não foi possível criar o arquivo")
                val out = contentResolver.openOutputStream(uri)
                    ?: throw IllegalStateException("não foi possível gravar o arquivo")
                out.use { o -> src.inputStream().use { it.copyTo(o) } }
                where = "Download/FS-Launcher/$name"
            } else {
                val dir = File(getExternalFilesDir(null), "apk")
                dir.mkdirs()
                val dest = File(dir, name)
                src.copyTo(dest, true)
                where = dest.absolutePath
            }
            runOnUiThread { Toast.makeText(this, "APK salvo em $where", Toast.LENGTH_LONG).show() }
        } catch (e: Exception) {
            runOnUiThread { Toast.makeText(this, "Não foi possível exportar: " + e.message, Toast.LENGTH_LONG).show() }
        }
    }.start()
}

internal fun MainActivity.chooseTileFor(app: AppEntry) {
    // Fora desta lista: o card Apps (gaveta) e o atalho Carro, para nunca perder o acesso a eles.
    val tiles = cardTiles.filter { it.key != tApps.key } + dockTiles.filter { it.key != tCar.key }
    val names = tiles.map { t ->
        val kind = if (cardTiles.any { it.key == t.key }) "Card" else "Atalho"
        val current = tileTitle(t, assignedPackage(t))
        "$kind: ${t.label}   (agora: $current)"
    }.toTypedArray()
    newDialog().setTitle("Colocar " + app.label + " em...")
        .setItems(names) { _, i ->
            val t = tiles[i]
            saveTile(t, app.pkg)
            prefs.edit().remove("tile_name_" + t.key).apply()
            refreshTiles()
            Toast.makeText(this, app.label + " agora está em " + t.label + ".", Toast.LENGTH_LONG).show()
        }
        .setNegativeButton("Cancelar", null)
        .show()
}

internal fun MainActivity.renameApp(app: AppEntry, original: String) {
    val input = LauncherDialogs.input(this, isNight).apply {
        setSingleLine(true)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
        filters = arrayOf(android.text.InputFilter.LengthFilter(30))
        setText(appAlias(app.pkg) ?: "")
        hint = original
        selectAll()
    }
    val dialog = newDialog().setTitle("Nome na gaveta")
        .setMessage("Até 30 caracteres. Deixe vazio para voltar ao nome original. Não altera o nome do app no Android.")
        .setView(input).setPositiveButton("Salvar", null).setNegativeButton("Cancelar", null).create()
    dialog.setOnShowListener {
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val name = input.text.toString().trim()
            if (name.any { Character.isISOControl(it) }) {
                input.error = "Use um nome em uma linha"
            } else {
                val e = prefs.edit()
                if (name.isEmpty()) e.remove("app_name_" + app.pkg) else e.putString("app_name_" + app.pkg, name)
                e.apply()
                refreshDrawer()
                dialog.dismiss()
            }
        }
    }
    dialog.show()
}

internal fun MainActivity.openAppInfo(pkg: String) {
    try {
        startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    } catch (e: Exception) {
        Toast.makeText(this, "Esta central não tem a tela de informações do app.", Toast.LENGTH_LONG).show()
    }
}

internal fun MainActivity.confirmUninstall(app: AppEntry, original: String) {
    newDialog().setTitle("Desinstalar $original?")
        .setMessage("Remove o app e os dados dele. O Android ainda vai pedir a confirmação final.")
        .setPositiveButton("Desinstalar") { _, _ ->
            try {
                startActivity(
                    Intent(Intent.ACTION_DELETE, Uri.parse("package:" + app.pkg))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
                prefs.edit().remove("app_name_" + app.pkg).apply()
            } catch (e: Exception) {
                Toast.makeText(this, "Não foi possível desinstalar: " + e.message, Toast.LENGTH_LONG).show()
            }
        }
        .setNegativeButton("Cancelar", null)
        .show()
}
