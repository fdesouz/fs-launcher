package com.fabio.carlauncher

import android.content.Context

object LauncherSpeedSettings {
    private fun prefs(c: Context) = c.getSharedPreferences("launcher_speed", Context.MODE_PRIVATE)
    private fun legacy(c: Context) = c.getSharedPreferences("launcher_extras", Context.MODE_PRIVATE)

    fun migrate(c: Context) {
        val runtime = c.getSharedPreferences("launcher_runtime", Context.MODE_PRIVATE)
        if (runtime.getBoolean("speed_modes_v2", false)) return
        val old = legacy(c)
        val hadManual = old.getBoolean("speed_alert", false)
        val oldLimit = old.getInt("speed_limit", 110).coerceIn(20, 250)
        prefs(c).edit()
            .putString("mode", if (hadManual) "manual" else "auto")
            .putInt("manual_limit", if (hadManual) oldLimit else 0)
            .apply()
        runtime.edit().putBoolean("speed_modes_v2", true).apply()
    }

    fun mode(c: Context): String = prefs(c).getString("mode", "manual") ?: "manual"

    fun setMode(c: Context, value: String) {
        require(value == "auto" || value == "manual") { "Modo inválido" }
        prefs(c).edit().putString("mode", value).apply()
    }

    fun manualLimit(c: Context): Int = prefs(c).getInt("manual_limit", 0).coerceIn(0, 250)

    fun setManual(c: Context, value: Int) {
        require(value == 0 || value in 20..250) { "Use 0 ou um limite entre 20 e 250" }
        prefs(c).edit().putInt("manual_limit", value).apply()
    }

    fun autoLimit(c: Context): Int = prefs(c).getInt("auto_limit", 0).coerceIn(0, 250)

    fun applyRadar(c: Context, radarLimit: Int) {
        if (radarLimit !in 20..250) return
        if (mode(c) != "auto") return
        prefs(c).edit().putInt("auto_limit", radarLimit).apply()
    }

    fun limit(c: Context): Int = when (mode(c)) {
        "auto" -> autoLimit(c)
        else -> manualLimit(c)
    }

    fun set(c: Context, value: Int) = setManual(c, value)
}
