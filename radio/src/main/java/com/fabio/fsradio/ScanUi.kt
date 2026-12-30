package com.fabio.fsradio

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.widget.Toast

/** Interface da varredura, reutilizavel por qualquer tela. */
object ScanUi {
    @Volatile private var running = false
    private val noop: (RadioClient.State) -> Unit = { }

    private fun dialog(a: Activity): AlertDialog.Builder = Theme.builder(a)

    fun start(a: Activity, onFinished: () -> Unit) {
        if (running) return
        val s = RadioClient.state
        if (!s.connected) { Toast.makeText(a, "Sem conexão com o rádio.", Toast.LENGTH_SHORT).show(); return }
        val fmBand = if (s.band in 0..2) s.band else 0
        // Sem setMessage: com mensagem, o Android esconde a lista de opcoes.
        dialog(a).setTitle("Varrer e somar à lista de salvas")
            .setItems(arrayOf("Só FM", "Só AM", "FM e AM")) { _, i ->
                when (i) {
                    0 -> run(a, listOf(fmBand), onFinished)
                    1 -> run(a, listOf(RadioClient.BAND_AM), onFinished)
                    else -> run(a, listOf(fmBand, RadioClient.BAND_AM), onFinished)
                }
            }.setNegativeButton("Fechar", null).show()
    }

    private fun lastLocation(a: Activity): Location? {
        if (a.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return null
        return try {
            val m = a.getSystemService(Activity.LOCATION_SERVICE) as LocationManager
            var best: Location? = null
            for (p in m.getProviders(true)) {
                val l = m.getLastKnownLocation(p) ?: continue
                if (best == null || l.time > best.time) best = l
            }
            best
        } catch (_: Exception) { null }
    }

    private fun nameFor(a: Activity, loc: Location?, f: Scanner.Found): String {
        if (f.ps.isNotBlank()) return f.ps
        val l = loc ?: return ""
        val isAm = f.band == RadioClient.BAND_AM
        var best: Stations.Station? = null
        var bestD = 200.0
        for (s in Stations.all(a)) {
            if (s.am != isAm || Math.abs(s.kHz - f.kHz) > 50) continue
            val d = Stations.distanceKm(l.latitude, l.longitude, s.lat, s.lon)
            if (d < bestD) { bestD = d; best = s }
        }
        return best?.entity ?: ""
    }

    private fun addToPresets(a: Activity, loc: Location?, found: List<Scanner.Found>): Int {
        if (found.isEmpty()) return 0
        val items = Presets.load(a)
        var n = 0
        for (f in found) {
            val name = nameFor(a, loc, f)
            // FM1, FM2 e FM3 contam como uma banda so (FM); AM e a outra.
            val fAm = f.band == RadioClient.BAND_AM
            val ex = items.firstOrNull { (it.band == RadioClient.BAND_AM) == fAm && it.kHz == f.kHz }
            if (ex != null) { if (ex.name.isBlank() && name.isNotBlank()) ex.name = name; continue }
            items.add(Presets.Item(f.band, f.kHz, name))
            n++
        }
        items.sortWith(compareBy({ it.band }, { it.kHz }))
        Presets.save(a, items)
        return n
    }

    private fun run(a: Activity, bands: List<Int>, onFinished: () -> Unit) {
        if (running) return
        running = true
        Scanner.cancel = false
        RadioClient.start(a)
        RadioClient.addListener(noop)
        val startedRds = !Rds.isRunning
        if (startedRds) Rds.start { }
        val d = dialog(a).setTitle("Varrendo…").setMessage("Iniciando…").setCancelable(false)
            .setNegativeButton("Cancelar") { _, _ -> Scanner.cancel = true }.create()
        d.show()
        val loc = StationNames.location(a) ?: lastLocation(a)
        Thread {
            val all = ArrayList<Scanner.Found>()
            var error: String? = null
            try {
                for (b in bands) {
                    if (Scanner.cancel) break
                    all.addAll(Scanner.scan(b) { msg -> a.runOnUiThread { d.setMessage(msg) } })
                }
            } catch (e: Exception) {
                error = e.message ?: e.javaClass.simpleName
            }
            val added = addToPresets(a, loc, all)
            val cancelled = Scanner.cancel
            a.runOnUiThread {
                RadioClient.removeListener(noop)
                if (startedRds) Rds.stop()
                try { d.dismiss() } catch (_: Exception) { }
                running = false
                val msg = (if (error != null) "Erro na varredura: " + error + ". " else if (cancelled) "Varredura cancelada. " else "Varredura concluída. ") +
                    all.size + " estações achadas, " + added + " novas na lista."
                Toast.makeText(a, msg, Toast.LENGTH_LONG).show()
                onFinished()
            }
        }.start()
    }
}
