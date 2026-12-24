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
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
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

// Callback que o CarInfo chama quando tem dados novos. Somente recebe; nao envia nada ao carro.
private class CarInfoCallback(
    private val descriptor: String,
    private val sink: (Int, Parcel) -> Unit
) : Binder() {
    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code == IBinder.INTERFACE_TRANSACTION) {
            reply?.writeString(descriptor)
            return true
        }
        try { data.enforceInterface(descriptor) } catch (_: Exception) {}
        try { sink(code, data) } catch (_: Throwable) {}
        reply?.writeNoException()
        return true
    }
}

// Teste CAN da central: somente leitura. Descobre sozinho as acoes de broadcast dos apps da central,
// registra o que muda no Android (ajustes, propriedades, broadcasts, teclas), ouve os dados do CarInfo
// (servico exportado, so registra callbacks), acompanha as sessoes de midia (Zlink, CarPlay, Android Auto)
// e, no relatorio, mostra para cada passo o que mudou em volta.
class LauncherCanTest(private val host: Activity) {

    private class Ev(val t: Long, val kind: String, val key: String, val text: String)
    private class Reg(val binder: IBinder, val descriptor: String, val unregisterCode: Int, val callback: Binder)

    private val dataDesc = "com.hcn.autocan.aidl.ICustomDataServices"
    private val dataCbDesc = "com.hcn.autocan.aidl.ICustomDataCallBack"
    private val airDesc = "com.hcn.autocan.aidl.IAirCtrlServices"
    private val airCbDesc = "com.hcn.autocan.aidl.IAirCallBack"

    private val lines = ArrayList<String>()
    private val events = ArrayList<Ev>()
    private val stepMarks = ArrayList<Pair<Long, String>>()
    private val discovery = StringBuilder()
    private val carInfoNotes = StringBuilder()
    private val mediaNotes = StringBuilder()
    private val stamp = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private val ui = Handler(Looper.getMainLooper())
    private val counts = ConcurrentHashMap<String, Int>()
    private val muted = HashSet<String>()
    private val recentActions = LinkedHashMap<String, Long>()
    private val lastPayload = HashMap<String, ByteArray>()
    private val lastText = HashMap<String, String>()
    private val lastSession = HashMap<String, String>()
    private val regs = ArrayList<Reg>()
    private val conns = ArrayList<ServiceConnection>()

    @Volatile private var previous: Map<String, String> = emptyMap()
    @Volatile private var running = false
    @Volatile private var lastRev: String = "sem leitura"
    @Volatile private var lastAcc: String = "sem leitura"
    @Volatile private var broadcastCount = 0
    @Volatile private var listened = 0
    @Volatile private var carInfoStarted = false
    @Volatile private var dataEvents = 0
    @Volatile private var airEvents = 0
    @Volatile private var sameEvents = 0
    @Volatile private var mediaNow: String = "sem leitura"
    @Volatile private var mediaChanges = 0
    @Volatile private var lastAudio: String = ""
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

    // Ajustes do carro: nunca silenciados, para registrar velocidade e marcha durante a direcao.
    private val alwaysKeys = listOf("system:car_", "system:key_can", "system:can_", "system:hcn_", "system:outdoor", "system:headlight")

    private val steps = arrayOf(
        "Nenhuma acao (marca de referencia)",
        "Musica INICIADA (Zlink / CarPlay / Android Auto)", "Musica PAUSADA", "Proxima faixa", "Faixa anterior",
        "Troquei de app de musica", "Chamada recebida", "Chamada encerrada",
        "Porta motorista ABERTA", "Porta motorista FECHADA",
        "Porta passageiro ABERTA", "Porta passageiro FECHADA",
        "Portas traseiras abertas/fechadas", "Porta-malas ABERTO", "Porta-malas FECHADO",
        "Cinto motorista COLOCADO", "Cinto motorista SOLTO",
        "Cinto passageiro COLOCADO", "Cinto passageiro SOLTO",
        "Freio de mao PUXADO", "Freio de mao SOLTO",
        "Farol baixo LIGADO", "Farol baixo DESLIGADO", "Farol alto LIGADO", "Farol alto DESLIGADO",
        "Farol de neblina LIGADO", "Lanterna/posicao LIGADA",
        "Pisca ESQUERDO ligado", "Pisca DIREITO ligado", "Pisca de alerta LIGADO", "Piscas DESLIGADOS",
        "Re engatada", "Re desengatada",
        "Marcha P", "Marcha R", "Marcha N", "Marcha D",
        "Comecei a andar (dirigindo)", "Acelerando forte", "Parei o carro",
        "Travei as portas (chave/botao)", "Destravei as portas",
        "Vidro abrindo/fechando", "Limpador de para-brisa LIGADO",
        "A/C LIGADO", "A/C DESLIGADO", "Temperatura do ar AUMENTADA", "Temperatura do ar DIMINUIDA",
        "Ventilador AUMENTADO", "Ventilador DIMINUIDO", "Recirculacao LIGADA", "Recirculacao DESLIGADA",
        "Desembacador ligado", "Direcao do ar mudada",
        "Botao do volante (vou apertar um)", "Volume + do volante", "Volume - do volante"
    )

    private fun log(line: String) {
        synchronized(lines) {
            lines.add(stamp.format(Date()) + " " + line)
            while (lines.size > 6000) lines.removeAt(0)
        }
    }

    private fun event(kind: String, key: String, text: String) {
        synchronized(events) {
            events.add(Ev(System.currentTimeMillis(), kind, key, text))
            while (events.size > 12000) events.removeAt(0)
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
            val always = alwaysKeys.any { k.startsWith(it) }
            val n = (counts[k] ?: 0) + 1
            counts[k] = n
            if (n > 12 && !always) {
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

    // ---------------------------------------------------------------- midia (Zlink, CarPlay, Android Auto)

    private fun stateName(s: Int?): String = when (s) {
        PlaybackState.STATE_PLAYING -> "PLAYING"
        PlaybackState.STATE_PAUSED -> "PAUSED"
        PlaybackState.STATE_STOPPED -> "STOPPED"
        PlaybackState.STATE_BUFFERING -> "BUFFERING"
        PlaybackState.STATE_NONE, null -> "NONE"
        else -> "estado $s"
    }

    private fun mediaNote(text: String) {
        log(text)
        synchronized(mediaNotes) { if (mediaNotes.length < 12000) mediaNotes.append(stamp.format(Date())).append(' ').append(text).append('\n') }
    }

    /** Lista as sessoes de midia ativas e o audio em reproducao; registra so o que mudou. */
    private fun pollMedia() {
        val flat = Settings.Secure.getString(host.contentResolver, "enabled_notification_listeners") ?: ""
        val access = flat.contains(host.packageName)
        val shown = ArrayList<String>()
        try {
            val msm = host.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
            val list = msm.getActiveSessions(ComponentName(host, MediaListener::class.java))
            val seen = HashSet<String>()
            for (c in list) {
                val md = c.metadata
                val title = md?.getString(MediaMetadata.METADATA_KEY_TITLE)
                val artist = md?.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: md?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
                val album = md?.getString(MediaMetadata.METADATA_KEY_ALBUM)
                val hasArt = md?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) != null || md?.getBitmap(MediaMetadata.METADATA_KEY_ART) != null
                val st = c.playbackState
                val actions = if (st != null) "0x" + java.lang.Long.toHexString(st.actions) else "-"
                val text = "SESSAO " + c.packageName + " estado=" + stateName(st?.state) + " titulo='" + (title ?: "") + "' artista='" + (artist ?: "") +
                    "' album='" + (album ?: "") + "' capa=" + hasArt + " acoes=" + actions + " tag=" + (c.tag ?: "")
                shown.add(c.packageName + " " + stateName(st?.state) + " " + (title ?: "-") + " / " + (artist ?: "-"))
                seen.add(c.packageName)
                val prev = lastSession[c.packageName]
                if (prev != text) {
                    lastSession[c.packageName] = text
                    mediaChanges++
                    mediaNote(text)
                    event("midia", "media:" + c.packageName, text)
                }
            }
            for (p in lastSession.keys.toList()) {
                if (p !in seen && lastSession[p] != "fechada") {
                    lastSession[p] = "fechada"
                    mediaChanges++
                    mediaNote("SESSAO $p encerrada")
                    event("midia", "media:$p", "SESSAO $p encerrada")
                }
            }
            if (list.isEmpty() && lastSession.isEmpty()) lastSession["-"] = "nenhuma"
        } catch (e: SecurityException) {
            shown.add("sem acesso as notificacoes")
            if (lastSession["!erro"] == null) {
                lastSession["!erro"] = "x"
                mediaNote("MIDIA: sem acesso as notificacoes (" + (e.message ?: "").take(80) + "). Ative o acesso do FS-Launcher em Acesso a notificacoes.")
            }
        } catch (e: Exception) {
            if (lastSession["!falha"] == null) {
                lastSession["!falha"] = "x"
                mediaNote("MIDIA: falha ao listar sessoes: " + e.javaClass.simpleName + " " + (e.message ?: "").take(80))
            }
        }
        try {
            val am = host.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val sb = StringBuilder("musicAtiva=").append(am.isMusicActive)
            if (Build.VERSION.SDK_INT >= 26) {
                for (cfg in am.activePlaybackConfigurations) {
                    val a = cfg.audioAttributes
                    sb.append(" [uso=").append(a.usage).append(" conteudo=").append(a.contentType).append(']')
                }
            }
            val audio = sb.toString()
            if (audio != lastAudio) {
                lastAudio = audio
                mediaChanges++
                mediaNote("AUDIO $audio")
                event("midia", "audio", "AUDIO $audio")
            }
        } catch (_: Exception) {
        }
        mediaNow = (if (access) "" else "(sem acesso as notificacoes) ") + (if (shown.isEmpty()) "nenhuma sessao" else shown.joinToString(" | ")) + " | " + lastAudio
    }

    // ---------------------------------------------------------------- descoberta automatica

    private fun isHcnPackage(name: String): Boolean {
        val n = name.lowercase(Locale.US)
        return n.contains("hcn") || n.contains("autocan") || n.contains("canbus") || n.contains("mcu") ||
            n.contains("hiworld") || n.startsWith("com.auto.") || n.contains("zjinnova") || n.contains("zlink")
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
            for (c in comps) {
                for (a in c.actions) {
                    if (actions.size >= 300) break
                    if (skipAction(a)) continue
                    if (hcn || keywordAction(a)) actions.add(a)
                }
            }
            if (hcn && report.length < 30000) {
                report.append("-- ").append(name).append(' ').append(p.versionName ?: "").append('\n')
                val full = name == "com.hcn.autocan"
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
                if (n > 60) return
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
                val always = alwaysKeys.any { tag.startsWith(it) }
                val n = (counts["obs:$tag"] ?: 0) + 1
                counts["obs:$tag"] = n
                if (n > 20 && !always) return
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

    // ---------------------------------------------------------------- ouvir o CarInfo

    private fun hex(b: ByteArray, max: Int = 160): String {
        val sb = StringBuilder()
        for (i in 0 until minOf(b.size, max)) sb.append(String.format("%02X", b[i].toInt() and 0xFF)).append(' ')
        if (b.size > max) sb.append("...")
        return sb.toString().trim()
    }

    private fun note(text: String) {
        log(text)
        synchronized(carInfoNotes) { if (carInfoNotes.length < 8000) carInfoNotes.append(stamp.format(Date())).append(' ').append(text).append('\n') }
    }

    private fun carInfoBytes(channel: String, b: ByteArray) {
        val prev = synchronized(lastPayload) { val p = lastPayload[channel]; lastPayload[channel] = b; p }
        if (prev != null && prev.contentEquals(b)) { sameEvents++; return }
        if (channel == "ar") airEvents++ else dataEvents++
        val changes = StringBuilder()
        val posKey = StringBuilder()
        if (prev != null && prev.size == b.size) {
            var n = 0
            for (i in b.indices) {
                if (prev[i] != b[i]) {
                    if (n < 14) changes.append('[').append(i).append("]:").append(String.format("%02X", prev[i].toInt() and 0xFF)).append("->").append(String.format("%02X", b[i].toInt() and 0xFF)).append(' ')
                    if (n < 14) posKey.append(i).append(',')
                    n++
                }
            }
            if (n > 14) changes.append("(+").append(n - 14).append(')')
        } else {
            changes.append("primeiro ou tamanho novo (antes: ").append(prev?.size ?: 0).append(')')
            posKey.append("novo")
        }
        val text = "CARINFO $channel ${b.size}B: ${hex(b)} | mudou: ${changes.toString().trim()}"
        if (dataEvents + airEvents < 20000) {
            log(text)
            event("carinfo", "carinfo:$channel:$posKey", text)
        }
    }

    private fun carInfoString(channel: String, s: String?) {
        val value = s ?: ""
        val prev = synchronized(lastText) { val p = lastText[channel]; lastText[channel] = value; p }
        if (prev == value) { sameEvents++; return }
        dataEvents++
        val text = "CARINFO $channel texto: " + value.take(300).replace('\n', ' ')
        if (dataEvents + airEvents < 20000) {
            log(text)
            event("carinfo", "carinfo:$channel:texto", text)
        }
    }

    private fun dataEvent(code: Int, data: Parcel) {
        when (code) {
            1 -> carInfoString("dados", data.readString())
            2 -> carInfoBytes("dados", data.createByteArray() ?: ByteArray(0))
            else -> log("CARINFO dados: codigo $code desconhecido")
        }
    }

    private fun airEvent(code: Int, data: Parcel) {
        if (code != 1) { log("CARINFO ar: codigo $code desconhecido"); return }
        val present = data.readInt()
        val start = data.dataPosition()
        val raw = try { data.marshall() } catch (e: Exception) { ByteArray(0) }
        val body = if (raw.size > start) raw.copyOfRange(start, raw.size) else ByteArray(0)
        if (present == 0 || body.isEmpty()) { log("CARINFO ar: evento vazio"); return }
        carInfoBytes("ar", body)
    }

    private fun transactRegister(binder: IBinder, descriptor: String, code: Int, cb: Binder): String {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(descriptor)
            data.writeStrongBinder(cb)
            binder.transact(code, data, reply, 0)
            reply.readException()
            "ok"
        } catch (e: Exception) {
            e.javaClass.simpleName + " " + (e.message ?: "").take(80)
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    private fun onCarInfoBound(label: String, binder: IBinder) {
        val desc = try { binder.interfaceDescriptor } catch (e: Exception) { "erro " + e.javaClass.simpleName }
        note("CARINFO ($label) conectou: interface='$desc'")
        when (desc) {
            dataDesc -> {
                val cb = CarInfoCallback(dataCbDesc) { code, data -> dataEvent(code, data) }
                val r = transactRegister(binder, dataDesc, 3, cb)
                note("CARINFO registro de dados: $r")
                synchronized(regs) { regs.add(Reg(binder, dataDesc, 4, cb)) }
            }
            airDesc -> {
                val cb = CarInfoCallback(airCbDesc) { code, data -> airEvent(code, data) }
                val r = transactRegister(binder, airDesc, 2, cb)
                note("CARINFO registro do ar-condicionado: $r")
                synchronized(regs) { regs.add(Reg(binder, airDesc, 3, cb)) }
            }
            else -> note("CARINFO ($label): interface desconhecida, nada registrado")
        }
    }

    /** Conecta ao CanService do CarInfo e so registra callbacks de leitura (dados e ar-condicionado). */
    private fun listenCarInfo() {
        if (carInfoStarted) {
            log("CARINFO: ja esta ouvindo")
            return
        }
        carInfoStarted = true
        val app = host.applicationContext
        val pkg = "com.hcn.autocan"
        val cls = "com.hcn.autocan.service.CanService"
        val targets = listOf(
            "dados" to "com.hcn.autocan.action.DATA_CTRL_SERVICE",
            "ar" to "com.hcn.autocan.CanService"
        )
        for ((label, action) in targets) {
            val intent = Intent(action).setComponent(ComponentName(pkg, cls))
            val conn = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                    if (binder == null) { note("CARINFO ($label): conexao sem binder"); return }
                    Thread { try { onCarInfoBound(label, binder) } catch (e: Throwable) { note("CARINFO ($label) falhou: " + e.javaClass.simpleName + " " + (e.message ?: "").take(80)) } }.start()
                }

                override fun onServiceDisconnected(name: ComponentName?) {
                    note("CARINFO ($label) desconectou")
                }
            }
            try {
                val ok = app.bindService(intent, conn, Context.BIND_AUTO_CREATE)
                note("CARINFO bind($label, $action) = $ok")
                if (ok) conns.add(conn) else { try { app.unbindService(conn) } catch (_: Exception) {} }
            } catch (e: SecurityException) {
                note("CARINFO ($label) recusado: " + (e.message ?: "").take(120))
            } catch (e: Exception) {
                note("CARINFO ($label) falhou: " + e.javaClass.simpleName + " " + (e.message ?: "").take(100))
            }
        }
    }

    private fun stopCarInfo() {
        val app = host.applicationContext
        val list = synchronized(regs) { ArrayList(regs).also { regs.clear() } }
        for (r in list) {
            try { transactRegister(r.binder, r.descriptor, r.unregisterCode, r.callback) } catch (_: Throwable) {}
        }
        for (c in conns) {
            try { app.unbindService(c) } catch (_: Exception) {}
        }
        conns.clear()
        carInfoStarted = false
    }

    // ---------------------------------------------------------------- relatorio

    private fun packageLine(pkg: String): String = try {
        val pi = host.packageManager.getPackageInfo(pkg, 0)
        "$pkg: " + (pi.versionName ?: "?")
    } catch (_: Exception) {
        "$pkg: nao instalado"
    }

    private fun header(): String {
        val sb = StringBuilder()
        sb.append("FS-Launcher - teste CAN da central\n")
        sb.append(SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date())).append('\n')
        sb.append("FS-Launcher ").append(LauncherErrorLog.version(host)).append('\n')
        sb.append("Android ").append(Build.VERSION.RELEASE).append(" / API ").append(Build.VERSION.SDK_INT).append('\n')
        sb.append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append('\n')
        try {
            val pi = host.packageManager.getPackageInfo("com.hcn.autocan", 0)
            sb.append("CarInfo (com.hcn.autocan): ").append(pi.versionName).append('\n')
        } catch (_: Exception) {
            sb.append("CarInfo (com.hcn.autocan): nao encontrado\n")
        }
        for (p in listOf("com.zjinnova.zlink", "com.google.android.projection.gearhead", "com.hcn.mediaservice", "com.hcn.AutoMediaPlayer")) sb.append(packageLine(p)).append('\n')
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

    private fun settingNow(key: String): String = try {
        Settings.System.getString(host.contentResolver, key) ?: "-"
    } catch (_: Exception) {
        "-"
    }

    private fun liveText(): String {
        val b = brightnessNow()
        val lamp = when {
            b < 0 -> "sem leitura"
            b <= 40 -> "$b (baixo: farol aceso?)"
            else -> "$b (alto: farol apagado?)"
        }
        val recent = synchronized(recentActions) { recentActions.keys.toList() }
        return "Reconhecido agora\n" +
            "Re: $lastRev\n" +
            "ACC: $lastAcc\n" +
            "Brilho da central: $lamp\n" +
            "Velocidade CAN: " + settingNow("car_speed_value") + "  Marcha CAN: " + settingNow("key_can_gear") + "\n" +
            "CarInfo: dados $dataEvents, ar $airEvents, repetidos $sameEvents\n" +
            "Midia: " + mediaNow.take(160) + "\n" +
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
                sb.append("    ").append(String.format(Locale.US, "%+.1f s", off)).append("  ").append(e.text.take(260)).append('\n')
            }
        }
        return sb.toString()
    }

    private fun relevantNow(): String {
        val words = listOf("cem", "car_", "door", "belt", "brake", "gear", "hcn", "can_", "fuel", "odo", "mile", "light", "lamp", "turn", "speed", "outdoor", "air", "zlink", "zjinnova", "carplay", "projection")
        val sb = StringBuilder()
        for ((k, v) in previous.toSortedMap()) {
            if (k.startsWith("prop:ro.")) continue
            val low = k.lowercase(Locale.US)
            if (words.any { low.contains(it) }) sb.append(k).append(" = ").append(v.take(120)).append('\n')
        }
        return sb.toString()
    }

    private fun carInfoSummary(): String {
        val sb = StringBuilder()
        synchronized(carInfoNotes) { sb.append(carInfoNotes) }
        sb.append("Eventos de dados: ").append(dataEvents).append(", ar: ").append(airEvents).append(", repetidos ignorados: ").append(sameEvents).append('\n')
        synchronized(lastPayload) { for ((k, v) in lastPayload) sb.append("Ultimo ").append(k).append(" (").append(v.size).append(" B): ").append(hex(v, 400)).append('\n') }
        synchronized(lastText) { for ((k, v) in lastText) sb.append("Ultimo texto ").append(k).append(": ").append(v.take(300)).append('\n') }
        return sb.toString()
    }

    private fun mediaSummary(): String {
        val sb = StringBuilder()
        val flat = Settings.Secure.getString(host.contentResolver, "enabled_notification_listeners") ?: ""
        sb.append("Acesso do FS-Launcher as notificacoes: ").append(if (flat.contains(host.packageName)) "ligado" else "DESLIGADO").append('\n')
        sb.append("Mudancas de midia registradas: ").append(mediaChanges).append('\n')
        sb.append("Agora: ").append(mediaNow).append('\n')
        synchronized(mediaNotes) { sb.append(mediaNotes) }
        return sb.toString()
    }

    private fun buildReport(): String {
        val sb = StringBuilder(header())
        sb.append("\n== ").append(liveText().replace("\n", "\n   ")).append('\n')
        sb.append("\n== Midia (sessoes e audio) ==\n").append(mediaSummary())
        sb.append("\n== CarInfo ouvido (servico exportado, somente callbacks) ==\n").append(carInfoSummary())
        sb.append("\n== Candidatos por passo (automatico: 8 s antes ate 12 s depois) ==\n").append(candidates())
        sb.append("\n== Descoberta dos apps da central ==\n")
        synchronized(discovery) { sb.append(if (discovery.isEmpty()) "ainda em andamento\n" else discovery.toString()) }
        sb.append("\n== Chaves relevantes no estado final ==\n").append(relevantNow())
        sb.append("\n== Registro (mais antigo primeiro) ==\n")
        synchronized(lines) { for (l in lines) sb.append(l).append('\n') }
        return sb.toString().take(600000)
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
        try { receiver?.let { host.unregisterReceiver(it) } } catch (_: Exception) {}
        receiver = null
        try { observer?.let { host.contentResolver.unregisterContentObserver(it) } } catch (_: Exception) {}
        observer = null
        Thread { try { stopCarInfo() } catch (_: Throwable) {} }.start()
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
            text = "Deixe esta tela aberta, tambem enquanto dirige (nao mexa no celular com o carro andando: marque os passos parado). " +
                "Para a musica: abra o Zlink (CarPlay ou Android Auto), toque uma faixa e marque Musica INICIADA; depois pause e pule faixas. " +
                "O teste ouve o CarInfo e as sessoes de midia. Depois use Salvar .txt ou Enviar. Nada e enviado ao carro."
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

        val buttons = LinearLayout(host).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(button("Marcar passo") { markStep() }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(button("Ouvir CarInfo") { listenCarInfo() }, LinearLayout.LayoutParams(0, -2, 1f))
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
            addView(buttons, LinearLayout.LayoutParams(-1, -2))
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
                try { pollMedia() } catch (_: Throwable) {}
            }
        }, "Launcher-CanTest").apply { isDaemon = true; start() }
        ui.postDelayed({ if (running) listenCarInfo() }, 1500L)
        refresh()
    }
}
