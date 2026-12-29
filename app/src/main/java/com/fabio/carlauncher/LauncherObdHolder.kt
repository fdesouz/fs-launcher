package com.fabio.carlauncher

import android.content.Context

/** Um único gerenciador do OBD2 por processo: a gravação continua com outro app na frente. */
object LauncherObdHolder {
    /** Adaptador OBD2 do carro, usado como padrão quando nenhum foi salvo ainda. */
    const val DEFAULT_ADDRESS = "AA:BB:BB:11:22:33"

    @Volatile private var instance: LauncherObdManager? = null
    @Volatile var uiVisible = false

    @Synchronized
    fun get(context: Context): LauncherObdManager {
        val cur = instance
        if (cur != null) return cur
        seedDefaultAddress(context.applicationContext)
        val created = LauncherObdManager(context.applicationContext)
        instance = created
        LauncherAdvisor.start(context.applicationContext)
        return created
    }

    fun peek(): LauncherObdManager? = instance

    /** Grava o adaptador padrão uma única vez, só se não houver outro salvo. */
    private fun seedDefaultAddress(context: Context) {
        val prefs = context.getSharedPreferences("launcher", Context.MODE_PRIVATE)
        if (prefs.getBoolean("obd_default_seeded", false)) return
        val editor = prefs.edit().putBoolean("obd_default_seeded", true)
        if (prefs.getString("obd_device_address", null).isNullOrBlank()) {
            editor.putString("obd_device_address", DEFAULT_ADDRESS)
        }
        editor.apply()
    }
}
