package com.fabio.fsradio

import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Le o RDS do radio de fabrica chamando direto o servico de sistema android.radio.IRadioPlayer. O servico e procurado
 * pelo nome da interface entre os servicos do sistema.
 *
 * Ordem exata do RadioInfo (extraida do APK original, RadioInfo.readFromParcel): frequencia, tipo de busca, estereo,
 * local, banda, indice, nome (PS), texto (RT), estado do RDS, tipo (PTY), regiao.
 *
 * O radio original recebe o RDS por aviso (android.radio.IRadioCallback: onEvent = 1, onStringEvent = 2), registrado
 * com setcallback = 1 e removido com removecallback = 2. As funcoes listenStart e listenStop fazem isso so durante o
 * diagnostico. Codigos de evento do RadioPlayer: 1 estado, 2 busca terminou, 4 estado do RDS, 7 lista mudou,
 * 8 PS pronto, 34 tipo (PTY), 38 nome (PS), 41 texto (RT).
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
    private const val CB_DESC = "android.radio.IRadioCallback"
    private const val T_SET_CB = 1
    private const val T_REMOVE_CB = 2
    private const val T_GET_INFO = 12
    private const val T_GET_PRESET = 16
    private val BAND_LABELS = arrayOf("FM1", "FM2", "FM3", "AM")

    private val EVENT_NAMES = mapOf(
        1 to "estado", 2 to "busca terminou", 4 to "estado do RDS", 7 to "lista mudou",
        8 to "PS pronto", 34 to "tipo (PTY)", 38 to "nome (PS)", 41 to "texto (RT)"
    )
    private val stamp = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private val cbLog = ArrayList<String>()
    @Volatile private var cbCount = 0
    @Volatile private var cbRegistered = false
    @Volatile private var cbPs = ""
    @Volatile private var cbRt = ""
    @Volatile private var cbPty = ""
    @Volatile private var cbState = ""
    private val cb = Cb()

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
                val band = r.readString() ?: ""
                val index = r.readInt()
                val ps = r.readString() ?: ""
                val rt = r.readString() ?: ""
                val state = r.readString() ?: ""
                val pty = r.readString() ?: ""
                val region = r.readInt()
                val raw = "freq=" + freq + " busca=" + scan + " estereo=" + stereo + " local=" + local + " banda='" + band +
                    "' indice=" + index + " ps='" + ps + "' rt='" + rt + "' rds='" + state + "' pty='" + pty + "' regiao=" + region
                info = Info(ps.trim(), rt.trim(), pty.trim(), state.trim(), stereo, raw)
                error = ""
            } finally {
                d.recycle()
                r.recycle()
            }
        } catch (e: Throwable) {
            error = e.javaClass.simpleName + ": " + (e.message ?: "")
            info = null
            binder = null
            cbRegistered = false
        }
    }

    // ------------------------------------------------------------------ RDS por callback (diagnostico)

    private fun logEvent(ev: Int, text: String) {
        val name = EVENT_NAMES[ev] ?: "evento"
        val time = synchronized(stamp) { stamp.format(Date()) }
        val line = time + " [" + ev + " " + name + "] " + text
        synchronized(cbLog) {
            cbLog.add(line)
            while (cbLog.size > 300) cbLog.removeAt(0)
        }
        cbCount++
    }

    private fun onInfoEvent(data: Parcel) {
        val ev = data.readInt()
        if (data.readInt() == 0) {
            logEvent(ev, "sem dados (RadioInfo nulo)")
            return
        }
        val freq = data.readInt()
        val scan = data.readInt()
        val stereo = data.readInt() != 0
        val local = data.readInt() != 0
        val band = data.readString() ?: ""
        val index = data.readInt()
        val ps = data.readString() ?: ""
        val rt = data.readString() ?: ""
        val state = data.readString() ?: ""
        val pty = data.readString() ?: ""
        val region = data.readInt()
        if (ps.isNotBlank()) cbPs = ps.trim()
        if (rt.isNotBlank()) cbRt = rt.trim()
        if (pty.isNotBlank()) cbPty = pty.trim()
        if (state.isNotBlank()) cbState = state.trim()
        logEvent(ev, "freq=" + freq + " busca=" + scan + " estereo=" + stereo + " local=" + local + " banda='" + band +
            "' indice=" + index + " ps='" + ps + "' rt='" + rt + "' rds='" + state + "' pty='" + pty + "' regiao=" + region)
    }

    private fun onStringEvent(data: Parcel) {
        val ev = data.readInt()
        val s = (data.readString() ?: "").trim()
        when (ev) {
            38 -> cbPs = s
            41 -> cbRt = s
            34 -> cbPty = s
            4 -> cbState = s
        }
        logEvent(ev, "texto='" + s + "'")
    }

    /** Receptor dos avisos do tuner. So le; responde sem erro. */
    private class Cb : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code == IBinder.INTERFACE_TRANSACTION) {
                reply?.writeString(CB_DESC)
                return true
            }
            try { data.enforceInterface(CB_DESC) } catch (_: Exception) { }
            try {
                when (code) {
                    1 -> onInfoEvent(data)
                    2 -> onStringEvent(data)
                    else -> logEvent(code, "codigo de transacao desconhecido")
                }
            } catch (e: Throwable) {
                logEvent(code, "erro ao ler o evento: " + e.javaClass.simpleName + " " + (e.message ?: ""))
            }
            reply?.writeNoException()
            return true
        }
    }

    /** Registra o callback no servico (setcallback). Devolve "ok" ou o erro. */
    fun listenStart(): String {
        try {
            var b = binder
            if (b == null || !b.isBinderAlive) {
                b = findBinder()
                binder = b
            }
            if (b == null) return "serviço não encontrado"
            synchronized(cbLog) { cbLog.clear() }
            cbCount = 0
            cbPs = ""
            cbRt = ""
            cbPty = ""
            cbState = ""
            val d = Parcel.obtain()
            val r = Parcel.obtain()
            try {
                d.writeInterfaceToken(DESC)
                d.writeStrongBinder(cb)
                b.transact(T_SET_CB, d, r, 0)
                r.readException()
            } finally {
                d.recycle()
                r.recycle()
            }
            cbRegistered = true
            return "ok"
        } catch (e: Throwable) {
            return e.javaClass.simpleName + " " + (e.message ?: "")
        }
    }

    /** Remove o callback (removecallback). Devolve "ok" ou o erro. */
    fun listenStop(): String {
        try {
            val b = binder ?: return "sem conexão"
            val d = Parcel.obtain()
            val r = Parcel.obtain()
            try {
                d.writeInterfaceToken(DESC)
                d.writeStrongBinder(cb)
                b.transact(T_REMOVE_CB, d, r, 0)
                r.readException()
            } finally {
                d.recycle()
                r.recycle()
            }
            cbRegistered = false
            return "ok"
        } catch (e: Throwable) {
            cbRegistered = false
            return e.javaClass.simpleName + " " + (e.message ?: "")
        }
    }

    fun listenCount(): Int = cbCount
    fun listenPs(): String = cbPs
    fun listenRt(): String = cbRt
    fun listenPty(): String = cbPty
    fun listenState(): String = cbState
    fun listenLog(): List<String> = synchronized(cbLog) { ArrayList(cbLog) }

    fun diag(): String {
        val i = info
        val base = if (i != null)
            "RDS lido. nome='" + i.ps + "' texto='" + i.rt + "' estado='" + i.state + "' tipo='" + i.pty + "'\n" + i.raw
        else "RDS indisponível: " + (if (error.isEmpty()) "aguardando leitura" else error)
        return base +
            (if (lastSend.isEmpty()) "" else "\nÚltimo comando: " + lastSend) +
            "\nCallback do RDS: " + (if (cbRegistered) "registrado" else "não registrado") + ", eventos=" + cbCount +
            (if (presetsDump.isEmpty()) "" else "\nPredefinições da central:\n" + presetsDump)
    }
}
