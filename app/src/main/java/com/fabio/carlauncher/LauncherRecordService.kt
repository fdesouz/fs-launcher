package com.fabio.carlauncher

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.widget.Toast
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Grava os dados do OBD2 em um .txt (colunas separadas por ponto e vírgula), mesmo com outro app na frente. */
class LauncherRecordService : Service(), LocationListener {
    companion object {
        const val ACTION_STOP = "com.fabio.carlauncher.STOP_RECORDING"
        private const val CHANNEL = "launcher_recording"
        private const val NOTIF_ID = 810
        private const val INTERVAL_MS = 2000L
        private const val MAX_BYTES = 20L * 1024L * 1024L
        private const val MAX_MS = 4L * 60L * 60L * 1000L
        private const val IDLE_STOP_MS = 10L * 60L * 1000L

        @Volatile var live = false
        @Volatile var lines = 0
        @Volatile var bytes = 0L
        @Volatile var fileName = ""

        fun start(context: Context) {
            val i = Intent(context, LauncherRecordService::class.java)
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(i) else context.startService(i)
        }

        fun stop(context: Context) {
            context.startService(Intent(context, LauncherRecordService::class.java).setAction(ACTION_STOP))
        }

        fun toggle(activity: Activity, mgr: LauncherObdManager?) {
            if (live) {
                stop(activity)
                return
            }
            if (activity.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                Toast.makeText(activity, "Conceda a localização precisa ao launcher para gravar em segundo plano.", Toast.LENGTH_LONG).show()
                return
            }
            if (mgr == null || mgr.getSelectedDeviceAddress() == null) {
                Toast.makeText(activity, "Escolha o leitor OBD2 antes de gravar.", Toast.LENGTH_LONG).show()
                return
            }
            start(activity)
        }
    }

    private val thread = HandlerThread("Launcher-REC").apply { start() }
    private val h = Handler(thread.looper)
    private val ui = Handler(Looper.getMainLooper())
    private val clock = SimpleDateFormat("HH:mm:ss", Locale.US)
    private var out: OutputStream? = null
    private var startAt = 0L
    private var lastFreshAt = 0L
    private var wasStale = false
    private var lastSeq = -1L
    @Volatile private var lastGpsKmh = -1f
    @Volatile private var lastGpsAt = 0L
    @Volatile private var lastAlt = Double.NaN
    @Volatile private var lastVAcc = -1f
    private var promoted = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (live) return START_NOT_STICKY
        try {
            val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Gravação de dados", NotificationManager.IMPORTANCE_LOW))
            val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            val open = PendingIntent.getActivity(this, 810, Intent(this, MainActivity::class.java), piFlags)
            val stopPi = PendingIntent.getService(this, 811, Intent(this, LauncherRecordService::class.java).setAction(ACTION_STOP), piFlags)
            val n = Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_menu_save)
                .setContentTitle("Gravando dados do carro")
                .setContentText("Toque para abrir o launcher. Use Parar para encerrar.")
                .setContentIntent(open).setOngoing(true)
                .addAction(Notification.Action.Builder(null, "Parar", stopPi).build()).build()
            LauncherForeground.promote(this, NOTIF_ID, n)
            promoted = true
            out = openFile()
            writeHeader()
            bytes = bytes.coerceAtLeast(0L)
            lines = 0
            startAt = SystemClock.elapsedRealtime()
            lastFreshAt = startAt
            wasStale = false
            lastSeq = -1L
            live = true
            LauncherObdHolder.get(applicationContext).start()
            startGps()
            h.post(tick)
            ui.post { Toast.makeText(applicationContext, "Gravando em Download/FS-Launcher/$fileName", Toast.LENGTH_LONG).show() }
        } catch (e: Exception) {
            ui.post { Toast.makeText(applicationContext, "Gravação não iniciada: ${e.message}", Toast.LENGTH_LONG).show() }
            LauncherForeground.failAndStop(this, NOTIF_ID, promoted, e)
        }
        return START_NOT_STICKY
    }

    private fun openFile(): OutputStream {
        val name = "FS-Launcher-REC-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".txt"
        fileName = name
        bytes = 0L
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/FS-Launcher")
            }
            val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("não foi possível criar o arquivo")
            return contentResolver.openOutputStream(uri)
                ?: throw IllegalStateException("não foi possível gravar o arquivo")
        }
        val dir = File(getExternalFilesDir(null), "Gravacoes")
        dir.mkdirs()
        return FileOutputStream(File(dir, name))
    }

    private fun write(line: String) {
        val b = (line + "\n").toByteArray(Charsets.UTF_8)
        val o = out ?: return
        o.write(b)
        o.flush()
        bytes += b.size
    }

    private fun writeHeader() {
        write("# FS-Launcher - gravacao de dados (colunas separadas por ponto e virgula)")
        write("# " + SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date()))
        write("# FS-Launcher " + LauncherErrorLog.version(this))
        write("# Android " + Build.VERSION.RELEASE + " / API " + Build.VERSION.SDK_INT + " / " + Build.MANUFACTURER + " " + Build.MODEL)
        write("# Leitor: " + (LauncherObdHolder.get(applicationContext).getSelectedDeviceAddress() ?: "-"))
        write("# Uma linha a cada 2 s. idade_ms = idade da leitura do OBD2. Os blocos 2191 e 2103 so aparecem quando mudam (a cada uns 3 s).")
        write("# alt_gps = altitude do GPS em metros e prec_alt = precisao vertical em metros; servem so para estimar relevo.")
        write("hora;idade_ms;estado;vel_obd;vel_gps;rpm;carga;acel;motor;bateria;cvt_temp;pri;sec;rel;bloco2191;bloco2103;alt_gps;prec_alt")
    }

    private fun startGps() {
        try {
            val lm = getSystemService(LOCATION_SERVICE) as LocationManager
            if (lm.allProviders.contains(LocationManager.GPS_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, this, thread.looper)
            }
        } catch (e: SecurityException) {
        } catch (e: IllegalArgumentException) {
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!live) return
            try {
                sample()
            } catch (e: Exception) {
                if (live) {
                    LauncherErrorLog.record(this@LauncherRecordService, "Gravação de dados", e)
                    ui.post { stopSelf() }
                }
                return
            }
            if (live) h.postDelayed(this, INTERVAL_MS)
        }
    }

    private fun sample() {
        val now = SystemClock.elapsedRealtime()
        if (now - startAt > MAX_MS || bytes > MAX_BYTES) {
            ui.post {
                Toast.makeText(applicationContext, "Gravação encerrada: limite de tempo ou de tamanho.", Toast.LENGTH_LONG).show()
                stopSelf()
            }
            live = false
            return
        }
        val mgr = LauncherObdHolder.peek()
        val d = mgr?.latestData
        val age = if (d != null && d.timestamp > 0L) now - d.timestamp else Long.MAX_VALUE
        val fresh = mgr != null && d != null && mgr.state == LauncherObdManager.ConnectionState.CONNECTED && age < 10_000L
        if (!fresh || mgr == null || d == null) {
            if (!wasStale) {
                write("# " + clock.format(Date()) + " sem dados do OBD2 (estado=" + (mgr?.state ?: "-") + ")")
                wasStale = true
            }
            if (now - lastFreshAt > IDLE_STOP_MS) {
                ui.post {
                    Toast.makeText(applicationContext, "Gravação encerrada: 10 minutos sem dados do OBD2.", Toast.LENGTH_LONG).show()
                    stopSelf()
                }
                live = false
            }
            return
        }
        lastFreshAt = now
        if (wasStale) {
            write("# " + clock.format(Date()) + " dados do OBD2 voltaram")
            wasStale = false
        }
        val seqNow = mgr.tcmSeq
        val newBlock = seqNow != lastSeq
        if (newBlock) lastSeq = seqNow
        val b91 = if (newBlock) mgr.lastHex91 else ""
        val b03 = if (newBlock) mgr.lastHex03 else ""
        val gpsFresh = lastGpsAt != 0L && now - lastGpsAt < 5000L
        val gps = if (gpsFresh && lastGpsKmh >= 0f) String.format(Locale.US, "%.1f", lastGpsKmh) else ""
        val altValue = lastAlt
        val alt = if (gpsFresh && !altValue.isNaN()) String.format(Locale.US, "%.1f", altValue) else ""
        val vAcc = if (gpsFresh && !altValue.isNaN() && lastVAcc >= 0f) String.format(Locale.US, "%.0f", lastVAcc) else ""
        val volt = if (d.batteryVoltage > 0f) String.format(Locale.US, "%.1f", d.batteryVoltage) else ""
        val rel = if (d.ratio > 0f) String.format(Locale.US, "%.2f", d.ratio) else ""
        fun n(v: Int): String = if (v >= 0) v.toString() else ""
        write(
            listOf(
                clock.format(Date()), age.toString(), "OK", n(d.speedKmh), gps, n(d.rpm),
                n(d.loadPct), n(d.throttlePct), n(d.coolantTempC), volt, n(d.cvtFluidTempC),
                n(d.priRpm), n(d.secRpm), rel, b91, b03, alt, vAcc
            ).joinToString(";")
        )
        lines++
    }

    override fun onLocationChanged(loc: Location) {
        if (loc.hasSpeed()) {
            lastGpsKmh = loc.speed * 3.6f
            lastGpsAt = SystemClock.elapsedRealtime()
        }
        if (loc.hasAltitude()) {
            lastAlt = loc.altitude
            lastVAcc = if (Build.VERSION.SDK_INT >= 26 && loc.hasVerticalAccuracy()) loc.verticalAccuracyMeters else -1f
            if (lastGpsAt == 0L) lastGpsAt = SystemClock.elapsedRealtime()
        }
    }

    override fun onProviderEnabled(provider: String) {}

    override fun onProviderDisabled(provider: String) {
        lastGpsKmh = -1f
        lastGpsAt = 0L
        lastAlt = Double.NaN
        lastVAcc = -1f
    }

    @Suppress("DEPRECATION")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}

    override fun onDestroy() {
        val wasLive = live
        live = false
        h.removeCallbacksAndMessages(null)
        try {
            (getSystemService(LOCATION_SERVICE) as LocationManager).removeUpdates(this)
        } catch (_: Exception) {
        }
        try {
            out?.close()
        } catch (_: Exception) {
        }
        out = null
        thread.quitSafely()
        if (!LauncherObdHolder.uiVisible) LauncherObdHolder.peek()?.stop()
        stopForeground(true)
        if (wasLive) {
            val kb = (bytes + 1023L) / 1024L
            val msg = "Gravação salva: $lines linhas, $kb KB, em Download/FS-Launcher/$fileName"
            ui.post { Toast.makeText(applicationContext, msg, Toast.LENGTH_LONG).show() }
        }
        super.onDestroy()
    }
}
