package com.fabio.fsradio

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.SharedPreferences
import android.os.Binder
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Cliente do servico do radio de fabrica (com.hcn.autoradio, FMPlugService), interface IRadioServiceAPI.
 * Os codigos de chamada foram lidos do APK V.1.0.2512171412 e validados na central (ver radio/docs/PROTOCOLO.md).
 * A conexao e feita com o contexto do aplicativo, entao continua ativa quando a tela fecha e o radio segue tocando.
 *
 * Sem o radio de fabrica instalado (por exemplo no celular), entra em modo de demonstracao: estacoes e comandos
 * simulados, so para ver e testar a interface.
 */
object RadioClient {
    const val PKG = "com.hcn.autoradio"
    private const val CLS = "com.hcn.autoradio.service.FMPlugService"
    private const val ACTION = "com.hcn.autoradio.FM_PLUG_SERVICE"
    private const val DESC = "com.hcn.autoradio.IRadioServiceAPI"
    private const val CB_DESC = "com.hcn.autoradio.IRadioCallBack"

    private const val T_REGISTER_CLIENT = 1
    private const val T_UNREGISTER_CLIENT = 2
    private const val T_REGISTER_CB = 3
    private const val T_UNREGISTER_CB = 4
    private const val T_BAND = 5
    private const val T_SEEK_DOWN = 9
    private const val T_SEEK_UP = 10
    private const val T_MANUAL_UP = 11
    private const val T_MANUAL_DOWN = 12
    private const val T_GOTO_FREQ = 14
    private const val T_GET_BAND = 18
    private const val T_GET_FREQ = 19
    private const val T_GET_RDS_PS = 20
    private const val T_IS_SEEK = 26
    private const val T_IS_STEREO = 27
    private const val T_REQ_PLAY = 29
    private const val T_REL_PLAY = 32

    const val BAND_AM = 3
    val BAND_NAMES = arrayOf("FM1", "FM2", "FM3", "AM")

    fun minKhz(band: Int) = if (band == BAND_AM) 520 else 76000
    fun maxKhz(band: Int) = if (band == BAND_AM) 1710 else 108000
    fun stepKhz(band: Int) = if (band == BAND_AM) 10 else 100

    data class State(
        val connected: Boolean,
        val band: Int,
        val freqKhz: Int,
        val stereo: Boolean,
        val ps: String,
        val seeking: Boolean,
        val demo: Boolean = false
    )

    @Volatile var state = State(false, 0, 0, false, "", false)
        private set
    @Volatile var isDemo = false
        private set
    @Volatile private var lastInfo = ""

    private var appCtx: Context? = null
    private lateinit var prefs: SharedPreferences
    private var service: IBinder? = null
    private var binding = false
    private var audioRequested = false
    private var stereoStreak = 0
    @Volatile private var cbRegistered = false
    @Volatile private var polling = false

    private val main = Handler(Looper.getMainLooper())
    private val ioThread = HandlerThread("fsradio-io").apply { start() }
    private val io = Handler(ioThread.looper)
    private val listeners = CopyOnWriteArrayList<(State) -> Unit>()

    private val clientBinder = Binder().apply { attachInterface(null, "com.fabio.fsradio.client") }
    private val callback = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code == 1) {
                return try {
                    data.enforceInterface(CB_DESC)
                    val event = data.readInt()
                    val text = data.readString()
                    reply?.writeNoException()
                    lastInfo = "evento " + event + " " + (text ?: "")
                    true
                } catch (e: Throwable) {
                    false
                }
            }
            return super.onTransact(code, data, reply, flags)
        }
    }.also { it.attachInterface(null, CB_DESC) }

    // ------------------------------------------------------------------ configuracoes

    var seekInverted: Boolean
        get() = prefs.getBoolean("seek_inverted", false)
        set(v) { prefs.edit().putBoolean("seek_inverted", v).apply() }

    var autoAudio: Boolean
        get() = prefs.getBoolean("auto_audio", true)
        set(v) { prefs.edit().putBoolean("auto_audio", v).apply() }

    fun info(): String = if (isDemo) "modo demonstração (sem o rádio da central)" else if (lastInfo.isEmpty()) "nada a informar" else lastInfo

    // ------------------------------------------------------------------ modo demonstracao (so na thread principal)

    private var dBand = 0
    private var dFreq = 98100
    private var dSeeking = false
    private val dFm = intArrayOf(87900, 91300, 94500, 98100, 101300, 104500, 107100)
    private val dAm = intArrayOf(620, 810, 980, 1130, 1360)
    private val dDefaults = intArrayOf(98100, 91300, 104500, 810)

    private fun demoPublish() {
        publish(State(true, dBand, dFreq, !dSeeking && dBand != BAND_AM, "", dSeeking, true))
    }

    private fun demoStep(up: Boolean) {
        val s = stepKhz(dBand)
        dFreq = (dFreq + (if (up) s else -s)).coerceIn(minKhz(dBand), maxKhz(dBand))
        demoPublish()
    }

    private fun demoSeek(up: Boolean) {
        if (dSeeking) return
        dSeeking = true
        demoPublish()
        val list = if (dBand == BAND_AM) dAm else dFm
        val goal = if (up) (list.firstOrNull { it > dFreq } ?: list.first()) else (list.lastOrNull { it < dFreq } ?: list.last())
        main.postDelayed({ dFreq = goal; dSeeking = false; demoPublish() }, 1400)
    }

    private fun demoTune(kHz: Int) {
        dFreq = kHz.coerceIn(minKhz(dBand), maxKhz(dBand))
        demoPublish()
    }

    private fun demoBand(b: Int) {
        dBand = b
        dFreq = dDefaults[b]
        demoPublish()
    }

    // ------------------------------------------------------------------ conexao

    /** O servico de fabrica cria a lista de callbacks depois do onCreate: antes disso o registro da NullPointerException. */
    private fun registerCb(attempt: Int) {
        if (service == null || cbRegistered) return
        val ok = tx(T_REGISTER_CB, { it.writeStrongBinder(callback) }) { true }
        if (ok == true) {
            cbRegistered = true
            lastInfo = "callback registrado (tentativa " + (attempt + 1) + ")"
        } else if (attempt < 25) {
            io.postDelayed({ registerCb(attempt + 1) }, 1000)
        }
    }

    private val conn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            service = binder
            cbRegistered = false
            io.post {
                tx(T_REGISTER_CLIENT, { it.writeStrongBinder(clientBinder) }) { }
                registerCb(0)
                if (autoAudio && !audioRequested) {
                    audioRequested = true
                    tx(T_REQ_PLAY) { it.readInt() }
                }
                poll()
            }
        }

        override fun onServiceDisconnected(name: ComponentName) {
            service = null
            cbRegistered = false
            publish(State(false, state.band, state.freqKhz, false, "", false))
        }

        override fun onBindingDied(name: ComponentName) {
            service = null
            cbRegistered = false
            binding = false
            try { appCtx?.unbindService(this) } catch (_: Throwable) { }
            publish(State(false, state.band, state.freqKhz, false, "", false))
            main.postDelayed({ bind() }, 2000)
        }
    }

    fun start(ctx: Context) {
        if (appCtx == null) {
            appCtx = ctx.applicationContext
            prefs = ctx.applicationContext.getSharedPreferences("fsradio", Context.MODE_PRIVATE)
            isDemo = try {
                ctx.applicationContext.packageManager.getPackageInfo(PKG, 0)
                false
            } catch (e: Throwable) {
                true
            }
        }
        if (isDemo) {
            main.post { demoPublish() }
            return
        }
        bind()
    }

    private fun bind() {
        val ctx = appCtx ?: return
        if (binding || service != null) return
        binding = try {
            ctx.bindService(
                Intent(ACTION).setComponent(ComponentName(PKG, CLS)), conn, Context.BIND_AUTO_CREATE
            )
        } catch (e: Throwable) {
            lastInfo = "bindService: " + e.javaClass.simpleName
            false
        }
        if (!binding) main.postDelayed({ bind() }, 3000)
    }

    /** Solta o audio, desregistra e desconecta; o radio para. */
    fun shutdown() {
        if (isDemo) return
        io.post {
            tx(T_REL_PLAY) { }
            tx(T_UNREGISTER_CB, { it.writeStrongBinder(callback) }) { }
            tx(T_UNREGISTER_CLIENT) { }
            audioRequested = false
            cbRegistered = false
            service = null
            binding = false
            try { appCtx?.unbindService(conn) } catch (_: Throwable) { }
            publish(State(false, state.band, state.freqKhz, false, "", false))
        }
    }

    // ------------------------------------------------------------------ chamadas

    private fun <T> tx(code: Int, write: (Parcel) -> Unit = {}, read: (Parcel) -> T): T? {
        val b = service ?: return null
        val d = Parcel.obtain()
        val r = Parcel.obtain()
        return try {
            d.writeInterfaceToken(DESC)
            write(d)
            b.transact(code, d, r, 0)
            r.readException()
            read(r)
        } catch (e: Throwable) {
            lastInfo = "chamada " + code + ": " + e.javaClass.simpleName + " " + (e.message ?: "")
            null
        } finally {
            d.recycle()
            r.recycle()
        }
    }

    private fun readBand(): Int? = tx(T_GET_BAND) { it.readInt() }

    private fun poll() {
        if (isDemo) return
        val band = readBand()
        val freq = tx(T_GET_FREQ) { it.readInt() }
        if (band == null || freq == null) {
            publish(State(false, state.band, state.freqKhz, false, "", false))
            return
        }
        val stereoRaw = tx(T_IS_STEREO) { it.readInt() != 0 } ?: false
        val ps = tx(T_GET_RDS_PS) { it.readString() } ?: ""
        val seeking = tx(T_IS_SEEK) { it.readInt() != 0 } ?: false
        // O estereo oscila logo depois de sintonizar: so vale depois de duas leituras seguidas.
        stereoStreak = if (stereoRaw) stereoStreak + 1 else 0
        publish(State(true, band, freq, stereoStreak >= 2, ps.trim(), seeking))
    }

    private fun publish(s: State) {
        state = s
        main.post { for (l in listeners) l(s) }
    }

    private val pollTask = object : Runnable {
        override fun run() {
            if (listeners.isEmpty()) { polling = false; return }
            poll()
            io.postDelayed(this, 500)
        }
    }

    private fun ensurePolling() {
        if (isDemo) return
        if (!polling) { polling = true; io.post(pollTask) }
    }

    fun addListener(l: (State) -> Unit) {
        listeners.add(l)
        l(state)
        ensurePolling()
    }

    fun removeListener(l: (State) -> Unit) { listeners.remove(l) }

    // ------------------------------------------------------------------ comandos

    private fun pause(ms: Long) { try { Thread.sleep(ms) } catch (_: InterruptedException) { } }

    private fun command(block: () -> Unit) {
        io.post {
            try { block() } catch (e: Throwable) { lastInfo = "comando: " + e }
            poll()
        }
    }

    /** Passo de 0,1 MHz (FM) ou do passo da banda (AM). No firmware, Manual Down sobe e Manual Up desce. */
    fun step(up: Boolean) {
        if (isDemo) { main.post { demoStep(up) }; return }
        command { tx(if (up) T_MANUAL_DOWN else T_MANUAL_UP) { } }
    }

    /** Busca a proxima estacao. No firmware, Seek Up desce e Seek Down sobe (a opcao de inverter troca isso). */
    fun seek(up: Boolean) {
        val goesUp = if (seekInverted) !up else up
        if (isDemo) { main.post { demoSeek(goesUp) }; return }
        command { tx(if (goesUp) T_SEEK_DOWN else T_SEEK_UP) { } }
    }

    fun tune(kHz: Int) {
        if (isDemo) { main.post { demoTune(kHz) }; return }
        command { tx(T_GOTO_FREQ, { it.writeInt(kHz) }) { } }
    }

    fun setBand(target: Int) {
        if (isDemo) { main.post { demoBand(target) }; return }
        command { ensureBand(target) }
    }

    fun tuneStation(band: Int, kHz: Int) {
        if (isDemo) { main.post { demoBand(band); demoTune(kHz) }; return }
        command { if (ensureBand(band)) tx(T_GOTO_FREQ, { it.writeInt(kHz) }) { } }
    }

    fun requestAudio() {
        if (isDemo) return
        command { tx(T_REQ_PLAY) { it.readInt() } }
    }

    fun releaseAudio() {
        if (isDemo) return
        command { tx(T_REL_PLAY) { } }
    }

    private fun ensureBand(target: Int): Boolean {
        var cur = readBand() ?: return false
        var guard = 0
        while (cur != target && guard < 4) {
            tx(T_BAND) { }
            var waited = 0
            var next = cur
            while (waited < 3000) {
                pause(150)
                waited += 150
                next = readBand() ?: cur
                if (next != cur) break
            }
            cur = next
            guard++
        }
        pause(300)
        return cur == target
    }
}
