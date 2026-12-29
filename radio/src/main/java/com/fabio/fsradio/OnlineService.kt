package com.fabio.fsradio

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.Build
import android.os.IBinder

/** Mantem o app em primeiro plano enquanto uma radio online toca, com notificacao e botao Parar. */
class OnlineService : Service() {
    private val listener: () -> Unit = { notifyNow() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Rádio on-line", NotificationManager.IMPORTANCE_LOW))
        OnlinePlayer.addListener(listener)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            OnlinePlayer.stop(this)
            stopSelf()
            return START_NOT_STICKY
        }
        val n = build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        else startForeground(ID, n)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        OnlinePlayer.removeListener(listener)
        super.onDestroy()
    }

    private fun notifyNow() {
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(ID, build())
    }

    private fun build(): Notification {
        val st = OnlinePlayer.current
        val text = when (OnlinePlayer.status) {
            OnlinePlayer.Status.PLAYING -> "Tocando pela internet"
            OnlinePlayer.Status.LOADING -> if (OnlinePlayer.message.isNotBlank()) OnlinePlayer.message else "Conectando…"
            OnlinePlayer.Status.ERROR -> OnlinePlayer.message
            OnlinePlayer.Status.IDLE -> "Parado"
        }
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), flags)
        val stop = PendingIntent.getService(this, 1, Intent(this, OnlineService::class.java).setAction(ACTION_STOP), flags)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(st?.name ?: "FS Rádio on-line")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(Icon.createWithResource(this, android.R.drawable.ic_media_pause), "Parar", stop).build())
            .build()
    }

    companion object {
        private const val CHANNEL = "fsradio_online"
        private const val ID = 7421
        private const val ACTION_STOP = "com.fabio.fsradio.ONLINE_STOP"
    }
}
