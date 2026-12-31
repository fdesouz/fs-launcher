package com.fabio.carlauncher

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.PixelFormat
import android.hardware.input.InputManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import kotlin.math.abs

/**
 * Escurecimento global: camada preta/ambar translucida por cima de todos os apps (porte do FS-Dimmer).
 * Nao altera o brilho real da tela. Precisa da permissao "Sobrepor a outros apps".
 *
 * A transparencia fica na propria janela (LayoutParams.alpha), nao na view: o Android 12+ decide se deixa os
 * toques passarem pela camada olhando a opacidade da janela, e bloqueia acima de 0,8. A camada so existe
 * enquanto a intensidade for maior que zero.
 *
 * Opcao "tocar na tela desliga o filtro por 5 s": telas do sistema (Play Protect, instalador) recusam toques
 * quando ha qualquer camada por cima. Uma janela invisivel de 1 pixel avisa de qualquer toque; a camada sai
 * na hora e volta 5 s depois do ultimo toque.
 */
class LauncherDimService : Service() {
    companion object {
        const val ACT_REOPEN = "com.fabio.carlauncher.DIM_REOPEN"
        private const val CHANNEL = "launcher_global_dim"
        private const val NOTIFICATION_ID = 915
        private const val TOUCH_PAUSE_MS = 5000L
    }

    private lateinit var wm: WindowManager
    private var dim: View? = null
    private var dimLp: WindowManager.LayoutParams? = null
    private var fab: LauncherDimFab? = null
    private var menu: View? = null
    private var watcher: View? = null
    private var anim: ValueAnimator? = null
    private var curAlpha = 0f
    private var fast = false
    private var permLost = false
    private var touchPaused = false
    private val h = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() { refreshDim(); h.postDelayed(this, 30_000) }
    }
    private val reopen = Runnable { refreshDim() }
    private val menuTimeout = Runnable { removeMenu() }
    private val touchResume = Runnable { touchPaused = false; refreshDim() }
    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> h.post { refreshDim() } }

    private fun dp(x: Int) = (x * resources.displayMetrics.density).toInt()

    /** Maior opacidade que o sistema aceita numa camada que deixa os toques passarem (0,8 no Android 12+). */
    private fun maxOpacity(): Float {
        if (Build.VERSION.SDK_INT < 31) return 1f
        return try {
            (getSystemService(Context.INPUT_SERVICE) as InputManager).maximumObscuringOpacityForTouch.coerceAtMost(0.8f)
        } catch (_: Exception) {
            0.8f
        }
    }

    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        LauncherGlobalDim.running = true
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        startForeground(NOTIFICATION_ID, notif(false))
        getSharedPreferences(LauncherDimPrefs.FILE, Context.MODE_PRIVATE).registerOnSharedPreferenceChangeListener(prefListener)
    }

    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int {
        if (i?.action == ACT_REOPEN) {
            h.removeCallbacks(reopen)
            LauncherDimPrefs(this).hiddenUntil = 0L
            post(notif(false))
        }
        h.removeCallbacks(tick); h.post(tick)
        return START_STICKY
    }

    private fun refreshDim() {
        val p = LauncherDimPrefs(this)
        if (!p.enabled) { stopSelf(); return }
        if (!Settings.canDrawOverlays(this)) {
            removeAll()
            if (!permLost) { permLost = true; post(notif(true)) }
            return
        }
        if (permLost) { permLost = false; post(notif(false)) }

        if (p.touchPause) {
            if (watcher == null) {
                addWatcher()
                // O botao flutuante precisa ficar acima da janela que escuta os toques.
                removeFab()
            }
        } else {
            removeWatcher()
            if (touchPaused) { touchPaused = false; h.removeCallbacks(touchResume) }
        }

        val target = (p.level() / 100f).coerceIn(0f, maxOpacity())
        if (touchPaused) {
            anim?.cancel()
            removeDim()
        } else if (target < 0.004f && curAlpha < 0.004f) {
            anim?.cancel()
            removeDim()
        } else {
            if (dim == null) addDim()
            dim?.setBackgroundColor(p.tint())
            animateTo(target)
        }

        if (p.fab) {
            if (p.isFabHidden()) {
                removeFab()
            } else {
                if (p.hiddenUntil != 0L) {
                    p.hiddenUntil = 0L
                    post(notif(false))
                }
                val f = fab ?: addFab(p)
                val n = p.isNightNow()
                f.night = n
                f.baseAlpha = if (n) 0.55f else 0.9f
                f.setAutoDock(p.dock)
            }
        } else removeFab()
    }

    /** Chamado por qualquer toque na tela (janela invisivel): tira a camada e agenda a volta. */
    private fun onScreenTouch() {
        if (fast) return
        if (!LauncherDimPrefs(this).touchPause) return
        h.removeCallbacks(touchResume)
        if (!touchPaused) {
            touchPaused = true
            anim?.cancel()
            removeDim()
        }
        h.postDelayed(touchResume, TOUCH_PAUSE_MS)
    }

    private fun addWatcher() {
        val v = View(this)
        v.setOnTouchListener { _, e ->
            if (e.action == MotionEvent.ACTION_OUTSIDE) onScreenTouch()
            false
        }
        val lp = WindowManager.LayoutParams(
            1, 1,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START }
        try {
            wm.addView(v, lp)
            watcher = v
        } catch (e: Exception) {
            LauncherErrorLog.record(this, "Escurecimento: janela de toque", e)
        }
    }

    private fun removeWatcher() {
        watcher?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        watcher = null
    }

    private fun hideFab(minutes: Int) {
        val p = LauncherDimPrefs(this)
        removeMenu()
        p.hiddenUntil = if (minutes <= 0) Long.MAX_VALUE else System.currentTimeMillis() + minutes * 60_000L
        removeFab()
        post(notif(false))
        h.removeCallbacks(reopen)
        if (minutes > 0) h.postDelayed(reopen, minutes * 60_000L)
    }

    private fun setWindowAlpha(a: Float) {
        curAlpha = a
        val v = dim ?: return
        val lp = dimLp ?: return
        lp.alpha = a
        try { wm.updateViewLayout(v, lp) } catch (_: Exception) {}
    }

    private fun animateTo(t: Float) {
        if (abs(t - curAlpha) < 0.002f) {
            if (t < 0.004f) removeDim()
            return
        }
        anim?.cancel()
        val a = ValueAnimator.ofFloat(curAlpha, t)
        a.duration = if (fast) 120 else 600
        a.addUpdateListener { setWindowAlpha(it.animatedValue as Float) }
        a.addListener(object : AnimatorListenerAdapter() {
            private var cancelled = false
            override fun onAnimationCancel(animation: Animator) { cancelled = true }
            override fun onAnimationEnd(animation: Animator) {
                if (!cancelled && t < 0.004f) removeDim()
            }
        })
        anim = a
        a.start()
    }

    private fun toggle() {
        val p = LauncherDimPrefs(this)
        val showingNight = p.isNightNow()
        p.mode = 0
        p.night = !showingNight
        refreshDim()
    }

    /** Traz o launcher para frente e pede que ele abra o menu de escurecimento. */
    private fun openLauncherSettings() {
        removeMenu()
        LauncherDimRequest.send(this)
        try {
            startActivity(
                Intent(this, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            )
        } catch (e: Exception) {
            LauncherErrorLog.record(this, "Abrir configuracoes do escurecimento", e)
        }
    }

    private fun addDim() {
        val v = View(this).apply { setBackgroundColor(Color.BLACK) }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        lp.alpha = curAlpha
        wm.addView(v, lp)
        dim = v
        dimLp = lp
    }

    private fun removeDim() {
        dim?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        dim = null
        dimLp = null
        curAlpha = 0f
    }

    private fun addFab(p: LauncherDimPrefs): LauncherDimFab {
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = if (p.fabX >= 0) p.fabX else dp(16)
            y = if (p.fabY >= 0) p.fabY else dp(120)
        }
        val cb = object : LauncherDimFab.Callbacks {
            override fun onTap() = toggle()

            override fun onAdjustStart(): Int {
                val q = LauncherDimPrefs(this@LauncherDimService)
                val n = q.isNightNow()
                q.mode = 0; q.night = n
                fast = true
                return if (n) q.nightPct else q.dayPct
            }

            override fun onAdjust(pct: Int) {
                val q = LauncherDimPrefs(this@LauncherDimService)
                if (q.night) q.nightPct = pct else q.dayPct = pct
                refreshDim()
            }

            override fun onAdjustEnd() { fast = false }

            override fun onMoved(x: Int, y: Int) {
                val q = LauncherDimPrefs(this@LauncherDimService)
                q.fabX = x; q.fabY = y
            }

            override fun onMenu(x: Int, y: Int) = showMenu(x, y)

            override fun onSettings() = openLauncherSettings()
        }
        val f = LauncherDimFab(this, wm, lp, cb)
        wm.addView(f, lp)
        fab = f
        return f
    }

    private fun showMenu(fx: Int, fy: Int) {
        val p = LauncherDimPrefs(this)
        if (!p.closeEnabled) return
        removeMenu()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xF2111827.toInt())
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        fun btn(t: String, a: () -> Unit): Button {
            val b = Button(this)
            b.text = t
            b.isAllCaps = false
            b.setOnClickListener { removeMenu(); a() }
            return b
        }
        box.addView(btn("Fechar por ${p.closeMinutes} min") { hideFab(p.closeMinutes) })
        box.addView(btn("Fechar até reabrir") { hideFab(0) })
        box.addView(btn("Cancelar") { })
        box.setOnTouchListener { _, e ->
            if (e.action == MotionEvent.ACTION_OUTSIDE) removeMenu()
            false
        }
        val dm = resources.displayMetrics
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = fx.coerceIn(0, maxOf(0, dm.widthPixels - dp(230)))
            y = (fy + dp(76)).coerceIn(0, maxOf(0, dm.heightPixels - dp(220)))
        }
        wm.addView(box, lp)
        menu = box
        h.postDelayed(menuTimeout, 7000)
    }

    private fun removeMenu() {
        h.removeCallbacks(menuTimeout)
        menu?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        menu = null
    }

    private fun removeFab() {
        fab?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        fab = null
    }

    private fun removeAll() {
        anim?.cancel()
        removeMenu()
        removeFab()
        removeWatcher()
        removeDim()
    }

    private fun post(n: Notification) =
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIFICATION_ID, n)

    private fun notif(lost: Boolean): Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Escurecimento da tela", NotificationManager.IMPORTANCE_LOW))
        val pi = PendingIntent.getActivity(this, 915, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val hidden = LauncherDimPrefs(this).isFabHidden()
        val b = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_day)
            .setContentTitle(if (lost) "Permissão de sobreposição perdida" else "Escurecimento ativo")
            .setContentText(
                when {
                    lost -> "Conceda Sobrepor a outros apps ao FS-Launcher"
                    hidden -> "Botão fechado"
                    else -> "Escurecendo a tela em todos os apps"
                }
            )
            .setContentIntent(pi)
            .setOngoing(true)
        if (hidden && !lost) {
            val ri = PendingIntent.getService(
                this, 916, Intent(this, LauncherDimService::class.java).setAction(ACT_REOPEN), PendingIntent.FLAG_IMMUTABLE
            )
            b.addAction(android.R.drawable.ic_menu_revert, "Reabrir botão", ri)
        }
        return b.build()
    }

    override fun onDestroy() {
        LauncherGlobalDim.running = false
        h.removeCallbacks(tick)
        h.removeCallbacks(reopen)
        h.removeCallbacks(touchResume)
        try { getSharedPreferences(LauncherDimPrefs.FILE, Context.MODE_PRIVATE).unregisterOnSharedPreferenceChangeListener(prefListener) } catch (_: Exception) {}
        removeAll()
        super.onDestroy()
    }
}
