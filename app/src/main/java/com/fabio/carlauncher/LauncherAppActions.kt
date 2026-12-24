package com.fabio.carlauncher

import android.app.AlertDialog
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.provider.Settings
import android.text.InputType
import android.widget.Toast

// Acoes ao segurar um app na gaveta: abrir, colocar em card/atalho, renomear, informacoes e desinstalar.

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
