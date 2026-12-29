package com.fabio.fsradio

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Radios da internet: busca no catalogo comunitario Radio Browser (sem chave) e favoritas salvas no aparelho. */
object OnlineStations {
    data class Station(val uuid: String, val name: String, val url: String, val country: String, val codec: String, val bitrate: Int)

    private val HOSTS = listOf(
        "https://all.api.radio-browser.info",
        "https://de1.api.radio-browser.info",
        "https://fi1.api.radio-browser.info"
    )

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("fsradio", Context.MODE_PRIVATE)

    fun world(ctx: Context): Boolean = prefs(ctx).getBoolean("online_world", false)

    fun setWorld(ctx: Context, v: Boolean) { prefs(ctx).edit().putBoolean("online_world", v).apply() }

    fun favorites(ctx: Context): MutableList<Station> {
        val out = mutableListOf<Station>()
        try {
            val arr = JSONArray(prefs(ctx).getString("online_favs", "[]"))
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val url = o.optString("url")
                if (url.isNotBlank()) {
                    out.add(Station(o.optString("uuid"), o.optString("name"), url, o.optString("country"), o.optString("codec"), o.optInt("bitrate")))
                }
            }
        } catch (_: Exception) { }
        return out
    }

    fun saveFavorites(ctx: Context, list: List<Station>) {
        val arr = JSONArray()
        for (s in list) {
            arr.put(JSONObject().put("uuid", s.uuid).put("name", s.name).put("url", s.url).put("country", s.country).put("codec", s.codec).put("bitrate", s.bitrate))
        }
        prefs(ctx).edit().putString("online_favs", arr.toString()).apply()
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    /** Chamar fora da thread principal. Lanca excecao se nenhum servidor do catalogo responder. */
    fun search(ctx: Context, query: String): List<Station> {
        val base = "/json/stations/search?hidebroken=true&order=clickcount&reverse=true&limit=40" +
            (if (world(ctx)) "" else "&countrycode=BR")
        var out = fetch(base + (if (query.isNotEmpty()) "&name=" + enc(query) else ""))
        if (out.isEmpty() && query.isNotEmpty()) out = fetch(base + "&tag=" + enc(query))
        return out
    }

    private fun fetch(path: String): List<Station> {
        var last: Exception? = null
        for (h in HOSTS) {
            try {
                return parse(get(h + path))
            } catch (e: Exception) {
                last = e
            }
        }
        throw last ?: IOException("sem servidor")
    }

    private fun get(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 8000
            c.readTimeout = 10000
            c.setRequestProperty("User-Agent", "FSLauncher-FSRadio/0.7 (Android)")
            if (c.responseCode != 200) throw IOException("HTTP " + c.responseCode)
            return c.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            c.disconnect()
        }
    }

    private fun parse(text: String): List<Station> {
        val arr = JSONArray(text)
        val seen = HashSet<String>()
        val out = mutableListOf<Station>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val url = o.optString("url_resolved").ifBlank { o.optString("url") }.trim()
            val name = o.optString("name").trim()
            if (name.isEmpty() || !url.startsWith("http")) continue
            if (!seen.add(name.lowercase() + "|" + url)) continue
            out.add(Station(o.optString("stationuuid"), name, url, o.optString("countrycode"), o.optString("codec"), o.optInt("bitrate")))
        }
        return out
    }
}
