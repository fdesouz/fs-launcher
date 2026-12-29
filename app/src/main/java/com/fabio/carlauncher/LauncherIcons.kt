package com.fabio.carlauncher

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.LayerDrawable
import android.net.Uri
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.min

/**
 * Icones do launcher: conjunto embutido (desenhado no proprio launcher), estilo do launcher (silhueta do icone
 * original na cor do tema) e troca por app ou card.
 * Cada app/card pode estar em um modo: custom (imagem escolhida), oem (icone embutido), style (silhueta do original),
 * app (icone original) ou padrao (comportamento automatico de antes). A chave e o pacote; "@apps" e "@car" sao os
 * cards especiais, "@fsradio" e "@manutencao" sao os apps internos (ver LauncherInternalApps) e "tile:<chave>" e um
 * card sem app definido.
 */
object LauncherIcons {
    private const val FILE = "launcher_icons"
    private const val MAX_SIDE = 256

    private fun sp(c: Context) = c.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    private fun safe(key: String) = key.replace(Regex("[^A-Za-z0-9._-]"), "_")
    fun dir(c: Context) = File(c.filesDir, "icons")
    fun customFile(c: Context, key: String) = File(dir(c), safe(key) + ".png")

    /** Apps conhecidos da central e do dia a dia que ganham desenho proprio no conjunto do launcher. */
    private val glyphs = mapOf(
        "com.hcn.autoradio" to "radio",
        "com.hcn.AutoMediaPlayer" to "music",
        "com.hcn.autoeq" to "eq",
        "com.auto.hcamera" to "camera",
        "com.hcn.gallery" to "gallery",
        "com.hcn.autosetting" to "settings",
        "com.mediatek.filemanager" to "files",
        "com.hcn.bluetooth" to "bluetooth",
        "com.hcn.bluetoothservice" to "bluetooth",
        "com.hcn.autocan" to "car",
        "com.zjinnova.zlink" to "link",
        "com.google.android.apps.maps" to "nav",
        "com.waze" to "nav",
        "com.google.android.dialer" to "phone",
        "com.android.dialer" to "phone",
        "com.android.chrome" to "browser",
        "com.google.android.gm" to "mail",
        "@apps" to "apps",
        "@car" to "car",
        "@fsradio" to "radio",
        "@manutencao" to "settings"
    )
    private val oemKinds = setOf("radio", "music", "nav", "phone", "apps", "eq", "camera", "gallery", "settings", "files")

    fun glyphKey(pkg: String): String? = glyphs[pkg]

    fun glyph(pkg: String, tint: Int): Drawable {
        val kind = glyphs[pkg] ?: "app"
        return when {
            kind == "car" -> CarSymbol(tint)
            kind in oemKinds -> OemSymbol(kind, tint)
            else -> LauncherGlyph(kind, tint)
        }
    }

    fun mode(c: Context, key: String): String = sp(c).getString("mode_$key", "") ?: ""

    fun setMode(c: Context, key: String, mode: String) {
        sp(c).edit().putString("mode_$key", mode).apply()
    }

    fun clear(c: Context, key: String) {
        sp(c).edit().remove("mode_$key").apply()
        try { customFile(c, key).delete() } catch (_: Exception) { }
    }

    fun drawerUsesLauncherSet(c: Context): Boolean = sp(c).getBoolean("drawer_set", false)

    fun setDrawerSet(c: Context, on: Boolean) {
        sp(c).edit().putBoolean("drawer_set", on).apply()
    }

    fun drawerUsesStyle(c: Context): Boolean = sp(c).getBoolean("drawer_style", false)

    fun setDrawerStyle(c: Context, on: Boolean) {
        sp(c).edit().putBoolean("drawer_style", on).apply()
    }

    private val bitmapCache = HashMap<String, Pair<Long, Bitmap>>()

    private fun loadCustom(c: Context, key: String): Drawable? {
        val f = customFile(c, key)
        if (!f.isFile) return null
        synchronized(bitmapCache) {
            val cached = bitmapCache[f.path]
            if (cached != null && cached.first == f.lastModified()) return BitmapDrawable(c.resources, cached.second)
            val bmp = try { BitmapFactory.decodeFile(f.path) } catch (_: Throwable) { null } ?: return null
            bitmapCache[f.path] = Pair(f.lastModified(), bmp)
            return BitmapDrawable(c.resources, bmp)
        }
    }

    /** Icone escolhido para esta chave, ou null para seguir o comportamento padrao. */
    fun override(c: Context, key: String, tint: Int, original: (String) -> Drawable?): Drawable? = when (mode(c, key)) {
        "custom" -> loadCustom(c, key)
        "oem" -> glyph(key, tint)
        "style" -> LauncherStyleIcon.make(c, key, tint)
        "app" -> original(key)
        else -> null
    }

    /** Copia a imagem escolhida para dentro do launcher, em PNG de ate 256 px. */
    fun importImage(c: Context, key: String, uri: Uri) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        c.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) } ?: error("Imagem indisponivel")
        require(bounds.outWidth > 0 && bounds.outHeight > 0) { "Arquivo nao e uma imagem" }
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / sample > MAX_SIDE * 2) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val decoded = c.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) } ?: error("Imagem ilegivel")
        val scale = min(1f, MAX_SIDE.toFloat() / max(decoded.width, decoded.height))
        val out = if (scale < 1f) Bitmap.createScaledBitmap(decoded, (decoded.width * scale).toInt().coerceAtLeast(1), (decoded.height * scale).toInt().coerceAtLeast(1), true) else decoded
        dir(c).mkdirs()
        val target = customFile(c, key)
        FileOutputStream(target).use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
        synchronized(bitmapCache) { bitmapCache.remove(target.path) }
        setMode(c, key, "custom")
    }
}

/** Simbolos extras do conjunto do launcher, no mesmo traco do OemSymbol. */
internal class LauncherGlyph(private val kind: String, tint: Int) : Drawable() {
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
            "bluetooth" -> c.drawPath(Path().apply {
                moveTo(32f, 34f); lineTo(68f, 66f); lineTo(50f, 82f); lineTo(50f, 18f); lineTo(68f, 34f); lineTo(32f, 66f)
            }, p)
            "video" -> {
                box(c, 14f, 28f, 86f, 72f)
                p.style = Paint.Style.FILL
                c.drawPath(Path().apply { moveTo(44f, 39f); lineTo(44f, 61f); lineTo(63f, 50f); close() }, p)
            }
            "browser" -> {
                c.drawCircle(50f, 50f, 31f, p)
                c.drawOval(36f, 19f, 64f, 81f, p)
                line(c, 19f, 50f, 81f, 50f)
            }
            "link" -> {
                box(c, 26f, 14f, 58f, 86f)
                line(c, 38f, 76f, 46f, 76f)
                line(c, 66f, 50f, 88f, 50f); line(c, 80f, 42f, 88f, 50f); line(c, 80f, 58f, 88f, 50f)
            }
            "mail" -> {
                box(c, 14f, 27f, 86f, 73f)
                c.drawPath(Path().apply { moveTo(16f, 30f); lineTo(50f, 55f); lineTo(84f, 30f) }, p)
            }
            else -> {
                box(c, 22f, 22f, 78f, 78f)
                c.drawCircle(50f, 50f, 9f, p)
            }
        }
        c.restoreToCount(save)
    }

    override fun setAlpha(alpha: Int) { p.alpha = alpha; invalidateSelf() }
    override fun setColorFilter(filter: ColorFilter?) { p.colorFilter = filter; invalidateSelf() }
    @Suppress("DEPRECATION")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/** Icone da gaveta: troca escolhida, depois o conjunto do launcher e a silhueta (se ligados), depois o original. */
internal fun MainActivity.drawerIcon(pkg: String): Drawable? {
    val d = resources.displayMetrics.density
    fun framed(g: Drawable, insetDp: Float): Drawable {
        val bg = GradientDrawable().apply { shape = GradientDrawable.RECTANGLE; cornerRadius = 16f * d; setColor(colIconBg) }
        return LayerDrawable(arrayOf(bg, InsetDrawable(g, (insetDp * d).toInt())))
    }
    fun original(): Drawable? =
        if (internalApp(pkg) != null) internalIcon(pkg)
        else try { packageManager.getApplicationIcon(pkg) } catch (_: Exception) { null }
    // Apps internos sem escolha do usuario: desenho do conjunto do launcher.
    if (internalApp(pkg) != null && LauncherIcons.mode(this, pkg).isEmpty()) return framed(LauncherIcons.glyph(pkg, colAccent), 14f)
    when (LauncherIcons.mode(this, pkg)) {
        "custom" -> LauncherIcons.override(this, pkg, colAccent) { null }?.let { return it }
        "oem" -> return framed(LauncherIcons.glyph(pkg, colAccent), 14f)
        "style" -> LauncherStyleIcon.make(this, pkg, colAccent)?.let { return framed(it, 8f) }
        "app" -> return original()
    }
    if (LauncherIcons.drawerUsesLauncherSet(this) && LauncherIcons.glyphKey(pkg) != null) return framed(LauncherIcons.glyph(pkg, colAccent), 14f)
    if (LauncherIcons.drawerUsesStyle(this)) LauncherStyleIcon.make(this, pkg, colAccent)?.let { return framed(it, 8f) }
    return original()
}

internal fun MainActivity.tileIconKey(t: Tile): String = assignedPackage(t) ?: ("tile:" + t.key)

internal fun MainActivity.showIconOptions(key: String, title: String) {
    val drawerSet = LauncherIcons.drawerUsesLauncherSet(this)
    val drawerStyle = LauncherIcons.drawerUsesStyle(this)
    val current = when (LauncherIcons.mode(this, key)) {
        "custom" -> "imagem escolhida"
        "oem" -> "do launcher"
        "style" -> "silhueta do original"
        "app" -> "original do app"
        else -> "padrão"
    }
    val options = arrayOf(
        "Escolher imagem da galeria",
        "Ícone do launcher (desenhado)",
        "Estilo do launcher (silhueta do original)",
        "Ícone original do app",
        "Voltar ao padrão",
        "Gaveta toda, desenhados: " + (if (drawerSet) "ligado" else "desligado") + " (tocar para alternar)",
        "Gaveta toda, silhueta do original: " + (if (drawerStyle) "ligado" else "desligado") + " (tocar para alternar)"
    )
    newDialog().setTitle("Ícone de $title (agora: $current)")
        .setItems(options) { _, i ->
            when (i) {
                0 -> try {
                    startActivity(Intent(this, LauncherIconPickActivity::class.java).putExtra(LauncherIconPickActivity.EXTRA_KEY, key))
                } catch (e: Exception) {
                    android.widget.Toast.makeText(this, "Não foi possível abrir o seletor: " + e.message, android.widget.Toast.LENGTH_LONG).show()
                }
                1 -> { LauncherIcons.setMode(this, key, "oem"); refreshTiles() }
                2 -> {
                    if (LauncherStyleIcon.make(this, key, colAccent) == null) {
                        android.widget.Toast.makeText(this, "Não consegui extrair a figura deste ícone.", android.widget.Toast.LENGTH_LONG).show()
                    } else {
                        LauncherIcons.setMode(this, key, "style"); refreshTiles()
                    }
                }
                3 -> { LauncherIcons.setMode(this, key, "app"); refreshTiles() }
                4 -> { LauncherIcons.clear(this, key); refreshTiles() }
                5 -> { LauncherIcons.setDrawerSet(this, !drawerSet); refreshTiles() }
                6 -> { LauncherIcons.setDrawerStyle(this, !drawerStyle); refreshTiles() }
            }
        }.setNegativeButton("Fechar", null).show()
}
