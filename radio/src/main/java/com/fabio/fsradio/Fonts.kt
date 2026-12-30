package com.fabio.fsradio

import android.app.Activity
import android.app.Application
import android.content.Context
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import java.io.File
import java.util.WeakHashMap

/**
 * Usa no radio a mesma fonte do launcher (mesmo APK): le ui_font e ui_weight das preferencias do launcher e carrega
 * o arquivo launcher_fonts/<slot>.ttf da pasta interna. Se o arquivo faltar ou falhar, usa a sans-serif padrao.
 * Aplica em todos os TextView de cada tela do radio; textos que ja eram negrito continuam negrito.
 * Nao alcanca textos desenhados em Paint nem as caixas de dialogo.
 */
object Fonts {
    private var installed = false
    private var key = ""
    private var normal: Typeface = Typeface.SANS_SERIF
    private var bold: Typeface = Typeface.DEFAULT_BOLD
    private val hooked = WeakHashMap<Activity, Boolean>()

    private fun style(base: Typeface, w: Int): Typeface =
        if (Build.VERSION.SDK_INT >= 28) Typeface.create(base, w, false)
        else Typeface.create(base, if (w >= 600) Typeface.BOLD else Typeface.NORMAL)

    @Synchronized private fun load(ctx: Context) {
        val app = ctx.applicationContext
        val p = app.getSharedPreferences("launcher", Context.MODE_PRIVATE)
        val slot = p.getString("ui_font", "system") ?: "system"
        val weight = p.getInt("ui_weight", 400)
        val file = File(app.filesDir, "launcher_fonts/" + slot + ".ttf")
        val usable = slot != "system" && file.isFile
        val k = slot + "|" + weight + "|" + (if (usable) file.lastModified() + file.length() else 0L)
        if (k == key) return
        val base = try {
            if (usable) Typeface.createFromFile(file) else Typeface.SANS_SERIF
        } catch (_: Exception) { Typeface.SANS_SERIF }
        normal = style(base, weight)
        bold = style(base, if (weight > 700) weight else 700)
        key = k
    }

    private fun applyTo(v: View) {
        if (v is TextView) {
            val cur = v.typeface
            if (cur !== normal && cur !== bold) {
                v.typeface = if (cur != null && cur.isBold) bold else normal
            }
        }
        if (v is ViewGroup) for (i in 0 until v.childCount) applyTo(v.getChildAt(i))
    }

    private fun hook(a: Activity) {
        synchronized(hooked) {
            if (hooked.containsKey(a)) return
            hooked[a] = true
        }
        val decor = a.window.decorView
        fun run() {
            try {
                load(a)
                applyTo(decor)
            } catch (_: Throwable) { }
        }
        run()
        decor.viewTreeObserver.addOnGlobalLayoutListener { run() }
    }

    /** Registra uma unica vez; chamado por Theme.init. */
    fun install(ctx: Context) {
        val app = ctx.applicationContext as? Application ?: return
        synchronized(this) {
            if (installed) return
            installed = true
        }
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                if (activity.javaClass.name.startsWith("com.fabio.fsradio")) hook(activity)
            }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) { }
            override fun onActivityResumed(activity: Activity) { }
            override fun onActivityPaused(activity: Activity) { }
            override fun onActivityStopped(activity: Activity) { }
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) { }
            override fun onActivityDestroyed(activity: Activity) { }
        })
    }
}
