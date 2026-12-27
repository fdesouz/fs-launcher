package com.fabio.fsradio

import android.content.Context
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

object Stations {
    class Station(
        val am: Boolean,
        val kHz: Int,
        val uf: String,
        val city: String,
        val lat: Double,
        val lon: Double,
        val erpKw: Double,
        val entity: String
    ) {
        var distKm: Double = 0.0
    }

    @Volatile private var cache: List<Station>? = null

    fun all(ctx: Context): List<Station> {
        cache?.let { return it }
        val out = ArrayList<Station>(7000)
        try {
            ctx.assets.open("estacoes_fm_am.csv").bufferedReader(Charsets.UTF_8).useLines { lines ->
                var first = true
                for (ln in lines) {
                    if (first) { first = false; continue }
                    val c = ln.split(';')
                    if (c.size < 9) continue
                    val khz = c[1].toIntOrNull() ?: continue
                    val lat = c[4].toDoubleOrNull() ?: continue
                    val lon = c[5].toDoubleOrNull() ?: continue
                    out.add(Station(c[0] == "AM", khz, c[2], c[3], lat, lon, c[6].toDoubleOrNull() ?: -1.0, c[8].trim()))
                }
            }
        } catch (_: Exception) { }
        cache = out
        return out
    }

    fun distanceKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6371.0
        val p1 = Math.toRadians(lat1)
        val p2 = Math.toRadians(lat2)
        val dp = p2 - p1
        val dl = Math.toRadians(lon2 - lon1)
        val a = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
        return 2 * r * atan2(sqrt(a), sqrt(1 - a))
    }

    fun nearby(ctx: Context, lat: Double, lon: Double, am: Boolean, maxKm: Double, limit: Int): List<Station> {
        val list = all(ctx).filter { it.am == am }
        for (s in list) s.distKm = distanceKm(lat, lon, s.lat, s.lon)
        return list.filter { it.distKm <= maxKm }.sortedBy { it.distKm }.take(limit)
    }

    fun powerLabel(erpKw: Double): String = when {
        erpKw < 0 -> ""
        erpKw >= 5.0 -> "potência alta"
        erpKw >= 1.0 -> "potência média"
        else -> "potência baixa"
    }
}
