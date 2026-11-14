package com.fabio.carlauncher

import android.Manifest
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.*
import android.os.*
import android.provider.Settings

/** Session must be started explicitly from the visible Activity. No boot autostart. */
class LauncherTripService : Service(), LocationListener {
    companion object {
        const val ACTION_PAUSE = "com.fabio.carlauncher.PAUSE_TRIP"
        const val ACTION_RESET = "com.fabio.carlauncher.RESET_TRIP"
        @Volatile var live = false
        @Volatile var speedKmh = -1f
        @Volatile var fixAt = 0L
        @Volatile var lastMotionAt = 0L
    }
    private val h = Handler(Looper.getMainLooper())
    private val p by lazy { getSharedPreferences("launcher_trip", MODE_PRIVATE) }
    private var active = false
    private var promoted = false
    private var meters = 0.0
    private var totalMs = 0L
    private var movingMs = 0L
    private var maxKmh = 0f
    private var observedMs = 0L
    private var lastSampleNs = 0L
    private var previousSpeed = 0f
    private var lastTick = 0L
    private var sinceSave = 0L
    private var lastPoint: Location? = null
    override fun onBind(intent: Intent?) = null
    override fun onCreate() {
        super.onCreate()
        meters = java.lang.Double.longBitsToDouble(p.getLong("meters", 0L))
        totalMs = p.getLong("total_ms", 0L); movingMs = p.getLong("moving_ms", 0L)
        observedMs = p.getLong("observed_ms", 0L); maxKmh = p.getFloat("max_kmh", 0f)
    }
    private fun snapshot() {
        p.edit().putLong("meters", java.lang.Double.doubleToLongBits(meters))
            .putLong("total_ms", totalMs).putLong("moving_ms", movingMs)
            .putLong("observed_ms", observedMs).putFloat("max_kmh", maxKmh).apply()
    }
    private val tick = object : Runnable {
        override fun run() {
            if (!active) return
            val now = SystemClock.elapsedRealtime()
            totalMs += (now - lastTick).coerceAtLeast(0L)
            lastTick = now
            if (now - sinceSave >= 5000L) { snapshot(); sinceSave = now }
            h.postDelayed(this, 1000L)
        }
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_PAUSE || intent?.action == ACTION_RESET) {
            if (intent.action == ACTION_RESET) {
                meters = 0.0; totalMs = 0; movingMs = 0; observedMs = 0; maxKmh = 0f
            }
            snapshot(); stopSelf(); return START_NOT_STICKY
        }
        if (active) return START_NOT_STICKY
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            LauncherErrorLog.record(this,"Viagem sem permissão",SecurityException("Localização precisa revogada"))
            stopSelf(); return START_NOT_STICKY
        }
        try {
            val channel = "launcher_trip_location"
            val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel(channel, "Viagem GPS", NotificationManager.IMPORTANCE_LOW))
            val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            val open = PendingIntent.getActivity(this, 800, Intent(this, MainActivity::class.java), piFlags)
            val pause = PendingIntent.getService(this, 801, Intent(this, LauncherTripService::class.java).setAction(ACTION_PAUSE), piFlags)
            val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, channel) else Notification.Builder(this)
            val n = builder.setSmallIcon(android.R.drawable.ic_menu_mylocation)
                .setContentTitle("Viagem GPS em andamento")
                .setContentText("Registrando percurso. Toque para abrir a launcher.")
                .setContentIntent(open).setOngoing(true)
                .addAction(Notification.Action.Builder(null, "Pausar", pause).build()).build()
            LauncherForeground.promote(this,800,n)
            promoted = true
            active = true; live = true
            speedKmh = -1f; fixAt = 0L; lastMotionAt = 0L
            lastSampleNs = 0L; lastPoint = null
            val lm = getSystemService(LOCATION_SERVICE) as LocationManager
            require(lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) { "Ative o GPS." }
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, this, Looper.getMainLooper())
            lastTick = SystemClock.elapsedRealtime(); sinceSave = lastTick
            h.post(tick)
        } catch (e: Exception) {
            android.widget.Toast.makeText(this, "Viagem não iniciada: ${e.message}", android.widget.Toast.LENGTH_LONG).show()
            LauncherForeground.failAndStop(this,800,promoted,e)
        }
        return START_NOT_STICKY
    }
    override fun onLocationChanged(loc: Location) {
        val nowNs = SystemClock.elapsedRealtimeNanos()
        val ageNs = nowNs - loc.elapsedRealtimeNanos
        if (ageNs !in 0L..5_000_000_000L || !loc.hasAccuracy() || loc.accuracy > 30f || !loc.hasSpeed()) return
        if (Build.VERSION.SDK_INT >= 26 && loc.hasSpeedAccuracy() && loc.speedAccuracyMetersPerSecond > 2f) return
        if (loc.speed < 0f || loc.speed > 70f) return
        val sampleNs = loc.elapsedRealtimeNanos
        if (lastSampleNs > 0 && sampleNs <= lastSampleNs) return
        val dt = if (lastSampleNs == 0L) 0.0 else (sampleNs - lastSampleNs) / 1e9
        val velocity = if (loc.speed * 3.6f < 4f) 0f else loc.speed
        val old = lastPoint
        if (dt in 0.2..5.0) {
            if (kotlin.math.abs(velocity - previousSpeed) / dt > 8.0) {
                lastSampleNs = 0L; lastPoint = null; speedKmh = -1f; fixAt = 0L; return
            }
            if (old != null && old.distanceTo(loc) > 70.0 * dt + old.accuracy + loc.accuracy) {
                lastSampleNs = 0L; lastPoint = null; return
            }
            observedMs += (dt * 1000).toLong()
            if (velocity > 0f && previousSpeed > 0f) {
                // Integrate receiver speed, avoiding position jitter while stationary.
                meters += (velocity + previousSpeed) * 0.5 * dt
                movingMs += (dt * 1000).toLong()
                maxKmh = maxOf(maxKmh, minOf(velocity, previousSpeed) * 3.6f)
            }
        }
        previousSpeed = velocity; lastSampleNs = sampleNs; lastPoint = Location(loc)
        speedKmh = velocity * 3.6f; fixAt = SystemClock.elapsedRealtime()
        if (velocity > 0f) lastMotionAt = fixAt
    }
    override fun onProviderEnabled(provider: String) { }
    override fun onProviderDisabled(provider: String) { speedKmh = -1f; fixAt = 0L; lastSampleNs = 0L; lastPoint = null }
    @Suppress("DEPRECATION")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) { }
    override fun onDestroy() {
        active = false; live = false; h.removeCallbacks(tick)
        try { (getSystemService(LOCATION_SERVICE) as LocationManager).removeUpdates(this) } catch (_: Exception) { }
        snapshot(); speedKmh = -1f; fixAt = 0L; lastMotionAt = 0L
        stopForeground(true); super.onDestroy()
    }
}
