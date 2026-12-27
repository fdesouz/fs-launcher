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
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

class NearbyActivity : Activity() {
    private val cBg1 = Color.parseColor("#0D1015")
    private val cBg2 = Color.parseColor("#171E28")
    private val cCard = Color.parseColor("#1B222C")
    private val cStroke = Color.parseColor("#2A3442")
    private val cAccent = Color.parseColor("#A8C7FA")
    private val cOnAccent = Color.parseColor("#0B1220")
    private val cText = Color.parseColor("#E8ECF2")
    private val cMuted = Color.parseColor("#9BA6B4")
    private val cAmber = Color.parseColor("#FDD663")

    private lateinit var tvInfo: TextView
    private lateinit var listBox: LinearLayout
    private lateinit var tabFm: TextView
    private lateinit var tabAm: TextView
    private var am = false
    private var loc: Location? = null
    private var lastDrawn: Location? = null
    private var lm: LocationManager? = null
    private var importing = false
    private var scanning = false
    private var scanDialog: AlertDialog? = null
    private val noop: (RadioClient.State) -> Unit = { }
    private val locListener = object : LocationListener {
        override fun onLocationChanged(l: Location) {
            val first = loc == null
            loc = l
            if (first || (lastDrawn?.distanceTo(l) ?: 99999f) > 2000f) rebuild()
        }
        @Deprecated("old API") override fun onStatusChanged(p: String?, s: Int, e: Bundle?) {}
        override fun onProviderEnabled(p: String) {}
        override fun onProviderDisabled(p: String) {}
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun shape(fill: Int, r: Int, stroke: Int = 0) = GradientDrawable().apply {
        setColor(fill); cornerRadius = dp(r).toFloat()
        if (stroke != 0) setStroke(dp(1), stroke)
    }

    private fun surface(fill: Int, r: Int, stroke: Int = 0): Drawable {
        val mask = GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = dp(r).toFloat() }
        return RippleDrawable(ColorStateList.valueOf(Color.argb(60, 168, 199, 250)), shape(fill, r, stroke), mask)
    }

    private fun label(t: String, sp: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = t
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        setTextColor(color)
        typeface = Typeface.create("sans-serif-medium", if (bold) Typeface.BOLD else Typeface.NORMAL)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        am = RadioClient.state.band == RadioClient.BAND_AM
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(12), dp(24), dp(14))
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(cBg1, cBg2))
        }
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val back = label("‹ Voltar", 18f, cAccent, true).apply {
            setPadding(dp(14), dp(8), dp(18), dp(8))
            background = surface(cCard, 14, cStroke)
            isClickable = true
            setOnClickListener { finish() }
        }
        header.addView(back)
        header.addView(label("Estações perto de você", 20f, cText, true), LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(16) })
        val scan = label("Varrer", 16f, cOnAccent, true).apply {
            gravity = Gravity.CENTER
            background = surface(cAccent, 14)
            isClickable = true
            setOnClickListener { askScan() }
        }
        header.addView(scan, LinearLayout.LayoutParams(dp(100), dp(44)).apply { setMargins(0, 0, dp(10), 0) })
        val imp = label("Importar", 16f, cAccent, true).apply {
            gravity = Gravity.CENTER
            background = surface(cCard, 14, cStroke)
            isClickable = true
            setOnClickListener { pickFile() }
        }
        header.addView(imp, LinearLayout.LayoutParams(dp(110), dp(44)).apply { setMargins(0, 0, dp(10), 0) })
        tabFm = tab("FM", false)
        tabAm = tab("AM", true)
        header.addView(tabFm, LinearLayout.LayoutParams(dp(90), dp(44)).apply { setMargins(dp(4), 0, dp(4), 0) })
        header.addView(tabAm, LinearLayout.LayoutParams(dp(90), dp(44)))
        root.addView(header, LinearLayout.LayoutParams(-1, -2))

        tvInfo = label("Procurando sua localização…", 15f, cMuted)
        root.addView(tvInfo, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(ScrollView(this).apply { addView(listBox) }, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(6) })
        setContentView(root)
        paintTabs()
    }

    private fun tab(text: String, isAm: Boolean) = TextView(this).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        isClickable = true
        setOnClickListener { am = isAm; paintTabs(); rebuild() }
    }

    private fun paintTabs() {
        tabFm.background = surface(if (!am) cAccent else cCard, 14, if (!am) 0 else cStroke)
        tabFm.setTextColor(if (!am) cOnAccent else cText)
        tabAm.background = surface(if (am) cAccent else cCard, 14, if (am) 0 else cStroke)
        tabAm.setTextColor(if (am) cOnAccent else cText)
    }

    // ------------------------------------------------------------ varredura

    private fun dialog() = AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)

    private fun askScan() {
        if (scanning) return
        val s = RadioClient.state
        if (!s.connected) { Toast.makeText(this, "Sem conexão com o rádio.", Toast.LENGTH_SHORT).show(); return }
        val fmBand = if (s.band in 0..2) s.band else 0
        dialog().setTitle("Varrer estações")
            .setMessage("O rádio vai percorrer a banda e as estações achadas serão somadas à sua lista de salvas. O áudio muda durante a varredura.")
            .setItems(arrayOf("Só FM", "Só AM", "FM e AM")) { _, i ->
                when (i) {
                    0 -> runScan(listOf(fmBand))
                    1 -> runScan(listOf(RadioClient.BAND_AM))
                    else -> runScan(listOf(fmBand, RadioClient.BAND_AM))
                }
            }.setNegativeButton("Fechar", null).show()
    }

    private fun runScan(bands: List<Int>) {
        if (scanning) return
        scanning = true
        Scanner.cancel = false
        RadioClient.start(this)
        RadioClient.addListener(noop)
        val d = dialog().setTitle("Varrendo…").setMessage("Iniciando…").setCancelable(false)
            .setNegativeButton("Cancelar") { _, _ -> Scanner.cancel = true }.create()
        scanDialog = d
        d.show()
        Thread {
            val all = ArrayList<Scanner.Found>()
            var error: String? = null
            try {
                for (b in bands) {
                    if (Scanner.cancel) break
                    all.addAll(Scanner.scan(b) { msg -> runOnUiThread { scanDialog?.setMessage(msg) } })
                }
            } catch (e: Exception) {
                error = e.message ?: e.javaClass.simpleName
            }
            val added = addToPresets(all)
            val cancelled = Scanner.cancel
            runOnUiThread {
                RadioClient.removeListener(noop)
                scanDialog?.dismiss()
                scanDialog = null
                scanning = false
                val msg = (if (error != null) "Erro na varredura: " + error + ". " else if (cancelled) "Varredura cancelada. " else "Varredura concluída. ") +
                    all.size + " estações achadas, " + added + " novas na lista."
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                tvInfo.text = msg
            }
        }.start()
    }

    private fun nameFor(f: Scanner.Found): String {
        if (f.ps.isNotBlank()) return f.ps
        val l = loc ?: return ""
        val isAm = f.band == RadioClient.BAND_AM
        var best: Stations.Station? = null
        var bestD = 200.0
        for (s in Stations.all(this)) {
            if (s.am != isAm || Math.abs(s.kHz - f.kHz) > 50) continue
            val d = Stations.distanceKm(l.latitude, l.longitude, s.lat, s.lon)
            if (d < bestD) { bestD = d; best = s }
        }
        return best?.entity ?: ""
    }

    private fun addToPresets(found: List<Scanner.Found>): Int {
        if (found.isEmpty()) return 0
        val items = Presets.load(this)
        var n = 0
        for (f in found) {
            if (items.any { it.band == f.band && it.kHz == f.kHz }) continue
            items.add(Presets.Item(f.band, f.kHz, nameFor(f)))
            n++
        }
        items.sortWith(compareBy({ it.band }, { it.kHz }))
        Presets.save(this, items)
        return n
    }

    // ------------------------------------------------------------ importar

    private fun pickFile() {
        if (importing) return
        try {
            val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
            }
            startActivityForResult(i, 21)
        } catch (e: Exception) {
            Toast.makeText(this, "Esta central não tem seletor de arquivos.", Toast.LENGTH_LONG).show()
        }
    }

    @Deprecated("usa a API classica")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 21 || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        importing = true
        tvInfo.text = "Importando… pode levar alguns segundos."
        Thread {
            val msg = try {
                val n = Stations.importFrom(applicationContext, uri)
                "Importadas " + n + " estações de FM e AM."
            } catch (e: Exception) {
                "Erro ao importar: " + (e.message ?: e.javaClass.simpleName)
            }
            runOnUiThread {
                importing = false
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                rebuild()
                tvInfo.text = msg + "  " + tvInfo.text
            }
        }.start()
    }

    // ------------------------------------------------------------ localizacao

    override fun onStart() {
        super.onStart()
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION), 11)
        } else startLocation()
    }

    override fun onStop() {
        try { lm?.removeUpdates(locListener) } catch (_: Exception) { }
        super.onStop()
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(code, perms, res)
        if (res.isNotEmpty() && res[0] == PackageManager.PERMISSION_GRANTED) startLocation()
        else tvInfo.text = "Sem permissão de localização. Ative em Configurações > Apps > FS Rádio."
    }

    private fun startLocation() {
        val m = getSystemService(LOCATION_SERVICE) as LocationManager
        lm = m
        try {
            var best: Location? = null
            for (p in m.getProviders(true)) {
                val l = m.getLastKnownLocation(p) ?: continue
                if (best == null || l.time > best.time) best = l
            }
            if (best != null) { loc = best; rebuild() }
            for (p in m.getProviders(true)) {
                if (p == LocationManager.PASSIVE_PROVIDER) continue
                m.requestLocationUpdates(p, 5000L, 500f, locListener)
            }
            if (loc == null && m.getProviders(true).isEmpty()) tvInfo.text = "GPS desligado. Ative a localização do aparelho."
        } catch (e: SecurityException) {
            tvInfo.text = "Sem permissão de localização."
        }
    }

    // ------------------------------------------------------------ lista

    private fun rebuild() {
        val l = loc ?: return
        lastDrawn = l
        val total = Stations.all(this).size
        val list = Stations.nearby(this, l.latitude, l.longitude, am, if (am) 300.0 else 150.0, 80)
        val src = if (Stations.source.isEmpty()) "sem base" else "base " + Stations.source
        tvInfo.text = String.format(Locale("pt", "BR"), "Sua posição: %.3f, %.3f  ·  %d estações num raio de %d km  ·  %s (%d). Dados da Anatel, podem não estar no ar.",
            l.latitude, l.longitude, list.size, if (am) 300 else 150, src, total)
        listBox.removeAllViews()
        if (total == 0) {
            listBox.addView(label("Sem base de estações. Toque em Importar e escolha o ZIP ou o TV_FM_OM.csv da Anatel.", 16f, cMuted).apply { setPadding(dp(4), dp(8), dp(4), 0) })
            return
        }
        if (list.isEmpty()) {
            listBox.addView(label("Nenhuma estação encontrada perto daqui.", 16f, cMuted).apply { setPadding(dp(4), dp(8), dp(4), 0) })
            return
        }
        for (s in list) listBox.addView(row(s), LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(4), 0, dp(4)) })
    }

    private fun bandFor(s: Stations.Station): Int {
        if (s.am) return RadioClient.BAND_AM
        val b = RadioClient.state.band
        return if (b in 0..2) b else 0
    }

    private fun freqText(s: Stations.Station) =
        if (s.am) s.kHz.toString() + " kHz" else String.format(Locale("pt", "BR"), "%.1f MHz", s.kHz / 1000.0)

    private fun row(s: Stations.Station): LinearLayout {
        val r = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(10))
            background = surface(cCard, 16, cStroke)
            isClickable = true
            setOnClickListener {
                RadioClient.tuneStation(bandFor(s), s.kHz)
                finish()
            }
            setOnLongClickListener {
                val items = Presets.load(this@NearbyActivity)
                val band = bandFor(s)
                if (items.none { it.band == band && it.kHz == s.kHz }) {
                    items.add(Presets.Item(band, s.kHz, ""))
                    items.sortWith(compareBy({ it.band }, { it.kHz }))
                    Presets.save(this@NearbyActivity, items)
                    Toast.makeText(this@NearbyActivity, freqText(s) + " salva.", Toast.LENGTH_SHORT).show()
                } else Toast.makeText(this@NearbyActivity, "Já está salva.", Toast.LENGTH_SHORT).show()
                true
            }
        }
        r.addView(label(freqText(s), 26f, cText, true), LinearLayout.LayoutParams(dp(170), -2))
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(label(s.city + " - " + s.uf, 18f, cAccent, true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
        col.addView(label(s.entity, 14f, cMuted).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
        r.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        val right = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.END }
        val d = if (s.distKm < 10) String.format(Locale("pt", "BR"), "%.1f km", s.distKm) else String.format(Locale("pt", "BR"), "%.0f km", s.distKm)
        right.addView(label(d, 18f, cAmber, true))
        val pw = Stations.powerLabel(s.erpKw)
        if (pw.isNotEmpty()) right.addView(label(pw, 13f, cMuted))
        r.addView(right)
        return r
    }
}
