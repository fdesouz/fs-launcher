package com.fabio.fsradio

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Estacoes salvas pelo usuario (banda, frequencia em kHz e nome), guardadas no proprio app. */
object Presets {
    data class Item(val band: Int, val kHz: Int, var name: String)

    private fun prefs(c: Context) = c.getSharedPreferences("fsradio", Context.MODE_PRIVATE)

    fun load(c: Context): MutableList<Item> {
        val out = ArrayList<Item>()
        val raw = prefs(c).getString("presets", null) ?: return out
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                out.add(Item(o.getInt("band"), o.getInt("khz"), o.optString("name", "")))
            }
        } catch (_: Exception) {
        }
        out.sortWith(compareBy({ it.band }, { it.kHz }))
        return out
    }

    fun save(c: Context, list: List<Item>) {
        val arr = JSONArray()
        for (p in list) arr.put(JSONObject().put("band", p.band).put("khz", p.kHz).put("name", p.name))
        prefs(c).edit().putString("presets", arr.toString()).apply()
    }

    /** Texto JSON com todas as estacoes salvas, para guardar num arquivo (por exemplo no Drive). */
    fun exportJson(c: Context): String {
        val arr = JSONArray()
        for (p in load(c)) arr.put(JSONObject().put("band", p.band).put("khz", p.kHz).put("name", p.name))
        return JSONObject().put("app", "fsradio").put("version", 1).put("presets", arr).toString(2)
    }

    /** Soma as estacoes do arquivo as ja salvas, sem duplicar; preenche nomes vazios. Devolve quantas eram novas. */
    fun importJson(c: Context, text: String): Int {
        val t = text.trim()
        val arr = if (t.startsWith("[")) JSONArray(t) else JSONObject(t).getJSONArray("presets")
        val items = load(c)
        var added = 0
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val band = o.getInt("band")
            val khz = o.getInt("khz")
            val name = o.optString("name", "")
            val ex = items.firstOrNull { it.band == band && it.kHz == khz }
            if (ex == null) { items.add(Item(band, khz, name)); added++ }
            else if (ex.name.isBlank() && name.isNotBlank()) ex.name = name
        }
        items.sortWith(compareBy({ it.band }, { it.kHz }))
        save(c, items)
        return added
    }
}
