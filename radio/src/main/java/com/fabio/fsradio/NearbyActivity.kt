package com.fabio.fsradio

import android.Manifest
import android.app.Activity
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
    private lateinit var p: Theme.Pal
    private var night = false

    private lateinit var tvInfo: TextView
    private lateinit var listBox: LinearLayout
    private lateinit var tabFm: TextView
    private lateinit var tabAm: TextView
    private var am = false
    private var loc: Location? = null
    private var lastDrawn: Location? = null
    private var lm: LocationManager? = null
    private var importing = false
    private val locListener = object : LocationListener {
        override fun onLocationChanged(l: Location) {
            val first = loc == null
            loc = l
            if (first || (lastDrawn?.distanceTo(l) ?: 99999f) > 2000f) rebuild()
        }
        @Deprecated("old API") override fun onStatusChanged(pr: String?, s: Int, e: Bundle?) {}
        override fun onProviderEnabled(pr: String) {}
        override fun onProviderDisabled(pr: String) {}
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun shape(fill: Int, r: Int, stroke: Int = 0) = GradientDrawable().apply {
        setColor(fill); cornerRadius = dp(r).toFloat()
        if (stroke != 0) setStroke(dp(1), stroke)
    }

    private fun surface(fill: Int, r: Int, stroke: Int = 0): Drawable {
        val mask = GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = dp(r).toFloat() }
        return RippleDrawable(ColorStateList.valueOf(p.ripple), shape(fill, r, stroke), mask)
    }

    private fun label(t: String, sp: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = t
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        setTextColor(color)
        typeface = Typeface.create("sans-serif-medium", if (bold) Typeface.BOLD else Typeface.NORMAL)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        p = Theme.init(this)
        night = p.night
        am = RadioClient.state.band == RadioClient.BAND_AM
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(12), dp(24), dp(14))
            setBackgroundColor(p.bg)
        }
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val back = label("‹ Voltar", 19f, p.accent, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(18), 0, dp(20), 0)
            background = surface(p.card, 22, p.border)
            isClickable = true
            setOnClickListener { finish() }
        }
        header.addView(back, LinearLayout.LayoutParams(-2, dp(52)))
        header.addView(label("Estações perto de você", 21f, p.text, true), LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(16) })
        val scan = label("Varrer", 17f, p.onAccent, true).apply {
            gravity = Gravity.CENTER
            background = surface(p.accent, 22)
            isClickable = true
            setOnClickListener { ScanUi.start(this@NearbyActivity) { rebuild() } }
        }
        header.addView(scan, LinearLayout.LayoutParams(dp(104), dp(52)).apply { setMargins(0, 0, dp(10), 0) })
        val imp = label("Importar", 17f, p.accent, true).apply {
            gravity = Gravity.CENTER
            background = surface(p.card, 22, p.border)
            isClickable = true
            setOnClickListener { pickFile() }
        }
        header.addView(imp, LinearLayout.LayoutParams(dp(116), dp(52)).apply { setMargins(0, 0, dp(10), 0) })
        tabFm = tab("FM", false)
        tabAm = tab("AM", true)
        header.addView(tabFm, LinearLayout.LayoutParams(dp(92), dp(52)).apply { setMargins(dp(4), 0, dp(4), 0) })
        header.addView(tabAm, LinearLayout.LayoutParams(dp(92), dp(52)))
        root.addView(header, LinearLayout.LayoutParams(-1, -2))

        tvInfo = label("Procurando sua localização…", 15f, p.muted)
        root.addView(tvInfo, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(ScrollView(this).apply { addView(listBox) }, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(6) })
        setContentView(root)
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(p.bg))
        paintTabs()
    }

    private fun tab(text: String, isAm: Boolean) = TextView(this).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        isClickable = true
        setOnClickListener { am = isAm; paintTabs(); rebuild() }
    }

    private fun paintTabs() {
        tabFm.background = surface(if (!am) p.accent else p.card, 22, if (!am) 0 else p.border)
        tabFm.setTextColor(if (!am) p.onAccent else p.text)
        tabAm.background = surface(if (am) p.accent else p.card, 22, if (am) 0 else p.border)
        tabAm.setTextColor(if (am) p.onAccent else p.text)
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
        if (Theme.computeNight(this) != night && !Theme.hasOpen(this)) { recreate(); return }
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
            for (pr in m.getProviders(true)) {
                val l = m.getLastKnownLocation(pr) ?: continue
                if (best == null || l.time > best.time) best = l
            }
            if (best != null) { loc = best; rebuild() }
            for (pr in m.getProviders(true)) {
                if (pr == LocationManager.PASSIVE_PROVIDER) continue
                m.requestLocationUpdates(pr, 5000L, 500f, locListener)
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
            listBox.addView(label("Sem base de estações. Toque em Importar e escolha o ZIP ou o TV_FM_OM.csv da Anatel.", 16f, p.muted).apply { setPadding(dp(4), dp(8), dp(4), 0) })
            return
        }
        if (list.isEmpty()) {
            listBox.addView(label("Nenhuma estação encontrada perto daqui.", 16f, p.muted).apply { setPadding(dp(4), dp(8), dp(4), 0) })
            return
        }
        for (s in list) listBox.addView(row(s), LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(5), 0, dp(5)) })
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
            minimumHeight = dp(68)
            setPadding(dp(18), dp(10), dp(18), dp(10))
            background = surface(p.card, 20, p.border)
            isClickable = true
            setOnClickListener {
                RadioClient.tuneStation(bandFor(s), s.kHz)
                finish()
            }
            setOnLongClickListener {
                val items = Presets.load(this@NearbyActivity)
                val band = bandFor(s)
                if (items.none { it.band == band && it.kHz == s.kHz }) {
                    items.add(Presets.Item(band, s.kHz, s.entity))
                    items.sortWith(compareBy({ it.band }, { it.kHz }))
                    Presets.save(this@NearbyActivity, items)
                    Toast.makeText(this@NearbyActivity, freqText(s) + " salva.", Toast.LENGTH_SHORT).show()
                } else Toast.makeText(this@NearbyActivity, "Já está salva.", Toast.LENGTH_SHORT).show()
                true
            }
        }
        r.addView(label(freqText(s), 27f, p.text, true), LinearLayout.LayoutParams(dp(180), -2))
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(label(s.city + " - " + s.uf, 19f, p.accent, true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
        col.addView(label(s.entity, 14f, p.muted).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
        r.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        val right = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.END }
        val d = if (s.distKm < 10) String.format(Locale("pt", "BR"), "%.1f km", s.distKm) else String.format(Locale("pt", "BR"), "%.0f km", s.distKm)
        right.addView(label(d, 19f, p.amber, true))
        val pw = Stations.powerLabel(s.erpKw)
        if (pw.isNotEmpty()) right.addView(label(pw, 13f, p.muted))
        r.addView(right)
        return r
    }
}
