package com.fabio.carlauncher

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

/** Uma hora da previsão. [startAt] é o início do horário, em milissegundos UTC. */
internal data class WeatherHour(val startAt: Long, val rain: Double?, val uv: Double?)

internal data class Weather(
    val temp: Double,
    val code: Int,
    val min: Double,
    val max: Double,
    val sunriseMin: Int,
    val sunsetMin: Int,
    val hours: List<WeatherHour> = emptyList(),
    val timezone: String = "UTC",
    val fetchedAt: Long = System.currentTimeMillis()
)

/** Consulta, interpretação e texto do clima. Sem dependência de tela. */
internal object LauncherWeather {
    private const val HOUR_MS = 3_600_000L
    private const val STALE_MS = 40 * 60_000L

    fun request(lat: Double, lon: Double): Weather? {
        return try {
            val url = URL(
                String.format(
                    Locale.US,
                    "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f" +
                        "&current=temperature_2m,weather_code" +
                        "&daily=temperature_2m_max,temperature_2m_min,sunrise,sunset" +
                        "&hourly=precipitation_probability,uv_index" +
                        "&timezone=auto&forecast_days=2",
                    lat, lon
                )
            )
            val root = JSONObject(httpGet(url))
            val cur = root.getJSONObject("current")
            val daily = root.getJSONObject("daily")
            val timezone = root.optString("timezone", "UTC")
            Weather(
                temp = cur.getDouble("temperature_2m"),
                code = cur.getInt("weather_code"),
                min = daily.getJSONArray("temperature_2m_min").getDouble(0),
                max = daily.getJSONArray("temperature_2m_max").getDouble(0),
                sunriseMin = minutesOf(daily.optJSONArray("sunrise")?.optString(0) ?: ""),
                sunsetMin = minutesOf(daily.optJSONArray("sunset")?.optString(0) ?: ""),
                hours = parseHours(root.optJSONObject("hourly"), timezone),
                timezone = timezone,
                fetchedAt = System.currentTimeMillis()
            )
        } catch (e: Exception) {
            null
        }
    }

    private fun parseHours(hourly: JSONObject?, timezone: String): List<WeatherHour> {
        val times = hourly?.optJSONArray("time") ?: return emptyList()
        val rain = hourly.optJSONArray("precipitation_probability")
        val uv = hourly.optJSONArray("uv_index")
        val zone = try { ZoneId.of(timezone) } catch (e: Exception) { return emptyList() }
        return (0 until times.length()).mapNotNull { i ->
            try {
                val start = LocalDateTime.parse(times.getString(i)).atZone(zone).toInstant().toEpochMilli()
                WeatherHour(start, number(rain, i, 100.0), number(uv, i, 100.0))
            } catch (e: Exception) {
                null
            }
        }.sortedBy { it.startAt }
    }

    private fun number(array: JSONArray?, index: Int, max: Double): Double? {
        val value = array?.opt(index) as? Number ?: return null
        val d = value.toDouble()
        return if (d.isFinite() && d in 0.0..max) d else null
    }

    fun minutesOf(iso: String): Int = try {
        iso.substring(11, 13).toInt() * 60 + iso.substring(14, 16).toInt()
    } catch (e: Exception) {
        -1
    }

    private fun httpGet(url: URL): String {
        val conn = url.openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 8000
            conn.readTimeout = 8000
            conn.setRequestProperty("User-Agent", "CarLauncher/0.5 (uso pessoal)")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    fun kind(code: Int): Int = when (code) {
        0 -> 0
        1, 2 -> 1
        3 -> 2
        45, 48 -> 5
        in 51..67 -> 3
        in 71..77 -> 2
        in 80..82 -> 3
        85, 86 -> 2
        95, 96, 99 -> 4
        else -> 6
    }

    fun text(code: Int): String = when (code) {
        0 -> "Céu limpo"
        1 -> "Predomínio de sol"
        2 -> "Parcialmente nublado"
        3 -> "Nublado"
        45, 48 -> "Neblina"
        51, 53, 55, 56, 57 -> "Garoa"
        61, 80 -> "Chuva fraca"
        63, 81 -> "Chuva"
        65, 82 -> "Chuva forte"
        66, 67 -> "Chuva congelante"
        71, 73, 75, 77, 85, 86 -> "Neve"
        95 -> "Trovoada"
        96, 99 -> "Trovoada com granizo"
        else -> "Tempo variável"
    }

    fun isStale(w: Weather, failed: Boolean): Boolean {
        val age = System.currentTimeMillis() - w.fetchedAt
        return failed || age < 0L || age > STALE_MS
    }

    /** Horário previsto que contém o momento atual, ou null se a previsão não cobrir agora. */
    fun currentHour(w: Weather): WeatherHour? {
        val now = System.currentTimeMillis()
        return w.hours.firstOrNull { now >= it.startAt && now < it.startAt + HOUR_MS }
    }

    fun rainText(h: WeatherHour?): String = h?.rain?.let { "${it.roundToInt()}%" } ?: "—"

    fun uvText(h: WeatherHour?): String =
        h?.uv?.let { String.format(Locale("pt", "BR"), "%.1f", it) } ?: "—"

    fun riskLine(w: Weather, failed: Boolean): String {
        val h = currentHour(w)
        return "Chuva ${rainText(h)} · UV ${uvText(h)}" + if (isStale(w, failed)) "*" else ""
    }

    fun details(w: Weather?, failed: Boolean): String {
        if (w == null) return "Previsão ainda indisponível."
        val h = currentHour(w)
        val zone = try { ZoneId.of(w.timezone) } catch (e: Exception) { ZoneId.systemDefault() }
        val format = DateTimeFormatter.ofPattern("dd/MM HH:mm")
        fun stamp(ms: Long) = Instant.ofEpochMilli(ms).atZone(zone).format(format)
        val ref = h?.let { stamp(it.startAt) } ?: "sem dados para este horário"
        return "Horário de referência: $ref\n" +
            "Probabilidade de chuva: ${if (h?.rain != null) rainText(h) else "não informada"}\n" +
            "Índice UV previsto: ${if (h?.uv != null) uvText(h) else "não informado"}\n" +
            "Consultado em: ${stamp(w.fetchedAt)}\n" +
            (if (isStale(w, failed)) "Previsão antiga ou atualização indisponível.\n" else "") +
            "Chuva é probabilidade, não volume. UV é o valor previsto para o horário, não o máximo do dia. Fonte: Open-Meteo."
    }
}
