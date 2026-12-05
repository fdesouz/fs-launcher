package com.fabio.carlauncher

import android.content.Context

/** Um único gerenciador do OBD2 por processo: a gravação continua com outro app na frente. */
object LauncherObdHolder {
    @Volatile private var instance: LauncherObdManager? = null
    @Volatile var uiVisible = false

    @Synchronized
    fun get(context: Context): LauncherObdManager {
        val cur = instance
        if (cur != null) return cur
        val created = LauncherObdManager(context.applicationContext)
        instance = created
        return created
    }

    fun peek(): LauncherObdManager? = instance
}
