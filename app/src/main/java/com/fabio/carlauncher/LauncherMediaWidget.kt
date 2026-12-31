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

// Parte da MainActivity separada em arquivo próprio (funções de extensão).

// ------------------------------------------------------------------ mídia (tocando agora)

internal fun MainActivity.buildMediaWidget(): View {
    val box = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(10), dp(8), dp(8), dp(8))
        background = GradientDrawable().apply {
            setColor(colMedia)
            cornerRadius = dp(24).toFloat()
            if (!isNight) setStroke(dp(1).coerceAtLeast(1), colBorder)
        }
    }
    mediaArt = ImageView(this).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        setImageDrawable(OemSymbol("music", colAccent))
        background = GradientDrawable().apply {
            setColor(colIconBg)
            cornerRadius = dp(10).toFloat()
        }
        clipToOutline = true
        outlineProvider = ViewOutlineProvider.BACKGROUND
    }
    box.addView(mediaArt, LinearLayout.LayoutParams(dp(50), dp(50)))

    val texts = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(10), 0, dp(6), 0)
        isClickable = true
        setOnClickListener { mediaTextClick() }
        setOnLongClickListener {
            openNotificationAccessSettings()
            true
        }
    }
    tvMediaTitle = label("Nada tocando", 16f, colText, bold = true).apply {
        setSingleLine(true)
        ellipsize = TextUtils.TruncateAt.MARQUEE
        marqueeRepeatLimit = -1
        isSelected = true
        isHorizontalFadingEdgeEnabled = true
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
    }
    tvMediaSub = label("", 13f, colMuted).apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        gravity = Gravity.START
    }
    texts.addView(tvMediaTitle, LinearLayout.LayoutParams(-1, -2))
    texts.addView(tvMediaSub, LinearLayout.LayoutParams(-1, -2))
    box.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))

    val prev = MediaButtonView(this, 0)
    btnPlay = MediaButtonView(this, 1)
    val next = MediaButtonView(this, 3)
    for ((view, kind) in listOf(prev to 0, btnPlay to 1, next to 3)) {
        view.glyphColor = colText
        view.accentColor = colAccent
        view.background = pressable(Color.TRANSPARENT, colRipple, dp(32).toFloat())
        view.isClickable = true
        view.setOnClickListener { mediaAction(kind) }
        // Alvo de toque de 64 dp.
        box.addView(view, LinearLayout.LayoutParams(dp(64), dp(64)).apply { leftMargin = dp(8) })
    }
    val brightness=LauncherBrightnessBar(this) { isNight }
    return LinearLayout(this).apply {
        orientation=LinearLayout.VERTICAL
        addView(brightness,LinearLayout.LayoutParams(-1,-2))
        addView(box,LinearLayout.LayoutParams(-1,-2))
    }
}

internal fun MainActivity.notificationAccessEnabled(): Boolean {
    val flat = Settings.Secure.getString(contentResolver, "enabled_notification_listeners") ?: return false
    return flat.contains(packageName)
}

internal fun MainActivity.openNotificationAccessSettings() {
    try {
        startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (e: Exception) {
        Toast.makeText(
            this,
            "Esta central não tem a tela de acesso a notificações. Os botões ainda enviam teclas de mídia.",
            Toast.LENGTH_LONG
        ).show()
    }
}

internal fun MainActivity.pollSessions() {
    if (!notificationAccessEnabled()) {
        pickController(null)
        return
    }
    try {
        val msm = getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
        pickController(msm.getActiveSessions(ComponentName(this, MediaListener::class.java)))
    } catch (e: SecurityException) {
        pickController(null)
    } catch (e: Exception) {
    }
}

internal fun MainActivity.pickController(list: List<MediaController>?) {
    val chosen = list?.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
        ?: list?.firstOrNull()
    if (chosen?.sessionToken != controller?.sessionToken) {
        try {
            controller?.unregisterCallback(controllerCallback)
        } catch (e: Exception) {
        }
        controller = chosen
        try {
            chosen?.registerCallback(controllerCallback)
        } catch (e: Exception) {
        }
    }
    updateMediaViews()
}

internal fun MainActivity.stopMedia() {
    try {
        controller?.unregisterCallback(controllerCallback)
    } catch (e: Exception) {
    }
    controller = null
}

internal fun MainActivity.updateMediaViews() {
    val c = controller
    if (c == null) {
        tvMediaTitle.text = "Nada tocando"
        tvMediaSub.text = if (notificationAccessEnabled()) "toque para abrir a Música" else "toque para ativar o controle de mídia"
        btnPlay.kind = 1
        if (lastMediaKey != "") {
            mediaArt.setImageDrawable(OemSymbol("music", colAccent))
            lastMediaKey = ""
        }
        return
    }
    val md = c.metadata
    val app = appLabel(c.packageName) ?: c.packageName
    val title = md?.getString(MediaMetadata.METADATA_KEY_TITLE)
    val artist = md?.getString(MediaMetadata.METADATA_KEY_ARTIST)
        ?: md?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
    tvMediaTitle.text = title ?: app
    tvMediaSub.text = if (artist != null) "$artist  ·  $app" else app
    btnPlay.kind = if (c.playbackState?.state == PlaybackState.STATE_PLAYING) 2 else 1

    val key = c.packageName + "|" + (title ?: "")
    if (key != lastMediaKey) {
        lastMediaKey = key
        val bmp = md?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: md?.getBitmap(MediaMetadata.METADATA_KEY_ART)
        if (bmp != null) mediaArt.setImageBitmap(bmp) else mediaArt.setImageDrawable(iconFor(c.packageName) ?: OemSymbol("music", colAccent))
    }
}

internal fun MainActivity.mediaTextClick() {
    val c = controller
    when {
        c != null -> launchPackage(c.packageName)
        !notificationAccessEnabled() -> openNotificationAccessSettings()
        else -> assignedPackage(tMusic)?.let { launchPackage(it) }
    }
}

/** 0 anterior, 1/2 tocar-pausar, 3 próxima. Usa a sessão de mídia; se não houver, manda a tecla de mídia. */
internal fun MainActivity.mediaAction(kind: Int) {
    val c = controller
    if (c != null) {
        try {
            val tc = c.transportControls
            when (kind) {
                0 -> tc.skipToPrevious()
                3 -> tc.skipToNext()
                else -> if (c.playbackState?.state == PlaybackState.STATE_PLAYING) tc.pause() else tc.play()
            }
            return
        } catch (e: Exception) {
        }
    }
    val code = when (kind) {
        0 -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
        3 -> KeyEvent.KEYCODE_MEDIA_NEXT
        else -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
    }
    val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
    val now = SystemClock.uptimeMillis()
    am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0))
    am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0))
}
