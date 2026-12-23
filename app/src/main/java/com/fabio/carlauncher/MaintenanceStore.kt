package com.fabio.carlauncher

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** Dados do histórico de manutenção: arquivo local, validação e mesclagem entre aparelhos. */
object MaintenanceStore {
    const val FILE_NAME = "maintenance.json"
    private const val FORMAT = "com.fabio.carlauncher.maintenance"
    private const val MAX_RECORDS = 5000
    private const val MAX_ATTACHMENTS = 30
    private val ID_RE = Regex("[A-Za-z0-9-]{1,64}")
    private val ALLOWED_MIME = setOf("application/pdf", "image/jpeg", "image/png")

    val DEFAULT_SERVICES = listOf(
        "Troca de óleo do motor", "Filtro de óleo", "Filtro de ar", "Filtro de combustível",
        "Filtro da cabine (ar-condicionado)", "Velas", "Correia / corrente de distribuição",
        "Líquido de arrefecimento", "Óleo do câmbio (CVT)", "Pastilhas de freio", "Discos de freio",
        "Fluido de freio", "Balanceamento", "Alinhamento", "Rodízio de pneus", "Pneus novos",
        "Amortecedores", "Buchas e pivôs", "Bateria", "Palhetas", "Lâmpadas", "Revisão geral"
    )
    val DEFAULT_PAYMENTS = listOf("Dinheiro", "Pix", "Cartão de crédito", "Cartão de débito")
    val DEFAULT_PLACES = listOf("Em casa (feito por mim)")

    class Item(val name: String, val note: String)

    /** Anexo (foto ou PDF de nota fiscal). O arquivo local e o do Drive se chamam id + extensão. */
    class Attachment(val id: String, val name: String, val mime: String, val size: Long) {
        val fileName: String get() = id + "." + extFor(mime)
    }

    class Record(
        val id: String,
        var date: Long,
        var km: Int,
        var items: List<Item>,
        var place: String,
        var payment: String,
        var cost: Double,
        var note: String,
        var updatedAt: Long,
        var deleted: Boolean,
        var attachments: List<Attachment> = emptyList()
    )

    class Data {
        val records = mutableListOf<Record>()
        val services = linkedSetOf<String>()
        val places = linkedSetOf<String>()
        val payments = linkedSetOf<String>()
    }

    private val lock = Any()

    fun newId(): String = UUID.randomUUID().toString()

    fun extFor(mime: String): String = when (mime) {
        "application/pdf" -> "pdf"
        "image/png" -> "png"
        else -> "jpg"
    }

    fun attachmentsDir(c: Context): File = File(c.filesDir, "attachments").also { it.mkdirs() }

    fun attachmentFile(c: Context, a: Attachment): File = File(attachmentsDir(c), a.fileName)

    fun active(d: Data): List<Record> = d.records.filter { !it.deleted }.sortedByDescending { it.date }

    private fun file(c: Context) = File(c.filesDir, FILE_NAME)

    fun load(c: Context): Data = synchronized(lock) {
        val f = file(c)
        if (!f.isFile) Data() else try {
            parse(f.readBytes())
        } catch (e: Exception) {
            LauncherErrorLog.record(c, "Leitura do histórico de manutenção", e)
            f.renameTo(File(c.filesDir, "maintenance.corrupt.json"))
            Data()
        }
    }

    fun save(c: Context, data: Data) {
        synchronized(lock) {
            val f = file(c)
            val tmp = File(c.filesDir, "$FILE_NAME.tmp")
            tmp.writeBytes(toBytes(data))
            require(tmp.renameTo(f) || (f.delete() && tmp.renameTo(f))) { "Falha ao salvar o histórico" }
        }
    }

    fun toBytes(d: Data): ByteArray {
        val recs = JSONArray()
        d.records.forEach { r ->
            val items = JSONArray()
            r.items.forEach { items.put(JSONObject().put("name", it.name).put("note", it.note)) }
            val atts = JSONArray()
            r.attachments.forEach {
                atts.put(JSONObject().put("id", it.id).put("name", it.name).put("mime", it.mime).put("size", it.size))
            }
            recs.put(
                JSONObject().put("id", r.id).put("date", r.date).put("km", r.km).put("items", items)
                    .put("place", r.place).put("payment", r.payment).put("cost", r.cost).put("note", r.note)
                    .put("updatedAt", r.updatedAt).put("deleted", r.deleted).put("attachments", atts)
            )
        }
        return JSONObject().put("format", FORMAT).put("version", 1).put("records", recs)
            .put("services", JSONArray(d.services.toList()))
            .put("places", JSONArray(d.places.toList()))
            .put("payments", JSONArray(d.payments.toList()))
            .toString().toByteArray(Charsets.UTF_8)
    }

    fun parse(bytes: ByteArray): Data {
        val root = JSONObject(String(bytes, Charsets.UTF_8))
        require(root.getString("format") == FORMAT && root.getInt("version") == 1) { "Arquivo de manutenção incompatível" }
        val d = Data()
        val recs = root.getJSONArray("records")
        require(recs.length() <= MAX_RECORDS) { "Histórico grande demais" }
        for (i in 0 until recs.length()) {
            val o = recs.getJSONObject(i)
            val itemsJson = o.getJSONArray("items")
            val items = ArrayList<Item>()
            for (j in 0 until itemsJson.length()) {
                val ij = itemsJson.getJSONObject(j)
                items.add(Item(ij.getString("name").take(80), ij.optString("note", "").take(300)))
            }
            val atts = ArrayList<Attachment>()
            val attsJson = o.optJSONArray("attachments")
            if (attsJson != null) {
                for (k in 0 until minOf(attsJson.length(), MAX_ATTACHMENTS)) {
                    val x = attsJson.getJSONObject(k)
                    val id = x.getString("id")
                    val mime = x.getString("mime")
                    if (ID_RE.matches(id) && mime in ALLOWED_MIME) {
                        atts.add(Attachment(id, x.optString("name", "anexo").take(120), mime, x.optLong("size", 0L).coerceAtLeast(0L)))
                    }
                }
            }
            val cost = o.optDouble("cost", 0.0)
            d.records.add(
                Record(
                    o.getString("id").take(64), o.getLong("date"), o.getInt("km").coerceIn(0, 3_000_000), items,
                    o.optString("place", "").take(80), o.optString("payment", "").take(60),
                    if (cost.isFinite() && cost >= 0.0) cost else 0.0,
                    o.optString("note", "").take(1000), o.optLong("updatedAt", 0L), o.optBoolean("deleted", false), atts
                )
            )
        }
        strings(root, "services", d.services)
        strings(root, "places", d.places)
        strings(root, "payments", d.payments)
        return d
    }

    private fun strings(root: JSONObject, key: String, out: MutableSet<String>) {
        val a = root.optJSONArray(key) ?: return
        for (i in 0 until a.length()) {
            val s = a.optString(i, "").trim().take(80)
            if (s.isNotEmpty()) out.add(s)
        }
    }

    /** Une os dois lados: cada registro vale pela alteração mais recente. */
    fun merge(local: Data, remote: Data): Data {
        val out = Data()
        val byId = LinkedHashMap<String, Record>()
        (local.records + remote.records).forEach { r ->
            val cur = byId[r.id]
            if (cur == null || r.updatedAt > cur.updatedAt) byId[r.id] = r
        }
        out.records.addAll(byId.values)
        out.services.addAll(local.services); out.services.addAll(remote.services)
        out.places.addAll(local.places); out.places.addAll(remote.places)
        out.payments.addAll(local.payments); out.payments.addAll(remote.payments)
        return out
    }

    /** Mescla o arquivo remoto (se houver) com o local, grava e devolve os bytes para enviar de volta. */
    fun mergeRemote(c: Context, remote: ByteArray?): ByteArray = synchronized(lock) {
        val local = load(c)
        val merged = if (remote == null) local else merge(local, parse(remote))
        save(c, merged)
        toBytes(merged)
    }
}
