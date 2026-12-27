package com.fabio.carlauncher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import kotlin.math.abs
import kotlin.math.max

/**
 * Estilo do launcher a partir do icone original: pega a figura do icone (a camada da frente nos icones
 * adaptativos, ou a parte que se destaca do fundo nos icones antigos) e a pinta com a cor do tema.
 */
object LauncherStyleIcon {
    private const val SRC = 192
    private const val OUT = 128
    private const val FILL = 0.78f
    private val cache = HashMap<String, Bitmap>()

    fun make(c: Context, pkg: String, tint: Int): Drawable? {
        if (pkg.isEmpty() || pkg.startsWith("@") || pkg.startsWith("tile:")) return null
        val k = "$pkg#$tint"
        synchronized(cache) { cache[k]?.let { return BitmapDrawable(c.resources, it) } }
        val bmp = try { build(c, pkg, tint) } catch (_: Throwable) { null } ?: return null
        synchronized(cache) { cache[k] = bmp }
        return BitmapDrawable(c.resources, bmp)
    }

    private fun build(c: Context, pkg: String, tint: Int): Bitmap? {
        val icon = c.packageManager.getApplicationIcon(pkg)
        val layer: Drawable = if (Build.VERSION.SDK_INT >= 26 && icon is AdaptiveIconDrawable) icon.foreground ?: icon else icon
        val src = layer.constantState?.newDrawable()?.mutate() ?: layer
        val bmp = Bitmap.createBitmap(SRC, SRC, Bitmap.Config.ARGB_8888)
        src.setBounds(0, 0, SRC, SRC)
        src.draw(Canvas(bmp))
        val px = IntArray(SRC * SRC)
        bmp.getPixels(px, 0, SRC, 0, 0, SRC, SRC)

        var opaque = 0
        for (p in px) if ((p ushr 24) > 200) opaque++
        if (opaque > px.size * 0.75) {
            // Icone de imagem cheia: a figura e o que se diferencia da cor de fundo.
            val bg = backgroundColor(px)
            val br = (bg shr 16) and 0xFF
            val bgG = (bg shr 8) and 0xFF
            val bb = bg and 0xFF
            for (i in px.indices) {
                val p = px[i]
                val a = p ushr 24
                val d = max(abs(((p shr 16) and 0xFF) - br), max(abs(((p shr 8) and 0xFF) - bgG), abs((p and 0xFF) - bb)))
                val f = ((d - 28) / 90f).coerceIn(0f, 1f)
                px[i] = (a * f).toInt() shl 24
            }
        } else {
            for (i in px.indices) px[i] = px[i] and (0xFF shl 24)
        }

        var minX = SRC; var minY = SRC; var maxX = -1; var maxY = -1
        for (y in 0 until SRC) for (x in 0 until SRC) {
            if ((px[y * SRC + x] ushr 24) > 24) {
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y
            }
        }
        if (maxX < minX || maxY < minY) return null

        val rgb = tint and 0xFFFFFF
        for (i in px.indices) px[i] = (px[i] and (0xFF shl 24)) or rgb
        val mask = Bitmap.createBitmap(px, SRC, SRC, Bitmap.Config.ARGB_8888)
        val w = maxX - minX + 1
        val h = maxY - minY + 1
        val scale = OUT * FILL / max(w, h)
        val dw = w * scale
        val dh = h * scale
        val out = Bitmap.createBitmap(OUT, OUT, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        Canvas(out).drawBitmap(
            mask, Rect(minX, minY, maxX + 1, maxY + 1),
            RectF((OUT - dw) / 2f, (OUT - dh) / 2f, (OUT + dw) / 2f, (OUT + dh) / 2f), paint
        )
        return out
    }

    private fun backgroundColor(px: IntArray): Int {
        val m = 6
        val points = intArrayOf(
            m * SRC + SRC / 2, (SRC - 1 - m) * SRC + SRC / 2, (SRC / 2) * SRC + m, (SRC / 2) * SRC + SRC - 1 - m
        )
        var r = 0; var g = 0; var b = 0; var n = 0
        for (i in points) {
            val p = px[i]
            if ((p ushr 24) > 200) { r += (p shr 16) and 0xFF; g += (p shr 8) and 0xFF; b += p and 0xFF; n++ }
        }
        if (n == 0) return px[SRC / 2 * SRC + SRC / 2]
        return (r / n shl 16) or (g / n shl 8) or (b / n)
    }
}
