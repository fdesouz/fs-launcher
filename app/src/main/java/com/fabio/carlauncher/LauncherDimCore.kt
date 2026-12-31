package com.fabio.carlauncher

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

/** Nascer/por do sol (formula NOAA simplificada), sem GPS e sem permissao. */
object LauncherSun {
    /** Retorna (nascer, por) em minutos do dia no fuso do aparelho, ou null em dias polares. */
    fun times(lat: Double, lon: Double, cal: Calendar): Pair<Double, Double>? {
        val n = cal.get(Calendar.DAY_OF_YEAR)
        val tzH = cal.timeZone.getOffset(cal.timeInMillis) / 3_600_000.0
        val g = 2 * Math.PI / 365 * (n - 1)
        val eq = 229.18 * (0.000075 + 0.001868 * cos(g) - 0.032077 * sin(g) -
            0.014615 * cos(2 * g) - 0.040849 * sin(2 * g))
        val d = 0.006918 - 0.399912 * cos(g) + 0.070257 * sin(g) - 0.006758 * cos(2 * g) +
            0.000907 * sin(2 * g) - 0.002697 * cos(3 * g) + 0.00148 * sin(3 * g)
        val la = Math.toRadians(lat)
        val c = cos(Math.toRadians(90.833)) / (cos(la) * cos(d)) - tan(la) * tan(d)
        if (c > 1.0 || c < -1.0) return null
        val ha = Math.toDegrees(acos(c))
        val rise = 720 - 4 * (lon + ha) - eq + tzH * 60
        val set = 720 - 4 * (lon - ha) - eq + tzH * 60
        return Pair(rise, set)
    }
}

/** Preferencias do escurecimento global (porte do FS-Dimmer). Desligado por padrao. */
class LauncherDimPrefs(c: Context) {
    companion object {
        const val FILE = "launcher_global_dim"

        fun validate(o: JSONObject) {
            fun int(k: String, r: IntRange) {
                if (!o.has(k)) return
                val v = o.get(k)
                require(v is Number && v.toDouble() == Math.floor(v.toDouble()) && v.toInt() in r) { "Escurecimento global: $k invalido" }
            }
            fun bool(k: String) {
                if (o.has(k)) require(o.get(k) is Boolean) { "Escurecimento global: $k invalido" }
            }
            for (k in listOf("enabled", "closeEnabled", "smooth", "fab", "dock", "night", "touchPause")) bool(k)
            int("mode", 0..2); int("dayPct", 0..90); int("nightPct", 0..90)
            int("tone", 0..1); int("warm", 0..100); int("closeMinutes", 1..240)
            if (o.has("lat")) {
                val v = o.get("lat")
                require(v is Number && v.toDouble() in -90.0..90.0) { "Escurecimento global: latitude invalida" }
            }
            if (o.has("lon")) {
                val v = o.get("lon")
                require(v is Number && v.toDouble() in -180.0..180.0) { "Escurecimento global: longitude invalida" }
            }
            if (o.has("hours")) {
                val a = o.getJSONArray("hours")
                require(a.length() == 24) { "Escurecimento global: horas invalidas" }
                for (i in 0 until 24) {
                    val v = a.get(i)
                    require(v is Number && v.toInt() in 0..90) { "Escurecimento global: hora invalida" }
                }
            }
        }
    }

    private val sp = c.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    var enabled: Boolean
        get() = sp.getBoolean("enabled", false)
        set(v) = sp.edit().putBoolean("enabled", v).apply()

    /** permite fechar o botao flutuante (menu ao soltar sem mudar o valor) */
    var closeEnabled: Boolean
        get() = sp.getBoolean("closeEnabled", true)
        set(v) = sp.edit().putBoolean("closeEnabled", v).apply()

    var closeMinutes: Int
        get() = sp.getInt("closeMinutes", 10)
        set(v) = sp.edit().putInt("closeMinutes", v).apply()

    /** Tocar na tela tira a camada por 5 s (telas do sistema, como o Play Protect, recusam toques com camada por cima). */
    var touchPause: Boolean
        get() = sp.getBoolean("touchPause", false)
        set(v) = sp.edit().putBoolean("touchPause", v).apply()

    /** 0 = visivel; Long.MAX_VALUE = fechado ate reabrir; senao, hora (ms) em que reabre */
    var hiddenUntil: Long
        get() = sp.getLong("hiddenUntil", 0L)
        set(v) = sp.edit().putLong("hiddenUntil", v).apply()

    fun isFabHidden(): Boolean {
        val u = hiddenUntil
        return u == Long.MAX_VALUE || u > System.currentTimeMillis()
    }

    /** 0 = manual (botao), 1 = por hora, 2 = nascer/por do sol */
    var mode: Int
        get() = sp.getInt("mode", 2)
        set(v) = sp.edit().putInt("mode", v).apply()

    /** modo manual atual: true = noite */
    var night: Boolean
        get() = sp.getBoolean("night", false)
        set(v) = sp.edit().putBoolean("night", v).apply()

    var dayPct: Int
        get() = sp.getInt("dayPct", 0)
        set(v) = sp.edit().putInt("dayPct", v.coerceIn(0, 90)).apply()

    var nightPct: Int
        get() = sp.getInt("nightPct", 60)
        set(v) = sp.edit().putInt("nightPct", v.coerceIn(0, 90)).apply()

    /** tom da camada: 0 = preto, 1 = ambar */
    var tone: Int
        get() = sp.getInt("tone", 1)
        set(v) = sp.edit().putInt("tone", v).apply()

    /** intensidade do ambar, 0..100 (so vale com tone = 1) */
    var warm: Int
        get() = sp.getInt("warm", 60)
        set(v) = sp.edit().putInt("warm", v.coerceIn(0, 100)).apply()

    var smooth: Boolean
        get() = sp.getBoolean("smooth", true)
        set(v) = sp.edit().putBoolean("smooth", v).apply()

    var fab: Boolean
        get() = sp.getBoolean("fab", true)
        set(v) = sp.edit().putBoolean("fab", v).apply()

    var dock: Boolean
        get() = sp.getBoolean("dock", true)
        set(v) = sp.edit().putBoolean("dock", v).apply()

    var fabX: Int
        get() = sp.getInt("fabX", -1)
        set(v) = sp.edit().putInt("fabX", v).apply()

    var fabY: Int
        get() = sp.getInt("fabY", -1)
        set(v) = sp.edit().putInt("fabY", v).apply()

    var lat: Double
        get() = sp.getString("lat", null)?.toDoubleOrNull() ?: -23.27
        set(v) = sp.edit().putString("lat", v.toString()).apply()

    var lon: Double
        get() = sp.getString("lon", null)?.toDoubleOrNull() ?: -51.05
        set(v) = sp.edit().putString("lon", v.toString()).apply()

    /** 24 valores (0..90), um por hora. Padrao: dia claro, noite escura. */
    fun hours(): IntArray {
        val s = sp.getString("hours", null)
        val parsed = s?.split(",")?.mapNotNull { it.trim().toIntOrNull() }
        return if (parsed == null || parsed.size != 24) IntArray(24) { h -> if (h in 7..17) 0 else if (h == 6 || h == 18) 30 else 60 }
        else parsed.map { it.coerceIn(0, 90) }.toIntArray()
    }

    fun setHour(h: Int, v: Int) {
        val a = hours(); a[h] = v.coerceIn(0, 90)
        sp.edit().putString("hours", a.joinToString(",")).apply()
    }

    /** Cor da camada: preto puro, ou ambar escuro conforme a intensidade. */
    fun tint(): Int {
        if (tone == 0) return Color.BLACK
        val w = warm / 100f
        return Color.rgb((90 * w).toInt(), (28 * w).toInt(), 0)
    }

    /** 0 = dia, 1 = noite. Rampa de 40 min em volta do nascer/por do sol. */
    private fun nightFactor(): Float {
        val now = Calendar.getInstance()
        val t = LauncherSun.times(lat, lon, now)
        val rise = t?.first ?: 360.0
        val sunset = t?.second ?: 1080.0
        val m = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE) + now.get(Calendar.SECOND) / 60.0
        val half = if (smooth) 20.0 else 0.0
        if (half == 0.0) return if (m >= sunset || m < rise) 1f else 0f
        return when {
            m < rise - half -> 1f
            m < rise + half -> (1.0 - (m - (rise - half)) / (2 * half)).toFloat()
            m < sunset - half -> 0f
            m < sunset + half -> ((m - (sunset - half)) / (2 * half)).toFloat()
            else -> 1f
        }
    }

    /** Nivel atual em % (0..90). */
    fun level(): Float {
        val d = dayPct.toFloat()
        val n = nightPct.toFloat()
        return when (mode) {
            1 -> {
                val cal = Calendar.getInstance()
                val h = cal.get(Calendar.HOUR_OF_DAY)
                val m = cal.get(Calendar.MINUTE)
                val a = hours()
                val cur = a[h].toFloat()
                if (!smooth) cur else cur + (a[(h + 1) % 24] - cur) * (m / 60f)
            }
            2 -> d + (n - d) * nightFactor()
            else -> if (night) n else d
        }
    }

    /** Define se o botao mostra lua (true) ou sol (false). */
    fun isNightNow(): Boolean = when (mode) {
        1 -> { val l = level(); l * 2 >= (dayPct + nightPct) && l > dayPct }
        2 -> nightFactor() >= 0.5f
        else -> night
    }

    fun toJson(): JSONObject = JSONObject()
        .put("enabled", enabled).put("closeEnabled", closeEnabled).put("closeMinutes", closeMinutes)
        .put("mode", mode).put("night", night).put("dayPct", dayPct).put("nightPct", nightPct)
        .put("tone", tone).put("warm", warm).put("smooth", smooth).put("fab", fab).put("dock", dock)
        .put("touchPause", touchPause)
        .put("lat", lat).put("lon", lon).put("hours", JSONArray(hours().toList()))

    fun restore(o: JSONObject) {
        validate(o)
        val e = sp.edit()
        for (k in listOf("enabled", "closeEnabled", "smooth", "fab", "dock", "night", "touchPause")) if (o.has(k)) e.putBoolean(k, o.getBoolean(k))
        for (k in listOf("mode", "dayPct", "nightPct", "tone", "warm", "closeMinutes")) if (o.has(k)) e.putInt(k, o.getInt(k))
        if (o.has("lat")) e.putString("lat", o.getDouble("lat").toString())
        if (o.has("lon")) e.putString("lon", o.getDouble("lon").toString())
        if (o.has("hours")) {
            val a = o.getJSONArray("hours")
            e.putString("hours", (0 until 24).joinToString(",") { a.getInt(it).toString() })
        }
        require(e.commit()) { "Falha ao salvar o escurecimento global" }
    }
}

object LauncherGlobalDim {
    @Volatile var running = false

    /** Inicia o servico se estiver ligado e com a permissao de sobreposicao. */
    fun ensure(c: Context) {
        try {
            if (running || !LauncherDimPrefs(c).enabled || !Settings.canDrawOverlays(c)) return
            val i = Intent(c, LauncherDimService::class.java)
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i) else c.startService(i)
        } catch (e: Exception) {
            LauncherErrorLog.record(c, "Escurecimento global", e)
        }
    }

    fun stop(c: Context) {
        try { c.stopService(Intent(c, LauncherDimService::class.java)) } catch (_: Exception) { }
    }
}
