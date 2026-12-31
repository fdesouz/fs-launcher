package com.fabio.fsradio

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.StateListDrawable
import android.widget.EditText
import java.lang.ref.WeakReference
import java.util.Calendar
import java.util.TimeZone
import java.util.WeakHashMap
import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.tan

/**
 * Tema claro e escuro do FS Radio, com as mesmas cores do launcher. Modo: auto, day ou night.
 * O modo e unico: vem do arquivo de preferencias do launcher (mesmo APK), entao trocar o tema em um muda o outro.
 * A cor de destaque (ui_accent_idx) e o estilo (ui_preset) tambem sao unicos: ficam nas preferencias do launcher.
 */
object Theme {
    class Pal(
        val night: Boolean,
        val bg: Int, val card: Int, val press: Int, val border: Int,
        val accent: Int, val onAccent: Int, val text: Int, val muted: Int,
        val iconBg: Int, val divider: Int, val ripple: Int,
        val green: Int, val amber: Int, val danger: Int,
        val tick: Int, val tickMajor: Int
    )

    private fun c(s: String) = Color.parseColor(s)

    val NIGHT = Pal(
        true, c("#111418"), c("#20252D"), c("#35475C"), Color.TRANSPARENT,
        c("#A8C7FA"), c("#0B1220"), c("#E3E7ED"), c("#A9B1BC"),
        c("#2C394B"), c("#37414F"), Color.argb(45, 168, 199, 250),
        c("#81C995"), c("#FDD663"), c("#F28B82"),
        c("#4A5666"), c("#8A97A8")
    )

    val DAY = Pal(
        false, c("#EDF0F5"), c("#FFFFFF"), c("#DCE6F4"), c("#D7DEE8"),
        c("#1A5FB4"), c("#FFFFFF"), c("#161B22"), c("#556070"),
        c("#E4EDF9"), c("#CBD4E0"), Color.argb(40, 26, 95, 180),
        c("#1E7B34"), c("#B26A00"), c("#B3261E"),
        c("#9AA6B6"), c("#5E6B7C")
    )

    @Volatile var current: Pal = NIGHT
        private set

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("fsradio", Context.MODE_PRIVATE)

    /** Preferencias do launcher: guardam o modo do tema, o estilo, a cor de destaque e o nascer e o por do sol do dia. */
    private fun launcherPrefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("launcher", Context.MODE_PRIVATE)

    fun mode(ctx: Context): String = launcherPrefs(ctx).getString("ui_theme_mode", "auto") ?: "auto"

    fun setMode(ctx: Context, m: String) { launcherPrefs(ctx).edit().putString("ui_theme_mode", m).apply() }

    fun label(ctx: Context): String = when (mode(ctx)) {
        "day" -> "Claro"
        "night" -> "Escuro"
        else -> "Automático"
    }

    // ------------------------------------------------------------------ estilo (mesma tabela do launcher)

    // Ordem: fundo, cartao, cartao apertado, borda (vazio = sem borda), destaque, texto, texto apagado, midia, fundo do icone, divisoria.
    private val PRESET_NIGHT = arrayOf<Array<String>?>(
        null,
        arrayOf("#15171A", "#1F2227", "#2E343C", "#2A2F36", "#9DB4D0", "#E6E8EB", "#9AA1AA", "#1B1E22", "#2B333D", "#30353C"),
        arrayOf("#121315", "#2A2D31", "#3A3E44", "", "#8AB4F8", "#E8EAED", "#9AA0A6", "#25282C", "#2F3C55", "#3C4043"),
        arrayOf("#0A0A0B", "#17171A", "#2A2418", "#26231F", "#FFB74D", "#ECE7DF", "#A8A196", "#131316", "#2A2216", "#2D2B28")
    )
    private val PRESET_DAY = arrayOf<Array<String>?>(
        null,
        arrayOf("#ECEEF1", "#FFFFFF", "#E1E6EC", "#D9DDE2", "#3F5F8A", "#1B1F24", "#5A6470", "#FFFFFF", "#E6ECF3", "#D0D5DB"),
        arrayOf("#F1F3F4", "#FFFFFF", "#E8EAED", "#DADCE0", "#1A73E8", "#202124", "#5F6368", "#FFFFFF", "#E8F0FE", "#DADCE0"),
        arrayOf("#F6F1E8", "#FFFFFF", "#F0E6D5", "#E4DACB", "#C25E00", "#211C14", "#6B6254", "#FFFFFF", "#FBEBD3", "#E0D6C5")
    )

    private fun pc(s: String): Int = if (s.isEmpty()) Color.TRANSPARENT else Color.parseColor(s)

    private fun presetIndex(ctx: Context): Int = launcherPrefs(ctx).getInt("ui_preset", 0).coerceIn(0, PRESET_NIGHT.size - 1)

    /** Aplica o estilo escolhido sobre a paleta base; o Padrao devolve a base sem mudanca. */
    private fun withPreset(ctx: Context, base: Pal): Pal {
        val pv = (if (base.night) PRESET_NIGHT else PRESET_DAY)[presetIndex(ctx)] ?: return base
        val a = pc(pv[4])
        return Pal(
            base.night, pc(pv[0]), pc(pv[1]), pc(pv[2]), pc(pv[3]),
            a, base.onAccent, pc(pv[5]), pc(pv[6]),
            pc(pv[8]), pc(pv[9]),
            Color.argb(if (base.night) 45 else 40, Color.red(a), Color.green(a), Color.blue(a)),
            base.green, base.amber, base.danger, base.tick, base.tickMajor
        )
    }

    // ------------------------------------------------------------------ cor de destaque

    private val ACCENT_NAMES = arrayOf("Padrão do estilo", "Verde", "Laranja", "Vermelho", "Roxo")
    private val ACCENT_NIGHT = arrayOf(null, "#81C995", "#FFB74D", "#F28B82", "#D0BCFF")
    private val ACCENT_DAY = arrayOf(null, "#1E7B34", "#C25E00", "#B3261E", "#6750A4")

    /** Cor unica: vem do launcher; sem a chave la, usa a que o radio ja tinha guardado. */
    fun accentIndex(ctx: Context): Int {
        val lp = launcherPrefs(ctx)
        val i = if (lp.contains("ui_accent_idx")) lp.getInt("ui_accent_idx", 0) else prefs(ctx).getInt("ui_accent", 0)
        return i.coerceIn(0, ACCENT_NAMES.size - 1)
    }

    fun accentLabel(ctx: Context): String = ACCENT_NAMES[accentIndex(ctx)]

    fun setAccent(ctx: Context, index: Int) { launcherPrefs(ctx).edit().putInt("ui_accent_idx", index).apply() }

    /** Mistura a com b: t = 0 fica em a, t = 1 fica em b. */
    fun mix(a: Int, b: Int, t: Float): Int = Color.argb(
        (Color.alpha(a) + (Color.alpha(b) - Color.alpha(a)) * t).roundToInt(),
        (Color.red(a) + (Color.red(b) - Color.red(a)) * t).roundToInt(),
        (Color.green(a) + (Color.green(b) - Color.green(a)) * t).roundToInt(),
        (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).roundToInt()
    )

    private fun withAccent(base: Pal, index: Int): Pal {
        val hex = (if (base.night) ACCENT_NIGHT else ACCENT_DAY)[index] ?: return base
        val a = c(hex)
        return Pal(
            base.night, base.bg, base.card, base.press, base.border,
            a, if (base.night) c("#0B1220") else Color.WHITE, base.text, base.muted,
            mix(base.card, a, 0.22f), base.divider,
            Color.argb(if (base.night) 45 else 40, Color.red(a), Color.green(a), Color.blue(a)),
            base.green, base.amber, base.danger, base.tick, base.tickMajor
        )
    }

    private fun norm(x: Int) = ((x % 1440) + 1440) % 1440

    /** Nascer e por do sol em minutos do dia, pela localizacao (formula NOAA simplificada). */
    private fun sunMinutes(lat: Double, lon: Double): IntArray? {
        val cal = Calendar.getInstance()
        val n = cal.get(Calendar.DAY_OF_YEAR)
        val g = 2.0 * PI / 365.0 * (n - 1)
        val eq = 229.18 * (0.000075 + 0.001868 * cos(g) - 0.032077 * sin(g) - 0.014615 * cos(2 * g) - 0.040849 * sin(2 * g))
        val decl = 0.006918 - 0.399912 * cos(g) + 0.070257 * sin(g) - 0.006758 * cos(2 * g) + 0.000907 * sin(2 * g) -
            0.002697 * cos(3 * g) + 0.00148 * sin(3 * g)
        val latR = Math.toRadians(lat)
        val cosH = cos(Math.toRadians(90.833)) / (cos(latR) * cos(decl)) - tan(latR) * tan(decl)
        if (cosH < -1.0 || cosH > 1.0) return null
        val ha = Math.toDegrees(acos(cosH))
        val off = TimeZone.getDefault().getOffset(cal.timeInMillis) / 60000
        val rise = norm((720 - 4 * (lon + ha) - eq + off).roundToInt())
        val set = norm((720 - 4 * (lon - ha) - eq + off).roundToInt())
        return intArrayOf(rise, set)
    }

    fun computeNight(ctx: Context): Boolean = when (mode(ctx)) {
        "day" -> false
        "night" -> true
        else -> {
            val cal = Calendar.getInstance()
            val now = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
            var rise = 6 * 60
            var set = 18 * 60
            val lp = launcherPrefs(ctx)
            if (lp.contains("sun_rise_min") && lp.contains("sun_set_min")) {
                // Mesmo horario que o launcher usa, para os dois trocarem juntos.
                rise = lp.getInt("sun_rise_min", rise)
                set = lp.getInt("sun_set_min", set)
            } else {
                val loc = StationNames.location(ctx)
                if (loc != null) {
                    val s = try { sunMinutes(loc.latitude, loc.longitude) } catch (_: Exception) { null }
                    if (s != null && s[0] < s[1]) { rise = s[0]; set = s[1] }
                }
            }
            now < rise || now >= set
        }
    }

    /** Escolhe a paleta do momento; chamar no onCreate de cada tela, antes de montar as views. */
    fun init(ctx: Context): Pal {
        Fonts.install(ctx)
        val base = if (computeNight(ctx)) NIGHT else DAY
        current = withAccent(withPreset(ctx, base), accentIndex(ctx))
        return current
    }

    // ------------------------------------------------------------------ janelas

    private val windows = WeakHashMap<Activity, MutableList<WeakReference<AlertDialog>>>()

    fun builder(host: Activity): AlertDialog.Builder = object : AlertDialog.Builder(
        host,
        if (current.night) android.R.style.Theme_Material_Dialog_Alert else android.R.style.Theme_Material_Light_Dialog_Alert
    ) {
        override fun create(): AlertDialog {
            val dialog = super.create()
            if (presetIndex(host) > 0) {
                // Com um estilo ativo, o fundo do dialogo usa a cor do cartao (com a mesma margem do dialogo padrao).
                val density = host.resources.displayMetrics.density
                // Le a cor fora do apply: dentro dele, current seria Drawable.getCurrent().
                val cardColor = Theme.current.card
                val shape = GradientDrawable().apply { setColor(cardColor); cornerRadius = 20f * density }
                dialog.window?.setBackgroundDrawable(InsetDrawable(shape, (16f * density).toInt()))
            }
            val list = windows.getOrPut(host) { mutableListOf() }
            list.removeAll { it.get() == null }
            list.add(WeakReference(dialog))
            return dialog
        }

        override fun show(): AlertDialog = create().also { it.show() }
    }

    fun hasOpen(host: Activity): Boolean = windows[host]?.any { it.get()?.isShowing == true } == true

    fun input(host: Activity, hint: String, type: Int, text: String = ""): EditText {
        val ctx = builder(host).context
        val p = current
        val d = host.resources.displayMetrics.density
        fun dp(n: Int) = (n * d + 0.5f).toInt()
        val border = if (p.night) c("#64748B") else c("#8996A8")
        val fill = if (presetIndex(host) > 0) p.card else if (p.night) c("#20252D") else c("#F3F5F8")
        fun shape(stroke: Int) = GradientDrawable().apply {
            setColor(fill)
            cornerRadius = dp(8).toFloat()
            setStroke(dp(2).coerceAtLeast(1), stroke)
        }
        return EditText(ctx).apply {
            this.hint = hint
            inputType = type
            setSingleLine()
            setText(text)
            setTextColor(p.text)
            setHintTextColor(p.muted)
            textSize = 18f
            highlightColor = Color.argb(80, Color.red(p.accent), Color.green(p.accent), Color.blue(p.accent))
            backgroundTintList = null
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), shape(p.accent))
                addState(intArrayOf(), shape(border))
            }
            setPadding(dp(12), dp(10), dp(12), dp(10))
            minimumHeight = dp(48)
            selectAll()
        }
    }

    fun showChooser(host: Activity, onChanged: () -> Unit) {
        val modes = arrayOf("auto", "day", "night")
        val names = arrayOf("Automático (nascer e pôr do sol)", "Sempre claro", "Sempre escuro")
        val cur = modes.indexOf(mode(host)).coerceAtLeast(0)
        builder(host).setTitle("Tema")
            .setSingleChoiceItems(names, cur) { d, which ->
                d.dismiss()
                setMode(host, modes[which])
                onChanged()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    fun showAccentChooser(host: Activity, onChanged: () -> Unit) {
        builder(host).setTitle("Cor de destaque")
            .setSingleChoiceItems(ACCENT_NAMES, accentIndex(host)) { d, which ->
                d.dismiss()
                setAccent(host, which)
                onChanged()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }
}
