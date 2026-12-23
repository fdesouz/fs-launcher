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
import android.provider.Settings
import kotlin.math.roundToInt

object LauncherRadarAudio {
    private val h = Handler(Looper.getMainLooper())
    private var pool: SoundPool? = null
    private var oneId = 0
    private var threeId = 0
    private val ready = mutableSetOf<Int>()
    private val failed = mutableSetOf<Int>()
    private var streamId = 0
    private data class Request(val context: Context, val triple: Boolean, val test: Boolean)
    private var pending: Request? = null
    private var timeout: Runnable? = null

    private fun log(context: Context, message: String) {
        LauncherErrorLog.record(context, "Audio dos radares", IllegalStateException(message))
    }

    private fun clearPending() {
        timeout?.let { h.removeCallbacks(it) }
        timeout = null
        pending = null
    }

    private fun stopNow() {
        clearPending()
        if (streamId != 0) {
            try { pool?.stop(streamId) } catch (_: Exception) { }
        }
        streamId = 0
    }

    private fun ensure(context: Context): Boolean {
        if (pool != null) return true
        return try {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION_EVENT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            val created = SoundPool.Builder().setMaxStreams(1).setAudioAttributes(attrs).build()
            pool = created
            ready.clear(); failed.clear()
            created.setOnLoadCompleteListener { source, id, status ->
                h.post {
                    if (pool === source) {
                        if (status == 0) ready.add(id)
                        else {
                            failed.add(id)
                            log(context, "Falha ao carregar WAV: sample=$id, status=$status")
                        }
                        playPending()
                    }
                }
            }
            oneId = created.load(context, R.raw.radar_beep_1, 1)
            threeId = created.load(context, R.raw.radar_beep_3, 1)
            check(oneId != 0 && threeId != 0) { "SoundPool nao aceitou os arquivos WAV" }
            true
        } catch (e: Exception) {
            try { pool?.release() } catch (_: Exception) { }
            pool = null; oneId = 0; threeId = 0
            ready.clear(); failed.clear()
            LauncherErrorLog.record(context, "Inicializacao do audio dos radares", e)
            false
        }
    }

    private fun playPending() {
        val request = pending ?: return
        val id = if (request.triple) threeId else oneId
        if (id in failed) { clearPending(); return }
        if (id !in ready) return
        clearPending()
        val p = LauncherRadarStore.prefs(request.context)
        if (!request.test && !p.getBoolean("sound", true)) return
        val volume = p.getInt("volume", 60).coerceIn(10, 100) / 100f
        try {
            val stream = pool?.play(id, volume, volume, 1, 0, 1f) ?: 0
            streamId = stream
            if (stream == 0) log(request.context, "SoundPool recusou a reproducao: sample=$id")
        } catch (e: Exception) {
            LauncherErrorLog.record(request.context, "Reproducao do bipe", e)
        }
    }

    fun stop() {
        if (Looper.myLooper() == Looper.getMainLooper()) stopNow()
        else h.post { stopNow() }
    }

    fun play(context: Context, triple: Boolean, test: Boolean = false) {
        val app = context.applicationContext
        if (Looper.myLooper() != Looper.getMainLooper()) {
            h.post { play(app, triple, test) }
            return
        }
        val p = LauncherRadarStore.prefs(app)
        if (!test && !p.getBoolean("sound", true)) { stopNow(); return }
        stopNow()
        if (!ensure(app)) return
        val request = Request(app, triple, test)
        pending = request
        val expiration = Runnable {
            if (pending === request) {
                clearPending()
                log(app, "Tempo esgotado ao carregar bipe; aviso sonoro cancelado")
                try { pool?.release() } catch (_: Exception) { }
                pool = null; oneId = 0; threeId = 0
                ready.clear(); failed.clear()
            }
        }
        timeout = expiration
        h.postDelayed(expiration, 3000L)
        playPending()
    }
}

/** Independent from trip recording. Started only by an explicit action in the visible launcher. */
class LauncherRadarService : Service(), LocationListener {
    companion object {
        const val STOP = "com.fabio.carlauncher.STOP_RADARS"
        private const val MONITOR_CHANNEL = "launcher_radar_monitor"
        private const val ALERT_CHANNEL = "launcher_radar_alert"
        private const val MONITOR_NOTIFICATION_ID = 910
        private const val ALERT_NOTIFICATION_ID = 912
        // Aviso triplo fica fixo até passar do ponto (ou até este limite de segurança).
        private const val PIN_TIMEOUT_MS = 300_000L
        private const val PIN_PASSED_MARGIN_M = 50f
        @Volatile var running = false
        @Volatile var event: LauncherRadarEvent? = null
        @Volatile var eventAt = 0L
        @Volatile var lastFixAt = 0L
        /** Aviso do ponto mais próximo enquanto está fixo; null quando não há nenhum. A distância é atualizada a cada posição do GPS. */
        @Volatile var pinned: LauncherRadarEvent? = null
    }
    private val h = Handler(Looper.getMainLooper())
    private var engine: LauncherRadarEngine? = null
    private var alive = false
    private var promoted = false
    private var pinPoint: LauncherRadarPoint? = null
    private var pinClosest = Float.MAX_VALUE
    private var pinSince = 0L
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
            val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            if(Build.VERSION.SDK_INT >= 26) {
                manager.createNotificationChannel(NotificationChannel(MONITOR_CHANNEL, "Alertas de pontos cadastrados", NotificationManager.IMPORTANCE_LOW))
                val alert = NotificationChannel(ALERT_CHANNEL, "Aviso de radar à frente", NotificationManager.IMPORTANCE_HIGH).apply {
                    enableVibration(true)
                    setSound(Settings.System.DEFAULT_NOTIFICATION_URI, null)
                }
                manager.createNotificationChannel(alert)
            }
            val flagsPi = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            val open = PendingIntent.getActivity(this, 910, Intent(this, MainActivity::class.java), flagsPi)
            val stop = PendingIntent.getService(this, 911, Intent(this, LauncherRadarService::class.java).setAction(STOP), flagsPi)
            val builder = if(Build.VERSION.SDK_INT >= 26) Notification.Builder(this, MONITOR_CHANNEL) else Notification.Builder(this)
            val n = builder.setSmallIcon(android.R.drawable.ic_menu_mylocation)
                .setContentTitle("Alertas de radares ativos")
                .setContentText("GPS e base local. Não detecta radares em operação.")
                .setContentIntent(open).setOngoing(true)
                .addAction(Notification.Action.Builder(null, "Parar", stop).build()).build()
            LauncherForeground.promote(this, MONITOR_NOTIFICATION_ID, n)
            promoted = true
            if(!p.getBoolean("enabled",false) || !p.getBoolean("mapping_confirmed",false)) { stopSelf();return START_NOT_STICKY }
            running = true; lastFixAt = 0L; event = null; pinned = null; pinPoint = null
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
        LauncherForeground.failAndStop(this, MONITOR_NOTIFICATION_ID, promoted, e)
    }
    override fun onLocationChanged(location: Location) {
        if(!LauncherRadarStore.prefs(this).getBoolean("enabled", false)) { stopSelf(); return }
        val age = SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos
        if(age in 0L..5_000_000_000L && location.hasAccuracy() && location.accuracy <= 30f) lastFixAt = SystemClock.elapsedRealtime()
        // Bipe de excesso tambem com outro app na frente (mesmo limite, excedente e trava de 15 s)
        try {
            if(location.hasSpeed() && age in 0L..5_000_000_000L) {
                LauncherSpeedAlert.check(this, location.speed * 3.6f, LauncherSpeedSettings.limit(this))
            }
        } catch(e: Exception) { LauncherErrorLog.record(this, "Bipe de excesso no monitor", e) }
        try { updatePin(location) } catch(e: Exception) { LauncherErrorLog.record(this, "Aviso fixo do radar", e); clearPin() }
        val result = engine?.feed(location) ?: return
        event = result; eventAt = SystemClock.elapsedRealtime()
        if (result.point.speed > 0) LauncherSpeedSettings.applyRadar(this, result.point.speed)
        LauncherRadarAudio.play(this, result.triple)
        val text = alertText(result.point, result.meters)
        if (result.triple) {
            // Aviso triplo: fica fixo até passar do ponto.
            pinPoint = result.point
            pinClosest = result.meters.toFloat()
            pinSince = SystemClock.elapsedRealtime()
            pinned = result
            showRadarAlert(text, true)
            LauncherRadarOverlay.sync(this, pinned)
        } else if (pinPoint == null) {
            showRadarAlert(text, false)
        }
        updateMonitorNotification(text)
    }

    private fun alertText(p: LauncherRadarPoint, meters: Int): String {
        val limit = if(p.speed > 0) " · ${p.speed} km/h cadastrados" else ""
        return "${LauncherRadarStore.categoryName(LauncherRadarStore.category(this,p.type))} · $meters m$limit"
    }

    /** Acompanha a distância até o ponto do aviso triplo e libera o aviso fixo quando o carro passa dele. */
    private fun updatePin(location: Location) {
        val point = pinPoint ?: return
        if (SystemClock.elapsedRealtime() - pinSince > PIN_TIMEOUT_MS) { clearPin(); return }
        val age = SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos
        if (age !in 0L..5_000_000_000L || !location.hasAccuracy() || location.accuracy > 50f) return
        val target = Location("radar").apply { latitude = point.lat; longitude = point.lon }
        val distance = location.distanceTo(target)
        if (distance < pinClosest) pinClosest = distance
        if (distance > pinClosest + PIN_PASSED_MARGIN_M) { clearPin(); return }
        val current = pinned ?: return
        val meters = distance.roundToInt()
        pinned = current.copy(meters = meters)
        showRadarAlert(alertText(point, meters), true, true)
        LauncherRadarOverlay.sync(this, pinned)
    }

    private fun clearPin() {
        pinPoint = null
        pinned = null
        pinClosest = Float.MAX_VALUE
        LauncherRadarOverlay.remove()
        try {
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).cancel(ALERT_NOTIFICATION_ID)
        } catch (_: Exception) { }
    }

    private fun showRadarAlert(text: String, pin: Boolean, quiet: Boolean = false) {
        try {
            val open = PendingIntent.getActivity(
                this,
                910,
                Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val builder = if (Build.VERSION.SDK_INT >= 26) {
                Notification.Builder(this, ALERT_CHANNEL)
            } else {
                @Suppress("DEPRECATION")
                Notification.Builder(this).apply { setDefaults(Notification.DEFAULT_ALL) }
            }
            val notification = builder
                .setSmallIcon(android.R.drawable.ic_dialog_alert)
                .setContentTitle("Radar à frente")
                .setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text))
                .setContentIntent(open)
                .setCategory(Notification.CATEGORY_ALARM)
                .setOngoing(pin)
                .setAutoCancel(!pin)
                .setOnlyAlertOnce(quiet)
                .build()
            val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(ALERT_NOTIFICATION_ID, notification)
            h.removeCallbacks(dismissAlert)
            if (!pin) h.postDelayed(dismissAlert, 15_000L)
        } catch (e: Exception) {
            LauncherErrorLog.record(this, "Notificação de radar", e)
        }
    }

    private val dismissAlert = Runnable {
        try {
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
                .cancel(ALERT_NOTIFICATION_ID)
        } catch (_: Exception) { }
    }

    private fun updateMonitorNotification(text: String) {
        try {
            val open = PendingIntent.getActivity(
                this,
                910,
                Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val stop = PendingIntent.getService(
                this,
                911,
                Intent(this, LauncherRadarService::class.java).setAction(STOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val builder = if (Build.VERSION.SDK_INT >= 26) {
                Notification.Builder(this, MONITOR_CHANNEL)
            } else {
                Notification.Builder(this)
            }
            val notification = builder
                .setSmallIcon(android.R.drawable.ic_menu_mylocation)
                .setContentTitle("Ponto cadastrado à frente")
                .setContentText(text)
                .setContentIntent(open)
                .setOngoing(true)
                .addAction(Notification.Action.Builder(null, "Parar", stop).build())
                .build()
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
                .notify(MONITOR_NOTIFICATION_ID, notification)
        } catch (e: Exception) {
            LauncherErrorLog.record(this, "Atualização da notificação do monitor", e)
        }
    }

    override fun onProviderEnabled(provider: String) { }
    override fun onProviderDisabled(provider: String) { lastFixAt = 0L }
    @Suppress("DEPRECATION") override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) { }
    override fun onDestroy() {
        alive=false; running=false; lastFixAt=0L; pinned=null; pinPoint=null
        LauncherRadarOverlay.remove()
        h.removeCallbacks(dismissAlert)
        try {
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
                .cancel(ALERT_NOTIFICATION_ID)
        } catch (_: Exception) { }
        try { (getSystemService(LOCATION_SERVICE) as LocationManager).removeUpdates(this) } catch(_:Exception) { }
        LauncherRadarAudio.stop(); stopForeground(true); super.onDestroy()
    }
}
