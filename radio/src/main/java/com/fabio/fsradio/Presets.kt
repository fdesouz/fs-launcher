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
}
