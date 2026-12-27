package com.fabio.fsradio

import android.app.Activity
import android.app.AlertDialog
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.text.InputType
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
    private val cBg = Color.parseColor("#111418")
    private val cCard = Color.parseColor("#20252D")
    private val cSel = Color.parseColor("#35475C")
    private val cAccent = Color.parseColor("#A8C7FA")
    private val cText = Color.parseColor("#E3E7ED")
    private val cMuted = Color.parseColor("#A9B1BC")
    private val cDanger = Color.parseColor("#F28B82")

    private lateinit var tvStatus: TextView
    private lateinit var tvFreq: TextView
    private lateinit var tvUnit: TextView
    private lateinit var tvName: TextView
    private lateinit var tvStereo: TextView
    private lateinit var listBox: LinearLayout
    private val bandChips = ArrayList<TextView>()
    private var presets = mutableListOf<Presets.Item>()
    private var last: RadioClient.State = RadioClient.state
    private var listKey = ""

    private val listener: (RadioClient.State) -> Unit = { s -> last = s; render() }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun surface(color: Int, radiusDp: Int): Drawable {
        val shape = GradientDrawable().apply { setColor(color); cornerRadius = dp(radiusDp).toFloat() }
        return RippleDrawable(ColorStateList.valueOf(Color.argb(70, 168, 199, 250)), shape, null)
    }

    private fun pill(text: String, sp: Float, bg: Int, fg: Int, onClick: () -> Unit): TextView = TextView(this).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        setTextColor(fg)
        gravity = Gravity.CENTER
        typeface = Typeface.DEFAULT_BOLD
        background = surface(bg, 16)
        isClickable = true
        setOnClickListener { onClick() }
    }

    private fun fmtFreq(band: Int, kHz: Int): String =
        if (band == RadioClient.BAND_AM) "$kHz kHz" else String.format(Locale("pt", "BR"), "%.1f MHz", kHz / 1000.0)

    private fun bandName(band: Int) = RadioClient.BAND_NAMES.getOrElse(band) { "?" }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(cBg)
        }

        // ---- painel esquerdo
        val left = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(16), dp(16), dp(16))
        }
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        header.addView(TextView(this).apply {
            text = "FS Rádio"; setTextColor(cMuted); setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        })
        tvStatus = TextView(this).apply {
            setTextColor(cMuted); setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f); gravity = Gravity.END
            setPadding(0, 0, dp(16), 0)
        }
        header.addView(tvStatus, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(pill("Menu", 16f, cCard, cText) { showMenu() }, LinearLayout.LayoutParams(dp(110), dp(46)))
        left.addView(header, LinearLayout.LayoutParams(-1, -2))

        val bands = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (i in 0..3) {
            val chip = pill(RadioClient.BAND_NAMES[i], 20f, cCard, cText) { RadioClient.setBand(i) }
            bandChips.add(chip)
            bands.addView(chip, LinearLayout.LayoutParams(0, dp(56), 1f).apply { setMargins(dp(4), dp(12), dp(4), dp(4)) })
        }
        left.addView(bands, LinearLayout.LayoutParams(-1, -2))

        val center = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
        tvFreq = TextView(this).apply {
            setTextColor(cText); setTextSize(TypedValue.COMPLEX_UNIT_SP, 96f); typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER; isClickable = true
            setOnClickListener { showTuneDialog() }
        }
        tvUnit = TextView(this).apply { setTextColor(cMuted); setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f); gravity = Gravity.CENTER }
        tvName = TextView(this).apply {
            setTextColor(cAccent); setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f); gravity = Gravity.CENTER; maxLines = 1
        }
        tvStereo = TextView(this).apply {
            text = "ESTÉREO"; setTextColor(cMuted); setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f); gravity = Gravity.CENTER
        }
        center.addView(tvFreq, LinearLayout.LayoutParams(-1, -2))
        center.addView(tvUnit, LinearLayout.LayoutParams(-1, -2))
        center.addView(tvName, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        center.addView(tvStereo, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        left.addView(center, LinearLayout.LayoutParams(-1, 0, 1f))

        val controls = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun ctl(label: String, action: () -> Unit) = controls.addView(
            pill(label, 20f, cCard, cText, action),
            LinearLayout.LayoutParams(0, dp(84), 1f).apply { setMargins(dp(4), 0, dp(4), 0) }
        )
        ctl("« Buscar") { RadioClient.seek(false) }
        ctl("‹ − 0,1") { RadioClient.step(false) }
        ctl("+ 0,1 ›") { RadioClient.step(true) }
        ctl("Buscar »") { RadioClient.seek(true) }
        left.addView(controls, LinearLayout.LayoutParams(-1, -2))

        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        actions.addView(
            pill("Digitar frequência", 18f, cSel, cText) { showTuneDialog() },
            LinearLayout.LayoutParams(0, dp(64), 1f).apply { setMargins(dp(4), dp(10), dp(4), 0) }
        )
        actions.addView(
            pill("Salvar esta estação", 18f, cSel, cText) { showSaveDialog() },
            LinearLayout.LayoutParams(0, dp(64), 1f).apply { setMargins(dp(4), dp(10), dp(4), 0) }
        )
        left.addView(actions, LinearLayout.LayoutParams(-1, -2))
        root.addView(left, LinearLayout.LayoutParams(0, -1, 3f))

        // ---- painel direito: estacoes salvas
        val right = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(16), dp(24), dp(16))
        }
        right.addView(TextView(this).apply {
            text = "Estações salvas"; setTextColor(cMuted); setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setPadding(dp(4), dp(4), 0, dp(8))
        })
        listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        right.addView(ScrollView(this).apply { addView(listBox) }, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(right, LinearLayout.LayoutParams(0, -1, 2f))

        setContentView(root)
    }

    override fun onStart() {
        super.onStart()
        RadioClient.start(this)
        presets = Presets.load(this)
        listKey = ""
        RadioClient.addListener(listener)
    }

    override fun onStop() {
        RadioClient.removeListener(listener)
        super.onStop()
    }

    // ------------------------------------------------------------------ tela

    private fun currentPreset(): Presets.Item? = presets.firstOrNull { it.band == last.band && it.kHz == last.freqKhz }

    private fun render() {
        val s = last
        tvStatus.text = when {
            !s.connected -> "Sem conexão com o rádio…"
            s.seeking -> "Buscando estação…"
            else -> "Conectado"
        }
        tvStatus.setTextColor(if (s.connected) cMuted else cDanger)

        if (s.connected || s.freqKhz > 0) {
            val full = fmtFreq(s.band, s.freqKhz)
            val cut = full.lastIndexOf(' ')
            tvFreq.text = full.substring(0, cut)
            tvUnit.text = full.substring(cut + 1) + "  ·  " + bandName(s.band)
        } else {
            tvFreq.text = "—"
            tvUnit.text = ""
        }
        tvName.text = currentPreset()?.name?.takeIf { it.isNotBlank() } ?: s.ps
        tvStereo.visibility = if (s.stereo) View.VISIBLE else View.INVISIBLE

        for ((i, chip) in bandChips.withIndex()) {
            val sel = s.connected && i == s.band
            chip.background = surface(if (sel) cSel else cCard, 16)
            chip.setTextColor(if (sel) cAccent else cText)
        }
        val key = s.band.toString() + ":" + s.freqKhz + ":" + presets.size
        if (key != listKey) { listKey = key; rebuildList() }
    }

    private fun rebuildList() {
        listBox.removeAllViews()
        if (presets.isEmpty()) {
            listBox.addView(TextView(this).apply {
                text = "Nenhuma estação salva. Sintonize e toque em “Salvar esta estação”."
                setTextColor(cMuted); setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f); setPadding(dp(4), dp(8), dp(4), 0)
            })
            return
        }
        for (p in presets) {
            val sel = last.connected && p.band == last.band && p.kHz == last.freqKhz
            val freq = fmtFreq(p.band, p.kHz) + "  ·  " + bandName(p.band)
            val row = TextView(this).apply {
                text = if (p.name.isBlank()) freq else p.name + "\n" + freq
                setTextColor(if (sel) cAccent else cText)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
                setPadding(dp(16), dp(12), dp(16), dp(12))
                background = surface(if (sel) cSel else cCard, 14)
                isClickable = true
                setOnClickListener { RadioClient.tuneStation(p.band, p.kHz) }
                setOnLongClickListener { showPresetMenu(p); true }
            }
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
        val box = input("nome (opcional)", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS, existing?.name ?: last.ps)
        dialog().setTitle("Salvar " + fmtFreq(band, kHz) + " (" + bandName(band) + ")")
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
        dialog().setTitle(if (p.name.isBlank()) fmtFreq(p.band, p.kHz) else p.name)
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

    private fun showMenu() {
        val items = arrayOf(
            "Ligar áudio do rádio",
            "Desligar áudio do rádio",
            "Direção da busca: " + (if (RadioClient.seekInverted) "invertida" else "normal") + " (tocar para trocar)",
            "Ligar o áudio ao abrir: " + (if (RadioClient.autoAudio) "sim" else "não") + " (tocar para trocar)",
            "Desligar o rádio e sair",
            "Informação técnica: " + RadioClient.info()
        )
        dialog().setTitle("FS Rádio")
            .setItems(items) { _, i ->
                when (i) {
                    0 -> RadioClient.requestAudio()
                    1 -> RadioClient.releaseAudio()
                    2 -> RadioClient.seekInverted = !RadioClient.seekInverted
                    3 -> RadioClient.autoAudio = !RadioClient.autoAudio
                    4 -> { RadioClient.shutdown(); finish() }
                    5 -> Toast.makeText(this, RadioClient.info(), Toast.LENGTH_LONG).show()
                }
            }.setNegativeButton("Fechar", null).show()
    }
}
