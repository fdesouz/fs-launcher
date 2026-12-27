package com.fabio.carlauncher

import android.content.Context

/** Pedido do botao flutuante para abrir as configuracoes de escurecimento no launcher (segurar 5 s). */
object LauncherDimRequest {
    const val KEY = "settingsRequestAt"

    fun send(c: Context) {
        c.getSharedPreferences(LauncherDimPrefs.FILE, Context.MODE_PRIVATE).edit().putLong(KEY, System.currentTimeMillis()).apply()
    }

    fun at(c: Context): Long = c.getSharedPreferences(LauncherDimPrefs.FILE, Context.MODE_PRIVATE).getLong(KEY, 0L)
}
