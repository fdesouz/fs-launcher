package com.fabio.fsradio

import android.os.SystemClock

/** Varredura de uma banda usando a busca automatica do radio de fabrica. Bloqueante: chamar fora da thread principal. */
object Scanner {
    class Found(val band: Int, val kHz: Int, val ps: String)

    @Volatile var cancel = false

    private fun pause(ms: Long) { try { Thread.sleep(ms) } catch (_: InterruptedException) { } }

    private fun waitFor(timeoutMs: Long, cond: (RadioClient.State) -> Boolean): Boolean {
        val end = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < end) {
            if (cancel) return false
            if (cond(RadioClient.state)) return true
            pause(150)
        }
        return false
    }

    private fun curPs(): String {
        val a = RadioClient.state.ps
        return if (a.isNotBlank()) a else (Rds.info?.ps ?: "")
    }

    /**
     * Comeca na menor frequencia e busca sempre para cima. Para quando a busca da a volta na banda
     * (frequencia nova menor ou igual a ultima achada) ou cai numa frequencia ja achada.
     */
    fun scan(target: Int, onProgress: (String) -> Unit): List<Found> {
        val name = RadioClient.BAND_NAMES.getOrElse(target) { "?" }
        onProgress(name + ": preparando…")
        RadioClient.setBand(target)
        if (!waitFor(12000) { it.connected && it.band == target })
            throw IllegalStateException("Não consegui trocar para " + name + ".")
        RadioClient.tune(RadioClient.minKhz(target))
        pause(1500)

        val found = LinkedHashMap<Int, String>()
        var stuck = 0
        var iter = 0
        while (!cancel && iter < 150) {
            iter++
            val before = RadioClient.state.freqKhz
            val beforePs = curPs()
            // Passa o inverso da opcao de inverter a direcao, para a varredura sempre subir em frequencia.
            RadioClient.seek(!RadioClient.seekInverted)
            // O aviso "buscando" do radio nao e confiavel: so conta a frequencia mudar e depois ficar parada.
            val moved = waitFor(9000) { it.freqKhz != before }
            if (cancel) break
            if (!moved) {
                stuck++
                if (stuck >= 2) break else continue
            }

            var lastF = RadioClient.state.freqKhz
            var stableSince = SystemClock.elapsedRealtime()
            val deadline = stableSince + 15000
            while (!cancel && SystemClock.elapsedRealtime() < deadline) {
                pause(200)
                val s = RadioClient.state
                val now = SystemClock.elapsedRealtime()
                if (s.freqKhz != lastF) { lastF = s.freqKhz; stableSince = now }
                else if (now - stableSince >= 1500) break
            }
            if (cancel) break

            // Espera ate 4 s pelo nome do RDS da estacao nova (o nome da estacao anterior nao vale).
            val rdsEnd = SystemClock.elapsedRealtime() + 4000
            while (!cancel && SystemClock.elapsedRealtime() < rdsEnd) {
                val p = curPs()
                if (p.isNotBlank() && p != beforePs) break
                pause(250)
            }
            if (cancel) break

            val s = RadioClient.state
            val f = s.freqKhz
            stuck = 0
            if (found.containsKey(f)) break
            // Deu a volta na banda: a busca sobe, entao uma frequencia menor ou igual a ultima achada e o comeco de novo.
            if (found.isNotEmpty() && f <= found.keys.last()) break
            var ps = curPs()
            if (ps == beforePs) ps = ""
            found[f] = ps
            val txt = if (target == RadioClient.BAND_AM) f.toString() + " kHz" else String.format(java.util.Locale("pt", "BR"), "%.1f MHz", f / 1000.0)
            onProgress(name + ": " + found.size + " estações achadas · última em " + txt)
        }
        return found.map { Found(target, it.key, it.value) }
    }
}
