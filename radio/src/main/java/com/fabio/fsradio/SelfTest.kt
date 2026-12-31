package com.fabio.fsradio

import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Teste completo: roda em sequencia tudo o que da para validar sozinho na central e grava um relatorio em texto.
 * Muda a frequencia e as opcoes do tuner durante o teste e, no fim, volta a banda e a frequencia de antes.
 */
object SelfTest {
    @Volatile var running = false
        private set
    @Volatile private var cancelled = false

    fun cancel() { cancelled = true }

    fun run(ctx: Context, progress: (String) -> Unit, done: (String, String) -> Unit) {
        if (running) return
        running = true
        cancelled = false
        val app = ctx.applicationContext
        Thread {
            val text = try {
                Run(app, progress).execute()
            } catch (e: Throwable) {
                "O teste parou por um erro inesperado: " + e.javaClass.simpleName + " " + (e.message ?: "")
            }
            val path = save(app, text)
            running = false
            done(path, text)
        }.also { it.isDaemon = true; it.start() }
    }

    private fun save(ctx: Context, text: String): String {
        val name = "fsradio-teste-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".txt"
        try {
            val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            dir.mkdirs()
            val f = File(dir, name)
            f.writeText(text, Charsets.UTF_8)
            if (f.exists() && f.length() > 0) return f.absolutePath
        } catch (_: Throwable) { }
        try {
            val dir = ctx.getExternalFilesDir(null) ?: ctx.filesDir
            val f = File(dir, name)
            f.writeText(text, Charsets.UTF_8)
            if (f.exists() && f.length() > 0) return f.absolutePath
        } catch (_: Throwable) { }
        return "(não foi possível gravar o arquivo)"
    }

    private class Run(val ctx: Context, val progress: (String) -> Unit) {
        val sb = StringBuilder()
        var ok = 0
        var bad = 0

        fun now() = SystemClock.elapsedRealtime()

        fun line(s: String = "") { sb.append(s).append('\n') }

        fun head(title: String, msg: String) {
            if (msg.isNotEmpty()) progress(msg)
            line()
            line("== " + title + " ==")
        }

        fun chk(name: String, good: Boolean, detail: String) {
            if (good) ok++ else bad++
            line((if (good) "[OK] " else "[FALHA] ") + name + " - " + detail)
        }

        fun st() = RadioClient.state

        fun nap(ms: Long) {
            var left = ms
            while (left > 0 && !cancelled) {
                val t = if (left < 100L) left else 100L
                try { Thread.sleep(t) } catch (_: InterruptedException) { }
                left -= t
            }
        }

        fun waitFor(ms: Long, cond: () -> Boolean): Boolean {
            val end = now() + ms
            while (now() < end && !cancelled) {
                if (cond()) return true
                nap(100)
            }
            return cond()
        }

        fun fm(k: Int) = String.format(Locale.US, "%.1f MHz", k / 1000.0)

        fun fx(k: Int) = if (st().band == RadioClient.BAND_AM) k.toString() + " kHz" else fm(k)

        fun ver(pkg: String): String = try {
            ctx.packageManager.getPackageInfo(pkg, 0).versionName ?: "?"
        } catch (_: Throwable) {
            "não instalado"
        }

        fun parseLocal(): Boolean? = Regex("local=(true|false)").find(Rds.info?.raw ?: "")?.groupValues?.get(1)?.toBoolean()

        fun lastCmd(): String = Rds.diag().lines().firstOrNull { it.startsWith("Último comando:") }?.removePrefix("Último comando: ") ?: "(sem resposta)"

        fun pick(list: List<Int>, max: Int): List<Int> {
            if (list.size <= max) return list
            val out = ArrayList<Int>()
            for (i in 0 until max) out.add(list[i * list.size / max])
            return out
        }

        fun tuneTo(k: Int): Boolean {
            RadioClient.tune(k)
            val g = waitFor(5000) { st().freqKhz == k }
            nap(700)
            return g
        }

        fun goBand(b: Int): Boolean {
            if (st().band == b) return true
            RadioClient.setBand(b)
            val g = waitFor(12000) { st().band == b }
            nap(800)
            return g
        }

        fun stepTest(label: String, base: Int, expect: Int) {
            if (!tuneTo(base)) { chk(label + ": sintonia de partida", false, "não foi para " + fx(base)); return }
            RadioClient.step(true)
            val movedUp = waitFor(3000) { st().freqKhz != base }
            nap(500)
            val a = st().freqKhz
            RadioClient.step(false)
            val movedDown = waitFor(3000) { st().freqKhz != a }
            nap(500)
            val b = st().freqKhz
            chk(label + ": passo +", movedUp && a - base == expect, fx(base) + " -> " + fx(a) + " (esperado +" + expect + " kHz, veio " + (a - base) + ")")
            chk(label + ": passo -", movedDown && b - a == -expect, fx(a) + " -> " + fx(b) + " (esperado -" + expect + " kHz, veio " + (b - a) + ")")
        }

        /** Espera a busca terminar: a frequencia mexeu e ficou parada por 2 s. Devolve a frequencia e se estourou o tempo. */
        fun waitSeek(): Pair<Int, Boolean> {
            val t0 = now()
            var lastF = st().freqKhz
            var lastChange = t0
            var moved = false
            while (now() - t0 < 70000 && !cancelled) {
                nap(250)
                val f = st().freqKhz
                if (f != lastF) { lastF = f; lastChange = now(); moved = true }
                if (moved && now() - lastChange > 2000) return Pair(lastF, false)
                if (!moved && now() - t0 > 5000) return Pair(lastF, false)
            }
            return Pair(lastF, true)
        }

        fun seekRun(up: Boolean, saved: List<Int>) {
            if (cancelled) return
            val b = st().freqKhz
            val t = now()
            RadioClient.seek(up)
            val r = waitSeek()
            val land = r.first
            val secs = String.format(Locale.US, "%.1f", (now() - t) / 1000.0)
            val dirOk = if (up) land > b else land < b
            val inSaved = saved.any { Math.abs(it - land) <= 50 }
            val exp = if (up) (saved.filter { it > b }.minOrNull() ?: saved.minOrNull()) else (saved.filter { it < b }.maxOrNull() ?: saved.maxOrNull())
            chk("Buscar " + (if (up) "próxima" else "anterior"), land != b && !r.second,
                fx(b) + " -> " + fx(land) + " em " + secs + " s" + (if (r.second) " (tempo esgotado)" else "") +
                    "; sentido " + (if (dirOk) "correto" else "deu a volta na faixa ou inesperado") +
                    "; é estação salva: " + (if (inSaved) "sim" else "não") +
                    "; próxima salva seria: " + (if (exp != null) fx(exp) else "(nenhuma salva)"))
            if (r.second) tuneTo(b)
            nap(600)
        }

        fun finish(): String {
            val first = sb.indexOf("\n")
            val second = if (first >= 0) sb.indexOf("\n", first + 1) else -1
            val at = if (second >= 0) second + 1 else sb.length
            val secs = (now() - t0) / 1000
            sb.insert(at, "RESUMO: " + ok + " verificações OK, " + bad + " com falha. Duração: " + secs + " s." +
                (if (cancelled) " TESTE CANCELADO antes do fim." else "") + "\n")
            return sb.toString()
        }

        val t0 = SystemClock.elapsedRealtime()

        fun execute(): String {
            line("RELATÓRIO DO TESTE COMPLETO - FS Rádio")
            line("Gerado em " + SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()))

            head("1. Aparelho e app", "1/10 Aparelho e versões…")
            line("Aparelho: " + Build.MANUFACTURER + " " + Build.MODEL + " (" + Build.DEVICE + ")")
            line("Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + "), build " + Build.DISPLAY)
            line("App: " + ver(ctx.packageName) + "; rádio de fábrica (" + RadioClient.PKG + "): " + ver(RadioClient.PKG))
            line("Localização permitida: " + (ctx.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED))

            head("2. Conexão com o rádio", "2/10 Conexão com o rádio…")
            val s0 = st()
            chk("Conexão com o serviço do rádio", s0.connected && !s0.demo, "conectado=" + s0.connected + ", demonstração=" + s0.demo)
            line("Estado inicial: banda " + RadioClient.BAND_NAMES.getOrElse(s0.band) { "?" } + ", " + fx(s0.freqKhz) + ", estéreo=" + s0.stereo + ", nome do cliente='" + s0.ps + "'")
            line("Última informação do serviço: " + RadioClient.info())
            if (!s0.connected || s0.demo) {
                line("Sem conexão com o rádio da central: os testes do tuner foram pulados.")
                return finish()
            }
            val origBand = s0.band
            val origFreq = s0.freqKhz

            head("3. Tuner e predefinições da central", "3/10 Lendo o tuner e as predefinições…")
            waitFor(4000) { Rds.diag().contains("Predefinições") }
            val d = Rds.diag()
            for (l in d.lines()) line("  " + l)
            chk("Leitura do tuner (getRadioInfo)", Rds.info != null, if (Rds.info != null) "ok" else "sem resposta: " + Rds.error)
            chk("Leitura das predefinições (getPreset)", d.contains("Predefinições") && !d.contains("erro"), "ver listas acima")

            val presets = Presets.load(ctx)
            val fmSaved = presets.filter { it.band != RadioClient.BAND_AM }.map { it.kHz }.distinct().sorted()
            val amSaved = presets.filter { it.band == RadioClient.BAND_AM }.map { it.kHz }.distinct().sorted()
            line("Estações salvas no FS Rádio: " + fmSaved.size + " FM, " + amSaved.size + " AM")

            head("4. Teclas do volante (observação de 30 s, no FM)", "4/10 Preparando o FM…")
            if (st().band == RadioClient.BAND_AM) {
                RadioClient.setBand(0)
                waitFor(12000) { st().band != RadioClient.BAND_AM }
                nap(800)
            }
            val startK = if (fmSaved.isNotEmpty()) fmSaved[0] else 98100
            tuneTo(startK)
            nap(2000)
            line("Durante esta fase você aperta PRÓXIMA e ANTERIOR no volante. Cada mudança de frequência e cada evento do serviço é registrado.")
            if (!cancelled) {
                val allSaved = fmSaved + amSaved
                var lf = st().freqKhz
                var lb = st().band
                var li = RadioClient.info()
                line("Ao começar: banda " + RadioClient.BAND_NAMES.getOrElse(lb) { "?" } + ", " + fx(lf))
                val tw = now()
                var events = 0
                var lastSec = -1
                while (now() - tw < 30000 && !cancelled) {
                    nap(200)
                    val sec = ((now() - tw) / 1000).toInt()
                    if (sec != lastSec) {
                        lastSec = sec
                        progress("4/10 TECLAS DO VOLANTE: aperte PRÓXIMA e ANTERIOR no volante agora. Restam " + (30 - sec) + " s. Mudanças vistas: " + events)
                    }
                    val s = st()
                    val at = String.format(Locale.US, "%.1f", (now() - tw) / 1000.0)
                    if (s.freqKhz != lf || s.band != lb) {
                        events++
                        if (events <= 60) {
                            line("  +" + at + " s: " + RadioClient.BAND_NAMES.getOrElse(s.band) { "?" } + " " + fx(lf) + " -> " + fx(s.freqKhz) +
                                "; estação salva: " + (if (allSaved.any { Math.abs(it - s.freqKhz) <= 50 }) "sim" else "não"))
                        }
                        lf = s.freqKhz
                        lb = s.band
                    }
                    val inf = RadioClient.info()
                    if (inf != li) {
                        li = inf
                        line("  +" + at + " s: evento do serviço: " + inf)
                    }
                }
                line("Mudanças de frequência observadas: " + events + (if (events > 60) " (só as 60 primeiras foram listadas)" else ""))
            }
            nap(1500)

            head("5. Opções do tuner (AF, TA, EON, Local)", "5/10 Testando AF, TA, EON e Local…")
            for (f in TunerFlags.all.take(3)) {
                if (cancelled) break
                Rds.send(f.code, true)
                nap(900)
                val l1 = lastCmd()
                Rds.send(f.code, TunerFlags.get(ctx, f))
                nap(900)
                val l2 = lastCmd()
                chk(f.title, l1.endsWith("enviado") && l2.endsWith("enviado"), "ligar: " + l1 + " | voltar ao seu valor: " + l2 + " (o tuner não informa o estado, só se aceitou o comando)")
            }
            if (!cancelled) {
                val origLocal = parseLocal()
                Rds.send(14, true)
                nap(2500)
                val on = parseLocal()
                Rds.send(14, false)
                nap(2500)
                val off = parseLocal()
                chk("Local (só emissoras fortes)", on == true && off == false, "antes=" + origLocal + ", depois de ligar=" + on + ", depois de desligar=" + off)
                if (origLocal != null) { Rds.send(14, origLocal); nap(800) }
                TunerFlags.apply(ctx)
            }

            head("6. FM: sintonia, passo e busca", "6/10 FM: sintonia, passo e busca…")
            if (st().band == RadioClient.BAND_AM) goBand(0)
            for (k in listOf(88100, 98100, 107700)) {
                if (cancelled) break
                val g = tuneTo(k)
                chk("Sintonizar " + fm(k), g, "lido depois do comando: " + fx(st().freqKhz))
            }
            if (!cancelled) stepTest("FM", 98100, 100)
            if (!cancelled) tuneTo(98100)
            repeat(3) { seekRun(true, fmSaved) }
            repeat(3) { seekRun(false, fmSaved) }

            head("7. FM: RDS nas estações salvas", "7/10 RDS das estações salvas…")
            val rdsList = pick(fmSaved, 10)
            if (rdsList.isEmpty()) {
                line("Nenhuma estação FM salva para testar.")
            } else {
                var withRds = 0
                for ((n, k) in rdsList.withIndex()) {
                    if (cancelled) break
                    progress("7/10 RDS " + (n + 1) + " de " + rdsList.size + ": " + fm(k))
                    tuneTo(k)
                    nap(3500)
                    val i = Rds.info
                    val has = i != null && (i.ps.isNotBlank() || i.rt.isNotBlank() || i.pty.isNotBlank())
                    if (has) withRds++
                    line("  " + fm(k) + ": nome='" + (i?.ps ?: "") + "' texto='" + (i?.rt ?: "") + "' tipo='" + (i?.pty ?: "") + "' estéreo=" + st().stereo + " nome do cliente='" + st().ps + "'")
                }
                line("Estações com algum dado de RDS: " + withRds + " de " + rdsList.size + " (depende de a emissora transmitir)")
            }

            head("8. AM: sintonia, passo e busca", "8/10 AM…")
            if (cancelled) {
                line("Pulado (teste cancelado).")
            } else if (!goBand(RadioClient.BAND_AM)) {
                chk("Trocar para AM", false, "a banda não mudou em 12 s")
            } else {
                chk("Trocar para AM", true, "banda " + RadioClient.BAND_NAMES.getOrElse(st().band) { "?" })
                val k = if (amSaved.isNotEmpty()) amSaved[0] else 810
                chk("Sintonizar " + k + " kHz", tuneTo(k), "lido: " + fx(st().freqKhz))
                if (!cancelled) stepTest("AM", k, 10)
                if (!cancelled) tuneTo(k)
                seekRun(true, amSaved)
                seekRun(false, amSaved)
            }

            head("9. Nomes pela base da Anatel", "9/10 Base da Anatel…")
            try {
                val loc = StationNames.location(ctx)
                line("Localização para calcular distância: " + (if (loc != null) "disponível" else "indisponível"))
                var hit = 0
                var tot = 0
                val sample = ArrayList<Pair<Boolean, Int>>()
                for (k in pick(fmSaved, 8)) sample.add(Pair(false, k))
                for (k in pick(amSaved, 4)) sample.add(Pair(true, k))
                for (p in sample) {
                    tot++
                    val m = StationNames.find(ctx, p.first, p.second, loc)
                    val label = if (p.first) p.second.toString() + " kHz" else fm(p.second)
                    if (m != null) {
                        hit++
                        line("  " + label + ": " + m.st.entity + " - " + m.st.city + "/" + m.st.uf + " (" + String.format(Locale.US, "%.0f", m.distKm) + " km)")
                    } else {
                        line("  " + label + ": sem correspondência")
                    }
                }
                if (tot == 0) line("Sem estações salvas para comparar.")
                else chk("Nomes pela Anatel", hit > 0, hit.toString() + " de " + tot.toString() + " frequências salvas com correspondência (se for zero, a base não foi importada)")
            } catch (e: Throwable) {
                chk("Base da Anatel", false, "erro: " + e.javaClass.simpleName + " " + (e.message ?: ""))
            }

            head("10. Voltando ao que estava antes", "10/10 Restaurando banda e frequência…")
            if (st().band != origBand) {
                RadioClient.setBand(origBand)
                waitFor(12000) { st().band == origBand }
                nap(800)
            }
            RadioClient.tune(origFreq)
            val back = waitFor(5000) { st().freqKhz == origFreq }
            line("Banda " + RadioClient.BAND_NAMES.getOrElse(st().band) { "?" } + ", " + fx(st().freqKhz) + (if (back) " (restaurado)" else " (não voltou à frequência " + origFreq + ")"))
            TunerFlags.apply(ctx)
            line("Opções AF, TA, EON e Local reenviadas com as suas escolhas feitas no app (as que você nunca mexeu não são reenviadas).")

            head("11. RDS por callback (android.radio.IRadioCallback)", "11/11 RDS por callback…")
            if (cancelled) {
                line("Pulado (teste cancelado).")
            } else if (st().band == RadioClient.BAND_AM) {
                line("A banda de antes era AM: troque para FM e rode o teste de novo para esta fase.")
            } else {
                line("Eventos: 1 estado, 2 busca terminou, 4 estado do RDS, 7 lista mudou, 8 PS pronto, 34 tipo (PTY), 38 nome (PS), 41 texto (RT).")
                line("Nesta fase o callback fica registrado no serviço. Se o rádio de fábrica parar de atualizar depois, reinicie o rádio.")
                val reg = Rds.listenStart()
                chk("Registro do callback (setcallback)", reg == "ok", reg)
                if (reg == "ok") {
                    val list = pick(if (fmSaved.isNotEmpty()) fmSaved else listOf(98100), 8)
                    for ((n, k) in list.withIndex()) {
                        if (cancelled) break
                        progress("11/11 RDS por callback " + (n + 1) + " de " + list.size + ": " + fm(k))
                        val before = Rds.listenCount()
                        RadioClient.tune(k)
                        nap(7000)
                        val got = Rds.listenCount() - before
                        line("  " + fm(k) + ": " + got + " eventos; nome='" + Rds.listenPs() + "' texto='" + Rds.listenRt() + "' tipo='" + Rds.listenPty() +
                            "' estado do RDS='" + Rds.listenState() + "'; getRadioInfo agora: " + (if (Rds.info != null) "com dados" else "nulo"))
                    }
                    val total = Rds.listenCount()
                    chk("Eventos recebidos por callback", total > 0, total.toString() + " eventos no total")
                    line("Registro dos eventos (até 300):")
                    for (l in Rds.listenLog()) line("  " + l)
                    line("Remoção do callback (removecallback): " + Rds.listenStop())
                }
                RadioClient.tune(origFreq)
                nap(2500)
                line("Voltando à estação " + fx(origFreq) + " (leitura atual: " + fx(st().freqKhz) + ")")
            }
            return finish()
        }
    }
}
