package com.fabio.fsradio

import android.os.IBinder
import android.os.Parcel

/**
 * Le o RDS do radio de fabrica chamando direto o servico de sistema do android.radio.IRadioPlayer (codigo 12,
 * getRadioInfo). A classe android.radio.RadioPlayer nao pode ser usada por reflexao (NoSuchMethodException).
 * O servico e procurado pelo nome da interface entre os servicos do sistema. O diagnostico mostra os valores crus.
 */
object Rds {
    class Info(val ps: String, val rt: String, val pty: String, val state: String, val stereo: Boolean, val raw: String)

    @Volatile var info: Info? = null
        private set
    @Volatile var error: String = ""
        private set

    private const val DESC = "android.radio.IRadioPlayer"
    private const val T_GET_INFO = 12

    @Volatile private var running = false
    val isRunning: Boolean get() = running
    private var onUpdate: (() -> Unit)? = null
    private var binder: IBinder? = null
    private var checked = 0
    private var fatal = false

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
            val d = Parcel.obtain()
            val r = Parcel.obtain()
            try {
                d.writeInterfaceToken(DESC)
                b.transact(T_GET_INFO, d, r, 0)
                r.readException()
                if (r.readInt() == 0) { error = "getRadioInfo devolveu nulo"; info = null; return }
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
                info = Info(s1.trim(), s2.trim(), s4.trim(), s3.trim(), stereo, raw)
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
        return if (i != null)
            "RDS lido. nome='" + i.ps + "' texto='" + i.rt + "' estado='" + i.state + "' tipo='" + i.pty + "'\n" + i.raw
        else "RDS indisponível: " + (if (error.isEmpty()) "aguardando leitura" else error)
    }
}
