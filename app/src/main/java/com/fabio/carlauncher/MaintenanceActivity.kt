package com.fabio.carlauncher

import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.ClipData
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.ExifInterface
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Histórico de manutenção: lista, cadastro, anexos e sincronização pelo Drive (telefone e central). */
class MaintenanceActivity : Activity() {
    private companion object {
        const val REQ_PHOTO = 41
        const val REQ_FILE = 42
        const val MAX_PDF = 10L * 1024 * 1024
        const val MAX_IMAGE_SOURCE = 40L * 1024 * 1024
    }

    private val cBg = Color.parseColor("#111418")
    private val cCard = Color.parseColor("#20252D")
    private val cBtn = Color.parseColor("#2C394B")
    private val cText = Color.parseColor("#E3E7ED")
    private val cMuted = Color.parseColor("#A9B1BC")
    private val cAccent = Color.parseColor("#A8C7FA")
    private val ptBr = Locale("pt", "BR")
    private lateinit var list: LinearLayout
    private lateinit var summary: TextView
    private lateinit var syncButton: Button
    private var data = MaintenanceStore.Data()
    private var syncing = false
    private var attachCallback: ((MaintenanceStore.Attachment) -> Unit)? = null
    private var pendingPhoto: MaintenanceStore.Attachment? = null

    private fun dp(v: Int) = (v * resources.displayMetrics.density + 0.5f).toInt()
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
    private fun shape(color: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(14).toFloat() }
    private fun dialog() = AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)

    private fun label(s: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = s; textSize = size; setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun button(s: String) = Button(this).apply {
        text = s; isAllCaps = false; setTextColor(cText); background = shape(cBtn)
    }

    private fun kmText(v: Int) = String.format(ptBr, "%,d km", v)
    private fun money(v: Double) = String.format(ptBr, "R$ %.2f", v)
    private fun dateTime(ms: Long) = SimpleDateFormat("dd/MM/yyyy HH:mm", ptBr).format(Date(ms))
    private fun monthKey(ms: Long) = SimpleDateFormat("yyyyMM", Locale.US).format(Date(ms))
    private fun monthTitle(ms: Long): String {
        val s = SimpleDateFormat("MMMM 'de' yyyy", ptBr).format(Date(ms))
        return s.replaceFirstChar { it.uppercase(ptBr) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(cBg); setPadding(dp(16), dp(16), dp(16), dp(8))
        }
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        header.addView(label("Manutenção", 22f, cText, true), LinearLayout.LayoutParams(0, -2, 1f))
        syncButton = button("Sincronizar")
        syncButton.setOnClickListener { sync(true) }
        header.addView(syncButton, LinearLayout.LayoutParams(-2, -2))
        val addButton = button("+ Serviço")
        addButton.setOnClickListener { edit(null) }
        header.addView(addButton, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(8) })
        root.addView(header, LinearLayout.LayoutParams(-1, -2))
        summary = label("", 14f, cMuted)
        summary.setPadding(dp(14), dp(12), dp(14), dp(12))
        summary.background = shape(cCard)
        root.addView(summary, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12); bottomMargin = dp(8) })
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(ScrollView(this).apply { addView(list) }, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        data = MaintenanceStore.load(this)
        render()
    }

    override fun onResume() {
        super.onResume()
        sync(false)
    }

    private fun sync(interactive: Boolean) {
        if (syncing) return
        syncing = true
        syncButton.text = "Sincronizando..."
        LauncherDriveBackup.syncMaintenance(this, interactive) { ok ->
            if (isDestroyed || !ok) {
                syncing = false
                if (!isDestroyed) syncButton.text = "Sincronizar"
            } else {
                data = MaintenanceStore.load(this)
                render()
                MaintenanceAttachmentSync.run(this) { pending ->
                    syncing = false
                    if (!isDestroyed) {
                        syncButton.text = "Sincronizar"
                        data = MaintenanceStore.load(this)
                        render()
                        if (interactive) {
                            toast(
                                if (pending > 0) "$pending anexo(s) não sincronizados. Tente de novo."
                                else if (pending < 0) "Histórico sincronizado. Não consegui verificar os anexos."
                                else "Histórico e anexos sincronizados."
                            )
                        }
                    }
                }
            }
        }
    }

    private fun persist() {
        try { MaintenanceStore.save(this, data) } catch (e: Exception) { toast("Não foi possível salvar: ${e.message}") }
        render()
        sync(false)
    }

    private fun render() {
        val recs = MaintenanceStore.active(data)
        val lastKm = recs.maxOfOrNull { it.km }
        val nowKey = monthKey(System.currentTimeMillis())
        val month = recs.filter { monthKey(it.date) == nowKey }.sumOf { it.cost }
        summary.text = "Quilometragem registrada: " + (if (lastKm != null) kmText(lastKm) else "—") +
            "\nGasto neste mês: " + money(month) + "\nServiços registrados: " + recs.size
        list.removeAllViews()
        if (recs.isEmpty()) {
            list.addView(label("Nenhum serviço registrado.\nToque em \"+ Serviço\" para começar.", 16f, cMuted).apply {
                setPadding(dp(4), dp(24), dp(4), dp(24))
            })
            return
        }
        var current = ""
        recs.forEach { r ->
            val title = monthTitle(r.date)
            if (title != current) {
                current = title
                list.addView(label(title, 16f, cAccent, true).apply { setPadding(dp(4), dp(16), dp(4), dp(6)) })
            }
            list.addView(recordView(r), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        }
    }

    private fun recordView(r: MaintenanceStore.Record): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(12), dp(14), dp(12)); background = shape(cCard)
        }
        val first = r.items.firstOrNull()?.name ?: "Serviço"
        val extra = if (r.items.size > 1) " (+${r.items.size - 1})" else ""
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        top.addView(label(first + extra, 17f, cText, true), LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(label(money(r.cost), 16f, cText, true), LinearLayout.LayoutParams(-2, -2))
        box.addView(top, LinearLayout.LayoutParams(-1, -2))
        box.addView(label(dateTime(r.date) + "  •  " + kmText(r.km), 14f, cMuted))
        r.items.forEach { item ->
            val line = "• " + item.name + (if (item.note.isNotBlank()) ": " + item.note else "")
            box.addView(label(line, 14f, cText).apply { setPadding(0, dp(4), 0, 0) })
        }
        val where = listOf(r.place, r.payment).filter { it.isNotBlank() }.joinToString("  |  ")
        if (where.isNotEmpty()) box.addView(label(where, 13f, cMuted).apply { setPadding(0, dp(6), 0, 0) })
        if (r.note.isNotBlank()) box.addView(label(r.note, 13f, cMuted).apply { setPadding(0, dp(4), 0, 0) })
        if (r.attachments.isNotEmpty()) {
            box.addView(label("Anexos: " + r.attachments.size, 13f, cAccent).apply { setPadding(0, dp(4), 0, 0) })
        }
        box.setOnClickListener { edit(r) }
        box.setOnLongClickListener { confirmDelete(r); true }
        return box
    }

    private fun confirmDelete(r: MaintenanceStore.Record) {
        dialog().setTitle("Apagar este serviço?").setMessage("Ele também será removido nos outros aparelhos na próxima sincronização.")
            .setPositiveButton("Apagar") { _, _ ->
                val target = data.records.firstOrNull { it.id == r.id }
                if (target != null) {
                    target.deleted = true
                    target.updatedAt = System.currentTimeMillis()
                    persist()
                }
            }.setNegativeButton("Cancelar", null).show()
    }

    private fun askText(title: String, initial: String, onOk: (String) -> Unit) {
        val field = EditText(this).apply {
            setText(initial); setTextColor(cText); setPadding(dp(20), dp(12), dp(20), dp(12)); setSingleLine()
        }
        dialog().setTitle(title).setView(field).setPositiveButton("OK") { _, _ ->
            val s = field.text.toString().trim().take(80)
            if (s.isNotEmpty()) onOk(s)
        }.setNegativeButton("Cancelar", null).show()
    }

    private fun pickOrNew(title: String, options: List<String>, store: MutableSet<String>, onPick: (String) -> Unit) {
        val opts = ArrayList<String>()
        opts.add("(nenhum)")
        opts.addAll(options)
        opts.add("Novo...")
        dialog().setTitle(title).setItems(opts.toTypedArray()) { _, i ->
            if (i == 0) onPick("")
            else if (i == opts.size - 1) askText(title, "") { s -> store.add(s); onPick(s) }
            else onPick(opts[i])
        }.show()
    }

    // ---------------------------------------------------------------- anexos

    private fun takePhoto() {
        val stamp = SimpleDateFormat("dd-MM-yyyy HH-mm", ptBr).format(Date())
        val att = MaintenanceStore.Attachment(MaintenanceStore.newId(), "Foto $stamp.jpg", "image/jpeg", 0L)
        val f = MaintenanceStore.attachmentFile(this, att)
        try { f.createNewFile() } catch (e: Exception) { toast("Não foi possível preparar a foto."); return }
        val uri = AttachmentProvider.uriFor(att.fileName)
        val intent = Intent(MediaStore.ACTION_IMAGE_CAPTURE)
            .putExtra(MediaStore.EXTRA_OUTPUT, uri)
            .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        intent.clipData = ClipData.newRawUri("foto", uri)
        pendingPhoto = att
        try {
            startActivityForResult(intent, REQ_PHOTO)
        } catch (e: Exception) {
            f.delete()
            pendingPhoto = null
            toast("Este aparelho não tem app de câmera.")
        }
    }

    private fun pickFile() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
            .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/pdf", "image/*"))
        try { startActivityForResult(i, REQ_FILE) } catch (e: Exception) { toast("Este aparelho não tem seletor de arquivos.") }
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_PHOTO) {
            val att = pendingPhoto ?: return
            pendingPhoto = null
            val f = MaintenanceStore.attachmentFile(this, att)
            if (resultCode != RESULT_OK || f.length() == 0L) { f.delete(); return }
            toast("Processando a foto...")
            Thread {
                try {
                    shrink(f, f)
                    val done = MaintenanceStore.Attachment(att.id, att.name, att.mime, f.length())
                    runOnUiThread { val cb = attachCallback; if (cb != null) cb(done) else f.delete() }
                } catch (e: Exception) {
                    f.delete()
                    runOnUiThread { toast("Foto não aproveitada: ${e.message}") }
                }
            }.start()
        } else if (requestCode == REQ_FILE && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            importFile(uri)
        }
    }

    private fun importFile(uri: Uri) {
        val mimeIn = contentResolver.getType(uri) ?: ""
        var found = "anexo"
        try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) found = it.getString(0) ?: found
            }
        } catch (e: Exception) { }
        val label = found.take(120)
        val isPdf = mimeIn == "application/pdf" || label.lowercase().endsWith(".pdf")
        val isImage = mimeIn.startsWith("image/")
        if (!isPdf && !isImage) { toast("Escolha um PDF ou uma imagem."); return }
        toast("Anexando...")
        Thread {
            val id = MaintenanceStore.newId()
            val mime = if (isPdf) "application/pdf" else "image/jpeg"
            val dest = MaintenanceStore.attachmentFile(this, MaintenanceStore.Attachment(id, label, mime, 0L))
            try {
                if (isPdf) {
                    copyLimited(uri, dest, MAX_PDF)
                    val head = dest.inputStream().use { s -> ByteArray(5).also { s.read(it) } }
                    check(String(head, Charsets.ISO_8859_1) == "%PDF-") { "o arquivo não é um PDF válido" }
                } else {
                    val tmp = File(dest.parentFile, "$id.tmp")
                    try {
                        copyLimited(uri, tmp, MAX_IMAGE_SOURCE)
                        shrink(tmp, dest)
                    } finally { tmp.delete() }
                }
                val done = MaintenanceStore.Attachment(id, label, mime, dest.length())
                runOnUiThread { val cb = attachCallback; if (cb != null) cb(done) else dest.delete() }
            } catch (e: Exception) {
                dest.delete()
                runOnUiThread { toast("Não foi possível anexar: ${e.message}") }
            }
        }.start()
    }

    private fun copyLimited(uri: Uri, dest: File, max: Long) {
        val input = contentResolver.openInputStream(uri) ?: throw IllegalStateException("não foi possível ler o arquivo")
        input.use { src ->
            dest.outputStream().use { out ->
                val buf = ByteArray(16384)
                var total = 0L
                while (true) {
                    val n = src.read(buf)
                    if (n < 0) break
                    total += n
                    check(total <= max) { "arquivo maior que ${max / 1024 / 1024} MB" }
                    out.write(buf, 0, n)
                }
            }
        }
    }

    /** Reduz a imagem (lado maior 2000 px), corrige a rotação e grava como JPEG. Pode usar o mesmo arquivo de origem e destino. */
    private fun shrink(src: File, dest: File) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(src.path, bounds)
        check(bounds.outWidth > 0 && bounds.outHeight > 0) { "imagem inválida" }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 4000) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val bmp = BitmapFactory.decodeFile(src.path, opts) ?: throw IllegalStateException("imagem inválida")
        val rotation = when (ExifInterface(src.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
        val longest = maxOf(bmp.width, bmp.height)
        val scale = if (longest > 2000) 2000f / longest else 1f
        val result: Bitmap = if (scale < 1f || rotation != 0f) {
            val m = Matrix()
            m.postScale(scale, scale)
            m.postRotate(rotation)
            Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
        } else bmp
        dest.outputStream().use { result.compress(Bitmap.CompressFormat.JPEG, 80, it) }
        if (result !== bmp) result.recycle()
        bmp.recycle()
    }

    private fun openAttachment(att: MaintenanceStore.Attachment) {
        val f = MaintenanceStore.attachmentFile(this, att)
        if (!f.isFile || f.length() == 0L) { toast("Este anexo ainda não foi baixado. Toque em Sincronizar."); return }
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(AttachmentProvider.uriFor(att.fileName), att.mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try { startActivity(intent) } catch (e: Exception) { toast("Nenhum app neste aparelho abre este tipo de arquivo.") }
    }

    // ---------------------------------------------------------------- cadastro

    private fun edit(existing: MaintenanceStore.Record?) {
        val cal = Calendar.getInstance()
        if (existing != null) cal.timeInMillis = existing.date
        val items = ArrayList<MaintenanceStore.Item>()
        if (existing != null) items.addAll(existing.items)
        val originalAtts = ArrayList<MaintenanceStore.Attachment>()
        if (existing != null) originalAtts.addAll(existing.attachments)
        val atts = ArrayList<MaintenanceStore.Attachment>(originalAtts)
        val added = ArrayList<MaintenanceStore.Attachment>()
        var saved = false
        var place = existing?.place ?: ""
        var payment = existing?.payment ?: ""
        val lastKm = MaintenanceStore.active(data).maxOfOrNull { it.km }

        val form = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(8), dp(18), dp(8)) }
        fun put(v: View, top: Int = 8) { form.addView(v, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(top) }) }

        val dateBtn = button("")
        val timeBtn = button("")
        fun refreshDate() {
            dateBtn.text = SimpleDateFormat("dd/MM/yyyy", ptBr).format(cal.time)
            timeBtn.text = SimpleDateFormat("HH:mm", ptBr).format(cal.time)
        }
        refreshDate()
        dateBtn.setOnClickListener {
            DatePickerDialog(this, { _, y, m, d -> cal.set(y, m, d); refreshDate() },
                cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)).show()
        }
        timeBtn.setOnClickListener {
            TimePickerDialog(this, { _, h, mi -> cal.set(Calendar.HOUR_OF_DAY, h); cal.set(Calendar.MINUTE, mi); refreshDate() },
                cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE), true).show()
        }
        val dateRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        dateRow.addView(dateBtn, LinearLayout.LayoutParams(0, -2, 1f))
        dateRow.addView(timeBtn, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(8) })
        put(dateRow, 0)

        val kmEdit = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = if (lastKm != null) "Odômetro (km). Último: $lastKm" else "Odômetro (km)"
            setTextColor(cText); setHintTextColor(cMuted)
            if (existing != null) setText(existing.km.toString())
        }
        put(kmEdit)

        val itemsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val noteEdits = ArrayList<EditText>()
        fun captureNotes() {
            for (i in items.indices) {
                if (i < noteEdits.size) items[i] = MaintenanceStore.Item(items[i].name, noteEdits[i].text.toString().trim().take(300))
            }
        }
        fun refreshItems() {
            itemsBox.removeAllViews()
            noteEdits.clear()
            items.forEachIndexed { i, item ->
                itemsBox.addView(label(item.name, 16f, cAccent, true).apply { setPadding(0, dp(10), 0, 0) })
                val note = EditText(this).apply {
                    hint = "Nota: marca, modelo, código da peça..."
                    setText(item.note); setTextColor(cText); setHintTextColor(cMuted); textSize = 14f
                }
                noteEdits.add(note)
                itemsBox.addView(note)
                val remove = button("Remover item")
                remove.setOnClickListener { captureNotes(); items.removeAt(i); refreshItems() }
                itemsBox.addView(remove)
            }
        }
        refreshItems()
        put(itemsBox)

        val addItem = button("+ Item de serviço")
        addItem.setOnClickListener {
            val opts = ArrayList<String>((MaintenanceStore.DEFAULT_SERVICES + data.services).distinct())
            opts.add("Novo serviço personalizado...")
            dialog().setTitle("Serviço").setItems(opts.toTypedArray()) { _, i ->
                val pick: (String) -> Unit = { name ->
                    captureNotes()
                    items.add(MaintenanceStore.Item(name, ""))
                    refreshItems()
                }
                if (i == opts.size - 1) askText("Novo serviço", "") { name -> data.services.add(name); pick(name) }
                else pick(opts[i])
            }.show()
        }
        put(addItem)

        val placeBtn = button("")
        val payBtn = button("")
        fun refreshPick() {
            placeBtn.text = "Local: " + (if (place.isEmpty()) "(nenhum)" else place)
            payBtn.text = "Pagamento: " + (if (payment.isEmpty()) "(nenhum)" else payment)
        }
        refreshPick()
        placeBtn.setOnClickListener {
            pickOrNew("Local", (MaintenanceStore.DEFAULT_PLACES + data.places).distinct(), data.places) { place = it; refreshPick() }
        }
        payBtn.setOnClickListener {
            pickOrNew("Forma de pagamento", (MaintenanceStore.DEFAULT_PAYMENTS + data.payments).distinct(), data.payments) { payment = it; refreshPick() }
        }
        put(placeBtn)
        put(payBtn)

        val costEdit = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            hint = "Valor total (R$)"; setTextColor(cText); setHintTextColor(cMuted)
            if (existing != null && existing.cost > 0.0) setText(String.format(Locale.US, "%.2f", existing.cost))
        }
        put(costEdit)
        val noteEdit = EditText(this).apply {
            hint = "Observações (opcional)"; setTextColor(cText); setHintTextColor(cMuted); minLines = 2
            if (existing != null) setText(existing.note)
        }
        put(noteEdit)

        put(label("Anexos (notas fiscais, fotos)", 16f, cAccent, true), 16)
        val attBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun refreshAtts() {
            attBox.removeAllViews()
            atts.forEachIndexed { i, att ->
                val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                val sizeText = if (att.size > 0L) "  (" + (att.size / 1024) + " KB)" else ""
                val nameView = label("• " + att.name + sizeText, 14f, cText)
                nameView.setOnClickListener { openAttachment(att) }
                row.addView(nameView, LinearLayout.LayoutParams(0, -2, 1f))
                val rm = button("Remover")
                rm.setOnClickListener { atts.removeAt(i); refreshAtts() }
                row.addView(rm, LinearLayout.LayoutParams(-2, -2))
                attBox.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
            }
        }
        refreshAtts()
        put(attBox)
        attachCallback = { att ->
            if (atts.size >= 30) {
                MaintenanceStore.attachmentFile(this, att).delete()
                toast("Limite de 30 anexos por serviço.")
            } else {
                added.add(att)
                atts.add(att)
                refreshAtts()
            }
        }
        val photoBtn = button("Tirar foto")
        photoBtn.setOnClickListener { takePhoto() }
        val fileBtn = button("Anexar PDF/imagem")
        fileBtn.setOnClickListener { pickFile() }
        val attRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        attRow.addView(photoBtn, LinearLayout.LayoutParams(0, -2, 1f))
        attRow.addView(fileBtn, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(8) })
        put(attRow)

        val scroll = ScrollView(this).apply { addView(form) }
        val d = dialog().setTitle(if (existing == null) "Novo serviço" else "Editar serviço").setView(scroll)
            .setPositiveButton("Salvar", null).setNegativeButton("Cancelar", null).create()
        d.setOnDismissListener {
            attachCallback = null
            if (!saved) added.forEach { MaintenanceStore.attachmentFile(this, it).delete() }
        }
        d.setOnShowListener {
            d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                captureNotes()
                val km = kmEdit.text.toString().trim().toIntOrNull()
                val costText = costEdit.text.toString().trim().replace(',', '.')
                val cost = if (costText.isEmpty()) 0.0 else costText.toDoubleOrNull()
                if (km == null || km < 0 || km > 3_000_000) kmEdit.error = "Informe o km (0 a 3.000.000)"
                else if (items.isEmpty()) toast("Adicione ao menos um item de serviço.")
                else if (cost == null || !cost.isFinite() || cost < 0.0 || cost > 10_000_000.0) costEdit.error = "Valor inválido"
                else {
                    val rec = (if (existing != null) data.records.firstOrNull { it.id == existing.id } else null)
                        ?: MaintenanceStore.Record(MaintenanceStore.newId(), 0L, 0, emptyList(), "", "", 0.0, "", 0L, false)
                            .also { data.records.add(it) }
                    rec.date = cal.timeInMillis
                    rec.km = km
                    rec.items = ArrayList(items)
                    rec.place = place
                    rec.payment = payment
                    rec.cost = cost
                    rec.note = noteEdit.text.toString().trim().take(1000)
                    rec.attachments = ArrayList(atts)
                    rec.updatedAt = System.currentTimeMillis()
                    rec.deleted = false
                    val keep = atts.map { it.id }.toSet()
                    (originalAtts + added).filter { it.id !in keep }.forEach { MaintenanceStore.attachmentFile(this, it).delete() }
                    items.forEach { if (it.name !in MaintenanceStore.DEFAULT_SERVICES) data.services.add(it.name) }
                    if (place.isNotEmpty()) data.places.add(place)
                    if (payment.isNotEmpty()) data.payments.add(payment)
                    saved = true
                    d.dismiss()
                    persist()
                }
            }
        }
        d.show()
    }
}
