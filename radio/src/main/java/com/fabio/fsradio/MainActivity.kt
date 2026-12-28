package com.fabio.fsradio

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.os.SystemClock
import android.text.InputType
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.style.RelativeSizeSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

class MainActivity : Activity() {
    private val cBg1 = Color.parseColor("#0D1015")
    private val cBg2 = Color.parseColor("#171E28")
    private val cCard = Color.parseColor("#1B222C")
    private val cStroke = Color.parseColor("#2A3442")
    private val cSel = Color.parseColor("#2F4258")
    private val cAccent = Color.parseColor("#A8C7FA")
    private val cOnAccent = Color.parseColor("#0B1220")
    private val cText = Color.parseColor("#E8ECF2")
    private val cMuted = Color.parseColor("#9BA6B4")
    private val cGreen = Color.parseColor("#81C995")
    private val cAmber = Color.parseColor("#FDD663")
    private val cDanger = Color.parseColor("#F28B82")

    private lateinit var statusDot: View
    private lateinit var tvStatus: TextView
    private lateinit var tvFreq: TextView
    private lateinit var tvName: TextView
    private lateinit var tvRt: TextView
    private lateinit var badgeStereo: TextView
    private lateinit var badgePty: TextView
    private lateinit var badgeSeek: TextView
    private lateinit var scale: TunerScaleView
    private lateinit var controls: LinearLayout
    private lateinit var listBox: LinearLayout
    private val segs = ArrayList<TextView>()
    private var presets = mutableListOf<Presets.Item>()
    private var last: RadioClient.State = RadioClient.state
    private var listKey = ""
    private var lastFreqSeen = -1
    private var lastChangeAt = 0L
    private var annKey = ""
    private var annMatch: StationNames.Match? = null
    private var askedLoc = false

    private val listener: (RadioClient.State) -> Unit = { s -> last = s; render() }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun shape(fill: Int, radiusDp: Int, stroke: Int = 0): GradientDrawable = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(radiusDp).toFloat()
        if (stroke != 0) setStroke(dp(1), stroke)
    }

    private fun surface(fill: Int, radiusDp: Int, stroke: Int = 0): Drawable {
        val mask = GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = dp(radiusDp).toFloat() }
        return RippleDrawable(ColorStateList.valueOf(Color.argb(60, 168, 199, 250)), shape(fill, radiusDp, stroke), mask)
    }

    private fun label(text: String, sp: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        setTextColor(color)
        typeface = Typeface.create("sans-serif-medium", if (bold) Typeface.BOLD else Typeface.NORMAL)
    }

    private fun badge(text: String) = TextView(this).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        typeface = Typeface.DEFAULT_BOLD
        setPadding(dp(12), dp(4), dp(12), dp(4))
        visibility = View.INVISIBLE
    }

    private fun fmtValue(band: Int, kHz: Int): String =
        if (kHz <= 0) "--,-" else if (band == RadioClient.BAND_AM) kHz.toString() else String.format(Locale("pt", "BR"), "%.1f", kHz / 1000.0)

    private fun fmtFull(band: Int, kHz: Int): String =
        fmtValue(band, kHz) + (if (band == RadioClient.BAND_AM) " kHz" else " MHz")

    private fun bandName(band: Int) = RadioClient.BAND_NAMES.getOrElse(band) { "?" }

    private fun setFreqText(band: Int, kHz: Int) {
        val value = fmtValue(band, kHz)
        val unit = if (band == RadioClient.BAND_AM) "kHz" else "MHz"
        val sp = SpannableString(value + " " + unit)
        sp.setSpan(RelativeSizeSpan(0.25f), value.length, sp.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        tvFreq.text = sp
    }

    private fun ctrl(kind: Int, caption: String, action: () -> Unit): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        background = surface(cCard, 20, cStroke)
        isClickable = true
        setOnClickListener { action() }
        addView(GlyphView(this@MainActivity, kind, cText), LinearLayout.LayoutParams(dp(40), dp(40)))
        addView(label(caption, 14f, cMuted), LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(2) })
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(cBg1, cBg2))
        }

        // ---------------------------------------------------------- painel principal
        val left = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(12), dp(14), dp(14))
        }

        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        header.addView(label("FS Rádio", 20f, cText, true))
        statusDot = View(this)
        header.addView(statusDot, LinearLayout.LayoutParams(dp(10), dp(10)).apply { setMargins(dp(18), 0, dp(8), 0) })
        tvStatus = label("", 15f, cMuted)
        header.addView(tvStatus, LinearLayout.LayoutParams(0, -2, 1f))
        val menuBtn = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            background = surface(cCard, 14, cStroke)
            isClickable = true
            setOnClickListener { showMenu() }
            addView(GlyphView(this@MainActivity, GlyphView.MENU, cText), LinearLayout.LayoutParams(dp(26), dp(26)))
        }
        header.addView(menuBtn, LinearLayout.LayoutParams(dp(52), dp(44)))
        left.addView(header, LinearLayout.LayoutParams(-1, -2))

        val segWrap = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = shape(cCard, 18, cStroke)
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        for (i in 0..3) {
            val seg = TextView(this).apply {
                text = RadioClient.BAND_NAMES[i]
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                isClickable = true
                setOnClickListener { RadioClient.setBand(i) }
            }
            segs.add(seg)
            segWrap.addView(seg, LinearLayout.LayoutParams(0, dp(46), 1f).apply { setMargins(dp(2), 0, dp(2), 0) })
        }
        left.addView(segWrap, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })

        tvFreq = TextView(this).apply {
            setTextColor(cText)
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            gravity = Gravity.CENTER
            maxLines = 1
            includeFontPadding = false
            isClickable = true
            setOnClickListener { showTuneDialog() }
            setOnLongClickListener { saveOrManage(); true }
            setAutoSizeTextTypeUniformWithConfiguration(44, 150, 2, TypedValue.COMPLEX_UNIT_SP)
        }
        left.addView(tvFreq, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(4) })

        tvName = label("", 26f, cAccent).apply {
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            isClickable = true
            setOnLongClickListener { saveOrManage(); true }
        }
        left.addView(tvName, LinearLayout.LayoutParams(-1, -2))

        tvRt = label("", 17f, cMuted).apply {
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        left.addView(tvRt, LinearLayout.LayoutParams(-1, -2))

        val badges = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        badgeStereo = badge("ESTÉREO").apply { setTextColor(cAccent); background = shape(Color.argb(46, 168, 199, 250), 12) }
        badgePty = badge("").apply { setTextColor(cGreen); background = shape(Color.argb(46, 129, 201, 149), 12) }
        badgeSeek = badge("BUSCANDO…").apply { setTextColor(cAmber); background = shape(Color.argb(46, 253, 214, 99), 12) }
        badges.addView(badgeStereo, LinearLayout.LayoutParams(-2, -2).apply { setMargins(dp(4), 0, dp(4), 0) })
        badges.addView(badgePty, LinearLayout.LayoutParams(-2, -2).apply { setMargins(dp(4), 0, dp(4), 0) })
        badges.addView(badgeSeek, LinearLayout.LayoutParams(-2, -2).apply { setMargins(dp(4), 0, dp(4), 0) })
        left.addView(badges, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })

        scale = TunerScaleView(this).apply {
            onPreview = { f -> setFreqText(last.band, f) }
            onCommit = { f -> RadioClient.tune(f) }
        }
        left.addView(scale, LinearLayout.LayoutParams(-1, dp(76)).apply { topMargin = dp(6) })

        controls = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun add(kind: Int, caption: String, action: () -> Unit) = controls.addView(
            ctrl(kind, caption, action),
            LinearLayout.LayoutParams(0, dp(86), 1f).apply { setMargins(dp(4), 0, dp(4), 0) }
        )
        add(GlyphView.SEEK_PREV, "Buscar") { RadioClient.seek(false) }
        add(GlyphView.STEP_PREV, "− 0,1") { RadioClient.step(false) }
        add(GlyphView.STEP_NEXT, "+ 0,1") { RadioClient.step(true) }
        add(GlyphView.SEEK_NEXT, "Buscar") { RadioClient.seek(true) }
        left.addView(controls, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        root.addView(left, LinearLayout.LayoutParams(0, -1, 3f))

        // ---------------------------------------------------------- estacoes salvas
        val right = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(6), dp(12), dp(22), dp(14))
        }
        val rHeader = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        rHeader.addView(label("Estações", 20f, cText, true), LinearLayout.LayoutParams(0, -2, 1f))
        val scanBtn = label("Varrer", 16f, cAccent, true).apply {
            gravity = Gravity.CENTER
            background = surface(cCard, 22, cStroke)
            setPadding(dp(14), 0, dp(14), 0)
            isClickable = true
            setOnClickListener {
                ScanUi.start(this@MainActivity) {
                    presets = Presets.load(this@MainActivity)
                    listKey = ""
                    render()
                }
            }
        }
        rHeader.addView(scanBtn, LinearLayout.LayoutParams(-2, dp(44)).apply { rightMargin = dp(8) })
        val save = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = surface(cAccent, 22)
            setPadding(dp(14), 0, dp(16), 0)
            isClickable = true
            setOnClickListener { showSaveDialog() }
            addView(GlyphView(this@MainActivity, GlyphView.PLUS, cOnAccent), LinearLayout.LayoutParams(dp(20), dp(20)))
            addView(label("Salvar", 16f, cOnAccent, true), LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(6) })
        }
        rHeader.addView(save, LinearLayout.LayoutParams(-2, dp(44)))
        right.addView(rHeader, LinearLayout.LayoutParams(-1, -2))
        listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        right.addView(ScrollView(this).apply { addView(listBox) }, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(8) })
        root.addView(right, LinearLayout.LayoutParams(0, -1, 2f))

        setContentView(root)
    }

    override fun onStart() {
        super.onStart()
        RadioClient.start(this)
        presets = Presets.load(this)
        listKey = ""
        annKey = ""
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED && !askedLoc) {
            askedLoc = true
            requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION), 31)
        }
        RadioClient.addListener(listener)
        Rds.start { runOnUiThread { render() } }
    }

    override fun onStop() {
        Rds.stop()
        RadioClient.removeListener(listener)
        super.onStop()
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(code, perms, res)
        annKey = ""
        render()
    }

    @Deprecated("usa a API classica")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        if (requestCode == 41) {
            try {
                contentResolver.openOutputStream(uri)?.use { it.write(Presets.exportJson(this).toByteArray(Charsets.UTF_8)) }
                Toast.makeText(this, "Estações salvas exportadas (" + presets.size + ").", Toast.LENGTH_LONG).show()
            } catch (e: Exception) {
                Toast.makeText(this, "Erro ao exportar: " + (e.message ?: e.javaClass.simpleName), Toast.LENGTH_LONG).show()
            }
        } else if (requestCode == 42) {
            try {
                val text = contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
                val n = Presets.importJson(this, text)
                presets = Presets.load(this)
                listKey = ""
                render()
                Toast.makeText(this, "Importadas " + n + " estações novas.", Toast.LENGTH_LONG).show()
            } catch (e: Exception) {
                Toast.makeText(this, "Erro ao importar: " + (e.message ?: e.javaClass.simpleName), Toast.LENGTH_LONG).show()
            }
        }
    }

    // ------------------------------------------------------------------ tela

    private fun currentPreset(): Presets.Item? = presets.firstOrNull { it.band == last.band && it.kHz == last.freqKhz }

    /** Toque longo na frequencia ou no nome: salvar a estacao sintonizada, ou renomear/remover se ja estiver salva. */
    private fun saveOrManage() {
        if (!last.connected) { Toast.makeText(this, "Sem conexão com o rádio.", Toast.LENGTH_SHORT).show(); return }
        val ex = currentPreset()
        if (ex != null) showPresetMenu(ex) else showSaveDialog()
    }

    private fun render() {
        val s = last
        val rds = Rds.info
        val dot = when {
            s.demo -> cAmber
            s.connected -> cGreen
            else -> cDanger
        }
        statusDot.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(dot) }
        tvStatus.text = when {
            s.demo -> "Demonstração (sem o rádio da central)"
            !s.connected -> "Sem conexão com o rádio…"
            else -> "Conectado"
        }
        tvStatus.setTextColor(if (!s.connected) cDanger else cMuted)

        if (!scale.isDragging) setFreqText(s.band, if (s.connected || s.freqKhz > 0) s.freqKhz else 0)
        tvFreq.alpha = if (s.connected) 1f else 0.45f

        // Nome pela base da Anatel (mesma frequencia e banda, perto da ultima localizacao)
        var ann: StationNames.Match? = null
        if (s.connected) {
            val loc = StationNames.location(this)
            val key = s.band.toString() + ":" + s.freqKhz + ":" + (loc != null)
            if (key != annKey) {
                annKey = key
                annMatch = StationNames.find(this, s.band == RadioClient.BAND_AM, s.freqKhz, loc)
            }
            ann = annMatch
        }

        val rdsPs = rds?.ps?.takeIf { it.isNotBlank() } ?: s.ps
        tvName.text = if (s.connected) {
            currentPreset()?.name?.takeIf { it.isNotBlank() } ?: rdsPs.takeIf { it.isNotBlank() } ?: (ann?.st?.entity ?: "")
        } else ""
        val rt = rds?.rt ?: ""
        tvRt.text = if (!s.connected) "" else if (rt.isNotBlank()) rt else if (ann != null) {
            val d = if (ann.distKm < 10) String.format(Locale("pt", "BR"), "%.1f km", ann.distKm) else String.format(Locale("pt", "BR"), "%.0f km", ann.distKm)
            ann.st.city + " - " + ann.st.uf + " · " + d
        } else ""
        badgeStereo.visibility = if (s.stereo) View.VISIBLE else View.INVISIBLE
        val pty = rds?.pty ?: ""
        if (s.connected && pty.isNotBlank()) { badgePty.text = pty; badgePty.visibility = View.VISIBLE } else badgePty.visibility = View.INVISIBLE

        // O aviso de busca do radio fica ligado depois de achar a estacao: so vale enquanto a frequencia ainda muda.
        val now = SystemClock.elapsedRealtime()
        if (s.freqKhz != lastFreqSeen) { lastFreqSeen = s.freqKhz; lastChangeAt = now }
        badgeSeek.visibility = if (s.seeking && now - lastChangeAt < 2500) View.VISIBLE else View.INVISIBLE

        for ((i, seg) in segs.withIndex()) {
            val sel = s.connected && i == s.band
            seg.background = surface(if (sel) cAccent else Color.TRANSPARENT, 14)
            seg.setTextColor(if (sel) cOnAccent else cText)
        }

        scale.band = s.band
        scale.marks = presets.filter { it.band == s.band }.map { it.kHz }
        scale.interactive = s.connected
        scale.alpha = if (s.connected) 1f else 0.4f
        if (s.connected) scale.setFrequency(s.freqKhz)
        controls.alpha = if (s.connected) 1f else 0.4f

        val key = s.band.toString() + ":" + s.freqKhz + ":" + presets.size + ":" + s.connected
        if (key != listKey) { listKey = key; rebuildList() }
    }

    private fun rebuildList() {
        listBox.removeAllViews()
        if (presets.isEmpty()) {
            listBox.addView(label("Nenhuma estação salva. Sintonize e toque em Salvar, ou use Varrer.", 16f, cMuted).apply {
                setPadding(dp(4), dp(8), dp(4), 0)
            })
            return
        }
        for (p in presets) {
            val sel = last.connected && p.band == last.band && p.kHz == last.freqKhz
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(10), dp(14), dp(10))
                background = surface(if (sel) cSel else cCard, 16, if (sel) cAccent else cStroke)
                isClickable = true
                setOnClickListener { RadioClient.tuneStation(p.band, p.kHz) }
                setOnLongClickListener { showPresetMenu(p); true }
            }
            row.addView(GlyphView(this, GlyphView.STAR, if (sel) cAmber else Color.parseColor("#4A5666")), LinearLayout.LayoutParams(dp(22), dp(22)))
            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            val title = if (p.name.isBlank()) fmtFull(p.band, p.kHz) else p.name
            col.addView(label(title, 19f, if (sel) cAccent else cText, true).apply {
                maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            })
            if (p.name.isNotBlank()) col.addView(label(fmtFull(p.band, p.kHz), 15f, cMuted))
            row.addView(col, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(12) })
            row.addView(label(bandName(p.band), 14f, cMuted))
            listBox.addView(row, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(4), 0, dp(4)) })
        }
    }

    // ------------------------------------------------------------------ dialogos

    private fun dialog() = AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)

    private fun input(hint: String, type: Int, text: String = "") = EditText(this).apply {
        this.hint = hint
        inputType = type
        setSingleLine()
        setText(text)
        selectAll()
    }

    private fun showTuneDialog() {
        if (!last.connected) { Toast.makeText(this, "Sem conexão com o rádio.", Toast.LENGTH_SHORT).show(); return }
        val am = last.band == RadioClient.BAND_AM
        val box = input(if (am) "ex.: 810" else "ex.: 98,1", InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
        dialog().setTitle(if (am) "Frequência (kHz)" else "Frequência (MHz)")
            .setView(box)
            .setPositiveButton("Sintonizar") { _, _ ->
                val v = box.text.toString().trim().replace(',', '.').toDoubleOrNull()
                if (v == null) { Toast.makeText(this, "Valor inválido.", Toast.LENGTH_SHORT).show(); return@setPositiveButton }
                val kHz = if (am || v >= 1000.0) Math.round(v).toInt() else Math.round(v * 1000.0).toInt()
                val ok = if (am) kHz in 500..1800 else kHz in 76000..108000
                if (ok) RadioClient.tune(kHz)
                else Toast.makeText(this, "Fora da faixa desta banda.", Toast.LENGTH_LONG).show()
            }
            .setNegativeButton("Cancelar", null).show()
    }

    private fun showSaveDialog() {
        if (!last.connected) { Toast.makeText(this, "Sem conexão com o rádio.", Toast.LENGTH_SHORT).show(); return }
        val band = last.band
        val kHz = last.freqKhz
        val existing = presets.firstOrNull { it.band == band && it.kHz == kHz }
        val suggestion = existing?.name ?: (Rds.info?.ps?.takeIf { it.isNotBlank() } ?: last.ps.takeIf { it.isNotBlank() } ?: (annMatch?.st?.entity ?: ""))
        val box = input("nome (opcional)", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS, suggestion)
        dialog().setTitle("Salvar " + fmtFull(band, kHz) + " (" + bandName(band) + ")")
            .setView(box)
            .setPositiveButton("Salvar") { _, _ ->
                val name = box.text.toString().trim()
                if (existing != null) existing.name = name else presets.add(Presets.Item(band, kHz, name))
                presets.sortWith(compareBy({ it.band }, { it.kHz }))
                Presets.save(this, presets)
                listKey = ""
                render()
            }
            .setNegativeButton("Cancelar", null).show()
    }

    private fun showPresetMenu(p: Presets.Item) {
        dialog().setTitle(if (p.name.isBlank()) fmtFull(p.band, p.kHz) else p.name)
            .setItems(arrayOf("Renomear", "Remover")) { _, i ->
                if (i == 0) {
                    val box = input("nome", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS, p.name)
                    dialog().setTitle("Nome da estação").setView(box)
                        .setPositiveButton("Salvar") { _, _ ->
                            p.name = box.text.toString().trim()
                            Presets.save(this, presets); listKey = ""; render()
                        }.setNegativeButton("Cancelar", null).show()
                } else {
                    presets.remove(p)
                    Presets.save(this, presets); listKey = ""; render()
                }
            }.setNegativeButton("Fechar", null).show()
    }

    private fun exportPresets() {
        try {
            val i = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "application/json"
                putExtra(Intent.EXTRA_TITLE, "fsradio-estacoes.json")
            }
            startActivityForResult(i, 41)
        } catch (e: Exception) {
            Toast.makeText(this, "Esta central não tem seletor de arquivos.", Toast.LENGTH_LONG).show()
        }
    }

    private fun importPresets() {
        try {
            val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
            }
            startActivityForResult(i, 42)
        } catch (e: Exception) {
            Toast.makeText(this, "Esta central não tem seletor de arquivos.", Toast.LENGTH_LONG).show()
        }
    }

    private fun showMenu() {
        val items = arrayOf(
            "Estações perto de você",
            "Ligar áudio do rádio",
            "Desligar áudio do rádio",
            "Direção da busca: " + (if (RadioClient.seekInverted) "invertida" else "normal") + " (tocar para trocar)",
            "Ligar o áudio ao abrir: " + (if (RadioClient.autoAudio) "sim" else "não") + " (tocar para trocar)",
            "Desligar o rádio e sair",
            "Informação técnica: " + RadioClient.info(),
            "Diagnóstico do RDS",
            "Exportar estações salvas",
            "Importar estações salvas"
        )
        dialog().setTitle("FS Rádio")
            .setItems(items) { _, i ->
                when (i) {
                    0 -> startActivity(Intent(this, NearbyActivity::class.java))
                    1 -> RadioClient.requestAudio()
                    2 -> RadioClient.releaseAudio()
                    3 -> RadioClient.seekInverted = !RadioClient.seekInverted
                    4 -> RadioClient.autoAudio = !RadioClient.autoAudio
                    5 -> { RadioClient.shutdown(); finish() }
                    6 -> Toast.makeText(this, RadioClient.info(), Toast.LENGTH_LONG).show()
                    7 -> dialog().setTitle("Diagnóstico do RDS").setMessage(Rds.diag()).setPositiveButton("Fechar", null).show()
                    8 -> exportPresets()
                    9 -> importPresets()
                }
            }.setNegativeButton("Fechar", null).show()
    }
}
