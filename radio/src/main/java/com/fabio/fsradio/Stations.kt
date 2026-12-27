package com.fabio.fsradio

import android.content.Context
import android.net.Uri
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.text.Normalizer
import java.util.Locale
import java.util.zip.ZipInputStream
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

    private const val IMPORTED = "estacoes_importadas.csv"
    private const val HEADER = "tipo;freq_khz;uf;cidade;lat;lon;erp_kw;status;entidade"

    @Volatile private var cache: List<Station>? = null
    @Volatile var source: String = ""
        private set

    fun reset() { cache = null }

    fun all(ctx: Context): List<Station> {
        cache?.let { return it }
        var out: List<Station> = emptyList()
        val f = File(ctx.filesDir, IMPORTED)
        if (f.exists()) {
            try {
                f.inputStream().use { out = readCompact(it) }
                if (out.isNotEmpty()) source = "importado"
            } catch (_: Exception) { }
        }
        if (out.isEmpty()) {
            try {
                ctx.assets.open("estacoes_fm_am.csv").use { out = readCompact(it) }
                if (out.isNotEmpty()) source = "embutido"
            } catch (_: Exception) { }
        }
        if (out.isEmpty()) source = ""
        cache = out
        return out
    }

    private fun readCompact(ins: InputStream): List<Station> {
        val out = ArrayList<Station>(7000)
        BufferedReader(InputStreamReader(ins, Charsets.UTF_8)).useLines { lines ->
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
        return out
    }

    // ------------------------------------------------------------ importador

    private fun norm(s: String): String =
        Normalizer.normalize(s.replace("\uFEFF", ""), Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "").trim().lowercase(Locale.ROOT)

    private fun splitCsv(line: String): List<String> {
        val out = ArrayList<String>(32)
        val sb = StringBuilder()
        var q = false
        for (ch in line) {
            when {
                ch == '"' -> q = !q
                ch == ';' && !q -> { out.add(sb.toString()); sb.setLength(0) }
                else -> sb.append(ch)
            }
        }
        out.add(sb.toString())
        return out
    }

    private fun title(s: String): String {
        val t = s.trim().replace(';', ' ').lowercase(Locale("pt", "BR"))
        return t.split(' ').filter { it.isNotEmpty() }.joinToString(" ") { w ->
            if (w.length <= 2 && w != "fm") w else w.replaceFirstChar { it.uppercase() }
        }.take(40)
    }

    /** Importa o ZIP ou CSV da Anatel (TV_FM_OM.csv) ou o CSV compacto. Retorna a quantidade de estacoes. */
    fun importFrom(ctx: Context, uri: Uri): Int {
        val raw = ctx.contentResolver.openInputStream(uri) ?: throw IllegalStateException("Não consegui abrir o arquivo.")
        val tmp = File(ctx.filesDir, IMPORTED + ".tmp")
        var count = 0
        raw.use { r ->
            val bin = BufferedInputStream(r, 1 shl 16)
            bin.mark(4)
            val b0 = bin.read()
            val b1 = bin.read()
            bin.reset()
            val isZip = b0 == 0x50 && b1 == 0x4B
            val stream: InputStream = if (isZip) {
                val zin = ZipInputStream(bin)
                var found = false
                while (true) {
                    val e = zin.nextEntry ?: break
                    val n = e.name.lowercase(Locale.ROOT)
                    if (!e.isDirectory && n.endsWith(".csv") && (n.contains("tv_fm_om") || n.contains("radiodifusao") || !n.contains("vsat"))) { found = true; break }
                }
                if (!found) throw IllegalStateException("O ZIP não tem o arquivo TV_FM_OM.csv.")
                zin
            } else bin
            count = convert(stream, tmp)
        }
        if (count <= 0) { tmp.delete(); throw IllegalStateException("Nenhuma estação de FM/AM reconhecida no arquivo.") }
        val dest = File(ctx.filesDir, IMPORTED)
        if (dest.exists()) dest.delete()
        if (!tmp.renameTo(dest)) throw IllegalStateException("Não consegui gravar o arquivo importado.")
        reset()
        return count
    }

    private fun convert(ins: InputStream, dest: File): Int {
        var n = 0
        BufferedReader(InputStreamReader(ins, Charsets.UTF_8), 1 shl 16).use { rd ->
            val head = rd.readLine() ?: return 0
            val names = splitCsv(head).map { norm(it) }
            dest.bufferedWriter(Charsets.UTF_8).use { w ->
                if (names.firstOrNull() == "tipo" && names.contains("freq_khz")) {
                    w.write(HEADER); w.newLine()
                    while (true) {
                        val ln = rd.readLine() ?: break
                        if (ln.split(';').size < 9) continue
                        w.write(ln); w.newLine(); n++
                    }
                    return n
                }
                fun idx(vararg c: String): Int { for (x in c) { val i = names.indexOf(x); if (i >= 0) return i }; return -1 }
                val iSrv = idx("siglaservico")
                val iUf = idx("srd_planobasico_siglauf")
                val iCid = idx("srd_planobasico_nomemunicipio")
                val iFreq = idx("frequencia")
                val iErp = idx("erp")
                val iSt = idx("sigla status")
                val iEnt = idx("entidade")
                val iLat = idx("latitude decimal srd")
                val iLon = idx("longitude decimal srd")
                if (iSrv < 0 || iFreq < 0 || iLat < 0 || iLon < 0 || iCid < 0 || iEnt < 0)
                    throw IllegalStateException("Cabeçalho não reconhecido. Use o arquivo TV_FM_OM.csv da Anatel.")
                w.write(HEADER); w.newLine()
                while (true) {
                    val ln = rd.readLine() ?: break
                    val c = splitCsv(ln)
                    if (c.size <= maxOf(iSrv, iFreq, iLat, iLon, iCid, iEnt)) continue
                    val srv = c[iSrv].trim().uppercase(Locale.ROOT)
                    val am = srv == "OM"
                    if (!am && srv != "FM" && srv != "RTRFM") continue
                    if (iSt >= 0 && c[iSt].trim().uppercase(Locale.ROOT) == "C0") continue
                    val ent = c[iEnt].trim()
                    if (ent.isEmpty()) continue
                    val f = c[iFreq].trim().replace(',', '.').toDoubleOrNull() ?: continue
                    val lat = c[iLat].trim().replace(',', '.').toDoubleOrNull() ?: continue
                    val lon = c[iLon].trim().replace(',', '.').toDoubleOrNull() ?: continue
                    if (lat < -34.0 || lat > 6.0 || lon < -74.0 || lon > -32.0) continue
                    val khz = if (am) Math.round(f).toInt() else Math.round(f * 1000.0).toInt()
                    val erp = if (iErp >= 0 && iErp < c.size) c[iErp].trim().replace(',', '.').toDoubleOrNull() else null
                    val uf = if (iUf >= 0) c[iUf].trim() else ""
                    w.write(
                        (if (am) "AM" else "FM") + ";" + khz + ";" + uf + ";" + c[iCid].trim().replace(';', ' ') + ";" +
                            String.format(Locale.US, "%.4f;%.4f", lat, lon) + ";" + (erp?.toString() ?: "") + ";" +
                            (if (iSt >= 0) c[iSt].trim() else "") + ";" + title(ent)
                    )
                    w.newLine()
                    n++
                }
            }
        }
        return n
    }

    // ------------------------------------------------------------ consulta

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
