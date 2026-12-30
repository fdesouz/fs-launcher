package com.fabio.fsradio

import android.os.IBinder
import android.os.Parcel

/**
 * Le o RDS do radio de fabrica chamando direto o servico de sistema do android.radio.IRadioPlayer (codigo 12,
 * getRadioInfo). A classe android.radio.RadioPlayer nao pode ser usada por reflexao (NoSuchMethodException).
 * O servico e procurado pelo nome da interface entre os servicos do sistema. O diagnostico mostra os valores crus.
 *
 * A resposta traz 5 textos em ordem nao confirmada; por isso cada um e classificado pelo conteudo:
 * tipo de programa (lista do RDS), texto de radio (o mais longo), nome da estacao (curto, com letra ou ponto).
 *
 * Tambem envia comandos de ligar/desligar ao mesmo servico (ver TunerFlags) e le, so para diagnostico,
 * as listas de predefinicoes da central (getPreset, codigo 16).
 */
object Rds {
    class Info(val ps: String, val rt: String, val pty: String, val state: String, val stereo: Boolean, val raw: String)

    @Volatile var info: Info? = null
        private set
    @Volatile var error: String = ""
        private set
    @Volatile private var lastSend: String = ""
    @Volatile private var presetsDump: String = ""

    private const val DESC = "android.radio.IRadioPlayer"
    private const val T_GET_INFO = 12
    private const val T_GET_PRESET = 16
    private val BAND_LABELS = arrayOf("FM1", "FM2", "FM3", "AM")

    private val PTY_NAMES = setOf(
        "none", "news", "info", "information", "sport", "sports", "talk", "rock m", "rock", "pop m", "pop",
        "easy m", "light m", "classics", "serious classics", "other m", "weather", "finance", "children",
        "social", "religion", "phone in", "travel", "leisure", "jazz", "country", "national m", "oldies",
        "folk m", "documentary", "test", "alarm", "varied", "r&b", "soft r&b", "language", "culture",
        "science", "education", "drama", "adult hits", "top 40", "soft rock", "classic rock", "current affairs",
        "affairs", "college", "foreign language"
    )
    private val NOT_PS = setOf("rds", "on", "off", "no rds", "ta", "tp", "af", "eon", "reg", "true", "false", "null")
    private val BAND_RE = Regex("^(fm|am)\\s*\\d?$", RegexOption.IGNORE_CASE)

    @Volatile private var running = false
    val isRunning: Boolean get() = running
    private var onUpdate: (() -> Unit)? = null
    private var binder: IBinder? = null
    private var checked = 0
    private var fatal = false
    private var readCount = 0

    fun start(cb: () -> Unit) {
        onUpdate = cb
        if (running) return
        running = true
        Thread {
            while (running) {
                read()
                try { onUpdate?.invoke() } catch (_: Throwable) { }
                try { Thread.sleep(if (fatal) 10000L else 1000L) } catch (_: InterruptedException) { }
            }
        }.also { it.isDaemon = true; it.start() }
    }

    fun stop() { running = false }

    private fun desc(b: IBinder): String? = try { b.interfaceDescriptor } catch (_: Throwable) { null }

    private fun findBinder(): IBinder? {
        checked = 0
        val sm = Class.forName("android.os.ServiceManager")
        val get = sm.getMethod("getService", String::class.java)
        for (n in arrayOf("radio", "radioplayer", "android.radio")) {
            val b = get.invoke(null, n) as? IBinder ?: continue
            checked++
            if (desc(b) == DESC) return b
        }
        val list = sm.getMethod("listServices").invoke(null) as? Array<*> ?: return null
        for (n in list) {
            val name = n as? String ?: continue
            val b = try { get.invoke(null, name) as? IBinder } catch (_: Throwable) { null } ?: continue
            checked++
            if (desc(b) == DESC) return b
        }
        return null
    }

    /** Envia um comando de ligar/desligar (um boolean) ao tuner, em segundo plano. */
    fun send(code: Int, on: Boolean) {
        Thread {
            try {
                var b = binder
                if (b == null || !b.isBinderAlive) {
                    b = findBinder()
                    binder = b
                }
                if (b == null) {
                    lastSend = "comando " + code + ": serviço não encontrado"
                    return@Thread
                }
                val d = Parcel.obtain()
                val r = Parcel.obtain()
                try {
                    d.writeInterfaceToken(DESC)
                    d.writeInt(if (on) 1 else 0)
                    b.transact(code, d, r, 0)
                    r.readException()
                    lastSend = "comando " + code + " = " + (if (on) "ligado" else "desligado") + ": enviado"
                } finally {
                    d.recycle()
                    r.recycle()
                }
            } catch (e: Throwable) {
                lastSend = "comando " + code + ": " + e.javaClass.simpleName + " " + (e.message ?: "")
            }
        }.also { it.isDaemon = true; it.start() }
    }

    /** Le as listas de predefinicoes da central (so leitura), para o diagnostico. */
    private fun readPresets(b: IBinder) {
        val sb = StringBuilder()
        for (band in 0..3) {
            val d = Parcel.obtain()
            val r = Parcel.obtain()
            try {
                d.writeInterfaceToken(DESC)
                d.writeInt(band)
                b.transact(T_GET_PRESET, d, r, 0)
                r.readException()
                val arr = r.createIntArray()
                sb.append(BAND_LABELS[band]).append(": ").append(arr?.joinToString(", ") ?: "nulo").append('\n')
            } catch (e: Throwable) {
                sb.append(BAND_LABELS[band]).append(": erro ").append(e.javaClass.simpleName).append('\n')
            } finally {
                d.recycle()
                r.recycle()
            }
        }
        presetsDump = sb.toString().trim()
    }

    private fun isPty(s: String) = s.trim().trimEnd('.').lowercase() in PTY_NAMES

    /** Devolve (nome, texto, tipo, estado) a partir dos 5 textos crus. */
    private fun classify(texts: List<String>): List<String> {
        val all = texts.map { it.trim() }
        var pty = ""
        val rest = ArrayList<String>()
        for (t in all) {
            if (t.isEmpty()) continue
            if (pty.isEmpty() && isPty(t)) pty = t else rest.add(t)
        }
        val longest = rest.maxByOrNull { it.length }
        val rt = if (longest != null && longest.length > 8) longest else ""
        val remaining = ArrayList(rest)
        if (rt.isNotEmpty()) remaining.remove(rt)
        val ps = remaining.firstOrNull {
            it.length >= 2 && it.lowercase() !in NOT_PS && !BAND_RE.matches(it) && (it.any { c -> c.isLetter() } || it.contains('.'))
        } ?: ""
        val state = remaining.firstOrNull { it != ps && !BAND_RE.matches(it) } ?: ""
        return listOf(ps, rt, pty, state)
    }

    private fun read() {
        try {
            var b = binder
            if (b == null || !b.isBinderAlive) {
                b = findBinder()
                binder = b
            }
            if (b == null) {
                error = "serviço do RDS não encontrado (" + checked + " serviços testados)"
                info = null
                fatal = true
                return
            }
            fatal = false
            // As predefinicoes sao lidas primeiro, para aparecerem mesmo quando o getRadioInfo devolve nulo.
            if (readCount++ % 15 == 0) readPresets(b)
            val d = Parcel.obtain()
            val r = Parcel.obtain()
            try {
                d.writeInterfaceToken(DESC)
                b.transact(T_GET_INFO, d, r, 0)
                r.readException()
                if (r.readInt() == 0) {
                    error = "getRadioInfo devolveu nulo (resposta de " + r.dataSize() + " bytes)"
                    info = null
                    return
                }
                val freq = r.readInt()
                val scan = r.readInt()
                val stereo = r.readInt() != 0
                val local = r.readInt() != 0
                val s0 = r.readString() ?: ""
                val i0 = r.readInt()
                val s1 = r.readString() ?: ""
                val s2 = r.readString() ?: ""
                val s3 = r.readString() ?: ""
                val s4 = r.readString() ?: ""
                val i1 = r.readInt()
                val raw = "freq=" + freq + " busca=" + scan + " local=" + local + " s0='" + s0 + "' i0=" + i0 +
                    " s1='" + s1 + "' s2='" + s2 + "' s3='" + s3 + "' s4='" + s4 + "' i1=" + i1
                val c = classify(listOf(s0, s1, s2, s3, s4))
                info = Info(c[0], c[1], c[2], c[3], stereo, raw)
                error = ""
            } finally {
                d.recycle()
                r.recycle()
            }
        } catch (e: Throwable) {
            error = e.javaClass.simpleName + ": " + (e.message ?: "")
            info = null
            binder = null
        }
    }

    fun diag(): String {
        val i = info
        val base = if (i != null)
            "RDS lido. nome='" + i.ps + "' texto='" + i.rt + "' estado='" + i.state + "' tipo='" + i.pty + "'\n" + i.raw
        else "RDS indisponível: " + (if (error.isEmpty()) "aguardando leitura" else error)
        return base +
            (if (lastSend.isEmpty()) "" else "\nÚltimo comando: " + lastSend) +
            (if (presetsDump.isEmpty()) "" else "\nPredefinições da central:\n" + presetsDump)
    }
}
