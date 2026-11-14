package com.fabio.carlauncher

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Module payload for launcher backup v3. Runtime permissions and active sessions are never exported. */
object LauncherDataBackup {
    fun export(c: Context, extras: LauncherExtras): JSONObject {
        val prefs = JSONObject()
        LauncherRadarStore.prefs(c).all.forEach { (key, value) ->
            if(key == "mapping_confirmed" || key == "profile" || key == "far_m" || key == "near_m" || key == "sound" || key == "volume" || key == "imported_at" || key == "point_count" || key.startsWith("category_") || key.startsWith("alert_")) prefs.put(key, value)
        }
        val radar = JSONObject().put("prefs", prefs)
        val file = LauncherRadarStore.file(c)
        radar.put("points", if(file.isFile) JSONArray(file.readText()) else JSONArray())
        // fs-night-backup-013
        return JSONObject().put("extras", extras.backup()).put("radars", radar).put("dimmer", LauncherNightDimmer.backup(c))
    }
    private fun integral(value: Any, low: Long, high: Long): Long {
        require(value is Number) { "Número inválido no backup" }
        val d = value.toDouble()
        require(d.isFinite() && d >= low.toDouble() && d <= high.toDouble() && d == kotlin.math.floor(d)) { "Número fora do intervalo" }
        return value.toLong()
    }
    private fun validateRadars(radar: JSONObject) {
        val p = radar.getJSONObject("prefs")
        val keys = p.keys()
        while(keys.hasNext()) {
            val k = keys.next(); val v = p.get(k)
            when {
                k == "mapping_confirmed" || k == "sound" -> require(v is Boolean) { "Opção inválida: $k" }
                k.startsWith("alert_") -> require(k.removePrefix("alert_") in LauncherRadarStore.categories && v is Boolean) { "Categoria inválida" }
                k.startsWith("category_") -> {
                    val code = k.removePrefix("category_").toIntOrNull()
                    require(code != null && code in 0..999 && v is String && v in LauncherRadarStore.categories) { "Classificação inválida" }
                }
                k == "profile" -> require(v is String && v in listOf("primo", "custom")) { "Perfil inválido" }
                k == "near_m" -> integral(v, 30, 2950)
                k == "far_m" -> integral(v, 80, 3000)
                k == "volume" -> integral(v, 10, 100)
                k == "point_count" -> integral(v, 0, 100000)
                k == "imported_at" -> integral(v, 0, Long.MAX_VALUE)
                else -> error("Opção de radar desconhecida: $k")
            }
        }
        require(p.optInt("far_m",1000) >= p.optInt("near_m",150) + 50) { "Distâncias incompatíveis" }
        val points = radar.getJSONArray("points")
        require(points.length() <= 100000) { "Base excede 100 mil pontos" }
        for(i in 0 until points.length()) {
            val a = points.getJSONArray(i)
            require(a.length() == 6 && a.get(0) is Number && a.get(1) is Number) { "Ponto inválido" }
            val lat = a.getDouble(0); val lon = a.getDouble(1)
            require(lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0) { "Coordenada inválida" }
            integral(a.get(2),0,999); integral(a.get(3),0,250)
            integral(a.get(4),0,2); integral(a.get(5),0,359)
        }
    }
    fun validate(c: Context, extras: LauncherExtras, root: JSONObject) {
        require(root.getString("format") == "com.fabio.carlauncher.backup" && root.getInt("version") in listOf(1,2,3)) { "Backup incompatível" }
        root.getJSONObject("settings"); root.getJSONObject("fonts")
        if(root.getInt("version") == 3) {
            val modules = root.getJSONObject("modules")
            extras.validateBackup(modules.getJSONObject("extras"))
            validateRadars(modules.getJSONObject("radars"))
        } else if(root.has("extras")) {
            extras.validateBackup(root.getJSONObject("extras"))
        }
        root.optJSONObject("modules")?.optJSONObject("dimmer")?.let { LauncherNightDimmer.validate(it) }
        val legacy = root.getJSONObject("settings")
        if(legacy.has("ui_speed_limit")) integral(legacy.get("ui_speed_limit"),0,250)
    }
    fun restore(c: Context, extras: LauncherExtras, root: JSONObject) {
        validate(c,extras,root)
        root.optJSONObject("modules")?.optJSONObject("dimmer")?.let { LauncherNightDimmer.restore(c,it) }
        if(root.getInt("version") == 3) {
            val modules = root.getJSONObject("modules")
            extras.restore(modules.getJSONObject("extras"))
            val radar = modules.getJSONObject("radars")
            val points = radar.getJSONArray("points")
            val target = LauncherRadarStore.file(c)
            if(points.length() > 0) {
                val temp = File(c.filesDir,"radars-restore.tmp")
                temp.writeText(points.toString())
                require(temp.renameTo(target)) { "Falha ao restaurar a base" }
            } else require(!target.exists() || target.delete()) { "Falha ao remover base anterior" }
            val p = radar.getJSONObject("prefs")
            val e = LauncherRadarStore.prefs(c).edit().clear()
            val keys = p.keys()
            while(keys.hasNext()) {
                val k = keys.next(); val v = p.get(k)
                when(v) {
                    is Boolean -> e.putBoolean(k,v)
                    is String -> e.putString(k,v)
                    is Number -> if(k == "imported_at") e.putLong(k,v.toLong()) else e.putInt(k,v.toInt())
                }
            }
            require(e.putBoolean("enabled",false).putInt("point_count",points.length()).commit()) { "Falha ao restaurar preferências" }
        } else {
            if(root.has("extras")) extras.restore(root.getJSONObject("extras"))
            val settings = root.getJSONObject("settings")
            if(settings.has("ui_speed_limit")) {
                val v = settings.getInt("ui_speed_limit")
                LauncherSpeedSettings.set(c,if(v > 0) v.coerceAtLeast(20) else 0)
            }
            // Older backups without radar data leave the existing database and mapping untouched.
            LauncherRadarStore.prefs(c).edit().putBoolean("enabled",false).commit()
        }
    }
}
