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
        while (!cancel && iter < 400) {
            iter++
            val before = RadioClient.state.freqKhz
            RadioClient.seek(true)
            waitFor(2500) { it.seeking || it.freqKhz != before }

            var lastF = RadioClient.state.freqKhz
            var stableSince = SystemClock.elapsedRealtime()
            val deadline = stableSince + 15000
            while (!cancel && SystemClock.elapsedRealtime() < deadline) {
                pause(200)
                val s = RadioClient.state
                val now = SystemClock.elapsedRealtime()
                if (s.seeking || s.freqKhz != lastF) { lastF = s.freqKhz; stableSince = now }
                else if (now - stableSince >= 1300) break
            }
            if (cancel) break

            val s = RadioClient.state
            val f = s.freqKhz
            if (f == before) {
                stuck++
                if (stuck >= 2) break else continue
            }
            stuck = 0
            if (found.containsKey(f)) break
            found[f] = s.ps
            val txt = if (target == RadioClient.BAND_AM) f.toString() + " kHz" else String.format(java.util.Locale("pt", "BR"), "%.1f MHz", f / 1000.0)
            onProgress(name + ": " + found.size + " estações achadas · agora em " + txt)
        }
        return found.map { Found(target, it.key, it.value) }
    }
}
