package com.fabio.carlauncher

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.location.Geocoder
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextClock
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Calendar
import java.util.Locale
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

// Visuais da launcher (placa de velocidade, ícones, botões e glifos do tempo), movidos do MainActivity.kt.

/** Serviço vazio: só existe para o Android liberar a leitura das sessões de mídia ("acesso a notificações"). */
/** Placa de velocidade: fundo branco, aro vermelho; âmbar quando acima do limite configurado. */
class SpeedPlateView(context: Context) : TextView(context) {
    var exceeded = false
        set(value) { if(field != value) { field = value; invalidate() } }
    private val plate = Paint(Paint.ANTI_ALIAS_FLAG)
    private val badge = Paint(Paint.ANTI_ALIAS_FLAG)
    var limit = 0
        set(value) { field = value; invalidate() }
    var limitMode = "manual"
        set(value) { field = value; invalidate() }

    override fun onDraw(canvas: Canvas) {
        val d = resources.displayMetrics.density
        val radius = (minOf(width, height) / 2f - 2.5f * d).coerceAtLeast(0f)
        val speed = text.toString().trim().toIntOrNull()
        val over = speed != null && limit in 20..250 && exceeded
        plate.style = Paint.Style.FILL
        plate.color = if (over) Color.parseColor("#FFB74D") else Color.WHITE
        canvas.drawCircle(width / 2f, height / 2f, radius, plate)
        plate.style = Paint.Style.STROKE
        plate.strokeWidth = 3f * d
        plate.color = Color.parseColor("#D32F2F")
        canvas.drawCircle(width / 2f, height / 2f, radius, plate)

        val badgeStroke = 2f * d
        val inset = badgeStroke / 2f + 1f * d
        val badgeSize = minOf(radius * 0.72f, minOf(width, height).toFloat() - 2f * inset).coerceAtLeast(0f)
        if (badgeSize > 0f) {
            val bounds = RectF(inset, inset, inset + badgeSize, inset + badgeSize)
            val corner = minOf(4f * d, badgeSize * 0.15f)
            badge.style = Paint.Style.FILL
            badge.color = Color.WHITE
            canvas.drawRoundRect(bounds, corner, corner, badge)
            badge.style = Paint.Style.STROKE
            badge.strokeWidth = badgeStroke
            badge.color = when {
                limit !in 20..250 -> Color.parseColor("#94A3B8")
                limitMode == "auto" -> Color.parseColor("#E8A317")
                else -> Color.parseColor("#2F7BD6")
            }
            canvas.drawRoundRect(bounds, corner, corner, badge)
            val hasLimit = limit in 20..250
            val label = if (hasLimit) limit.toString() else "—"
            badge.style = Paint.Style.FILL
            badge.color = Color.parseColor(if (hasLimit) "#111827" else "#64748B")
            badge.typeface = Typeface.create("sans-serif", Typeface.BOLD)
            badge.textAlign = Paint.Align.CENTER
            badge.textSize = badgeSize * 0.48f
            val available = (badgeSize - 2f * (badgeStroke + 2f * d)).coerceAtLeast(0f)
            val textWidth = badge.measureText(label)
            if (textWidth > available && textWidth > 0f) badge.textSize *= available / textWidth
            val metrics = badge.fontMetrics
            val textHeight = metrics.descent - metrics.ascent
            if (textHeight > available && textHeight > 0f) badge.textSize *= available / textHeight
            val fittedMetrics = badge.fontMetrics
            val baseline = bounds.centerY() - (fittedMetrics.ascent + fittedMetrics.descent) / 2f
            canvas.drawText(label, bounds.centerX(), baseline, badge)
        }
        super.onDraw(canvas)
    }
}

/** Ícone do tema: sol, lua ou A dentro de círculo para automático. */
class ThemeModeIcon(context: Context) : View(context) {
    var tint: Int = Color.parseColor("#CBD5E1")
        set(value) { field=value;invalidate() }
    var mode = "auto"
        set(value) {
            field = value
            contentDescription = when (value) {
                "day" -> "Tema claro"
                "night" -> "Tema escuro"
                else -> "Tema automático"
            }
            invalidate()
        }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(canvas: Canvas) {
        // icon-compact-011b
        val size = minOf(width, height).toFloat() * 0.70f
        if (size <= 0f) return
        val save = canvas.save()
        canvas.translate((width - size) / 2f, (height - size) / 2f)
        canvas.scale(size / 100f, size / 100f)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 7f
        paint.strokeCap = Paint.Cap.ROUND
        paint.color = tint
        when (mode) {
            "day" -> {
                paint.style = Paint.Style.FILL
                paint.color = Color.parseColor("#F2A93B")
                canvas.drawCircle(50f, 50f, 17f, paint)
                paint.style = Paint.Style.STROKE
                paint.color = Color.parseColor("#F2A93B")
                for (i in 0 until 8) {
                    val a = Math.toRadians((i * 45).toDouble())
                    canvas.drawLine(
                        50f + 26f * Math.cos(a).toFloat(), 50f + 26f * Math.sin(a).toFloat(),
                        50f + 34f * Math.cos(a).toFloat(), 50f + 34f * Math.sin(a).toFloat(), paint
                    )
                }
            }
            "night" -> {
                paint.style = Paint.Style.FILL
                paint.color = tint
                val moon = Path().apply {
                    addCircle(50f, 50f, 24f, Path.Direction.CW)
                    addCircle(63f, 42f, 20f, Path.Direction.CW)
                    fillType = Path.FillType.EVEN_ODD
                }
                canvas.drawPath(moon, paint)
            }
            else -> {
                canvas.drawCircle(50f, 50f, 32f, paint)
                paint.style = Paint.Style.FILL
                paint.textAlign = Paint.Align.CENTER
                paint.textSize = 38f
                paint.typeface = Typeface.DEFAULT_BOLD
                canvas.drawText("A", 50f, 63f, paint)
            }
        }
        canvas.restoreToCount(save)
    }

}

/** Engrenagem desenhada, no mesmo traço dos demais símbolos. */
class GearIconView(context: Context) : View(context) {
    var tint: Int = Color.parseColor("#CBD5E1")
        set(value) { field=value;invalidate() }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#CBD5E1")
        style = Paint.Style.STROKE
        strokeWidth = 7f
        strokeCap = Paint.Cap.ROUND
    }

    init { contentDescription = "Ajustes" }

    override fun onDraw(canvas: Canvas) {
        // icon-compact-011b
        val size = minOf(width, height).toFloat() * 0.70f
        if (size <= 0f) return
        val save = canvas.save()
        canvas.translate((width - size) / 2f, (height - size) / 2f)
        canvas.scale(size / 100f, size / 100f)
        paint.color = tint
        canvas.drawCircle(50f, 50f, 24f, paint)
        canvas.drawCircle(50f, 50f, 8f, paint)
        for (i in 0 until 8) {
            val n = canvas.save()
            canvas.rotate(i * 45f, 50f, 50f)
            canvas.drawLine(50f, 14f, 50f, 27f, paint)
            canvas.restoreToCount(n)
        }
        canvas.restoreToCount(save)
    }

}

class MediaListener : NotificationListenerService()

/** Botão de mídia desenhado: 0 anterior, 1 tocar, 2 pausar, 3 próxima. */
class MediaButtonView(context: Context, kind: Int) : View(context) {
    var kind: Int = kind
        set(value) {
            field = value
            invalidate()
        }
    var glyphColor: Int = Color.parseColor("#E3E7ED")
    var accentColor: Int = Color.parseColor("#A8C7FA")

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val path = Path()

    override fun onDraw(c: Canvas) {
        val s = min(width, height).toFloat()
        val cx = width / 2f
        val cy = height / 2f
        val u = s * 0.24f
        paint.color = if (kind == 1 || kind == 2) accentColor else glyphColor
        path.reset()
        when (kind) {
            0 -> {
                c.drawRect(cx - u * 1.15f, cy - u, cx - u * 0.8f, cy + u, paint)
                path.moveTo(cx + u * 1.0f, cy - u)
                path.lineTo(cx + u * 1.0f, cy + u)
                path.lineTo(cx - u * 0.55f, cy)
                path.close()
                c.drawPath(path, paint)
            }
            3 -> {
                c.drawRect(cx + u * 0.8f, cy - u, cx + u * 1.15f, cy + u, paint)
                path.moveTo(cx - u * 1.0f, cy - u)
                path.lineTo(cx - u * 1.0f, cy + u)
                path.lineTo(cx + u * 0.55f, cy)
                path.close()
                c.drawPath(path, paint)
            }
            2 -> {
                c.drawRect(cx - u * 0.9f, cy - u * 1.05f, cx - u * 0.3f, cy + u * 1.05f, paint)
                c.drawRect(cx + u * 0.3f, cy - u * 1.05f, cx + u * 0.9f, cy + u * 1.05f, paint)
            }
            else -> {
                path.moveTo(cx - u * 0.7f, cy - u * 1.1f)
                path.lineTo(cx - u * 0.7f, cy + u * 1.1f)
                path.lineTo(cx + u * 1.1f, cy)
                path.close()
                c.drawPath(path, paint)
            }
        }
    }
}

/**
 * Ícone de tempo desenhado, com cores para tema escuro e claro.
 * kind: 0 sol, 1 parcialmente nublado, 2 nublado, 3 chuva, 4 tempestade, 5 neblina, 6 sem dado.
 */
class WeatherGlyphView(context: Context) : View(context) {
    var kind: Int = 6
        set(value) {
            field = value
            invalidate()
        }
    var night: Boolean = true
        set(value) {
            field = value
            invalidate()
        }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val bolt = Path()

    private fun sunColor() = if (night) Color.parseColor("#F2A93B") else Color.parseColor("#E8960C")
    private fun cloudColor() = if (night) Color.parseColor("#C9D1DB") else Color.parseColor("#7F8EA3")

    override fun onDraw(c: Canvas) {
        val s = min(width, height).toFloat()
        val cx = width / 2f
        val cy = height / 2f
        line.strokeWidth = s * 0.045f
        when (kind) {
            0 -> sun(c, cx, cy, s * 0.20f)
            1 -> {
                sun(c, cx - s * 0.12f, cy - s * 0.12f, s * 0.15f)
                cloud(c, cx + s * 0.05f, cy + s * 0.10f, s * 0.85f)
            }
            2 -> cloud(c, cx, cy, s)
            3 -> {
                cloud(c, cx, cy - s * 0.10f, s)
                drops(c, cx, cy + s * 0.22f, s)
            }
            4 -> {
                cloud(c, cx, cy - s * 0.12f, s)
                bolt.reset()
                bolt.moveTo(cx + s * 0.04f, cy + s * 0.08f)
                bolt.lineTo(cx - s * 0.08f, cy + s * 0.28f)
                bolt.lineTo(cx, cy + s * 0.28f)
                bolt.lineTo(cx - s * 0.05f, cy + s * 0.44f)
                bolt.lineTo(cx + s * 0.12f, cy + s * 0.20f)
                bolt.lineTo(cx + s * 0.03f, cy + s * 0.20f)
                bolt.close()
                fill.color = sunColor()
                c.drawPath(bolt, fill)
            }
            5 -> {
                line.color = if (night) Color.parseColor("#9AA6B5") else Color.parseColor("#7A8797")
                for (i in 0 until 4) {
                    val y = cy - s * 0.18f + i * s * 0.12f
                    c.drawLine(cx - s * 0.28f, y, cx + s * 0.28f, y, line)
                }
            }
            else -> Unit
        }
    }

    private fun sun(c: Canvas, x: Float, y: Float, r: Float) {
        fill.color = sunColor()
        c.drawCircle(x, y, r, fill)
        line.color = sunColor()
        for (i in 0 until 8) {
            val a = Math.toRadians(i * 45.0)
            c.drawLine(
                x + (r * 1.45f * cos(a)).toFloat(), y + (r * 1.45f * sin(a)).toFloat(),
                x + (r * 1.85f * cos(a)).toFloat(), y + (r * 1.85f * sin(a)).toFloat(), line
            )
        }
    }

    private fun cloud(c: Canvas, x: Float, y: Float, s: Float) {
        fill.color = cloudColor()
        c.drawCircle(x - s * 0.18f, y, s * 0.17f, fill)
        c.drawCircle(x + s * 0.02f, y - s * 0.08f, s * 0.22f, fill)
        c.drawCircle(x + s * 0.22f, y + s * 0.02f, s * 0.16f, fill)
        c.drawRoundRect(RectF(x - s * 0.35f, y, x + s * 0.38f, y + s * 0.17f), s * 0.08f, s * 0.08f, fill)
    }

    private fun drops(c: Canvas, x: Float, y: Float, s: Float) {
        line.color = if (night) Color.parseColor("#6FB1FF") else Color.parseColor("#2F7BD6")
        for (i in -1..1) {
            val dx = x + i * s * 0.16f
            c.drawLine(dx, y, dx - s * 0.04f, y + s * 0.13f, line)
        }
    }
}

internal class OemSymbol(private val kind: String, tint: Int) : Drawable() {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = tint; strokeWidth = 4.5f; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private fun line(c: Canvas, x: Float, y: Float, a: Float, b: Float) = c.drawLine(x, y, a, b, p)
    private fun box(c: Canvas, x: Float, y: Float, a: Float, b: Float) = c.drawRoundRect(x, y, a, b, 6f, 6f, p)
    override fun draw(c: Canvas) {
        val size = min(bounds.width(), bounds.height()).toFloat()
        if (size <= 0f) return
        val save = c.save()
        c.translate(bounds.left + (bounds.width() - size) / 2f, bounds.top + (bounds.height() - size) / 2f)
        c.scale(size / 100f, size / 100f)
        p.style = Paint.Style.STROKE
        when (kind) {
            "radio" -> {
                box(c, 14f, 35f, 86f, 79f); line(c, 24f, 35f, 72f, 17f)
                c.drawCircle(34f, 57f, 11f, p)
                line(c, 57f, 50f, 74f, 50f); line(c, 57f, 63f, 74f, 63f)
            }
            "music" -> {
                line(c, 39f, 70f, 39f, 28f); line(c, 39f, 28f, 76f, 19f)
                line(c, 76f, 19f, 76f, 61f); line(c, 39f, 40f, 76f, 31f)
                p.style = Paint.Style.FILL
                c.drawOval(18f, 63f, 40f, 80f, p); c.drawOval(55f, 54f, 77f, 71f, p)
            }
            "nav" -> c.drawPath(Path().apply {
                moveTo(50f, 14f); lineTo(80f, 83f); lineTo(50f, 66f); lineTo(20f, 83f); close()
            }, p)
            "phone" -> c.drawPath(Path().apply {
                moveTo(26f, 18f); lineTo(40f, 35f); lineTo(31f, 45f)
                cubicTo(37f, 56f, 45f, 64f, 57f, 69f)
                lineTo(66f, 60f); lineTo(83f, 72f)
                cubicTo(82f, 94f, 58f, 85f, 38f, 68f)
                cubicTo(16f, 48f, 10f, 25f, 26f, 18f); close()
            }, p)
            "apps" -> {
                p.style = Paint.Style.FILL
                for (r in 0..2) for (col in 0..2) c.drawCircle(26f + col * 24f, 26f + r * 24f, 5.5f, p)
            }
            "eq" -> for (i in 0..2) {
                val x = 25f + i * 25f; val y = if (i == 1) 63f else 36f
                line(c, x, 18f, x, 82f); line(c, x - 8f, y, x + 8f, y)
            }
            "camera" -> {
                box(c, 14f, 33f, 86f, 78f); line(c, 32f, 33f, 40f, 22f)
                line(c, 40f, 22f, 60f, 22f); line(c, 60f, 22f, 68f, 33f)
                c.drawCircle(50f, 55f, 15f, p)
            }
            "gallery" -> {
                box(c, 17f, 20f, 83f, 80f); c.drawCircle(64f, 37f, 6f, p)
                c.drawPath(Path().apply {
                    moveTo(20f, 69f); lineTo(39f, 46f); lineTo(56f, 66f); lineTo(66f, 55f); lineTo(81f, 72f)
                }, p)
            }
            "settings" -> {
                c.drawCircle(50f, 50f, 23f, p); c.drawCircle(50f, 50f, 8f, p)
                for (i in 0..7) {
                    val n = c.save(); c.rotate(i * 45f, 50f, 50f)
                    line(c, 50f, 16f, 50f, 27f); c.restoreToCount(n)
                }
            }
            "files" -> {
                c.drawPath(Path().apply {
                    moveTo(16f, 25f); lineTo(40f, 25f); lineTo(50f, 35f)
                    lineTo(84f, 35f); lineTo(84f, 78f); lineTo(16f, 78f); close()
                }, p)
                line(c, 17f, 45f, 83f, 45f)
            }
            else -> c.drawCircle(50f, 50f, 24f, p)
        }
        c.restoreToCount(save)
    }
    override fun setAlpha(alpha: Int) { p.alpha = alpha; invalidateSelf() }
    override fun setColorFilter(filter: android.graphics.ColorFilter?) { p.colorFilter = filter; invalidateSelf() }
    @Suppress("DEPRECATION")
    override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
}