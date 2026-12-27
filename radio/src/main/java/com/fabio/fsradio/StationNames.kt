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

    fun location(ctx: Context): Location? {
        val now = SystemClock.elapsedRealtime()
        if (cachedLoc != null && now - cachedAt < 30000L) return cachedLoc
        if (ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return cachedLoc
        try {
            val m = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            var best: Location? = null
            for (p in m.getProviders(true)) {
                val l = m.getLastKnownLocation(p) ?: continue
                if (best == null || l.time > best.time) best = l
            }
            if (best != null) cachedLoc = best
            cachedAt = now
        } catch (_: Exception) { }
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
