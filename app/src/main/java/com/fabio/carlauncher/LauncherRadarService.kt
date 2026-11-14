package com.fabio.carlauncher

import android.Manifest
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.*
import android.media.AudioManager
import android.media.SoundPool
import android.media.AudioAttributes
import android.os.*

object LauncherRadarAudio {
    private val h = Handler(Looper.getMainLooper())
    private var pool: SoundPool? = null
    private var oneId = 0
    private var threeId = 0
    private var loaded = false
    private var generation = 0

    private fun ensure(context: Context) {
        if (loaded) return
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        pool = SoundPool.Builder().setMaxStreams(1).setAudioAttributes(attrs).build()
        oneId = pool?.load(context, R.raw.radar_beep_1, 1) ?: 0
        threeId = pool?.load(context, R.raw.radar_beep_3, 1) ?: 0
        loaded = true
    }

    fun stop() {
        generation++
        try { pool?.autoPause() } catch (_: Exception) { }
    }

    fun play(context: Context, triple: Boolean, test: Boolean = false) {
        val p = LauncherRadarStore.prefs(context)
        if (!test && !p.getBoolean("sound", true)) return
        ensure(context)
        stop()
        val token = generation
        val volume = p.getInt("volume", 60).coerceIn(10, 100) / 100f
        h.postDelayed({
            if (token != generation) return@postDelayed
            try {
                val id = if (triple) threeId else oneId
                if (id != 0) pool?.play(id, volume, volume, 1, 0, 1f)
            } catch (_: Exception) { }
        }, 60L)
    }
}

/** Independent from trip recording. Started only by an explicit action in the visible launcher. */
class LauncherRadarService : Service(), LocationListener {
    companion object {
        const val STOP = "com.fabio.carlauncher.STOP_RADARS"
        @Volatile var running = false
        @Volatile var event: LauncherRadarEvent? = null
        @Volatile var eventAt = 0L
        @Volatile var lastFixAt = 0L
    }
    private val h = Handler(Looper.getMainLooper())
    private var engine: LauncherRadarEngine? = null
    private var alive = false
    private var promoted = false
    override fun onBind(intent: Intent?) = null
    override fun onCreate() { super.onCreate(); alive = true }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if(intent?.action == STOP) { stopSelf(); return START_NOT_STICKY }
        if(running) return START_NOT_STICKY
        val p = LauncherRadarStore.prefs(this)
        if(checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            LauncherErrorLog.record(this,"Radar sem permissão",SecurityException("Localização precisa revogada"))
            stopSelf(); return START_NOT_STICKY
        }
        try {
            val channel = "launcher_radar_monitor"
            val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            if(Build.VERSION.SDK_INT >= 26) manager.createNotificationChannel(NotificationChannel(channel, "Alertas de pontos cadastrados", NotificationManager.IMPORTANCE_LOW))
            val flagsPi = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            val open = PendingIntent.getActivity(this, 910, Intent(this, MainActivity::class.java), flagsPi)
            val stop = PendingIntent.getService(this, 911, Intent(this, LauncherRadarService::class.java).setAction(STOP), flagsPi)
            val builder = if(Build.VERSION.SDK_INT >= 26) Notification.Builder(this, channel) else Notification.Builder(this)
            val n = builder.setSmallIcon(android.R.drawable.ic_menu_mylocation)
                .setContentTitle("Alertas de radares ativos")
                .setContentText("GPS e base local. Não detecta radares em operação.")
                .setContentIntent(open).setOngoing(true)
                .addAction(Notification.Action.Builder(null, "Parar", stop).build()).build()
            LauncherForeground.promote(this,910,n)
            promoted = true
            if(!p.getBoolean("enabled",false) || !p.getBoolean("mapping_confirmed",false)) { stopSelf();return START_NOT_STICKY }
            running = true; lastFixAt = 0L; event = null
            Thread {
                try {
                    val points = LauncherRadarStore.load(this)
                    require(points.isNotEmpty()) { "Base vazia" }
                    val created = LauncherRadarEngine(this, points)
                    h.post {
                        if(alive) {
                            try {
                                engine = created
                                val lm = getSystemService(LOCATION_SERVICE) as LocationManager
                                require(lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) { "Ative o GPS" }
                                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, this, Looper.getMainLooper())
                            } catch(e: Exception) { failure(e) }
                        }
                    }
                } catch(e: Exception) { h.post { if(alive) failure(e) } }
            }.start()
        } catch(e: Exception) { failure(e) }
        return START_NOT_STICKY
    }
    private fun failure(e: Exception) {
        android.widget.Toast.makeText(this, "Monitor não iniciado: ${e.message}", android.widget.Toast.LENGTH_LONG).show()
        LauncherRadarStore.prefs(this).edit().putBoolean("enabled",false).apply()
        LauncherForeground.failAndStop(this,910,promoted,e)
    }
    override fun onLocationChanged(location: Location) {
        if(!LauncherRadarStore.prefs(this).getBoolean("enabled", false)) { stopSelf(); return }
        val age = SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos
        if(age in 0L..5_000_000_000L && location.hasAccuracy() && location.accuracy <= 30f) lastFixAt = SystemClock.elapsedRealtime()
        val result = engine?.feed(location) ?: return
        event = result; eventAt = SystemClock.elapsedRealtime()
        if (result.point.speed > 0) LauncherSpeedSettings.applyRadar(this, result.point.speed)
        LauncherRadarAudio.play(this, result.triple)
        val p = result.point
        val limit = if(p.speed > 0) " · ${p.speed} km/h cadastrados" else ""
        val text = "${LauncherRadarStore.categoryName(LauncherRadarStore.category(this,p.type))} · ${result.meters} m$limit"
        // Reuse the ongoing notification: visual information is available even with another app open.
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        val open = PendingIntent.getActivity(this, 910, Intent(this, MainActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 911, Intent(this, LauncherRadarService::class.java).setAction(STOP), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val b = if(Build.VERSION.SDK_INT >= 26) Notification.Builder(this, "launcher_radar_monitor") else Notification.Builder(this)
        try { nm.notify(910, b.setSmallIcon(android.R.drawable.ic_menu_mylocation).setContentTitle("Ponto cadastrado à frente").setContentText(text).setContentIntent(open).setOngoing(true).addAction(Notification.Action.Builder(null,"Parar",stop).build()).build()) } catch(_:Exception) { }
    }
    override fun onProviderEnabled(provider: String) { }
    override fun onProviderDisabled(provider: String) { lastFixAt = 0L }
    @Suppress("DEPRECATION") override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) { }
    override fun onDestroy() {
        alive=false; running=false; lastFixAt=0L
        try { (getSystemService(LOCATION_SERVICE) as LocationManager).removeUpdates(this) } catch(_:Exception) { }
        LauncherRadarAudio.stop(); stopForeground(true); super.onDestroy()
    }
}
