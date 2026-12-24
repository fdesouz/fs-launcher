package com.fabio.carlauncher

import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.database.ContentObserver
import android.graphics.Typeface
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.Settings
import android.view.KeyEvent
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.xmlpull.v1.XmlPullParser
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

// Teste CAN da central: somente leitura. Descobre sozinho as acoes de broadcast dos apps da central,
// registra o que muda no Android (ajustes, propriedades, broadcasts, teclas), escuta os dados do CarInfo
// (servico CanService: dados brutos e ar-condicionado) e, no relatorio, mostra para cada passo marcado
// quais mudancas aconteceram em volta dele. Nenhum comando e enviado ao carro nem ao ar-condicionado.
class LauncherCanTest(private val host: Activity) {

    private class Ev(val t: Long, val kind: String, val key: String, val text: String)

    private val lines = ArrayList<String>()
    private val events = ArrayList<Ev>()
    private val stepMarks = ArrayList<Pair<Long, String>>()
    private val discovery = StringBuilder()
    private val stamp = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private val ui = Handler(Looper.getMainLooper())
    private val counts = ConcurrentHashMap<String, Int>()
    private val muted = HashSet<String>()
    private val recentActions = LinkedHashMap<String, Long>()

    // dados do CarInfo
    private val carLast = ConcurrentHashMap<String, String>()
    private val carLogged = ConcurrentHashMap<String, Int>()
    @Volatile private var carEvents = 0
    @Volatile private var carBytes = 0
    @Volatile private var carStrings = 0
    @Volatile private var carAir = 0
    @Volatile private var lastCarAt = 0L
    @Volatile private var carStatus = "nao iniciado"
    @Volatile private var airStatus = "nao iniciado"
    private var cConn: ServiceConnection? = null
    private var aConn: ServiceConnection? = null
    private var cService: IBinder? = null
    private var aService: IBinder? = null
    private var cCb: CarCb? = null
    private var aCb: CarCb? = null

    @Volatile private var previous: Map<String, String> = emptyMap()
    @Volatile private var running = false
    @Volatile private var lastRev: String = "sem leitura"
    @Volatile private var lastAcc: String = "sem leitura"
    @Volatile private var broadcastCount = 0
    @Volatile private var listened = 0
    @Volatile private var canServices: List<String> = emptyList()
    private var worker: Thread? = null
    private var finder: Thread? = null
    private var receiver: BroadcastReceiver? = null
    private var observer: ContentObserver? = null
    private var dialog: AlertDialog? = null
    private var logView: TextView? = null
    private var liveView: TextView? = null
    private var scroll: ScrollView? = null
    private val propRegex = Regex("\\[(.*?)\\]: \\[(.*)\\]")
    private val androidNs = "http://schemas.android.com/apk/res/android"

    private val pkgCan = "com.hcn.autocan"
    private val clsCanService = "com.hcn.autocan.service.CanService"
    private val actionData = "com.hcn.autocan.action.DATA_CTRL_SERVICE"
    private val actionAir = "com.hcn.autocan.CanService"
    private val descData = "com.hcn.autocan.aidl.ICustomDataServices"
    private val descDataCb = "com.hcn.autocan.aidl.ICustomDataCallBack"
    private val descAir = "com.hcn.autocan.aidl.IAirCtrlServices"
    private val descAirCb = "com.hcn.autocan.aidl.IAirCallBack"

    private val baseActions = listOf(
        "android.mcu.device.action.ACC",
        "android.mcu.device.action.REVSTATUS",
        "android.mcu.device.action.SILENCE_BUTTON",
        "android.mcu.device.action.TELMUTE",
        "hcn.air.outdoor_temp",
        "ACTION_AIR_INFO"
    )

    private val skipPrefixes = listOf(
        "android.intent.", "android.net.", "android.bluetooth.", "android.app.", "android.media.",
        "android.provider.", "android.service.", "android.settings.", "android.location.", "android.hardware.",
        "android.os.", "android.accounts.", "android.appwidget.", "android.speech.", "android.print.",
        "android.nfc.", "android.telephony.", "android.view.", "android.net", "com.google.", "com.android.",
        "androidx.", "org.", "com.samsung."
    )

    private val keywords = listOf(
        "mcu", "hcn", "canbus", ".can.", "_can", "door", "belt", "brake", "gear", "reverse", "headlight",
        "lamp", "turnsignal", "tpms", "steering", "swc", "vehicle", "handbrake", "parking"
    )

    private val noisePrefixes = listOf(
        "prop:log.", "prop:ril.", "prop:debug.", "prop:sys.", "prop:dev.", "prop:vold.", "prop:init.svc.",
        "prop:gsm.", "prop:net.", "prop:dhcp.", "prop:wifi.", "prop:persist.sys.fota",
        "system:auto_brightness_transition_time", "system:screen_off_timeout"
    )

    private val steps = arrayOf(
        "Porta motorista ABERTA", "Porta motorista FECHADA",
        "Porta passageiro ABERTA", "Porta passageiro FECHADA",
        "Portas traseiras abertas/fechadas", "Porta-malas ABERTO", "Porta-malas FECHADO",
        "Cinto motorista COLOCADO", "Cinto motorista SOLTO",
        "Cinto passageiro COLOCADO", "Cinto passageiro SOLTO",
        "Freio de mao PUXADO", "Freio de mao SOLTO",
        "Farol baixo LIGADO", "Farol baixo DESLIGADO", "Farol alto LIGADO", "Farol alto DESLIGADO",
        "Farol de neblina LIGADO", "Farol de neblina DESLIGADO",
        "Pisca ESQUERDO ligado", "Pisca DIREITO ligado", "Pisca de alerta LIGADO", "Piscas DESLIGADOS",
        "Re engatada", "Re desengatada",
        "Marcha P", "Marcha R", "Marcha N", "Marcha D",
        "Andando devagar (cerca de 20 km/h)", "Andando (cerca de 40 km/h)", "Parei de novo",
        "Pedal do freio PRESSIONADO", "Pedal do freio SOLTO", "Acelerando forte",
        "Ar: A/C ligado", "Ar: A/C desligado", "Ar: temperatura +1", "Ar: temperatura -1",
        "Ar: ventilador +1", "Ar: ventilador -1", "Ar: recirculacao interna", "Ar: ar externo",
        "Ar: AUTO", "Ar: desembacar dianteiro", "Ar: desembacar traseiro",
        "Ar: direcao rosto", "Ar: direcao pes", "Ar: direcao para-brisa",
        "Limpador de para-brisa", "Luz interna / leitura", "Buzina (um toque)",
        "Travar portas", "Destravar portas", "Vidro: abaixar um", "Vidro: subir um",
        "Botao do volante (vou apertar um)", "Volume do volante +", "Volume do volante -",
        "Nenhuma acao (marca de referencia)"
    )

    private fun log(line: String) {
        synchronized(lines) {
            lines.add(stamp.format(Date()) + " " + line)
            while (lines.size > 12000) lines.removeAt(0)
        }
    }

    private fun event(kind: String, key: String, text: String) {
        synchronized(events) {
            events.add(Ev(System.currentTimeMillis(), kind, key, text))
            while (events.size > 20000) events.removeAt(0)
        }
    }

    private fun isNoise(key: String): Boolean = key in muted || noisePrefixes.any { key.startsWith(it) }

    private fun snapshot(): HashMap<String, String> {
        val map = HashMap<String, String>()
        val uris = listOf(
            "system" to Settings.System.CONTENT_URI,
            "secure" to Settings.Secure.CONTENT_URI,
            "global" to Settings.Global.CONTENT_URI
        )
        for ((tag, uri) in uris) {
            try {
                host.contentResolver.query(uri, arrayOf("name", "value"), null, null, null)?.use { c ->
                    while (c.moveToNext()) map["$tag:${c.getString(0)}"] = c.getString(1) ?: ""
                }
            } catch (_: Exception) {
            }
        }
        try {
            val p = Runtime.getRuntime().exec("getprop")
            p.inputStream.bufferedReader().useLines { seq ->
                for (l in seq) {
                    val m = propRegex.matchEntire(l.trim()) ?: continue
                    map["prop:${m.groupValues[1]}"] = m.groupValues[2]
                }
            }
            p.destroy()
        } catch (_: Exception) {
        }
        return map
    }

    private fun diff(old: Map<String, String>, now: Map<String, String>) {
        val keys = HashSet<String>(old.keys)
        keys.addAll(now.keys)
        for (k in keys) {
            val a = old[k]
            val b = now[k]
            if (a == b || k in muted) continue
            val n = (counts[k] ?: 0) + 1
            counts[k] = n
            if (n > 12) {
                muted.add(k)
                log("(ignorado, muda demais) $k")
                continue
            }
            val text = ("MUDOU $k: '" + (a ?: "(novo)") + "' -> '" + (b ?: "(removido)") + "'").take(220)
            log(text)
            event(k.substringBefore(':'), k, text)
        }
    }

    private fun describe(intent: Intent): String {
        val sb = StringBuilder(intent.action ?: "?")
        val ex = intent.extras
        if (ex != null) {
            sb.append(" {")
            var first = true
            for (k in ex.keySet()) {
                if (!first) sb.append(", ")
                first = false
                @Suppress("DEPRECATION")
                sb.append(k).append('=').append(ex.get(k))
            }
            sb.append('}')
        }
        return sb.toString().take(300)
    }

    // ---------------------------------------------------------------- descoberta automatica

    private fun isHcnPackage(name: String): Boolean {
        val n = name.lowercase(Locale.US)
        return n.contains("hcn") || n.contains("autocan") || n.contains("canbus") || n.contains("mcu") ||
            n.contains("hiworld") || n.startsWith("com.auto.")
    }

    private fun skipAction(a: String): Boolean = skipPrefixes.any { a.startsWith(it) }

    private fun keywordAction(a: String): Boolean {
        val low = a.lowercase(Locale.US)
        return keywords.any { low.contains(it) }
    }

    private class Comp(val kind: String, val name: String, val actions: MutableList<String>)

    private fun manifestComponents(ai: ApplicationInfo): List<Comp> {
        val res = host.packageManager.getResourcesForApplication(ai)
        val parser = res.assets.openXmlResourceParser("AndroidManifest.xml")
        val out = ArrayList<Comp>()
        var cur: Comp? = null
        val kinds = setOf("receiver", "service", "provider", "activity", "activity-alias")
        try {
            var ev = parser.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG) {
                    val tag = parser.name
                    if (tag in kinds) {
                        val c = Comp(tag, parser.getAttributeValue(androidNs, "name") ?: "?", ArrayList())
                        cur = c
                        out.add(c)
                    } else if (tag == "action") {
                        val a = parser.getAttributeValue(androidNs, "name")
                        if (a != null) cur?.actions?.add(a)
                    }
                } else if (ev == XmlPullParser.END_TAG && parser.name in kinds) {
                    cur = null
                }
                ev = parser.next()
            }
        } finally {
            try { parser.close() } catch (_: Exception) {}
        }
        return out
    }

    private fun discover() {
        val pm = host.packageManager
        val actions = LinkedHashSet<String>(baseActions)
        val report = StringBuilder()
        val pkgs: List<PackageInfo> = try { pm.getInstalledPackages(0) } catch (_: Exception) { emptyList() }
        var scanned = 0
        report.append("Pacotes lidos: ").append(pkgs.size).append('\n')
        for (p in pkgs) {
            if (!running) return
            val ai = p.applicationInfo ?: continue
            val name = p.packageName
            val hcn = isHcnPackage(name)
            val comps = try { manifestComponents(ai) } catch (_: Throwable) { continue }
            scanned++
            if (name == pkgCan) {
                canServices = comps.filter { it.kind == "service" }
                    .map { if (it.name.startsWith(".")) name + it.name else it.name }
            }
            for (c in comps) {
                for (a in c.actions) {
                    if (actions.size >= 300) break
                    if (skipAction(a)) continue
                    if (hcn || keywordAction(a)) actions.add(a)
                }
            }
            if (hcn && report.length < 30000) {
                report.append("-- ").append(name).append(' ').append(p.versionName ?: "").append('\n')
                val full = name == pkgCan
                for (c in comps) {
                    if (!full && c.actions.isEmpty()) continue
                    report.append("   ").append(c.kind).append(' ').append(c.name)
                    if (c.actions.isNotEmpty()) report.append(": ").append(c.actions.joinToString(", "))
                    report.append('\n')
                }
            }
        }
        report.append("Manifestos lidos: ").append(scanned).append('\n')
        report.append("Acoes escutadas (").append(actions.size).append("):\n")
        for (a in actions) report.append("   ").append(a).append('\n')
        synchronized(discovery) { discovery.setLength(0); discovery.append(report) }
        listened = actions.size
        log("Descoberta: escutando " + actions.size + " acoes de broadcast")
        if (!running) return
        registerReceiver(actions)
    }

    private fun registerReceiver(actions: Collection<String>) {
        val r = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val action = intent.action ?: return
                val n = (counts["bc:$action"] ?: 0) + 1
                counts["bc:$action"] = n
                broadcastCount++
                synchronized(recentActions) {
                    recentActions[action] = System.currentTimeMillis()
                    while (recentActions.size > 6) recentActions.remove(recentActions.keys.first())
                }
                val text = describe(intent)
                if (action.endsWith("REVSTATUS")) lastRev = (if (intent.getBooleanExtra("REVSTATUS", false)) "engatada" else "desengatada") + " (" + stamp.format(Date()) + ")"
                if (action.endsWith("action.ACC")) lastAcc = text.substringAfter(action).trim() + " (" + stamp.format(Date()) + ")"
                if (n > 30) return
                log("BROADCAST $text")
                event("broadcast", action, "BROADCAST $text")
            }
        }
        val filter = IntentFilter()
        for (a in actions) filter.addAction(a)
        try {
            host.registerReceiver(r, filter)
            receiver = r
        } catch (e: Exception) {
            log("Falha ao registrar broadcasts: ${e.message}")
        }
    }

    private fun registerObserver() {
        val o = object : ContentObserver(ui) {
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                val segs = uri?.pathSegments ?: return
                if (segs.size < 2) return
                val table = segs[0]
                val key = segs[1]
                val cr = host.contentResolver
                val value = try {
                    when (table) {
                        "system" -> Settings.System.getString(cr, key)
                        "secure" -> Settings.Secure.getString(cr, key)
                        "global" -> Settings.Global.getString(cr, key)
                        else -> null
                    }
                } catch (_: Exception) {
                    null
                }
                val tag = "$table:$key"
                val n = (counts["obs:$tag"] ?: 0) + 1
                counts["obs:$tag"] = n
                if (n > 20) return
                val text = "AJUSTE $tag = ${value ?: "?"}"
                log(text)
                event(table, tag, text)
            }
        }
        try {
            val cr = host.contentResolver
            cr.registerContentObserver(Settings.System.CONTENT_URI, true, o)
            cr.registerContentObserver(Settings.Secure.CONTENT_URI, true, o)
            cr.registerContentObserver(Settings.Global.CONTENT_URI, true, o)
            observer = o
        } catch (e: Exception) {
            log("Falha ao observar ajustes: ${e.message}")
        }
    }

    // ---------------------------------------------------------------- ouvir o CarInfo (somente leitura)

    private fun hex(b: ByteArray, max: Int = 96): String {
        val n = minOf(b.size, max)
        val sb = StringBuilder()
        for (i in 0 until n) {
            if (i > 0) sb.append(' ')
            sb.append(String.format(Locale.US, "%02X", b[i].toInt() and 0xFF))
        }
        if (b.size > max) sb.append(" ...")
        return sb.toString()
    }

    private fun carEvent(kind: String, key: String, payload: String, display: String) {
        carEvents++
        lastCarAt = SystemClock.elapsedRealtime()
        if (carLast[key] == payload) return
        carLast[key] = payload
        val n = (carLogged[key] ?: 0) + 1
        carLogged[key] = n
        if (n > 150) return
        val text = "CARINFO $kind $display"
        log(text)
        event("carinfo", key, text)
    }

    /** Receptor de eventos do CarInfo: so le e registra; responde ao servico sem erro. */
    private inner class CarCb(val descriptor: String, val kind: String) : Binder() {
        init {
            attachInterface(null, descriptor)
        }

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            val oneway = (flags and IBinder.FLAG_ONEWAY) != 0
            try {
                if (kind == "custom" && code == 1) {
                    data.enforceInterface(descriptor)
                    val s = data.readString() ?: ""
                    carStrings++
                    carEvent("texto", "s:" + s.take(10), s, s.take(200))
                } else if (kind == "custom" && code == 2) {
                    data.enforceInterface(descriptor)
                    val b = data.createByteArray() ?: ByteArray(0)
                    carBytes++
                    val id = if (b.size >= 2) hex(b.copyOfRange(0, 2)) else hex(b)
                    carEvent("bytes", "b:$id", hex(b, 400), "(" + b.size + " B) " + hex(b))
                } else if (kind == "air" && code == 1) {
                    data.enforceInterface(descriptor)
                    val raw = data.marshall()
                    carAir++
                    carEvent("ar", "air", hex(raw, 400), "ar-condicionado (" + raw.size + " B) " + hex(raw, 160))
                } else {
                    return super.onTransact(code, data, reply, flags)
                }
            } catch (e: Throwable) {
                log("CARINFO erro no callback (" + kind + " " + code + "): " + e.javaClass.simpleName + " " + (e.message ?: "").take(80))
            }
            if (!oneway) reply?.writeNoException()
            return true
        }
    }

    private fun transactCallback(binder: IBinder, desc: String, code: Int, cb: IBinder): String {
        val d = Parcel.obtain()
        val r = Parcel.obtain()
        return try {
            d.writeInterfaceToken(desc)
            d.writeStrongBinder(cb)
            binder.transact(code, d, r, 0)
            r.readException()
            "ok"
        } catch (e: Throwable) {
            e.javaClass.simpleName + " " + (e.message ?: "").take(80)
        } finally {
            d.recycle()
            r.recycle()
        }
    }

    private fun bindListener(action: String, expected: String, code: Int, cb: CarCb, isAir: Boolean): ServiceConnection? {
        val app = host.applicationContext
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                val desc = try { binder?.interfaceDescriptor } catch (e: Exception) { null }
                log("OUVIR " + (if (isAir) "ar" else "dados") + ": conectado interface='" + desc + "'")
                if (binder == null || desc != expected) {
                    if (isAir) airStatus = "interface inesperada" else carStatus = "interface inesperada"
                    return
                }
                if (isAir) aService = binder else cService = binder
                Thread {
                    val res = transactCallback(binder, expected, code, cb)
                    log("OUVIR " + (if (isAir) "ar" else "dados") + ": registro do receptor = " + res)
                    val st = if (res == "ok") "ouvindo" else "falhou: $res"
                    if (isAir) airStatus = st else carStatus = st
                }.start()
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                log("OUVIR " + (if (isAir) "ar" else "dados") + ": desconectou")
                if (isAir) airStatus = "desconectado" else carStatus = "desconectado"
            }
        }
        val intent = Intent().setComponent(ComponentName(pkgCan, clsCanService)).setAction(action)
        return try {
            val ok = app.bindService(intent, conn, Context.BIND_AUTO_CREATE)
            log("OUVIR " + (if (isAir) "ar" else "dados") + ": bindService = " + ok)
            if (!ok) {
                try { app.unbindService(conn) } catch (_: Exception) {}
                if (isAir) airStatus = "recusado" else carStatus = "recusado"
                null
            } else {
                conn
            }
        } catch (e: SecurityException) {
            log("OUVIR recusado: " + (e.message ?: "").take(100))
            if (isAir) airStatus = "sem permissao" else carStatus = "sem permissao"
            null
        } catch (e: Exception) {
            log("OUVIR falhou: " + e.javaClass.simpleName + " " + (e.message ?: "").take(80))
            null
        }
    }

    private fun listenCarInfo() {
        if (cConn != null || aConn != null) {
            log("OUVIR: ja esta ouvindo")
            return
        }
        log("OUVIR: conectando ao CarInfo (so le; nenhum comando e enviado)")
        val dataCb = CarCb(descDataCb, "custom")
        val airCb = CarCb(descAirCb, "air")
        cCb = dataCb
        aCb = airCb
        carStatus = "conectando"
        airStatus = "conectando"
        cConn = bindListener(actionData, descData, 3, dataCb, false)
        aConn = bindListener(actionAir, descAir, 2, airCb, true)
    }

    private fun stopCarListen() {
        val app = host.applicationContext
        val cs = cService
        val cc = cCb
        val asv = aService
        val ac = aCb
        val c1 = cConn
        val c2 = aConn
        cConn = null
        aConn = null
        cService = null
        aService = null
        cCb = null
        aCb = null
        Thread {
            try { if (cs != null && cc != null) transactCallback(cs, descData, 4, cc) } catch (_: Throwable) {}
            try { if (asv != null && ac != null) transactCallback(asv, descAir, 3, ac) } catch (_: Throwable) {}
            ui.post {
                try { c1?.let { app.unbindService(it) } } catch (_: Exception) {}
                try { c2?.let { app.unbindService(it) } } catch (_: Exception) {}
            }
        }.start()
    }

    private fun carSummary(): String {
        if (carLast.isEmpty()) return "nenhum evento recebido\n"
        val sb = StringBuilder()
        for (k in carLast.keys.sorted()) {
            sb.append(k).append("  mudancas=").append(carLogged[k] ?: 0)
                .append("  ultimo=").append((carLast[k] ?: "").take(160)).append('\n')
        }
        return sb.toString()
    }

    // ---------------------------------------------------------------- sonda do CarInfo

    /** Conecta ao servico do CarInfo e registra o nome da interface dele. Nao envia nenhum comando. */
    private fun probeCanService() {
        val targets = ArrayList<Intent>()
        targets.add(Intent(actionAir).setPackage(pkgCan))
        for (cn in canServices) targets.add(Intent().setComponent(ComponentName(pkgCan, cn)))
        log("SONDA: " + targets.size + " tentativas de conexao ao CarInfo (somente leitura, sem enviar comandos)")
        val app = host.applicationContext
        for (intent in targets) {
            val label = intent.action ?: intent.component?.className ?: "?"
            val conn = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                    val desc = try { binder?.interfaceDescriptor } catch (e: Exception) { "erro " + e.javaClass.simpleName }
                    val alive = try { binder?.pingBinder() } catch (_: Exception) { null }
                    val text = "SONDA conectou $label -> " + (name?.flattenToShortString() ?: "?") +
                        " interface='" + desc + "' vivo=" + alive + " classe=" + (binder?.javaClass?.name ?: "?")
                    log(text)
                    event("sonda", "sonda:$label", text)
                    ui.postDelayed({ try { app.unbindService(this) } catch (_: Exception) {} }, 3000L)
                }

                override fun onServiceDisconnected(name: ComponentName?) {
                    log("SONDA desconectou $label")
                }
            }
            try {
                val ok = app.bindService(intent, conn, Context.BIND_AUTO_CREATE)
                log("SONDA bindService($label) = $ok")
                if (!ok) {
                    try { app.unbindService(conn) } catch (_: Exception) {}
                }
            } catch (e: SecurityException) {
                log("SONDA recusada ($label): " + (e.message ?: "").take(120))
            } catch (e: Exception) {
                log("SONDA falhou ($label): " + e.javaClass.simpleName + " " + (e.message ?: "").take(100))
            }
        }
    }

    // ---------------------------------------------------------------- relatorio

    private fun header(): String {
        val sb = StringBuilder()
        sb.append("FS-Launcher - teste CAN da central\n")
        sb.append(SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date())).append('\n')
        sb.append("FS-Launcher ").append(LauncherErrorLog.version(host)).append('\n')
        sb.append("Android ").append(Build.VERSION.RELEASE).append(" / API ").append(Build.VERSION.SDK_INT).append('\n')
        sb.append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append('\n')
        try {
            val pi = host.packageManager.getPackageInfo(pkgCan, 0)
            sb.append("CarInfo (com.hcn.autocan): ").append(pi.versionName).append('\n')
        } catch (_: Exception) {
            sb.append("CarInfo (com.hcn.autocan): nao encontrado\n")
        }
        for (k in listOf("ro.vendor.certificate", "persist.sys.hcnport", "persist.sys.customer", "ro.board.platform", "ro.build.fingerprint")) {
            sb.append(k).append(" = ").append(previous["prop:$k"] ?: "-").append('\n')
        }
        return sb.toString()
    }

    private fun brightnessNow(): Int = try {
        Settings.System.getInt(host.contentResolver, Settings.System.SCREEN_BRIGHTNESS, -1)
    } catch (_: Exception) {
        -1
    }

    private fun liveText(): String {
        val b = brightnessNow()
        val lamp = when {
            b < 0 -> "sem leitura"
            b <= 40 -> "$b (baixo: farol aceso?)"
            else -> "$b (alto: farol apagado?)"
        }
        val recent = synchronized(recentActions) { recentActions.keys.toList() }
        val ago = if (lastCarAt == 0L) "nunca" else ((SystemClock.elapsedRealtime() - lastCarAt) / 1000).toString() + " s atras"
        return "Reconhecido agora\n" +
            "Re: $lastRev\n" +
            "ACC: $lastAcc\n" +
            "Brilho da central: $lamp\n" +
            "CarInfo dados: $carStatus | ar: $airStatus\n" +
            "CarInfo eventos: $carEvents (bytes $carBytes, texto $carStrings, ar $carAir), ultimo $ago\n" +
            "Broadcasts: $broadcastCount em $listened acoes escutadas" +
            (if (recent.isEmpty()) "" else "\nUltimas: " + recent.joinToString(", ") { it.substringAfterLast('.') })
    }

    private fun candidates(): String {
        val evs = synchronized(events) { ArrayList(events) }
        val marks = synchronized(stepMarks) { ArrayList(stepMarks) }
        if (marks.isEmpty()) return "Nenhum passo marcado.\n"
        val sb = StringBuilder()
        for ((t, label) in marks) {
            val near = evs.filter { it.t >= t - 8000L && it.t <= t + 12000L && !isNoise(it.key) }
            val seen = LinkedHashMap<String, Ev>()
            for (e in near) {
                val id = e.kind + "|" + e.key
                if (!seen.containsKey(id)) seen[id] = e
            }
            sb.append(">>> ").append(label).append('\n')
            if (seen.isEmpty()) sb.append("    nada mudou nos canais lidos\n")
            for (e in seen.values.take(14)) {
                val off = (e.t - t) / 1000.0
                sb.append("    ").append(String.format(Locale.US, "%+.1f s", off)).append("  ").append(e.text.take(180)).append('\n')
            }
        }
        return sb.toString()
    }

    private fun relevantNow(): String {
        val words = listOf("cem", "car_", "door", "belt", "brake", "gear", "hcn", "can_", "fuel", "odo", "mile", "light", "lamp", "turn", "speed")
        val sb = StringBuilder()
        for ((k, v) in previous.toSortedMap()) {
            if (k.startsWith("prop:ro.")) continue
            val low = k.lowercase(Locale.US)
            if (words.any { low.contains(it) }) sb.append(k).append(" = ").append(v.take(120)).append('\n')
        }
        return sb.toString()
    }

    private fun buildReport(): String {
        val sb = StringBuilder(header())
        sb.append("\n== ").append(liveText().replace("\n", "\n   ")).append('\n')
        sb.append("\n== Candidatos por passo (automatico: 8 s antes ate 12 s depois) ==\n").append(candidates())
        sb.append("\n== CarInfo: resumo dos dados recebidos ==\n").append(carSummary())
        sb.append("\n== Descoberta dos apps da central ==\n")
        synchronized(discovery) { sb.append(if (discovery.isEmpty()) "ainda em andamento\n" else discovery.toString()) }
        sb.append("\n== Chaves relevantes no estado final ==\n").append(relevantNow())
        sb.append("\n== Registro (mais antigo primeiro) ==\n")
        synchronized(lines) { for (l in lines) sb.append(l).append('\n') }
        return sb.toString().take(900000)
    }

    private fun share() {
        try {
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "FS-Launcher teste CAN")
                putExtra(Intent.EXTRA_TEXT, buildReport())
            }
            host.startActivity(Intent.createChooser(send, "Enviar teste CAN"))
        } catch (e: Exception) {
            Toast.makeText(host, "Nao foi possivel enviar: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun save() {
        val text = buildReport()
        if (Build.VERSION.SDK_INT < 29) {
            share()
            return
        }
        val name = "FS-Launcher-CAN-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".txt"
        try {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/FS-Launcher")
            }
            val uri = host.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("nao foi possivel criar o arquivo")
            val stream = host.contentResolver.openOutputStream(uri)
                ?: throw IllegalStateException("nao foi possivel gravar o arquivo")
            stream.use { it.write(text.toByteArray(Charsets.UTF_8)) }
            Toast.makeText(host, "Salvo em Download/FS-Launcher/$name", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(host, "Nao foi possivel salvar: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun markStep() {
        AlertDialog.Builder(host).setTitle("Marcar passo")
            .setItems(steps) { _, i ->
                synchronized(stepMarks) { stepMarks.add(Pair(System.currentTimeMillis(), steps[i])) }
                log(">>> PASSO: " + steps[i])
            }
            .setNegativeButton("Cancelar", null).show()
    }

    private fun refresh() {
        if (!running) return
        val text = synchronized(lines) { lines.takeLast(60).joinToString("\n") }
        logView?.text = text
        liveView?.text = liveText()
        scroll?.post { scroll?.fullScroll(ScrollView.FOCUS_DOWN) }
        ui.postDelayed({ refresh() }, 1000L)
    }

    private fun stop() {
        running = false
        stopCarListen()
        try { receiver?.let { host.unregisterReceiver(it) } } catch (_: Exception) {}
        receiver = null
        try { observer?.let { host.contentResolver.unregisterContentObserver(it) } } catch (_: Exception) {}
        observer = null
        worker?.interrupt()
        worker = null
        finder?.interrupt()
        finder = null
        dialog = null
    }

    private fun button(label: String, action: () -> Unit): Button = Button(host).apply {
        text = label
        isAllCaps = false
        setOnClickListener { action() }
    }

    fun show() {
        if (running) return
        running = true
        val d = host.resources.displayMetrics.density
        val pad = (12 * d).toInt()

        val info = TextView(host).apply {
            text = "Deixe esta tela aberta. Faca a acao no carro e toque em Marcar passo logo antes ou depois (o relatorio olha 8 s antes e 12 s depois). " +
                "O teste ja ouve o CarInfo sozinho. Depois use Salvar .txt ou Enviar. Nada e gravado nem enviado ao carro."
            textSize = 12f
        }
        val live = TextView(host).apply {
            typeface = Typeface.MONOSPACE
            textSize = 12f
            setPadding(0, pad / 2, 0, pad / 2)
        }
        liveView = live
        val tv = TextView(host).apply {
            typeface = Typeface.MONOSPACE
            textSize = 11f
            setTextIsSelectable(true)
        }
        val sv = ScrollView(host)
        sv.addView(tv)
        logView = tv
        scroll = sv

        val row1 = LinearLayout(host).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(button("Marcar passo") { markStep() }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(button("Ouvir CarInfo") { listenCarInfo() }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(button("Sondar CarInfo") { probeCanService() }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        val row2 = LinearLayout(host).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(button("Salvar .txt") { save() }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(button("Enviar") { share() }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(button("Fechar") { dialog?.dismiss() }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        val root = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            addView(info, LinearLayout.LayoutParams(-1, -2))
            addView(live, LinearLayout.LayoutParams(-1, -2))
            addView(sv, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(row1, LinearLayout.LayoutParams(-1, -2))
            addView(row2, LinearLayout.LayoutParams(-1, -2))
        }

        val dlg = AlertDialog.Builder(host).setTitle("Teste CAN da central").setView(root).create()
        dlg.setOnDismissListener { stop() }
        dlg.setOnKeyListener { _, code, ev ->
            if (ev.action == KeyEvent.ACTION_DOWN && code != KeyEvent.KEYCODE_BACK) {
                val text = "TECLA " + KeyEvent.keyCodeToString(code) + " (" + code + ") scan=" + ev.scanCode
                log(text)
                event("tecla", "key:$code", text)
            }
            false
        }
        dialog = dlg
        dlg.show()
        dlg.window?.setLayout((host.resources.displayMetrics.widthPixels * 0.92).toInt(), (host.resources.displayMetrics.heightPixels * 0.92).toInt())

        registerObserver()
        finder = Thread({
            try { discover() } catch (e: Throwable) { log("Falha na descoberta: ${e.javaClass.simpleName} ${e.message}") }
        }, "Launcher-CanDiscover").apply { isDaemon = true; start() }
        worker = Thread({
            previous = snapshot()
            log("Linha de base: ${previous.size} chaves lidas")
            while (running) {
                try { Thread.sleep(1200) } catch (_: InterruptedException) { break }
                val now = snapshot()
                diff(previous, now)
                previous = now
            }
        }, "Launcher-CanTest").apply { isDaemon = true; start() }
        ui.postDelayed({ if (running) listenCarInfo() }, 1500L)
        refresh()
    }
}
