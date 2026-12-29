package com.fabio.carlauncher

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

/**
 * Avisos do carro com conselho: olha as leituras do OBD2 a cada 2 segundos (motor, bateria, CVT).
 * Um aviso so aparece depois de 10 s seguidos fora do limite e so some quando a leitura volta um pouco para dentro,
 * para nao piscar. Aparece como faixa no topo da tela (sobreposicao, mesmo com outro app na frente);
 * sem a permissao de sobreposicao, usa uma mensagem curta. No critico toca um bipe uma vez por ocorrencia.
 */
internal object LauncherAdvisor {
    private const val TICK_MS = 2000L
    private const val CONFIRM_MS = 10000L
    private const val BATTERY_GRACE_MS = 30000L

    // Motor e CVT: espelham coolantTempColor e cvtTempColor (LauncherCarPage.kt). Atencao = ambar, critico = vermelho.
    // Se mudar os limites de cor la, mude aqui tambem.
    private const val ENGINE_WARN = 101.0 // ambar acima de 100
    private const val ENGINE_CRIT = 111.0 // vermelho acima de 110
    private const val CVT_WARN = 91.0 // ambar acima de 90
    private const val CVT_CRIT = 106.0 // vermelho acima de 105
    // Bateria (sem cor nos cartoes): limites iniciais, ajustaveis depois de alguns dias de uso
    private const val BAT_LOW_WARN = 13.0
    private const val BAT_LOW_CRIT = 12.0
    private const val BAT_HIGH_WARN = 14.8
    private const val BAT_HIGH_CRIT = 15.2

    private val ids = listOf("motor", "cvt", "bat_low", "bat_high")
    private val handler = Handler(Looper.getMainLooper())
    private var started = false
    private var app: Context? = null
    private var banner: TextView? = null
    private var bannerText = ""
    private var lastToastAt = 0L
    private var runningSince = 0L
    private var demoUntil = 0L
    private val raw = HashMap<String, Int>()
    private val since = HashMap<String, Long>()
    private val shown = HashMap<String, Int>()
    private val messages = HashMap<String, String>()

    private fun prefs(c: Context) = c.getSharedPreferences("launcher", Context.MODE_PRIVATE)

    fun enabled(c: Context): Boolean = prefs(c).getBoolean("advisor_on", true)

    fun setEnabled(c: Context, on: Boolean) {
        prefs(c).edit().putBoolean("advisor_on", on).apply()
        if (!on) {
            resetState()
            hide()
        }
    }

    fun beepEnabled(c: Context): Boolean = prefs(c).getBoolean("advisor_beep", true)

    fun setBeep(c: Context, on: Boolean) {
        prefs(c).edit().putBoolean("advisor_beep", on).apply()
    }

    fun start(context: Context) {
        if (started) return
        started = true
        app = context.applicationContext
        handler.postDelayed(tick, TICK_MS)
    }

    private val tick = object : Runnable {
        override fun run() {
            try {
                evaluate()
            } catch (e: Exception) {
                app?.let { LauncherErrorLog.record(it, "Avisos do carro", e) }
            }
            handler.postDelayed(this, TICK_MS)
        }
    }

    private fun levelHigh(prev: Int, v: Double, warn: Double, crit: Double, margin: Double): Int = when {
        v >= crit || (prev == 2 && v >= crit - margin) -> 2
        v >= warn || (prev >= 1 && v >= warn - margin) -> 1
        else -> 0
    }

    private fun levelLow(prev: Int, v: Double, warn: Double, crit: Double, margin: Double): Int = when {
        v <= crit || (prev == 2 && v <= crit + margin) -> 2
        v <= warn || (prev >= 1 && v <= warn + margin) -> 1
        else -> 0
    }

    private fun track(id: String, now: Long, level: Int, warnText: String, critText: String) {
        raw[id] = level
        if (level == 0) {
            shown[id] = 0
            since[id] = 0L
            messages.remove(id)
            return
        }
        if ((shown[id] ?: 0) > level) shown[id] = level
        if ((shown[id] ?: 0) < level) {
            val s = since[id] ?: 0L
            if (s == 0L) {
                since[id] = now
            } else if (now - s >= CONFIRM_MS) {
                shown[id] = level
                since[id] = 0L
                if (level == 2) beep()
            }
        }
        val s = shown[id] ?: 0
        if (s > 0) messages[id] = if (s == 2) critText else warnText
    }

    private fun resetState() {
        raw.clear()
        since.clear()
        shown.clear()
        messages.clear()
        runningSince = 0L
    }

    private fun evaluate() {
        val c = app ?: return
        val now = SystemClock.elapsedRealtime()
        if (now < demoUntil) return
        if (!enabled(c)) {
            hide()
            return
        }
        val mgr = LauncherObdHolder.peek()
        if (mgr == null || mgr.state != LauncherObdManager.ConnectionState.CONNECTED || mgr.lastError != null) {
            resetState()
            hide()
            return
        }
        val d = mgr.latestData
        if (d.rpm >= 700) {
            if (runningSince == 0L) runningSince = now
        } else {
            runningSince = 0L
        }
        val running = runningSince != 0L && now - runningSince >= BATTERY_GRACE_MS
        val br = Locale("pt", "BR")

        if (d.coolantTempC in 1..200) {
            val t = d.coolantTempC
            track("motor", now, levelHigh(raw["motor"] ?: 0, t.toDouble(), ENGINE_WARN, ENGINE_CRIT, 3.0),
                "Motor quente: $t °C. Reduza a carga e observe.",
                "Motor muito quente: $t °C. Pare em local seguro e desligue o motor.")
        } else track("motor", now, 0, "", "")

        if (d.cvtFluidTempC in 1..200) {
            val t = d.cvtFluidTempC
            track("cvt", now, levelHigh(raw["cvt"] ?: 0, t.toDouble(), CVT_WARN, CVT_CRIT, 3.0),
                "Fluido do CVT quente: $t °C. Alivie o ritmo e confira o nível do fluido depois.",
                "CVT muito quente: $t °C. Reduza a carga agora; se continuar, pare e deixe esfriar.")
        } else track("cvt", now, 0, "", "")

        if (running && d.batteryVoltage > 5f) {
            val v = d.batteryVoltage.toDouble()
            val vs = String.format(br, "%.1f", v)
            track("bat_low", now, levelLow(raw["bat_low"] ?: 0, v, BAT_LOW_WARN, BAT_LOW_CRIT, 0.3),
                "Carga baixa: $vs V com o motor ligado. Veja correia, bornes e alternador.",
                "Bateria descarregando: $vs V. Desligue consumos e procure um mecânico.")
            track("bat_high", now, levelHigh(raw["bat_high"] ?: 0, v, BAT_HIGH_WARN, BAT_HIGH_CRIT, 0.3),
                "Tensão alta: $vs V. Suspeite do regulador do alternador.",
                "Tensão muito alta: $vs V. Risco para a bateria e os eletrônicos; procure um mecânico.")
        } else {
            track("bat_low", now, 0, "", "")
            track("bat_high", now, 0, "", "")
        }

        refreshBanner(c)
    }

    private fun refreshBanner(c: Context) {
        var level = 0
        var text = ""
        for (id in ids) {
            val l = shown[id] ?: 0
            val m = messages[id]
            if (l > level && m != null) {
                level = l
                text = m
            }
        }
        if (level == 0) hide() else show(c, text, level)
    }

    private fun show(c: Context, text: String, level: Int) {
        if (!Settings.canDrawOverlays(c)) {
            val now = SystemClock.elapsedRealtime()
            if (text != bannerText || now - lastToastAt > 60000L) {
                bannerText = text
                lastToastAt = now
                Toast.makeText(c, text, Toast.LENGTH_LONG).show()
            }
            return
        }
        val density = c.resources.displayMetrics.density
        fun dp(n: Int) = (n * density + 0.5f).toInt()
        val wm = c.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        var v = banner
        if (v == null) {
            v = TextView(c).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                setTextColor(Color.parseColor("#1B1B1B"))
                gravity = Gravity.CENTER
                setPadding(dp(22), dp(12), dp(22), dp(12))
                maxWidth = (c.resources.displayMetrics.widthPixels * 0.7f).toInt()
            }
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = dp(12)
            }
            try {
                wm.addView(v, lp)
            } catch (e: Exception) {
                Toast.makeText(c, text, Toast.LENGTH_LONG).show()
                return
            }
            banner = v
        }
        v.background = GradientDrawable().apply {
            cornerRadius = dp(18).toFloat()
            setColor(Color.parseColor(if (level == 2) "#F28B82" else "#FDD663"))
        }
        v.text = text
        bannerText = text
    }

    private fun hide() {
        val v = banner ?: run {
            bannerText = ""
            return
        }
        try {
            (v.context.getSystemService(Context.WINDOW_SERVICE) as WindowManager).removeView(v)
        } catch (_: Exception) {
        }
        banner = null
        bannerText = ""
    }

    private fun beep() {
        val c = app ?: return
        if (!beepEnabled(c)) return
        try {
            val tg = ToneGenerator(AudioManager.STREAM_ALARM, 90)
            tg.startTone(ToneGenerator.TONE_PROP_BEEP2, 500)
            handler.postDelayed({ try { tg.release() } catch (_: Exception) { } }, 900L)
        } catch (_: Exception) {
        }
    }

    /** Mostra um aviso de exemplo por 6 segundos (para ver a faixa e ouvir o bipe). */
    fun demo(c: Context) {
        val ctx = c.applicationContext
        if (app == null) app = ctx
        demoUntil = SystemClock.elapsedRealtime() + 6000L
        if (!Settings.canDrawOverlays(ctx)) {
            Toast.makeText(ctx, "Sem a permissão de sobreposição, o aviso aparece só como mensagem curta. Teste: motor muito quente.", Toast.LENGTH_LONG).show()
        } else {
            show(ctx, "Teste de aviso: assim aparece um alerta crítico do carro.", 2)
        }
        beep()
        handler.postDelayed({
            if (SystemClock.elapsedRealtime() >= demoUntil) {
                hide()
                bannerText = ""
            }
        }, 6200L)
    }
}
