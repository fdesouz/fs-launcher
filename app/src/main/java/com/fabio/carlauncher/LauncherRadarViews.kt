package com.fabio.carlauncher

import android.content.Context
import android.graphics.*
import android.graphics.drawable.Drawable
import android.view.Gravity
import android.widget.TextView

/** The number is current GPS speed, NOT a detected road speed limit. */
class LauncherSpeedBadge(context: Context) : TextView(context) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    init {
        gravity=Gravity.CENTER; includeFontPadding=false; setSingleLine(true)
        textSize=28f; setPadding(0,0,0,0)
        contentDescription="Velocidade atual por GPS"
    }
    override fun onDraw(c: Canvas) {
        val d = resources.displayMetrics.density
        val r = (minOf(width,height) / 2f - 2*d).coerceAtLeast(0f)
        p.style=Paint.Style.FILL; p.color=Color.parseColor("#20252D")
        c.drawCircle(width/2f,height/2f,r,p)
        // Respect the actual TextView alert color set by the existing trip/alert controller.
        val alert = currentTextColor == Color.parseColor("#FFB74D") || currentTextColor == Color.parseColor("#FFB547")
        p.style=Paint.Style.STROKE; p.strokeWidth=2*d
        p.color=if(alert) Color.parseColor("#FFB74D") else Color.parseColor("#64748B")
        c.drawCircle(width/2f,height/2f,r,p)
        super.onDraw(c)
    }
}

// Keep the limit parameter for compatibility; the alert text displays the limit.
class LauncherRadarIcon(private val category: String, private val limit: Int) : Drawable() {
    private val p=Paint(Paint.ANTI_ALIAS_FLAG)
    private fun line(c: Canvas,x:Float,y:Float,a:Float,b:Float)=c.drawLine(x,y,a,b,p)
    override fun draw(c: Canvas) {
        val size=minOf(bounds.width(),bounds.height()).toFloat(); if(size<=0) return
        val save=c.save()
        c.translate(bounds.left+(bounds.width()-size)/2,bounds.top+(bounds.height()-size)/2)
        c.scale(size/100,size/100)
        p.style=Paint.Style.FILL; p.color=Color.parseColor("#F8FAFC"); c.drawCircle(50f,50f,44f,p)
        p.style=Paint.Style.STROKE; p.strokeWidth=6f
        p.color=Color.parseColor(if(category=="bump") "#FBBF24" else if(category in setOf("police","toll","generic")) "#60A5FA" else "#EF4444")
        c.drawCircle(50f,50f,42f,p)
        p.strokeWidth=4f; p.strokeCap=Paint.Cap.ROUND; p.color=Color.parseColor("#111827")
        when(category) {
            "fixed", "combined", "mobile", "section" -> {
                p.style=Paint.Style.STROKE
                c.drawRoundRect(25f,35f,75f,67f,5f,5f,p)
                c.drawCircle(50f,51f,10f,p)
                if(category=="fixed") { line(c,50f,69f,50f,82f) }
                if(category=="mobile") { line(c,35f,70f,28f,80f); line(c,65f,70f,72f,80f) }
                if(category=="section") { line(c,30f,76f,70f,76f); line(c,62f,70f,70f,76f); line(c,62f,82f,70f,76f) }
                if(category=="combined") {
                    p.style=Paint.Style.FILL
                    for(i in 0..2) {
                        p.color=intArrayOf(Color.RED,Color.YELLOW,Color.GREEN)[i]
                        c.drawCircle(38f+i*12f,78f,4f,p)
                    }
                }
            }
            "light" -> {
                p.style=Paint.Style.FILL; c.drawRoundRect(36f,20f,64f,80f,6f,6f,p)
                for(i in 0..2) { p.color=intArrayOf(Color.RED,Color.YELLOW,Color.GREEN)[i]; c.drawCircle(50f,32f+i*18f,6f,p) }
            }
            "bump" -> {
                line(c,20f,65f,34f,65f)
                c.drawArc(32f,40f,68f,85f,180f,180f,false,p)
                line(c,66f,65f,80f,65f)
            }
            "toll" -> {
                c.drawRect(27f,38f,47f,78f,p); line(c,22f,38f,52f,38f)
                line(c,60f,75f,60f,46f); line(c,60f,46f,83f,30f)
            }
            "police" -> {
                val path=Path().apply { moveTo(50f,22f); lineTo(74f,32f); lineTo(68f,62f); lineTo(50f,78f); lineTo(32f,62f); lineTo(26f,32f); close() }
                c.drawPath(path,p); line(c,38f,48f,62f,48f)
            }
            else -> {
                p.style=Paint.Style.FILL; p.textSize=48f; p.textAlign=Paint.Align.CENTER; p.typeface=Typeface.DEFAULT_BOLD
                c.drawText("!",50f,67f,p)
            }
        }
        c.restoreToCount(save)
    }
    override fun setAlpha(alpha:Int) { p.alpha=alpha; invalidateSelf() }
    override fun setColorFilter(filter:ColorFilter?) { p.colorFilter=filter; invalidateSelf() }
    @Suppress("DEPRECATION") override fun getOpacity()=PixelFormat.TRANSLUCENT
}
