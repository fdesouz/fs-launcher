package com.fabio.carlauncher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter

/**
 * Temperatura externa lida do carro pela central (painel CAN Hiworld). A central avisa por broadcast
 * (hcn.air.outdoor_temp, extra hcn.air.extra.outdoor_temp, em graus Celsius) so quando o valor muda.
 * O ultimo valor fica guardado (last) e a Home o mostra o tempo todo; ageMs diz ha quanto tempo ele chegou.
 * current devolve o valor so enquanto ele tiver ate 30 minutos.
 */
object LauncherCarTemp {
    private const val ACTION = "hcn.air.outdoor_temp"
    private const val EXTRA = "hcn.air.extra.outdoor_temp"
    private const val MAX_AGE_MS = 30L * 60L * 1000L
    private const val MIN_C = -40f
    private const val MAX_C = 70f

    @Volatile private var started = false
    @Volatile private var value: Float? = null
    @Volatile private var at = 0L

    @Synchronized fun start(ctx: Context) {
        if (started) return
        val app = ctx.applicationContext
        val p = app.getSharedPreferences("launcher", Context.MODE_PRIVATE)
        if (p.contains("car_temp_at")) {
            value = p.getFloat("car_temp", 0f)
            at = p.getLong("car_temp_at", 0L)
        }
        try {
            app.registerReceiver(object : BroadcastReceiver() {
                override fun onReceive(c: Context, i: Intent) { read(c, i) }
            }, IntentFilter(ACTION))
            started = true
        } catch (_: Exception) { }
    }

    private fun toTemp(v: Any?): Float? {
        val f = when (v) {
            is Number -> v.toFloat()
            is String -> v.trim().replace(',', '.').toFloatOrNull()
            else -> null
        } ?: return null
        return if (f in MIN_C..MAX_C) f else null
    }

    @Suppress("DEPRECATION")
    private fun read(ctx: Context, intent: Intent) {
        val ex = intent.extras ?: return
        var t = toTemp(ex.get(EXTRA))
        if (t == null) {
            for (k in ex.keySet()) {
                val c = toTemp(ex.get(k))
                if (c != null) { t = c; break }
            }
        }
        val f = t ?: return
        value = f
        at = System.currentTimeMillis()
        ctx.applicationContext.getSharedPreferences("launcher", Context.MODE_PRIVATE).edit()
            .putFloat("car_temp", f).putLong("car_temp_at", at).apply()
    }

    /** Ultima temperatura do carro, sem limite de idade; nulo so se nunca chegou uma leitura. */
    fun last(): Float? = value

    /** Ha quantos milissegundos chegou a ultima leitura; Long.MAX_VALUE se nunca chegou. */
    fun ageMs(): Long {
        if (value == null) return Long.MAX_VALUE
        val age = System.currentTimeMillis() - at
        return if (age < 0L) Long.MAX_VALUE else age
    }

    /** Ultima temperatura do carro, ou nulo se nunca chegou ou se tem mais de 30 minutos. */
    fun current(): Float? {
        val v = value ?: return null
        val age = System.currentTimeMillis() - at
        return if (age in 0L..MAX_AGE_MS) v else null
    }
}
