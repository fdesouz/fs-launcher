package com.fabio.carlauncher

import android.content.Context
import android.location.Location
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.*

data class LauncherRadarPoint(val id: Int, val lat: Double, val lon: Double, val type: Int, val speed: Int, val dirType: Int, val direction: Int)
data class LauncherRadarEvent(val serial: Long, val point: LauncherRadarPoint, val meters: Int, val triple: Boolean, val demo: Boolean = false)

/** Category numbers are deliberately NOT assumed before the user's database is verified. */
object LauncherRadarStore {
    fun prefs(c: Context) = c.getSharedPreferences("launcher_radars", Context.MODE_PRIVATE)
    fun file(c: Context) = File(c.filesDir, "launcher-radars.json")
    /** Códigos internos da base Pardal (a partir de 101). O significado é fixo e não depende de conferência manual. */
    val pardalTypes = mapOf(101 to "fixed", 102 to "section", 103 to "light")
    fun isPardal(types: Collection<Int>) = types.isNotEmpty() && types.all { it in pardalTypes }
    fun category(c: Context, type: Int): String {
        pardalTypes[type]?.let { return it }
        return prefs(c).getString("category_$type", "generic") ?: "generic"
    }
    fun categoryName(key: String) = when(key) {
        "fixed" -> "Radar fixo"
        "section" -> "Radar de trecho"
        "mobile" -> "Ponto cadastrado de radar móvel"
        "light" -> "Semáforo com câmera"
        "combined" -> "Semáforo com radar"
        "police" -> "Polícia rodoviária cadastrada"
        "toll" -> "Pedágio"
        "bump" -> "Lombada"
        else -> "Ponto de alerta cadastrado"
    }
    val categories = arrayOf("generic", "fixed", "section", "mobile", "light", "combined", "police", "toll", "bump")
    val primoTypes = mapOf(1 to "fixed", 3 to "light", 5 to "mobile", 11 to "combined", 12 to "toll", 17 to "police", 18 to "bump")
    fun categoryEnabled(c: Context, category: String): Boolean = prefs(c).getBoolean("alert_$category", true)
    fun applyPrimo(c: Context, types: Set<Int>) {
        val e = prefs(c).edit().putString("profile", "primo").putBoolean("mapping_confirmed", false).putBoolean("enabled", false)
        types.forEach { e.putString("category_$it", primoTypes[it] ?: "generic") }
        require(e.commit()) { "Falha ao gravar perfil" }
    }
    fun load(c: Context): List<LauncherRadarPoint> {
        val f = file(c); if (!f.isFile) return emptyList()
        val a = JSONArray(f.readText())
        return (0 until a.length()).map { i ->
            val v = a.getJSONArray(i)
            LauncherRadarPoint(i, v.getDouble(0), v.getDouble(1), v.getInt(2), v.getInt(3), v.getInt(4), v.getInt(5))
        }
    }
    data class Parsed(val points: List<LauncherRadarPoint>, val ignored: Int, val types: Map<Int,Int>)
    fun parse(text: String): Parsed {
        val lines = text.removePrefix("\uFEFF").lineSequence().filter { it.isNotBlank() && !it.trimStart().startsWith("#") }.iterator()
        require(lines.hasNext()) { "Arquivo vazio" }
        val header = lines.next().split(',').map { it.trim().uppercase(java.util.Locale.ROOT) }
        if (header.contains("LAT") && header.contains("LNG") && header.contains("KIND")) return parsePardal(lines, header)
        fun index(name: String) = header.indexOf(name)
        require(listOf("X", "Y", "TYPE", "SPEED").all { index(it) >= 0 }) { "Esperado cabeçalho iGO: X,Y,TYPE,SPEED[,DIRTYPE,DIRECTION] ou CSV do Pardal: lat,lng,kind,... Não é leitor ASCII genérico." }
        val points = mutableListOf<LauncherRadarPoint>(); val seen = hashSetOf<String>(); var ignored = 0
        while (lines.hasNext()) {
            require(points.size < 100000) { "Limite: 100 mil pontos" }
            val row = lines.next().split(',').map { it.trim() }
            try {
                fun value(name: String) = row.getOrNull(index(name)) ?: ""
                val lon = value("X").toDouble(); val lat = value("Y").toDouble()
                val type = value("TYPE").toInt()
                val speedText = value("SPEED")
                val speed = if (speedText.isBlank()) 0 else speedText.toInt()
                val dText = value("DIRTYPE")
                val dt = if (dText.isBlank()) 0 else dText.toInt()
                val direction = if (dt == 0) 0 else value("DIRECTION").toInt()
                require(lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0)
                require(type in 0..999 && speed in 0..250 && dt in 0..2 && direction in 0..360)
                val unique = "$lat|$lon|$type|$speed|$dt|$direction"
                if (!seen.add(unique)) { ignored++; continue }
                points.add(LauncherRadarPoint(points.size, lat, lon, type, speed, dt, direction % 360))
            } catch (_: Exception) { ignored++ }
        }
        require(points.isNotEmpty()) { "Nenhum ponto válido" }
        return Parsed(points, ignored, points.groupingBy { it.type }.eachCount())
    }

    /**
     * CSV do Pardal (radares.csv): lat,lng,kind,limit_kmh,source,active,end_lat,end_lng,direction_deg.
     * A ordem é lat,lng (o iGO usa X=lon,Y=lat). Radares com active=0 não entram.
     * direction_deg vazio vale para os dois sentidos ou sentido desconhecido: o aviso vale nos dois.
     */
    private fun parsePardal(lines: Iterator<String>, header: List<String>): Parsed {
        fun index(name: String) = header.indexOf(name)
        val points = mutableListOf<LauncherRadarPoint>(); val seen = hashSetOf<String>(); var ignored = 0
        while (lines.hasNext()) {
            require(points.size < 100000) { "Limite: 100 mil pontos" }
            val row = lines.next().split(',').map { it.trim() }
            try {
                fun value(name: String): String = if (index(name) < 0) "" else row.getOrNull(index(name)) ?: ""
                if (value("ACTIVE") == "0") { ignored++; continue }
                val lat = value("LAT").toDouble(); val lon = value("LNG").toDouble()
                val kind = value("KIND").uppercase(java.util.Locale.ROOT)
                val type = if (kind == "FIXED") 101 else if (kind == "SECTION") 102 else if (kind == "RED_LIGHT") 103 else -1
                if (type < 0) { ignored++; continue }
                val limitText = value("LIMIT_KMH")
                val speed = if (limitText.isBlank()) 0 else limitText.toDouble().roundToInt()
                val dirText = value("DIRECTION_DEG")
                val dt = if (dirText.isBlank()) 0 else 1
                val direction = if (dt == 0) 0 else (dirText.toDouble().roundToInt() % 360 + 360) % 360
                require(lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0)
                require(speed in 0..250)
                val unique = "$lat|$lon|$type|$speed|$dt|$direction"
                if (!seen.add(unique)) { ignored++; continue }
                points.add(LauncherRadarPoint(points.size, lat, lon, type, speed, dt, direction))
            } catch (_: Exception) { ignored++ }
        }
        require(points.isNotEmpty()) { "Nenhum ponto válido" }
        return Parsed(points, ignored, points.groupingBy { it.type }.eachCount())
    }
    fun save(c: Context, parsed: Parsed) {
        val a = JSONArray()
        parsed.points.forEach { a.put(JSONArray().put(it.lat).put(it.lon).put(it.type).put(it.speed).put(it.dirType).put(it.direction)) }
        val target = file(c); val temp = File(c.filesDir,"launcher-radars.tmp")
        temp.writeText(a.toString())
        require(temp.renameTo(target)) { "Não foi possível gravar a base" }
        prefs(c).edit().putLong("imported_at", System.currentTimeMillis()).putInt("point_count", parsed.points.size)
            .putBoolean("mapping_confirmed", false).putBoolean("enabled", false).apply()
    }
}

class LauncherRadarEngine(private val context: Context, private val points: List<LauncherRadarPoint>) {
    private data class State(var last: Float = Float.MAX_VALUE, var stage: Int = 0, var closest: Float = Float.MAX_VALUE, var seenAt: Long = 0L)
    private val states = mutableMapOf<Int,State>()
    private val grid = points.groupBy { Pair(floor(it.lat * 100).toInt(), floor(it.lon * 100).toInt()) }
    private var lastLoc: Location? = null
    private var lastNs = 0L
    private var serial = System.currentTimeMillis()
    private fun diff(a: Float, b: Float): Float = abs(((a - b + 540f) % 360f) - 180f)
    fun feed(loc: Location): LauncherRadarEvent? {
        val age = SystemClock.elapsedRealtimeNanos() - loc.elapsedRealtimeNanos
        if (age !in 0L..5_000_000_000L || !loc.hasAccuracy() || loc.accuracy > 30f || !loc.hasSpeed() || loc.speed < 1.4f || loc.speed > 70f) {
            lastLoc = null; return null
        }
        if (android.os.Build.VERSION.SDK_INT >= 26 && loc.hasSpeedAccuracy() && loc.speedAccuracyMetersPerSecond > 2f) { lastLoc = null; return null }
        if (loc.elapsedRealtimeNanos <= lastNs) return null
        val old = lastLoc
        val dt = if (old == null) 0.0 else (loc.elapsedRealtimeNanos - old.elapsedRealtimeNanos)/1e9
        if (old != null && dt in 0.0..5.0 && old.distanceTo(loc) > 70*dt + old.accuracy + loc.accuracy) { lastLoc = null; return null }
        val heading = if (loc.hasBearing()) loc.bearing else if (old != null && old.distanceTo(loc) > 10f && dt in 0.1..5.0) old.bearingTo(loc) else null
        lastLoc = Location(loc); lastNs = loc.elapsedRealtimeNanos
        if (heading == null) return null
        val prefs = LauncherRadarStore.prefs(context)
        val near = prefs.getInt("near_m", 150); val far = prefs.getInt("far_m", 1000)
        val radius = far + 500
        val row = floor(loc.latitude * 100).toInt(); val col = floor(loc.longitude * 100).toInt()
        val rowRange = ceil(radius / 111000.0 * 100).toInt() + 1
        val colRange = ceil(radius / (111000.0 * cos(Math.toRadians(loc.latitude)).coerceAtLeast(0.1)) * 100).toInt() + 1
        val now = SystemClock.elapsedRealtime()
        val candidates = mutableListOf<Pair<Float,LauncherRadarEvent>>()
        for (r in row-rowRange..row+rowRange) for (c in col-colRange..col+colRange) {
            for (point in grid[Pair(r,c)].orEmpty()) {
                if (!LauncherRadarStore.categoryEnabled(context, LauncherRadarStore.category(context, point.type))) {
                    states.remove(point.id)
                    continue
                }
                val destination = Location("radar").apply { latitude=point.lat; longitude=point.lon }
                val distance = loc.distanceTo(destination)
                val state = states[point.id]
                if (distance > radius) { states.remove(point.id); continue }
                val st = state ?: State().also { states[point.id] = it }
                st.seenAt = now
                // Rearm only after moving away substantially. A GPS oscillation cannot repeatedly trigger.
                if (st.stage > 0 && distance > st.closest + 400f && distance > far + 200) {
                    states.remove(point.id); continue
                }
                val approaching = distance < st.last - 1f && st.last < Float.MAX_VALUE
                st.last = distance
                if (point.dirType != 0) {
                    val d = diff(heading, point.direction.toFloat())
                    if (point.dirType == 1 && d > 45f) continue
                    if (point.dirType == 2 && min(d, diff(heading, (point.direction+180).toFloat())) > 45f) continue
                }
                // Point must be roughly ahead, not behind or sharply to the side.
                if (diff(heading, loc.bearingTo(destination)) > 65f || !approaching) continue
                if (distance <= near && st.stage < 2) {
                    candidates.add(distance to LauncherRadarEvent(++serial, point, distance.roundToInt(), true))
                } else if (distance <= far && st.stage == 0) {
                    candidates.add(distance to LauncherRadarEvent(++serial, point, distance.roundToInt(), false))
                }
                st.closest = min(st.closest, distance)
            }
        }
        states.entries.removeAll { now - it.value.seenAt > 300000L }
        // Serialize events: closest urgent alert wins; remaining points can notify on following fixes.
        val chosen = candidates.sortedWith(compareBy<Pair<Float,LauncherRadarEvent>> { if(it.second.triple) 0 else 1 }.thenBy { it.first }).firstOrNull()?.second ?: return null
        states[chosen.point.id]?.let { it.stage = if(chosen.triple) 2 else 1 }
        return chosen
    }
}
