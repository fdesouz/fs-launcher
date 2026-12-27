package com.fabio.fsradio

import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method

/**
 * Le o RDS do radio de fabrica pelo servico de sistema android.radio.RadioPlayer (o mesmo que o app original usa:
 * nome PS, texto de radio RT, tipo de programa PTY e estado RDS). O acesso e por reflexao, porque a classe
 * so existe no firmware da central. Se nao der para acessar, o erro fica em diag().
 */
object Rds {
    class Info(val ps: String, val rt: String, val pty: String, val state: String, val stereo: Boolean)

    @Volatile var info: Info? = null
        private set
    @Volatile var error: String = ""
        private set

    @Volatile private var running = false
    private var onUpdate: (() -> Unit)? = null
    private var player: Any? = null
    private var getInfo: Method? = null
    private var fatal = false

    fun start(cb: () -> Unit) {
        onUpdate = cb
        if (running) return
        running = true
        Thread {
            while (running) {
                read()
                try { onUpdate?.invoke() } catch (_: Throwable) { }
                try { Thread.sleep(if (fatal) 8000L else 1000L) } catch (_: InterruptedException) { }
            }
        }.also { it.isDaemon = true; it.start() }
    }

    fun stop() { running = false }

    private fun str(o: Any, name: String): String = try {
        (o.javaClass.getField(name).get(o) as? String) ?: ""
    } catch (_: Throwable) { "" }

    private fun read() {
        try {
            if (getInfo == null) {
                val cls = Class.forName("android.radio.RadioPlayer")
                player = cls.getMethod("getRadioPlayer").invoke(null)
                getInfo = cls.getMethod("getRadioInfo")
            }
            val p = player
            if (p == null) { error = "getRadioPlayer devolveu nulo"; info = null; getInfo = null; return }
            val ri = getInfo!!.invoke(p)
            if (ri == null) { error = "getRadioInfo devolveu nulo"; info = null; return }
            val stereo = try { ri.javaClass.getField("mIsStereo").getBoolean(ri) } catch (_: Throwable) { false }
            info = Info(str(ri, "mPSname").trim(), str(ri, "mRTtype").trim(), str(ri, "mPTYtype").trim(), str(ri, "mRDSstate").trim(), stereo)
            error = ""
            fatal = false
        } catch (e: Throwable) {
            val c = if (e is InvocationTargetException && e.targetException != null) e.targetException else e
            error = c.javaClass.simpleName + ": " + (c.message ?: "")
            info = null
            if (e is ClassNotFoundException || e is NoSuchMethodException || e is LinkageError) fatal = true
        }
    }

    fun diag(): String {
        val i = info
        return if (i != null)
            "RDS: nome='" + i.ps + "' texto='" + i.rt + "' tipo='" + i.pty + "' estado='" + i.state + "' estéreo=" + i.stereo
        else "RDS indisponível: " + (if (error.isEmpty()) "aguardando leitura" else error)
    }
}
