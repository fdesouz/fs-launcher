package com.fabio.carlauncher

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.location.LocationManager
import android.net.Uri
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

/** Menu do escurecimento global (todos os apps). Aberto por Escurecimento extra > Escurecer todos os apps. */
class LauncherGlobalDimUi(
    private val host: Activity,
    private val night: () -> Boolean,
    private val onChange: () -> Unit
) {
    private val p = LauncherDimPrefs(host)
    private fun dialog() = LauncherDialogs.builder(host, night())
    private fun dp(n: Int) = (n * host.resources.displayMetrics.density + 0.5f).toInt()
    private fun toast(t: String) = Toast.makeText(host, t, Toast.LENGTH_LONG).show()
    private fun yesNo(v: Boolean) = if (v) "sim" else "nao"

    fun show() {
        val modes = arrayOf("Manual (botao)", "Por hora do dia", "Pelo nascer e por do sol")
        val options = arrayOf(
            "Escurecer todos os apps: " + (if (p.enabled) "ligado" else "desligado"),
            "Modo: " + modes[p.mode.coerceIn(0, 2)],
            "Intensidade de dia: " + p.dayPct + "%",
            "Intensidade de noite: " + p.nightPct + "%",
            "Tom: " + (if (p.tone == 0) "preto" else "ambar " + p.warm + "%"),
            "Botao flutuante: " + (if (p.fab) "visivel" else "oculto"),
            "Botao encaixa na borda: " + yesNo(p.dock),
            "Transicao suave: " + yesNo(p.smooth),
            "Intensidade por hora (modo por hora)",
            "Local do sol: " + String.format(Locale.US, "%.2f, %.2f", p.lat, p.lon),
            "Fechar botao por: " + p.closeMinutes + " min",
            "Tocar na tela desliga o filtro por 5 s: " + yesNo(p.touchPause)
        )
        dialog().setTitle("Escurecimento em todos os apps").setItems(options) { _, i ->
            when (i) {
                0 -> setEnabled(!p.enabled)
                1 -> dialog().setTitle("Modo").setSingleChoiceItems(modes, p.mode.coerceIn(0, 2)) { d, k -> p.mode = k; d.dismiss(); changed() }
                    .setNegativeButton("Fechar") { _, _ -> show() }.show()
                2 -> slider("Intensidade de dia", p.dayPct, 0, 90, 5) { p.dayPct = it }
                3 -> slider("Intensidade de noite", p.nightPct, 0, 90, 5) { p.nightPct = it }
                4 -> toneDialog()
                5 -> { p.fab = !p.fab; if (p.fab) p.hiddenUntil = 0L; changed() }
                6 -> { p.dock = !p.dock; changed() }
                7 -> { p.smooth = !p.smooth; changed() }
                8 -> hoursDialog()
                9 -> locationDialog()
                10 -> slider("Minutos fechado", p.closeMinutes, 1, 120, 1, " min") { p.closeMinutes = it }
                11 -> {
                    p.touchPause = !p.touchPause
                    if (p.touchPause) toast("Ligado. Toque uma vez para liberar a tela e toque de novo no botao. O filtro volta 5 s depois do ultimo toque.")
                    changed()
                }
            }
        }.setNegativeButton("Fechar", null).show()
    }

    private fun changed() {
        onChange()
        LauncherGlobalDim.ensure(host)
        show()
    }

    private fun setEnabled(on: Boolean) {
        p.enabled = on
        if (on) {
            p.hiddenUntil = 0L
            if (!Settings.canDrawOverlays(host)) {
                toast("Permita \"Sobrepor a outros apps\" para o FS-Launcher.")
                try {
                    host.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + host.packageName)))
                } catch (_: Exception) {
                    toast("Esta central nao tem a tela dessa permissao. Ela precisa ser concedida por comando (adb): appops set " + host.packageName + " SYSTEM_ALERT_WINDOW allow")
                }
                onChange()
                return
            }
        } else LauncherGlobalDim.stop(host)
        changed()
    }

    private fun toneDialog() {
        dialog().setTitle("Tom da camada").setItems(arrayOf("Preto", "Ambar (mais quente)", "Intensidade do ambar...")) { _, i ->
            when (i) {
                0 -> { p.tone = 0; changed() }
                1 -> { p.tone = 1; changed() }
                2 -> { p.tone = 1; slider("Intensidade do ambar", p.warm, 0, 100, 5) { p.warm = it } }
            }
        }.setNegativeButton("Fechar") { _, _ -> show() }.show()
    }

    private fun hoursDialog() {
        val a = p.hours()
        val labels = Array(24) { String.format(Locale.US, "%02dh: %d%%", it, a[it]) }
        dialog().setTitle("Intensidade por hora").setItems(labels) { _, hour ->
            slider(String.format(Locale.US, "Intensidade as %02dh", hour), a[hour], 0, 90, 5) { p.setHour(hour, it) }
        }.setNegativeButton("Fechar") { _, _ -> show() }.show()
    }

    private fun locationDialog() {
        dialog().setTitle("Local para nascer e por do sol").setItems(arrayOf("Usar a localizacao do GPS agora", "Digitar latitude e longitude")) { _, i ->
            when (i) {
                0 -> {
                    val loc = try {
                        val lm = host.getSystemService(Context.LOCATION_SERVICE) as LocationManager
                        lm.getLastKnownLocation(LocationManager.GPS_PROVIDER) ?: lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
                    } catch (_: SecurityException) { null } catch (_: Exception) { null }
                    if (loc == null) toast("Sem localizacao recente. Tente de novo com o GPS ativo.")
                    else { p.lat = loc.latitude; p.lon = loc.longitude; toast("Local salvo.") }
                    changed()
                }
                1 -> {
                    val edit = LauncherDialogs.input(host, night()).apply {
                        inputType = InputType.TYPE_CLASS_TEXT
                        setText(String.format(Locale.US, "%.4f, %.4f", p.lat, p.lon)); selectAll()
                    }
                    dialog().setTitle("Latitude, longitude").setView(edit)
                        .setPositiveButton("Salvar") { _, _ ->
                            val parts = edit.text.toString().split(',', ';').map { it.trim().replace(',', '.').toDoubleOrNull() }
                            val la = parts.getOrNull(0); val lo = parts.getOrNull(1)
                            if (parts.size == 2 && la != null && lo != null && la in -90.0..90.0 && lo in -180.0..180.0) {
                                p.lat = la; p.lon = lo; toast("Local salvo.")
                            } else toast("Use o formato: -23.27, -51.05")
                            changed()
                        }.setNegativeButton("Cancelar") { _, _ -> show() }.show()
                }
            }
        }.setNegativeButton("Fechar") { _, _ -> show() }.show()
    }

    /** Controle deslizante que aplica ao vivo; Concluir volta ao menu. */
    private fun slider(title: String, value: Int, min: Int, max: Int, step: Int, unit: String = "%", live: (Int) -> Unit) {
        val themed = dialog().context
        val box = LinearLayout(themed).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(16), dp(24), dp(12)) }
        val label = TextView(themed).apply { textSize = 18f; gravity = Gravity.CENTER; text = value.toString() + unit }
        box.addView(label, LinearLayout.LayoutParams(-1, -2))
        val bar = SeekBar(themed).apply { this.max = (max - min) / step; progress = ((value - min) / step).coerceIn(0, this.max) }
        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, v: Int, fromUser: Boolean) {
                val real = min + v * step
                label.text = real.toString() + unit
                if (fromUser) { live(real); onChange() }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
        box.addView(bar, LinearLayout.LayoutParams(-1, dp(48)))
        dialog().setTitle(title).setView(box)
            .setPositiveButton("Concluir") { _, _ -> changed() }
            .setOnCancelListener { changed() }.show()
    }
}
