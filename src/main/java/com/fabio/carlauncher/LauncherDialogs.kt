package com.fabio.carlauncher

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.widget.EditText
import java.lang.ref.WeakReference
import java.util.WeakHashMap

object LauncherDialogs {
    private val windows = WeakHashMap<Activity, MutableList<WeakReference<AlertDialog>>>()
    fun builder(host: Activity, night: Boolean): AlertDialog.Builder = object: AlertDialog.Builder(host,
        if(night) android.R.style.Theme_Material_Dialog_Alert else android.R.style.Theme_Material_Light_Dialog_Alert) {
        override fun create(): AlertDialog {
            val dialog = super.create()
            val list = windows.getOrPut(host) { mutableListOf() }
            list.removeAll { it.get() == null }
            list.add(WeakReference(dialog))
            return dialog
        }
        override fun show(): AlertDialog = create().also { it.show() }
    }
    /** Use the dialog context, not the Activity's fixed dark theme, for input controls. */
    fun input(host: Activity, night: Boolean): EditText {
        val context=builder(host,night).context
        val density=host.resources.displayMetrics.density
        fun dp(n:Int)=(n*density+0.5f).toInt()
        val textColorValue=Color.parseColor(if(night) "#E3E7ED" else "#161B22")
        val hintColorValue=Color.parseColor(if(night) "#A9B1BC" else "#556070")
        val accent=Color.parseColor(if(night) "#A8C7FA" else "#1A5FB4")
        val border=Color.parseColor(if(night) "#64748B" else "#8996A8")
        fun shape(stroke:Int)=GradientDrawable().apply {
            setColor(Color.parseColor(if(night) "#20252D" else "#F3F5F8"))
            cornerRadius=dp(8).toFloat();setStroke(dp(2).coerceAtLeast(1),stroke)
        }
        return EditText(context).apply {
            setTextColor(textColorValue);setHintTextColor(hintColorValue);textSize=18f
            highlightColor=Color.argb(80,Color.red(accent),Color.green(accent),Color.blue(accent))
            backgroundTintList=null
            background=StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused),shape(accent))
                addState(intArrayOf(),shape(border))
            }
            setPadding(dp(12),dp(10),dp(12),dp(10))
            minimumHeight=dp(48);includeFontPadding=true
        }
    }
    fun hasOpen(host: Activity): Boolean = windows[host]?.any { it.get()?.isShowing == true } == true
    fun dismissAll(host: Activity) {
        val list = windows.remove(host)?.toList().orEmpty()
        list.forEach { try { it.get()?.dismiss() } catch (_: Exception) { } }
    }
}
