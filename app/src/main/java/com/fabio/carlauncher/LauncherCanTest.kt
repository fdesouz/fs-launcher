package com.fabio.carlauncher

import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Typeface
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.Settings
import android.view.KeyEvent
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// Teste CAN da central: somente leitura. Registra o que muda no Android da central
// (configuracoes, propriedades, broadcasts e teclas) enquanto o usuario mexe no carro.
class LauncherCanTest(private val host: Activity) {

    private val lines = ArrayList<String>()
    private val stamp = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private val ui = Handler(Looper.getMainLooper())
    private val counts = HashMap<String, Int>()
    private val muted = HashSet<String>()

    @Volatile private var previous: Map<String, String> = emptyMap()
    @Volatile private var running = false
    private var worker: Thread? = null
    private var receiver: BroadcastReceiver? = null
    private var dialog: AlertDialog? = null
    private var logView: TextView? = null
    private var scroll: ScrollView? = null
    private val propRegex = Regex("\\[(.*?)\\]: \\[(.*)\\]")

    private val actions = listOf(
        "android.mcu.device.action.ACC",
        "android.mcu.device.action.REVSTATUS",
        "hcn.air.outdoor_temp",
        "ACTION_AIR_INFO"
    )

    private val steps = arrayOf(
        "Porta motorista ABERTA", "Porta motorista FECHADA",
        "Porta passageiro ABERTA", "Porta passageiro FECHADA",
        "Portas traseiras abertas/fechadas", "Porta-malas ABERTO", "Porta-malas FECHADO",
        "Cinto motorista COLOCADO", "Cinto motorista SOLTO",
        "Cinto passageiro COLOCADO", "Cinto passageiro SOLTO",
        "Freio de mao PUXADO", "Freio de mao SOLTO",
        "Farol baixo LIGADO", "Farol baixo DESLIGADO", "Farol alto LIGADO", "Farol alto DESLIGADO",
        "Pisca ESQUERDO ligado", "Pisca DIREITO ligado", "Pisca de alerta LIGADO", "Piscas DESLIGADOS",
        "Re engatada", "Re desengatada",
        "Botao do volante (vou apertar um)", "Nenhuma acao (marca de referencia)"
    )

    private fun log(line: String) {
        synchronized(lines) {
            lines.add(stamp.format(Date()) + " " + line)
            while (lines.size > 4000) lines.removeAt(0)
        }
    }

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
            log(("MUDOU $k: '" + (a ?: "(novo)") + "' -> '" + (b ?: "(removido)") + "'").take(220))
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

    private fun registerReceiver() {
        val r = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                log("BROADCAST " + describe(intent))
            }
        }
        val filter = IntentFilter()
        for (a in actions) filter.addAction(a)
        try {
            if (Build.VERSION.SDK_INT >= 33) host.registerReceiver(r, filter, Context.RECEIVER_EXPORTED)
            else host.registerReceiver(r, filter)
            receiver = r
        } catch (e: Exception) {
            log("Falha ao registrar broadcasts: ${e.message}")
        }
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
        for (k in listOf("ro.vendor.certificate", "persist.sys.hcnport", "persist.sys.customer", "ro.board.platform", "ro.build.fingerprint")) {
            sb.append(k).append(" = ").append(previous["prop:$k"] ?: "-").append('\n')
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
        sb.append("\n== Chaves relevantes no estado final ==\n").append(relevantNow())
        sb.append("\n== Registro (mais antigo primeiro) ==\n")
        synchronized(lines) { for (l in lines) sb.append(l).append('\n') }
        return sb.toString().take(300000)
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
            .setItems(steps) { _, i -> log(">>> PASSO: " + steps[i]) }
            .setNegativeButton("Cancelar", null).show()
    }

    private fun refresh() {
        if (!running) return
        val text = synchronized(lines) { lines.takeLast(60).joinToString("\n") }
        logView?.text = text
        scroll?.post { scroll?.fullScroll(ScrollView.FOCUS_DOWN) }
        ui.postDelayed({ refresh() }, 1000L)
    }

    private fun stop() {
        running = false
        try { receiver?.let { host.unregisterReceiver(it) } } catch (_: Exception) {}
        receiver = null
        worker?.interrupt()
        worker = null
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
            text = "Deixe esta tela aberta. Toque em Marcar passo, escolha a acao, faca a acao no carro e espere 3 segundos. " +
                "Depois use Salvar .txt ou Enviar. Nada e gravado no carro."
            textSize = 13f
        }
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
            addView(button("Salvar .txt") { save() }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(button("Enviar") { share() }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(button("Fechar") { dialog?.dismiss() }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        val root = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            addView(info, LinearLayout.LayoutParams(-1, -2))
            addView(sv, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(buttons, LinearLayout.LayoutParams(-1, -2))
        }

        val dlg = AlertDialog.Builder(host).setTitle("Teste CAN da central").setView(root).create()
        dlg.setOnDismissListener { stop() }
        dlg.setOnKeyListener { _, code, ev ->
            if (ev.action == KeyEvent.ACTION_DOWN && code != KeyEvent.KEYCODE_BACK) {
                log("TECLA " + KeyEvent.keyCodeToString(code) + " (" + code + ") scan=" + ev.scanCode)
            }
            false
        }
        dialog = dlg
        dlg.show()
        dlg.window?.setLayout((host.resources.displayMetrics.widthPixels * 0.92).toInt(), (host.resources.displayMetrics.heightPixels * 0.92).toInt())

        registerReceiver()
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
        refresh()
    }
}
