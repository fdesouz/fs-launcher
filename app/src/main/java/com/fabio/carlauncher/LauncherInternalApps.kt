package com.fabio.carlauncher

import android.content.ComponentName
import android.content.Intent
import android.graphics.drawable.Drawable
import android.widget.Toast

/**
 * Apps que moram dentro deste mesmo APK (telas com icone proprio). Como o pacote e o do proprio launcher,
 * a gaveta o esconde; esta lista os traz de volta para a gaveta, para os cards e para os atalhos.
 * Para incluir outro, some uma linha em INTERNAL_APPS: chave, nome, desenho do conjunto do launcher e a tela.
 */
internal class InternalApp(val key: String, val label: String, val glyph: String, val target: Class<*>)

internal const val FS_RADIO = "@fsradio"
internal const val FS_MAINTENANCE = "@manutencao"

internal val INTERNAL_APPS: List<InternalApp> = listOf(
    InternalApp(FS_RADIO, "FS Rádio", "radio", com.fabio.fsradio.MainActivity::class.java),
    InternalApp(FS_MAINTENANCE, "FS Manutenção", "settings", MaintenanceActivity::class.java)
)

internal fun internalApp(key: String?): InternalApp? =
    if (key == null) null else INTERNAL_APPS.firstOrNull { it.key == key }

internal fun MainActivity.internalIcon(key: String): Drawable? {
    val app = internalApp(key) ?: return null
    return try {
        packageManager.getActivityIcon(ComponentName(this, app.target))
    } catch (_: Exception) {
        null
    }
}

/** Abre a tela do app interno em tarefa propria (aparece separada nos recentes). */
internal fun MainActivity.launchInternal(key: String): Boolean {
    val app = internalApp(key) ?: return false
    return try {
        startActivity(Intent(this, app.target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (e: Exception) {
        Toast.makeText(this, "Não foi possível abrir " + app.label + ": " + e.message, Toast.LENGTH_LONG).show()
        false
    }
}

/** Menu de segurar na gaveta para apps internos: sem exportar APK, informacoes de pacote nem desinstalar. */
internal fun MainActivity.showInternalOptions(app: AppEntry) {
    newDialog().setTitle(app.label)
        .setItems(arrayOf("Abrir", "Colocar em um card ou atalho", "Trocar ícone")) { _, i ->
            when (i) {
                0 -> launchPackage(app.pkg)
                1 -> chooseTileFor(app)
                2 -> showIconOptions(app.pkg, app.label)
            }
        }
        .setNegativeButton("Fechar", null)
        .show()
}
