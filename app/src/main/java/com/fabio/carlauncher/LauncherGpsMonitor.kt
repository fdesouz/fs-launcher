package com.fabio.carlauncher

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.SystemClock

/** Monitor GPS único (radares): ligado por padrão, com chave de liga/desliga. */
object LauncherGpsMonitor {
    private const val FILE = "launcher_gps_monitor"
    private var lastTry = 0L

    private fun prefs(c: Context) = c.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun isOn(c: Context): Boolean = prefs(c).getBoolean("on", true)

    fun setOn(c: Context, value: Boolean) {
        prefs(c).edit().putBoolean("on", value).apply()
    }

    private fun gpsEnabled(c: Context): Boolean = try {
        (c.getSystemService(Context.LOCATION_SERVICE) as LocationManager)
            .isProviderEnabled(LocationManager.GPS_PROVIDER)
    } catch (e: Exception) {
        false
    }

    private fun waitingReason(c: Context): String? {
        val radars = LauncherRadarStore.prefs(c)
        return when {
            !LauncherRadarStore.file(c).isFile -> "importe a base de radares"
            !radars.getBoolean("mapping_confirmed", false) -> "confirme as categorias"
            c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED -> "sem permissão de localização"
            !gpsEnabled(c) -> "GPS desligado"
            else -> null
        }
    }

    /** Texto de estado para mostrar junto da chave. */
    fun status(c: Context): String = when {
        !isOn(c) -> "Desligado"
        LauncherRadarService.running -> "Ativo, monitorando"
        else -> waitingReason(c)?.let { "Ligado, aguardando: $it" } ?: "Ligado, iniciando"
    }

    /** Inicia o serviço sozinho, sem avisos, quando tudo o que ele precisa já existe. */
    fun autoStart(host: Activity, force: Boolean) {
        if (!isOn(host) || LauncherRadarService.running) return
        val now = SystemClock.elapsedRealtime()
        if (!force && lastTry != 0L && now - lastTry < 60_000L) return
        if (waitingReason(host) != null) return
        if (LauncherForeground.preflight(host) != null) return
        lastTry = now
        try {
            LauncherRadarStore.prefs(host).edit().putBoolean("enabled", true).apply()
            val i = Intent(host, LauncherRadarService::class.java)
            if (Build.VERSION.SDK_INT >= 26) host.startForegroundService(i) else host.startService(i)
        } catch (e: Exception) {
            LauncherErrorLog.record(host, "Monitor GPS automático", e)
        }
    }
}
