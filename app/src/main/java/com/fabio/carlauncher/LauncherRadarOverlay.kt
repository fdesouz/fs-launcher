package com.fabio.carlauncher

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Cartão do radar (aviso triplo) desenhado sobre outros apps, como o mapa, quando o launcher não está na frente.
 * Precisa da permissão "Sobrepor a outros apps" e da opção ligada no menu de radares. Não recebe toques.
 */
object LauncherRadarOverlay {
    /** Ligado pela tela do launcher: enquanto ela está visível, o cartão normal dela já aparece. */
    @Volatile var launcherVisible = false
    private var view: View? = null
    private var meters: TextView? = null
    private var manager: WindowManager? = null
    private var shownSerial = 0L
    private var failedSerial = 0L

    fun enabled(c: Context): Boolean = try {
        LauncherRadarStore.prefs(c).getBoolean("overlay", false) && Settings.canDrawOverlays(c)
    } catch (_: Exception) { false }

    private fun detail(e: LauncherRadarEvent): String {
        val limit = e.point.speed
        return "${e.meters} m" + (if (limit > 0) " · limite $limit km/h" else " · limite não informado")
    }

    fun sync(c: Context, pin: LauncherRadarEvent?) {
        try {
            if (pin == null || launcherVisible || !enabled(c)) { remove(); return }
            if (view != null && shownSerial == pin.serial) { meters?.text = detail(pin); return }
            if (failedSerial == pin.serial) return
            show(c.applicationContext, pin)
        } catch (e: Exception) {
            remove()
            if (pin != null) failedSerial = pin.serial
            LauncherErrorLog.record(c, "Cartão do radar sobre outros apps", e)
        }
    }

    fun remove() {
        val v = view ?: return
        try { manager?.removeView(v) } catch (_: Exception) { }
        view = null; meters = null; manager = null; shownSerial = 0L
    }

    private fun show(app: Context, e: LauncherRadarEvent) {
        remove()
        val dm = app.resources.displayMetrics
        fun dp(v: Int) = (v * dm.density + 0.5f).toInt()
        val category = LauncherRadarStore.category(app, e.point.type)
        val title = TextView(app).apply {
            text = LauncherRadarStore.categoryName(category); textSize = 21f; setTextColor(Color.WHITE); maxLines = 2
        }
        val sub = TextView(app).apply {
            text = detail(e); textSize = 17f; setTextColor(Color.parseColor("#CBD5E1"))
        }
        val texts = LinearLayout(app).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, 0, 0)
            addView(title); addView(sub)
        }
        val row = LinearLayout(app).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(16), dp(8))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F020252D")); cornerRadius = dp(18).toFloat(); setStroke(dp(1), Color.parseColor("#64748B"))
            }
            addView(ImageView(app).apply { setImageDrawable(LauncherRadarIcon(category, e.point.speed)) }, LinearLayout.LayoutParams(dp(76), dp(76)))
            addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
        }
        @Suppress("DEPRECATION") val legacyType = WindowManager.LayoutParams.TYPE_PHONE
        val type = if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else legacyType
        val width = minOf(dp(560), (dm.widthPixels - dp(48)).coerceAtLeast(dp(300)))
        val lp = WindowManager.LayoutParams(
            width, WindowManager.LayoutParams.WRAP_CONTENT, type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START; x = dp(30); y = dp(30) }
        val wm = app.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        wm.addView(row, lp)
        view = row; meters = sub; manager = wm; shownSerial = e.serial
    }
}
