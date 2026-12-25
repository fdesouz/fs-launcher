package com.fabio.carlauncher

import android.content.Context
import android.location.Location
import android.location.LocationManager
import android.os.SystemClock

object LauncherSpeedSettings {
    /** O limite pego de um radar vale por no maximo este tempo e esta distancia do ponto onde foi aplicado. */
    private const val AUTO_MAX_MS = 10 * 60_000L
    private const val AUTO_MAX_M = 3500f
    /** Abaixo desta fracao do limite do radar, o carro provavelmente esta em outra via (marginal, rua paralela). */
    private const val MIN_SPEED_FRACTION = 0.5f

    private fun prefs(c: Context) = c.getSharedPreferences("launcher_speed", Context.MODE_PRIVATE)
    private fun legacy(c: Context) = c.getSharedPreferences("launcher_extras", Context.MODE_PRIVATE)

    private fun lastLocation(c: Context): Location? = try {
        (c.getSystemService(Context.LOCATION_SERVICE) as LocationManager).getLastKnownLocation(LocationManager.GPS_PROVIDER)
    } catch (_: Exception) {
        null
    }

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

    /**
     * Limite vindo do ultimo radar. Volta a 0 (sem limite) depois de 10 minutos ou de 3,5 km de distancia do ponto
     * em que foi aplicado; antes ele ficava preso no valor do ultimo radar ate aparecer outro.
     */
    fun autoLimit(c: Context): Int {
        val p = prefs(c)
        val value = p.getInt("auto_limit", 0).coerceIn(0, 250)
        if (value == 0) return 0
        val now = System.currentTimeMillis()
        val at = p.getLong("auto_at", 0L)
        var expired = at == 0L || at > now + 60_000L || now - at > AUTO_MAX_MS
        if (!expired) {
            val lat = p.getString("auto_lat", null)?.toDoubleOrNull()
            val lon = p.getString("auto_lon", null)?.toDoubleOrNull()
            val loc = lastLocation(c)
            if (lat != null && lon != null && loc != null) {
                val r = FloatArray(1)
                Location.distanceBetween(lat, lon, loc.latitude, loc.longitude, r)
                if (r[0] > AUTO_MAX_M) expired = true
            }
        }
        if (expired) {
            p.edit().putInt("auto_limit", 0).apply()
            return 0
        }
        return value
    }

    fun applyRadar(c: Context, radarLimit: Int) {
        if (radarLimit !in 20..250) return
        if (mode(c) != "auto") return
        val loc = lastLocation(c)
        // Velocidade muito abaixo do limite do radar: provavelmente outra via. O aviso do radar continua, so o limite nao muda.
        if (loc != null && loc.hasSpeed() && SystemClock.elapsedRealtimeNanos() - loc.elapsedRealtimeNanos in 0L..5_000_000_000L &&
            loc.speed * 3.6f < radarLimit * MIN_SPEED_FRACTION
        ) return
        val e = prefs(c).edit().putInt("auto_limit", radarLimit).putLong("auto_at", System.currentTimeMillis())
        if (loc != null) e.putString("auto_lat", loc.latitude.toString()).putString("auto_lon", loc.longitude.toString())
        else e.remove("auto_lat").remove("auto_lon")
        e.apply()
    }

    fun limit(c: Context): Int = when (mode(c)) {
        "auto" -> autoLimit(c)
        else -> manualLimit(c)
    }

    fun set(c: Context, value: Int) = setManual(c, value)
}
