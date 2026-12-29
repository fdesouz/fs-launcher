package com.fabio.fsradio

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.SystemClock

/** Acha, na base da Anatel, a estação que está sintonizada, usando a frequência e a última localização conhecida. */
object StationNames {
    private var cachedLoc: Location? = null
    private var cachedAt = 0L

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("fsradio", Context.MODE_PRIVATE)

    /** Ultima localizacao guardada no app, para funcionar quando o aparelho nao tem localizacao no momento. */
    private fun saved(ctx: Context): Location? {
        val p = prefs(ctx)
        if (!p.contains("loc_lat") || !p.contains("loc_lon")) return null
        return Location("saved").apply {
            latitude = p.getFloat("loc_lat", 0f).toDouble().let { _ -> java.lang.Double.longBitsToDouble(p.getLong("loc_lat_bits", java.lang.Double.doubleToLongBits(0.0))) }
            longitude = java.lang.Double.longBitsToDouble(p.getLong("loc_lon_bits", java.lang.Double.doubleToLongBits(0.0)))
            time = p.getLong("loc_time", 0L)
        }
    }

    private fun save(ctx: Context, l: Location) {
        prefs(ctx).edit()
            .putFloat("loc_lat", l.latitude.toFloat())
            .putFloat("loc_lon", l.longitude.toFloat())
            .putLong("loc_lat_bits", java.lang.Double.doubleToLongBits(l.latitude))
            .putLong("loc_lon_bits", java.lang.Double.doubleToLongBits(l.longitude))
            .putLong("loc_time", l.time)
            .apply()
    }

    fun location(ctx: Context): Location? {
        val now = SystemClock.elapsedRealtime()
        if (cachedLoc != null && now - cachedAt < 30000L) return cachedLoc
        if (ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            try {
                val m = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
                var best: Location? = null
                for (p in m.getProviders(true)) {
                    val l = m.getLastKnownLocation(p) ?: continue
                    if (best == null || l.time > best.time) best = l
                }
                if (best != null) {
                    cachedLoc = best
                    save(ctx, best)
                }
                cachedAt = now
            } catch (_: Exception) { }
        }
        if (cachedLoc == null) cachedLoc = saved(ctx)
        return cachedLoc
    }

    class Match(val st: Stations.Station, val distKm: Double)

    fun find(ctx: Context, am: Boolean, kHz: Int, loc: Location?): Match? {
        val l = loc ?: return null
        if (kHz <= 0) return null
        var best: Stations.Station? = null
        var bestD = 200.0
        for (s in Stations.all(ctx)) {
            if (s.am != am || Math.abs(s.kHz - kHz) > 50) continue
            val d = Stations.distanceKm(l.latitude, l.longitude, s.lat, s.lon)
            if (d < bestD) { bestD = d; best = s }
        }
        return best?.let { Match(it, bestD) }
    }
}
