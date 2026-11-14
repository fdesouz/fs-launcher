package com.fabio.carlauncher

import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import kotlin.math.roundToInt

/** Compact local-dimmer control. Animation changes drawing only, never layout height. */
class LauncherBrightnessBar(host: Activity, private val night: () -> Boolean): View(host) {
    private val p=host.getSharedPreferences("launcher_dimmer",Context.MODE_PRIVATE)
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap=Paint.Cap.ROUND }
    private var expansion=0f
    private var animator: ValueAnimator?=null
    private var pointer=-1
    private var visibleProgress=70
    private val collapse=Runnable { animateExpansion(0f) }
    private val changed=SharedPreferences.OnSharedPreferenceChangeListener { _,_->sync() }
    private fun dp(n:Float)=n*resources.displayMetrics.density
    init {
        isClickable=true;isFocusable=true
        importantForAccessibility=IMPORTANT_FOR_ACCESSIBILITY_YES
        sync()
    }
    private fun animateExpansion(target:Float) {
        animator?.cancel()
        animator=ValueAnimator.ofFloat(expansion,target).apply {
            duration=150L
            addUpdateListener { expansion=it.animatedValue as Float;invalidate() }
            start()
        }
    }
    private fun active() { removeCallbacks(collapse);animateExpansion(1f) }
    private fun finish() {
        pointer=-1
        parent?.requestDisallowInterceptTouchEvent(false)
        removeCallbacks(collapse);postDelayed(collapse,1000L)
    }
    private fun sync() {
        visibility=if(p.getBoolean("quick_bar",true))VISIBLE else GONE
        val mode=p.getString("mode","auto")
        val intensity=if(mode=="manual" || (mode=="auto" && night()))p.getInt("intensity",20).coerceIn(0,70) else 0
        visibleProgress=70-intensity
        contentDescription="Luminosidade da launcher. Filtro: $intensity por cento. Ajustar ativa o modo manual."
        if(visibility==GONE) { pointer=-1;removeCallbacks(collapse);animator?.cancel();expansion=0f;parent?.requestDisallowInterceptTouchEvent(false) }
        invalidate()
    }
    private fun setProgress(value:Int) {
        val level=value.coerceIn(0,70)
        if(p.getString("mode","auto")!="manual" || p.getInt("intensity",20)!=70-level)
            p.edit().putString("mode","manual").putInt("intensity",70-level).apply()
        sync()
    }
    private fun updateAt(x:Float) {
        val margin=dp(12f)
        val length=(width-2*margin).coerceAtLeast(1f)
        setProgress((((x-margin)/length).coerceIn(0f,1f)*70).roundToInt())
    }
    override fun onMeasure(widthMeasureSpec:Int,heightMeasureSpec:Int) {
        setMeasuredDimension(resolveSize(dp(180f).roundToInt(),widthMeasureSpec),resolveSize(dp(28f).roundToInt(),heightMeasureSpec))
    }
    override fun onDraw(canvas:Canvas) {
        super.onDraw(canvas)
        val left=dp(12f);val right=(width-dp(12f)).coerceAtLeast(left+1f);val y=height/2f
        val accent=Color.parseColor(if(night())"#A8C7FA" else "#1A5FB4")
        paint.style=Paint.Style.STROKE
        paint.strokeWidth=dp(1.5f+2.5f*expansion)
        paint.color=Color.argb((35+35*expansion).roundToInt(),Color.red(accent),Color.green(accent),Color.blue(accent))
        canvas.drawLine(left,y,right,y,paint)
        val x=left+(right-left)*visibleProgress/70f
        paint.color=Color.argb((115+100*expansion).roundToInt(),Color.red(accent),Color.green(accent),Color.blue(accent))
        canvas.drawLine(left,y,x,y,paint)
        if(expansion>0.01f) {
            paint.style=Paint.Style.FILL
            paint.color=Color.argb((245*expansion).roundToInt(),Color.red(accent),Color.green(accent),Color.blue(accent))
            canvas.drawCircle(x,y,dp(6.5f)*expansion,paint)
        }

        paint.style=Paint.Style.STROKE
        paint.strokeWidth=dp(1.6f)
        paint.strokeCap=Paint.Cap.ROUND
        paint.color=Color.argb(190,Color.red(accent),Color.green(accent),Color.blue(accent))
        val symbol=dp(4f)
        canvas.drawLine(left-dp(9f),y,left-dp(9f)+symbol,y,paint)
        val plusX=right+dp(9f)
        canvas.drawLine(plusX-symbol,y,plusX+symbol,y,paint)
        canvas.drawLine(plusX,y-symbol,plusX,y+symbol,paint)
    }
    override fun onTouchEvent(event:MotionEvent):Boolean {
        if(!isEnabled)return false
        when(event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pointer=event.getPointerId(0);parent?.requestDisallowInterceptTouchEvent(true)
                active();updateAt(event.x);return true
            }
            MotionEvent.ACTION_MOVE -> {
                if(pointer<0)return true
                val index=event.findPointerIndex(pointer)
                if(index>=0)updateAt(event.getX(index)) else finish()
                return true
            }
            MotionEvent.ACTION_POINTER_UP -> { if(event.getPointerId(event.actionIndex)==pointer)finish();return true }
            MotionEvent.ACTION_UP -> {
                if(pointer>=0) { val index=event.findPointerIndex(pointer);if(index>=0)updateAt(event.getX(index));performClick() }
                finish();return true
            }
            MotionEvent.ACTION_CANCEL -> { finish();return true }
        }
        return true
    }
    override fun performClick():Boolean { super.performClick();return true }
    override fun performLongClick():Boolean { return true }
    override fun onKeyDown(keyCode:Int,event:KeyEvent):Boolean {
        val delta=when(keyCode){KeyEvent.KEYCODE_DPAD_RIGHT->2;KeyEvent.KEYCODE_DPAD_LEFT->-2;else->0}
        if(delta!=0) { active();setProgress(visibleProgress+delta);finish();return true }
        return super.onKeyDown(keyCode,event)
    }
    override fun onInitializeAccessibilityNodeInfo(info:AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className="android.widget.SeekBar"
        info.rangeInfo=AccessibilityNodeInfo.RangeInfo.obtain(AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_INT,0f,70f,visibleProgress.toFloat())
        info.addAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
        info.addAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS)
    }
    override fun performAccessibilityAction(action:Int,arguments:Bundle?):Boolean {
        val value=when(action) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD->visibleProgress+2
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD->visibleProgress-2
            AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id->{
                val v=arguments?.getFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE) ?: return false
                if(!v.isFinite())return false
                v.coerceIn(0f,70f).roundToInt()
            }
            else->return super.performAccessibilityAction(action,arguments)
        }
        active();setProgress(value);finish();return true
    }
    override fun onAttachedToWindow(){super.onAttachedToWindow();p.registerOnSharedPreferenceChangeListener(changed);sync()}
    override fun onDetachedFromWindow(){
        p.unregisterOnSharedPreferenceChangeListener(changed)
        removeCallbacks(collapse);animator?.cancel();pointer=-1;expansion=0f
        parent?.requestDisallowInterceptTouchEvent(false)
        super.onDetachedFromWindow()
    }
}
