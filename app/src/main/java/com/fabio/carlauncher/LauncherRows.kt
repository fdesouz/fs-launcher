package com.fabio.carlauncher

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView

/** Linhas de menu: chave liga/desliga para opções de duas escolhas e linha de navegação para as demais. */
object LauncherRows {
    private var current: AlertDialog? = null

    private fun dp(a: Activity, v: Int) = (v * a.resources.displayMetrics.density + 0.5f).toInt()
    // Com as cores ativas do launcher (no Padrão são os mesmos tons de sempre); sem elas, os tons fixos.
    private fun mainColor(night: Boolean) = if (LauncherColors.ready) LauncherColors.text else Color.parseColor(if (night) "#E3E7ED" else "#161B22")
    private fun mutedColor(night: Boolean) = if (LauncherColors.ready) LauncherColors.muted else Color.parseColor(if (night) "#A9B1BC" else "#556070")

    private fun ripple(a: Activity): Drawable? {
        val tv = TypedValue()
        return if (a.theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)) a.getDrawable(tv.resourceId) else null
    }

    private fun setSub(view: TextView, text: String?) {
        view.text = text ?: ""
        view.visibility = if (text.isNullOrEmpty()) View.GONE else View.VISIBLE
    }

    private fun labels(a: Activity, night: Boolean, label: String, sub: String?, subView: TextView): LinearLayout {
        subView.textSize = 14f
        subView.setTextColor(mutedColor(night))
        setSub(subView, sub)
        return LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(a).apply { text = label; textSize = 18f; setTextColor(mainColor(night)) })
            addView(subView)
        }
    }

    /** Chave liga/desliga. onChange recebe o novo estado e devolve o texto pequeno atualizado (ou null). */
    fun toggle(a: Activity, night: Boolean, label: String, sub: String?, checked: Boolean, onChange: (Boolean) -> String?): View {
        val subView = TextView(a)
        val sw = Switch(a).apply {
            isChecked = checked
            setOnCheckedChangeListener { _, on -> setSub(subView, onChange(on)) }
        }
        return LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(a, 24), dp(a, 14), dp(a, 24), dp(a, 14))
            background = ripple(a)
            isClickable = true
            setOnClickListener { sw.toggle() }
            addView(labels(a, night, label, sub, subView), LinearLayout.LayoutParams(0, -2, 1f))
            addView(sw)
        }
    }

    /** Linha que abre outro menu ou diálogo. Fecha o menu atual antes de executar a ação. */
    fun nav(a: Activity, night: Boolean, label: String, sub: String? = null, onClick: () -> Unit): View {
        return LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(a, 24), dp(a, 14), dp(a, 24), dp(a, 14))
            background = ripple(a)
            isClickable = true
            setOnClickListener {
                current?.dismiss()
                onClick()
            }
            addView(labels(a, night, label, sub, TextView(a)), LinearLayout.LayoutParams(0, -2, 1f))
            addView(TextView(a).apply { text = "›"; textSize = 22f; setTextColor(mutedColor(night)) })
        }
    }

    fun show(a: Activity, night: Boolean, title: String?, header: View?, rows: List<View>, onDismiss: (() -> Unit)? = null): AlertDialog {
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        if (header != null) box.addView(header)
        else if (title != null) box.addView(TextView(a).apply {
            text = title; textSize = 20f; setTextColor(mainColor(night))
            setPadding(dp(a, 24), dp(a, 18), dp(a, 24), dp(a, 8))
        })
        rows.forEach { box.addView(it, LinearLayout.LayoutParams(-1, -2)) }
        val dialog = LauncherDialogs.builder(a, night)
            .setView(ScrollView(a).apply { addView(box) })
            .setPositiveButton("Fechar", null)
            .create()
        dialog.setOnDismissListener {
            if (current === dialog) current = null
            onDismiss?.invoke()
        }
        current = dialog
        dialog.show()
        return dialog
    }
}
