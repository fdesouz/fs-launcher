package com.fabio.carlauncher

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/** Bipe quando a velocidade fica acima do limite configurado. */
object LauncherSpeedAlert {
    private val h = Handler(Looper.getMainLooper())
    private var pool: SoundPool? = null
    private var beepId = 0
    private var ready = false
    private var pending = false
    private var lastBeepAt = 0L
    private var wasOver = false

    private fun prefs(c: Context) = c.getSharedPreferences("launcher_speed", Context.MODE_PRIVATE)

    fun enabled(c: Context): Boolean = prefs(c).getBoolean("overspeed_sound", true)

    fun setEnabled(c: Context, value: Boolean) {
        prefs(c).edit().putBoolean("overspeed_sound", value).apply()
    }

    fun margin(c: Context): Int = prefs(c).getInt("overspeed_margin", 5).coerceIn(1, 50)

    fun setMargin(c: Context, value: Int) {
        prefs(c).edit().putInt("overspeed_margin", value.coerceIn(1, 50)).apply()
    }

    fun check(context: Context, speedKmh: Float, limit: Int) {
        val over = limit in 20..250 && speedKmh.isFinite() && speedKmh >= 0f &&
            speedKmh >= limit + margin(context)
        if (!over) {
            wasOver = false
            return
        }
        if (!enabled(context)) return
        val now = SystemClock.elapsedRealtime()
        if (!wasOver || now - lastBeepAt >= 15_000L) {
            play(context)
            lastBeepAt = now
        }
        wasOver = true
    }

    private fun play(context: Context) {
        val app = context.applicationContext
        if (Looper.myLooper() != Looper.getMainLooper()) {
            h.post { play(app) }
            return
        }
        if (pool == null) {
            try {
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION_EVENT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                val created = SoundPool.Builder().setMaxStreams(1).setAudioAttributes(attrs).build()
                created.setOnLoadCompleteListener { source, id, status ->
                    h.post {
                        if (pool === source) {
                            ready = status == 0
                            if (ready && pending) {
                                pending = false
                                playNow(app)
                            }
                        }
                    }
                }
                pool = created
                ready = false
                beepId = created.load(app, R.raw.radar_beep_1, 1)
            } catch (e: Exception) {
                LauncherErrorLog.record(app, "Inicialização do aviso de excesso", e)
                return
            }
        }
        if (ready) playNow(app) else pending = true
    }

    private fun playNow(context: Context) {
        try {
            val volume = 0.8f
            val stream = pool?.play(beepId, volume, volume, 1, 0, 1f) ?: 0
            if (stream == 0) {
                LauncherErrorLog.record(
                    context,
                    "Aviso de excesso",
                    IllegalStateException("SoundPool recusou a reprodução")
                )
            }
        } catch (e: Exception) {
            LauncherErrorLog.record(context, "Aviso de excesso", e)
        }
    }
}
