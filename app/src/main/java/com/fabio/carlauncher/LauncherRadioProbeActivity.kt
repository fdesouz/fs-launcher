package com.fabio.carlauncher

import android.app.Activity
import android.content.ComponentName
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Color
import android.graphics.Typeface
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.provider.MediaStore
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Diagnostico do radio da central (com.hcn.autoradio V.1.0.2512171412).
 * Fala com o FMPlugService pela interface com.hcn.autoradio.IRadioServiceAPI usando os codigos de chamada lidos do APK
 * (sem AIDL). Cada botao faz uma coisa; o "Teste automatico" roda a sequencia toda e salva o relatorio.
 */
class LauncherRadioProbeActivity : Activity() {
    companion object {
        const val PKG = "com.hcn.autoradio"
        const val CLS = "com.hcn.autoradio.service.FMPlugService"
        const val ACTION = "com.hcn.autoradio.FM_PLUG_SERVICE"
        const val DESC = "com.hcn.autoradio.IRadioServiceAPI"
        const val CB_DESC = "com.hcn.autoradio.IRadioCallBack"

        const val T_REGISTER_CLIENT = 1
        const val T_UNREGISTER_CLIENT = 2
        const val T_REGISTER_CB = 3
        const val T_UNREGISTER_CB = 4
        const val T_BAND = 5
        const val T_AS = 6
        const val T_PS = 7
        const val T_LOCDX = 8
        const val T_SEEK_DOWN = 9
        const val T_SEEK_UP = 10
        const val T_MANUAL_UP = 11
        const val T_MANUAL_DOWN = 12
        const val T_SCAN = 13
        const val T_GOTO_FREQ = 14
        const val T_GOTO_FREQ2 = 15
        const val T_GOTO_INDEX = 16
        const val T_FAVORITE = 17
        const val T_GET_BAND = 18
        const val T_GET_FREQ = 19
        const val T_GET_RDS_PS = 20
        const val T_IS_FAV_AT = 21
        const val T_IS_FAV = 22
        const val T_IS_AS = 23
        const val T_IS_PS = 24
        const val T_IS_SCAN = 25
        const val T_IS_SEEK = 26
        const val T_IS_STEREO = 27
        const val T_IS_DXLOCAL = 28
        const val T_REQ_PLAY = 29
        const val T_REQ_FOCUS = 30
        const val T_REL_FOCUS = 31
        const val T_REL_PLAY = 32
    }

    private var service: IBinder? = null
    private var registered = false
    private val report = StringBuilder()
    private lateinit var out: TextView
    private lateinit var scroll: ScrollView
    private lateinit var input: EditText
    private val ui = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val clock = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private var monitoring = false
    private var lastMonitor = ""
    @Volatile private var autoRunning = false

    private val clientBinder = Binder().apply { attachInterface(null, "com.fabio.carlauncher.radioprobe.client") }

    private val callback = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code == 1) {
                return try {
                    data.enforceInterface(CB_DESC)
                    val event = data.readInt()
                    val text = data.readString()
                    reply?.writeNoException()
                    say("EVENTO onEvent(" + event + ", " + (if (text == null) "null" else "\"" + text + "\"") + ")")
                    true
                } catch (e: Throwable) {
                    say("EVENTO com erro: " + e)
                    false
                }
            }
            return super.onTransact(code, data, reply, flags)
        }
    }.also { it.attachInterface(null, CB_DESC) }

    private val conn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            service = binder
            say("Conectado a " + name.flattenToShortString() + "; descritor=" + try { binder.interfaceDescriptor } catch (e: Throwable) { "?" } + "; vivo=" + binder.isBinderAlive)
        }

        override fun onServiceDisconnected(name: ComponentName) {
            service = null
            registered = false
            say("Serviço desconectado.")
        }

        override fun onBindingDied(name: ComponentName) {
            service = null
            registered = false
            say("Conexão com o serviço morreu.")
        }

        override fun onNullBinding(name: ComponentName) {
            say("O serviço devolveu conexão vazia.")
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    fun say(msg: String) {
        val line = clock.format(Date()) + "  " + msg + "\n"
        synchronized(report) { report.append(line) }
        ui.post {
            if (!::out.isInitialized) return@post
            out.append(line)
            scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
        }
    }

    private fun <T> tx(name: String, code: Int, write: (Parcel) -> Unit = {}, quiet: Boolean = false, read: (Parcel) -> T): T? {
        val b = service ?: run { say(name + ": sem conexão (toque em Conectar)"); return null }
        val d = Parcel.obtain()
        val r = Parcel.obtain()
        return try {
            d.writeInterfaceToken(DESC)
            write(d)
            b.transact(code, d, r, 0)
            r.readException()
            val v = read(r)
            if (!quiet) say(name + " [" + code + "] = " + v)
            v
        } catch (e: Throwable) {
            say(name + " [" + code + "] FALHOU: " + e.javaClass.simpleName + " " + (e.message ?: ""))
            null
        } finally {
            d.recycle()
            r.recycle()
        }
    }

    private fun callVoid(name: String, code: Int, write: (Parcel) -> Unit = {}) { tx(name, code, write) { "ok" } }
    private fun callBool(name: String, code: Int) { tx(name, code, {}) { it.readInt() != 0 } }
    private fun callInt(name: String, code: Int) { tx(name, code, {}) { it.readInt() } }
    private fun callString(name: String, code: Int) { tx(name, code, {}) { it.readString() } }

    private fun bg(block: () -> Unit) {
        worker.execute {
            try { block() } catch (e: Throwable) { say("Erro: " + e) }
        }
    }

    private fun readState() {
        callInt("getCurrentBand", T_GET_BAND)
        callInt("getCurrentFreq", T_GET_FREQ)
        callString("getCurrentFreqRdsPs", T_GET_RDS_PS)
        callBool("IsAS", T_IS_AS)
        callBool("IsPS", T_IS_PS)
        callBool("IsScan", T_IS_SCAN)
        callBool("IsSeek", T_IS_SEEK)
        callBool("IsStereo", T_IS_STEREO)
        callBool("IsDxLocal", T_IS_DXLOCAL)
        callBool("currentFreqIsFavorite", T_IS_FAV)
    }

    private fun connect() {
        if (service != null) { say("Já conectado."); return }
        val intent = Intent(ACTION).setComponent(ComponentName(PKG, CLS))
        val ok = try { bindService(intent, conn, Context.BIND_AUTO_CREATE) } catch (e: Throwable) { say("bindService falhou: " + e); false }
        say("bindService retornou " + ok + (if (ok) " (aguardando o serviço...)" else ""))
    }

    private fun registerAll() {
        callVoid("registerRadioClientBinder", T_REGISTER_CLIENT) { it.writeStrongBinder(clientBinder) }
        callVoid("registerRadioCallback", T_REGISTER_CB) { it.writeStrongBinder(callback) }
        registered = true
    }

    private fun unregisterAll() {
        callVoid("unRegisterRadioCallback", T_UNREGISTER_CB) { it.writeStrongBinder(callback) }
        callVoid("unRegisterRadioClientBinder", T_UNREGISTER_CLIENT)
        registered = false
    }

    // ------------------------------------------------------------------ teste automatico

    private fun qBand(): Int? = tx("getCurrentBand", T_GET_BAND, {}, true) { it.readInt() }
    private fun qFreq(): Int? = tx("getCurrentFreq", T_GET_FREQ, {}, true) { it.readInt() }
    private fun qPs(): String? = tx("getCurrentFreqRdsPs", T_GET_RDS_PS, {}, true) { it.readString() }
    private fun qBool(name: String, code: Int): Boolean? = tx(name, code, {}, true) { it.readInt() != 0 }

    private fun snap(label: String): Int? {
        val band = qBand()
        val freq = qFreq()
        val ps = qPs()
        val stereo = qBool("IsStereo", T_IS_STEREO)
        val fav = qBool("currentFreqIsFavorite", T_IS_FAV)
        say("AUTO " + label + ": banda=" + band + " freq=" + freq + " ps=\"" + (ps ?: "") + "\" estereo=" + stereo + " favorita=" + fav)
        return freq
    }

    private fun pause(ms: Long) { try { Thread.sleep(ms) } catch (_: InterruptedException) { } }

    private fun waitSeekEnd(label: String, timeoutMs: Long) {
        val start = System.currentTimeMillis()
        var idle = 0
        var last = -1
        while (System.currentTimeMillis() - start < timeoutMs) {
            pause(500)
            val seeking = qBool("IsSeek", T_IS_SEEK) ?: false
            val f = qFreq() ?: -1
            if (!seeking && f == last) idle++ else idle = 0
            last = f
            if (idle >= 3) break
        }
        say("AUTO " + label + ": busca terminou em " + (System.currentTimeMillis() - start) + " ms, freq=" + last)
    }

    private fun direction(label: String, before: Int?, after: Int?) {
        if (before == null || after == null) { say("AUTO " + label + ": sem leitura para comparar"); return }
        val verdict = when {
            after > before -> "SOBE"
            after < before -> "DESCE"
            else -> "NÃO MUDOU"
        }
        say("AUTO RESULTADO " + label + ": " + before + " -> " + after + " (" + verdict + ")")
    }

    private fun autoTest() {
        if (autoRunning) { say("O teste automático já está rodando."); return }
        autoRunning = true
        try {
            say("===== TESTE AUTOMÁTICO: início =====")
            if (service == null) {
                connect()
                var waited = 0
                while (service == null && waited < 6000) { pause(250); waited += 250 }
            }
            if (service == null) { say("AUTO: sem conexão com o serviço; teste cancelado."); return }
            if (!registered) registerAll()
            pause(500)
            val f0 = snap("estado inicial")
            val b0 = qBand()

            // 1) bandas: cinco toques voltam para a faixa inicial
            say("AUTO --- bandas ---")
            for (i in 1..5) {
                callVoid("onBandEvent", T_BAND)
                pause(1800)
                snap("banda após toque " + i)
            }
            var guard = 0
            while (qBand() != b0 && guard < 5) { callVoid("onBandEvent", T_BAND); pause(1800); guard++ }

            // 2) sintonia direta (so na banda FM inicial)
            say("AUTO --- sintonia direta ---")
            for (v in listOf(90700, 98100)) {
                callVoid("gotoFreq(" + v + ")", T_GOTO_FREQ) { it.writeInt(v) }
                pause(1800)
                snap("após gotoFreq(" + v + ")")
            }
            callVoid("gotoFreq2(\"101.3\")", T_GOTO_FREQ2) { it.writeString("101.3") }
            pause(1800)
            snap("após gotoFreq2(\"101.3\")")
            callVoid("gotoFreq2(\"88100\")", T_GOTO_FREQ2) { it.writeString("88100") }
            pause(1800)
            snap("após gotoFreq2(\"88100\")")
            callVoid("gotoFreqIndex(0)", T_GOTO_INDEX) { it.writeInt(0) }
            pause(1800)
            snap("após gotoFreqIndex(0)")
            if (f0 != null) {
                callVoid("gotoFreq(" + f0 + ")", T_GOTO_FREQ) { it.writeInt(f0) }
                pause(1800)
            }

            // 3) passo
            say("AUTO --- passo ---")
            var before = snap("antes do passo")
            callVoid("onManualUpEvent", T_MANUAL_UP); pause(1200)
            var after = snap("depois de onManualUpEvent")
            direction("onManualUpEvent", before, after)
            before = after
            callVoid("onManualDownEvent", T_MANUAL_DOWN); pause(1200)
            after = snap("depois de onManualDownEvent")
            direction("onManualDownEvent", before, after)

            // 4) busca
            say("AUTO --- busca ---")
            before = snap("antes da busca")
            callVoid("onSeekUpEvent", T_SEEK_UP)
            waitSeekEnd("onSeekUpEvent", 45000)
            after = snap("depois de onSeekUpEvent")
            direction("onSeekUpEvent", before, after)
            before = after
            callVoid("onSeekDownEvent", T_SEEK_DOWN)
            waitSeekEnd("onSeekDownEvent", 45000)
            after = snap("depois de onSeekDownEvent")
            direction("onSeekDownEvent", before, after)

            // 5) favorito: alterna e volta ao estado original
            say("AUTO --- favorito ---")
            val fav0 = qBool("currentFreqIsFavorite", T_IS_FAV)
            callVoid("favoriteCurrentFreq", T_FAVORITE); pause(800)
            val fav1 = qBool("currentFreqIsFavorite", T_IS_FAV)
            say("AUTO RESULTADO favorito: antes=" + fav0 + " depois=" + fav1)
            if (fav1 != fav0) { callVoid("favoriteCurrentFreq", T_FAVORITE); pause(800); say("AUTO favorito restaurado: " + qBool("currentFreqIsFavorite", T_IS_FAV)) }

            // 6) volta a estação inicial
            if (f0 != null) {
                callVoid("gotoFreq(" + f0 + ")", T_GOTO_FREQ) { it.writeInt(f0) }
                pause(1800)
                snap("final (voltando à estação inicial)")
            }
            pause(2000)
            say("===== TESTE AUTOMÁTICO: fim =====")
        } catch (e: Throwable) {
            say("AUTO erro: " + e)
        } finally {
            autoRunning = false
            saveReport()
        }
    }

    private val monitorTick = object : Runnable {
        override fun run() {
            if (!monitoring) return
            bg {
                val b = service
                if (b != null) {
                    val snap = StringBuilder()
                    for ((n, c) in listOf("banda" to T_GET_BAND, "freq" to T_GET_FREQ)) {
                        val d = Parcel.obtain(); val r = Parcel.obtain()
                        try { d.writeInterfaceToken(DESC); b.transact(c, d, r, 0); r.readException(); snap.append(n).append('=').append(r.readInt()).append(' ') } catch (e: Throwable) { snap.append(n).append("=erro ") } finally { d.recycle(); r.recycle() }
                    }
                    val d = Parcel.obtain(); val r = Parcel.obtain()
                    try { d.writeInterfaceToken(DESC); b.transact(T_GET_RDS_PS, d, r, 0); r.readException(); snap.append("ps=").append(r.readString()) } catch (e: Throwable) { snap.append("ps=erro") } finally { d.recycle(); r.recycle() }
                    val s = snap.toString()
                    if (s != lastMonitor) { lastMonitor = s; say("MONITOR " + s) }
                }
            }
            ui.postDelayed(this, 2000)
        }
    }

    private fun saveReport() {
        val text = synchronized(report) { report.toString() }
        val name = "FS-Launcher-RADIO-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".txt"
        Thread {
            try {
                val where: String
                if (Build.VERSION.SDK_INT >= 29) {
                    val values = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                        put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
                        put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/FS-Launcher")
                    }
                    val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("não foi possível criar o arquivo")
                    (contentResolver.openOutputStream(uri) ?: error("não foi possível gravar")).use { it.write(text.toByteArray(Charsets.UTF_8)) }
                    where = "Download/FS-Launcher/" + name
                } else {
                    val dir = File(getExternalFilesDir(null), "export"); dir.mkdirs()
                    val f = File(dir, name); f.writeText(text); where = f.absolutePath
                }
                say("Relatório salvo em " + where)
                ui.post { Toast.makeText(this, "Relatório salvo em " + where, Toast.LENGTH_LONG).show() }
            } catch (e: Throwable) {
                ui.post { Toast.makeText(this, "Não foi possível salvar: " + e.message, Toast.LENGTH_LONG).show() }
            }
        }.start()
    }

    private fun button(label: String, action: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setOnClickListener { action() }
    }

    private fun row(vararg buttons: Button) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        for (b in buttons) addView(b, LinearLayout.LayoutParams(0, -2, 1f))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#111418"))
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        root.addView(TextView(this).apply {
            text = "Diagnóstico do rádio (FMPlugService)"
            setTextColor(Color.parseColor("#E3E7ED"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        })
        root.addView(row(
            button("Teste automático (1 a 2 min)") { bg { autoTest() } },
            button("Conectar") { connect() },
            button("Registrar callback") { bg { registerAll() } },
            button("Desregistrar") { bg { unregisterAll() } },
            button("Ler estado") { bg { readState() } }
        ))
        root.addView(row(
            button("Banda") { bg { callVoid("onBandEvent", T_BAND) } },
            button("Buscar +") { bg { callVoid("onSeekUpEvent", T_SEEK_UP) } },
            button("Buscar −") { bg { callVoid("onSeekDownEvent", T_SEEK_DOWN) } },
            button("Passo +") { bg { callVoid("onManualUpEvent", T_MANUAL_UP) } },
            button("Passo −") { bg { callVoid("onManualDownEvent", T_MANUAL_DOWN) } }
        ))
        root.addView(row(
            button("AS") { bg { callVoid("onASEvent", T_AS) } },
            button("PS") { bg { callVoid("onPSEvent", T_PS) } },
            button("Scan") { bg { callVoid("onScanEvent", T_SCAN) } },
            button("Loc/DX") { bg { callVoid("onLocDxEvent", T_LOCDX) } },
            button("Favoritar") { bg { callVoid("favoriteCurrentFreq", T_FAVORITE) } }
        ))
        root.addView(row(
            button("Pedir áudio") { bg { callBool("requestPlayAudio", T_REQ_PLAY) } },
            button("Pedir foco") { bg { callVoid("requestAudioFocus", T_REQ_FOCUS) } },
            button("Soltar foco") { bg { callVoid("releaseAudioFocus", T_REL_FOCUS) } },
            button("Soltar áudio") { bg { callVoid("releasePlayAudio", T_REL_PLAY) } }
        ))
        input = EditText(this).apply {
            hint = "valor (número ou texto, ex.: 90700)"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT
        }
        val tuneRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        tuneRow.addView(input, LinearLayout.LayoutParams(0, -2, 2f))
        tuneRow.addView(button("gotoFreq(int)") {
            val v = input.text.toString().trim().toIntOrNull()
            if (v == null) say("gotoFreq: digite um número inteiro") else bg { callVoid("gotoFreq(" + v + ")", T_GOTO_FREQ) { it.writeInt(v) } }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        tuneRow.addView(button("gotoFreq2(texto)") {
            val v = input.text.toString().trim()
            if (v.isEmpty()) say("gotoFreq2: digite um texto") else bg { callVoid("gotoFreq2(\"" + v + "\")", T_GOTO_FREQ2) { it.writeString(v) } }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        tuneRow.addView(button("gotoFreqIndex") {
            val v = input.text.toString().trim().toIntOrNull()
            if (v == null) say("gotoFreqIndex: digite um número inteiro") else bg { callVoid("gotoFreqIndex(" + v + ")", T_GOTO_INDEX) { it.writeInt(v) } }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(tuneRow)
        root.addView(row(
            button("Monitorar (2 s)") {
                monitoring = !monitoring
                say("Monitor " + (if (monitoring) "ligado" else "desligado"))
                lastMonitor = ""
                ui.removeCallbacks(monitorTick)
                if (monitoring) ui.post(monitorTick)
            },
            button("Limpar tela") { out.text = "" },
            button("Salvar relatório") { saveReport() },
            button("Fechar") { finish() }
        ))
        out = TextView(this).apply {
            setTextColor(Color.parseColor("#CBD5E1"))
            typeface = Typeface.MONOSPACE
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextIsSelectable(true)
        }
        scroll = ScrollView(this).apply { addView(out) }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)

        val version = try { packageManager.getPackageInfo(PKG, 0).versionName } catch (_: Exception) { "não instalado" }
        say("FS Launcher - diagnóstico do rádio")
        say("Aparelho: " + Build.MANUFACTURER + " " + Build.MODEL + ", Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")")
        say("Pacote do rádio: " + PKG + " versão " + version)
        say("Toque em Teste automático: ele conecta, registra e roda tudo sozinho, e salva o relatório no fim.")
    }

    override fun onDestroy() {
        monitoring = false
        ui.removeCallbacksAndMessages(null)
        try {
            if (registered && service != null) unregisterAll()
        } catch (_: Throwable) { }
        try { unbindService(conn) } catch (_: Throwable) { }
        worker.shutdown()
        super.onDestroy()
    }
}
