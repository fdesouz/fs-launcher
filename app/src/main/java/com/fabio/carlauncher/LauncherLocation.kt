package com.fabio.carlauncher

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.location.Geocoder
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextClock
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Calendar
import java.util.Locale
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

// Parte da MainActivity separada em arquivo próprio (funções de extensão).

// ------------------------------------------------------------------ localização

internal fun MainActivity.hasLocationPermission() =
    checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

internal fun MainActivity.startLocation() {
    if (!hasLocationPermission() || locationActive) return
    val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
    try {
        val providers = lm.allProviders
        if (providers.contains(LocationManager.GPS_PROVIDER)) {
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, locListener)
        }
        if (providers.contains(LocationManager.NETWORK_PROVIDER)) {
            lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 10000L, 0f, locListener)
        }
        locationActive = true
        for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)) {
            val l = lm.getLastKnownLocation(p)
            val cur = anyLoc
            if (l != null && (cur == null || l.time > cur.time)) anyLoc = l
        }
    } catch (e: SecurityException) {
    } catch (e: IllegalArgumentException) {
    }
}

internal fun MainActivity.stopLocation() {
    if (!locationActive) return
    try {
        (getSystemService(Context.LOCATION_SERVICE) as LocationManager).removeUpdates(locListener)
    } catch (e: Exception) {
    }
    locationActive = false
}

internal fun MainActivity.gpsFixFresh(): Boolean =
    lastGpsFixAt != 0L && SystemClock.elapsedRealtime() - lastGpsFixAt < 10_000L

internal fun MainActivity.handleLocation(loc: Location) {
    if (loc.provider == LocationManager.GPS_PROVIDER) {
        gpsLoc = loc
        lastGpsFixAt = SystemClock.elapsedRealtime()
        anyLoc = loc
    } else if (!gpsFixFresh()) {
        anyLoc = loc
    }
    maybeFetchWeather()
    maybeGeocode()
    updateGpsViews()
}

internal fun MainActivity.compass(deg: Float): String {
    val dirs = arrayOf("N", "NE", "L", "SE", "S", "SO", "O", "NO")
    return dirs[((deg + 22.5f) / 45f).toInt() % 8]
}

/** Velocidade exibida e de onde ela veio: "OBD", "GPS" ou "" quando não há dado. */
internal data class SpeedReading(val kmh: Float, val source: String)

/** Regra única da Home e da Telemetria: OBD2 recente primeiro, GPS como reserva (modo "auto"). */
internal fun MainActivity.currentSpeed(): SpeedReading {
    val fresh = gpsFixFresh()
    val g = gpsLoc
    val gpsSpeed = if (fresh && g != null && g.hasSpeed()) g.speed * 3.6f else -1f

    val mode = prefs.getString("speed_source_mode", "auto") ?: "auto"
    val obdData = obdManager?.latestData
    val obdFresh = obdData != null && obdData.speedKmh >= 0 && (SystemClock.elapsedRealtime() - obdData.timestamp < 2500L)
    val obdSpeed = if (obdFresh) obdData!!.speedKmh.toFloat() else -1f

    return when (mode) {
        "gps" -> if (gpsSpeed >= 0f) SpeedReading(gpsSpeed, "GPS") else SpeedReading(-1f, "")
        "obd" -> if (obdSpeed >= 0f) SpeedReading(obdSpeed, "OBD") else SpeedReading(-1f, "")
        else -> when {
            obdSpeed >= 0f -> SpeedReading(obdSpeed, "OBD")
            gpsSpeed >= 0f -> SpeedReading(gpsSpeed, "GPS")
            else -> SpeedReading(-1f, "")
        }
    }
}

internal fun MainActivity.updateGpsViews() {
    (tvSpeed as? SpeedPlateView)?.limit = LauncherSpeedSettings.limit(this)
    (tvSpeed as? SpeedPlateView)?.limitMode = LauncherSpeedSettings.mode(this)
    val fresh = gpsFixFresh()
    val g = gpsLoc

    val speed = currentSpeed()
    val finalSpeed = speed.kmh

    tvSpeed.text = if (finalSpeed >= 0f) finalSpeed.roundToInt().toString() else "--"
    speedUnitLabel?.text = if (speed.source.isEmpty()) "km/h" else "km/h · " + speed.source

    if (extrasReady) {
        extras.sample(finalSpeed, finalSpeed >= 0f)
        (tvSpeed as? SpeedPlateView)?.exceeded = extras.speedColor(Color.BLACK) != Color.BLACK
    }

    if (fresh && g != null && g.hasAltitude()) {
        tvAlt.text = g.altitude.roundToInt().toString()
        tvAltLabel.text = "altitude (m)"
    } else {
        tvAlt.text = "--"
        tvAltLabel.text = when {
            !hasLocationPermission() -> "sem permissão (toque)"
            gpsEnabled() -> "procurando GPS"
            else -> "GPS sem sinal"
        }
    }

    tvCity.text = when {
        cityText != null -> cityText
        !hasLocationPermission() -> "Sem localização"
        else -> "Localizando..."
    }
}

internal fun MainActivity.gpsEnabled(): Boolean = try {
    (getSystemService(Context.LOCATION_SERVICE) as LocationManager).isProviderEnabled(LocationManager.GPS_PROVIDER)
} catch (e: Exception) {
    false
}

// ------------------------------------------------------------------ endereço

internal fun MainActivity.maybeGeocode() {
    val a = anyLoc ?: return
    val now = SystemClock.elapsedRealtime()
    val last = lastGeoLoc
    val moved = last == null || a.distanceTo(last) > 150f
    if (geoLoading || !moved || (lastGeoAt != 0L && now - lastGeoAt < 60_000L)) return
    geoLoading = true
    lastGeoLoc = a
    lastGeoAt = now
    Thread {
        val city = lookupCity(a.latitude, a.longitude)
        runOnUiThread {
            geoLoading = false
            if (city != null) {
                cityText = city
                MainActivity.cachedCity = city
            }
            updateGpsViews()
        }
    }.start()
}

internal fun MainActivity.lookupCity(lat: Double, lon: Double): String? {
    try {
        if (Geocoder.isPresent()) {
            @Suppress("DEPRECATION")
            val a = Geocoder(this, Locale("pt", "BR")).getFromLocation(lat, lon, 1)?.firstOrNull()
            val c = a?.locality ?: a?.subAdminArea
            if (!c.isNullOrEmpty()) return c
        }
    } catch (e: Exception) {
    }
    // Plano B: OpenStreetMap (uso leve, uma consulta por minuto no máximo)
    try {
        val url = URL(
            String.format(
                Locale.US,
                "https://nominatim.openstreetmap.org/reverse?format=jsonv2&lat=%.5f&lon=%.5f&zoom=12&accept-language=pt-BR",
                lat, lon
            )
        )
        val ad = JSONObject(httpGet(url)).getJSONObject("address")
        return listOf("city", "town", "village", "municipality")
            .map { ad.optString(it) }.firstOrNull { it.isNotEmpty() }
    } catch (e: Exception) {
    }
    return null
}

internal fun MainActivity.httpGet(url: URL): String {
    val conn = url.openConnection() as HttpURLConnection
    try {
        conn.connectTimeout = 8000
        conn.readTimeout = 8000
        conn.setRequestProperty("User-Agent", "CarLauncher/0.8 (uso pessoal)")
        return conn.inputStream.bufferedReader().use { it.readText() }
    } finally {
        conn.disconnect()
    }
}
