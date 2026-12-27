package com.fabio.carlauncher

import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

// Tela de conexao do OBD2: busca continua, pareamento por endereco, tipo de conexao (classico/BLE) e reconexao imediata.
class LauncherObdConnect(private val host: Activity) {

    companion object {
        @Volatile private var lastStopAt = 0L
        private const val STOP_GRACE_MS = 4500L
    }

    private val ui = Handler(Looper.getMainLooper())
    private val bt: BluetoothAdapter? = BluetoothAdapter.getDefaultAdapter()
    private val obd = LauncherObdHolder.get(host)
    private val found = LinkedHashMap<String, String>()
    private var dialog: AlertDialog? = null
    private var statusView: TextView? = null
    private var logView: TextView? = null
    private var listBox: LinearLayout? = null
    private var scanBtn: Button? = null
    private var transportBtn: Button? = null
    private var receiver: BroadcastReceiver? = null
    private var open = false
    private var scanning = false

    private fun toast(msg: String) = Toast.makeText(host, msg, Toast.LENGTH_LONG).show()

    private fun bonded(): List<BluetoothDevice> = try {
        bt?.bondedDevices?.toList() ?: emptyList()
    } catch (_: SecurityException) {
        emptyList()
    }

    private fun nameOf(d: BluetoothDevice): String = try { d.name ?: "" } catch (_: SecurityException) { "" }

    private fun transportLabel(): String = when (obd.getTransportMode()) {
        "classic" -> "Tipo: Clássico (SPP)"
        "ble" -> "Tipo: BLE"
        else -> "Tipo: Automático (clássico + BLE)"
    }

    private fun cycleTransport() {
        val next = when (obd.getTransportMode()) {
            "auto" -> "classic"
            "classic" -> "ble"
            else -> "auto"
        }
        obd.setTransportMode(next)
        transportBtn?.text = transportLabel()
        toast("Vale na próxima tentativa de conexão.")
    }

    private fun bondInfo(): String {
        val address = obd.getSelectedDeviceAddress() ?: return "Nenhum adaptador selecionado."
        return try {
            val dev = bt?.getRemoteDevice(address)
            val state = when (dev?.bondState) {
                BluetoothDevice.BOND_BONDED -> "pareado"
                BluetoothDevice.BOND_BONDING -> "pareando..."
                else -> "NÃO pareado"
            }
            val type = when (dev?.type) {
                BluetoothDevice.DEVICE_TYPE_CLASSIC -> "clássico"
                BluetoothDevice.DEVICE_TYPE_LE -> "BLE"
                BluetoothDevice.DEVICE_TYPE_DUAL -> "dual"
                else -> "tipo desconhecido"
            }
            "Adaptador $address: $state, $type"
        } catch (_: Exception) {
            "Adaptador $address"
        }
    }

    private fun startScan() {
        val adapter = bt ?: return toast("Bluetooth indisponível nesta central.")
        scanning = true
        try {
            if (adapter.isDiscovering) adapter.cancelDiscovery()
            adapter.startDiscovery()
        } catch (e: SecurityException) {
            scanning = false
            toast("Sem permissão para buscar: ${e.message}")
        }
        scanBtn?.text = if (scanning) "Parar busca" else "Buscar"
    }

    private fun stopScan() {
        scanning = false
        try { bt?.cancelDiscovery() } catch (_: SecurityException) {}
        scanBtn?.text = "Buscar"
    }

    private fun select(address: String, connect: Boolean) {
        obd.setSelectedDeviceAddress(address)
        var isBonded = false
        try {
            val dev = bt?.getRemoteDevice(address)
            if (dev != null) {
                if (dev.bondState == BluetoothDevice.BOND_NONE) {
                    stopScan()
                    dev.createBond()
                    toast("Pedindo pareamento com $address. Se a central pedir PIN, tente 1234 ou 0000.")
                } else {
                    isBonded = dev.bondState == BluetoothDevice.BOND_BONDED
                    toast("Adaptador selecionado: $address")
                }
            }
        } catch (e: Exception) {
            toast("Não foi possível usar $address: ${e.message}")
        }
        renderList()
        if (connect && isBonded) connectNow()
    }

    private fun connectNow() {
        if (obd.getSelectedDeviceAddress() == null) {
            toast("Selecione ou digite o endereço do adaptador primeiro.")
            return
        }
        stopScan()
        val wasActive = obd.state != LauncherObdManager.ConnectionState.DISCONNECTED
        if (wasActive) {
            obd.stop()
            lastStopAt = SystemClock.elapsedRealtime()
        }
        val wait = (STOP_GRACE_MS - (SystemClock.elapsedRealtime() - lastStopAt)).coerceAtLeast(0L)
        if (wait > 0) toast("Reiniciando a conexão em ${(wait / 1000) + 1} s...")
        ui.postDelayed({ obd.start() }, wait)
    }

    private fun disconnect() {
        obd.stop()
        lastStopAt = SystemClock.elapsedRealtime()
        toast("OBD2 desconectado.")
    }

    private fun forget() {
        val address = obd.getSelectedDeviceAddress()
        if (address == null) {
            toast("Nenhum adaptador salvo.")
            return
        }
        obd.stop()
        lastStopAt = SystemClock.elapsedRealtime()
        try {
            val dev = bt?.getRemoteDevice(address)
            if (dev != null) dev.javaClass.getMethod("removeBond").invoke(dev)
        } catch (e: Exception) {
            toast("Não foi possível esquecer o pareamento: ${e.message}")
        }
        obd.setSelectedDeviceAddress(null)
        toast("Pareamento esquecido. Busque ou digite o endereço para refazer.")
        renderList()
    }

    private fun manualAddress() {
        val edit = EditText(host).apply {
            hint = "AA:BB:CC:11:22:33"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
            setSingleLine()
            setText(obd.getSelectedDeviceAddress() ?: "")
            selectAll()
        }
        AlertDialog.Builder(host).setTitle("Endereço do adaptador (MAC)")
            .setMessage("Digite o endereço mostrado nos detalhes do adaptador no Bluetooth do celular. O launcher pede o pareamento direto, sem precisar achar o adaptador na busca.")
            .setView(edit)
            .setPositiveButton("Usar") { _, _ ->
                val mac = edit.text.toString().trim().uppercase().replace('-', ':')
                if (!BluetoothAdapter.checkBluetoothAddress(mac)) toast("Endereço inválido: $mac")
                else select(mac, true)
            }
            .setNegativeButton("Cancelar", null).show()
    }

    private fun renderList() {
        val box = listBox ?: return
        box.removeAllViews()
        val saved = obd.getSelectedDeviceAddress()
        val rows = LinkedHashMap<String, Pair<String, Boolean>>()
        for (d in bonded()) rows[d.address] = Pair(nameOf(d), true)
        for ((a, n) in found) if (!rows.containsKey(a)) rows[a] = Pair(n, false)
        if (saved != null && !rows.containsKey(saved)) rows[saved] = Pair("", false)
        val dp = host.resources.displayMetrics.density
        if (rows.isEmpty()) {
            box.addView(TextView(host).apply { text = "Nenhum dispositivo ainda. Toque em Buscar ou digite o endereço."; textSize = 13f })
        }
        for ((address, info) in rows) {
            val tags = StringBuilder()
            if (info.second) tags.append("  [pareado]")
            if (address == saved) tags.append("  [salvo]")
            val row = TextView(host).apply {
                text = (if (info.first.isEmpty()) "(sem nome)" else info.first) + "\n" + address + tags
                textSize = 15f
                setPadding((10 * dp).toInt(), (8 * dp).toInt(), (10 * dp).toInt(), (8 * dp).toInt())
                setOnClickListener { select(address, true) }
            }
            box.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = (4 * dp).toInt() })
        }
    }

    private fun refresh() {
        if (!open) return
        val st = obd.state
        val err = obd.lastError
        statusView?.text = when (st) {
            LauncherObdManager.ConnectionState.CONNECTED -> if (err != null) "Conectado (" + err + ")" else "Conectado"
            LauncherObdManager.ConnectionState.CONNECTING -> "Conectando..."
            LauncherObdManager.ConnectionState.ERROR -> "Erro: " + (err ?: "falha na conexão")
            else -> "Desconectado"
        }
        val tips = if (st == LauncherObdManager.ConnectionState.CONNECTED) "" else
            "\n\nDicas: ligue a ignição; desligue o Bluetooth do celular; se pedir PIN use 1234 ou 0000; se não conectar, use Esquecer pareamento e refaça."
        val phase = obd.phase
        val log = obd.debugSnapshot().lines().takeLast(5).joinToString("\n")
        logView?.text = bondInfo() + (if (phase.isNotEmpty()) "\n" + phase else "") + "\n" + log + tips
        ui.postDelayed({ refresh() }, 1000L)
    }

    private fun button(label: String, action: () -> Unit): Button = Button(host).apply {
        text = label
        isAllCaps = false
        setOnClickListener { action() }
    }

    private fun row(vararg buttons: Button): LinearLayout = LinearLayout(host).apply {
        orientation = LinearLayout.HORIZONTAL
        for (b in buttons) addView(b, LinearLayout.LayoutParams(0, -2, 1f))
    }

    fun show() {
        if (open) return
        open = true
        val dp = host.resources.displayMetrics.density
        val pad = (12 * dp).toInt()

        val status = TextView(host).apply { textSize = 20f; setTypeface(typeface, Typeface.BOLD); text = "..." }
        statusView = status
        val box = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }
        listBox = box
        val sv = ScrollView(host)
        sv.addView(box)
        val log = TextView(host).apply { typeface = Typeface.MONOSPACE; textSize = 11f }
        logView = log
        val scan = button("Buscar") { if (scanning) stopScan() else startScan() }
        scanBtn = scan
        val transport = button(transportLabel()) { cycleTransport() }
        transportBtn = transport

        val root = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            addView(status, LinearLayout.LayoutParams(-1, -2))
            addView(TextView(host).apply { text = "Toque num dispositivo para selecionar e conectar:"; textSize = 13f; setPadding(0, pad, 0, pad / 2) }, LinearLayout.LayoutParams(-1, -2))
            addView(sv, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(log, LinearLayout.LayoutParams(-1, -2))
            addView(row(scan, button("Endereço manual") { manualAddress() }, button("Conectar agora") { connectNow() }), LinearLayout.LayoutParams(-1, -2))
            addView(row(button("Desconectar") { disconnect() }, button("Esquecer pareamento") { forget() }, button("Fechar") { dialog?.dismiss() }), LinearLayout.LayoutParams(-1, -2))
            addView(row(transport), LinearLayout.LayoutParams(-1, -2))
        }

        val dlg = AlertDialog.Builder(host).setTitle("Conexão OBD2").setView(root).create()
        dlg.setOnDismissListener {
            open = false
            stopScan()
            try { receiver?.let { host.unregisterReceiver(it) } } catch (_: Exception) {}
            receiver = null
            dialog = null
        }
        dialog = dlg
        dlg.show()
        dlg.window?.setLayout((host.resources.displayMetrics.widthPixels * 0.92).toInt(), (host.resources.displayMetrics.heightPixels * 0.92).toInt())

        val r = object : BroadcastReceiver() {
            @Suppress("DEPRECATION")
            override fun onReceive(context: Context, intent: Intent) {
                when (intent.action) {
                    BluetoothDevice.ACTION_FOUND -> {
                        val dev = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE) ?: return
                        val name = intent.getStringExtra(BluetoothDevice.EXTRA_NAME) ?: nameOf(dev)
                        found[dev.address] = name
                        renderList()
                    }
                    BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> {
                        if (scanning) ui.postDelayed({
                            if (open && scanning) try { bt?.startDiscovery() } catch (_: SecurityException) {}
                        }, 1500L)
                    }
                    BluetoothDevice.ACTION_BOND_STATE_CHANGED -> {
                        when (intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, -1)) {
                            BluetoothDevice.BOND_BONDED -> {
                                toast("Pareado. Toque em Conectar agora.")
                                renderList()
                            }
                            BluetoothDevice.BOND_NONE -> renderList()
                        }
                    }
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_FOUND)
            addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
            addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
        }
        try {
            host.registerReceiver(r, filter)
            receiver = r
        } catch (e: Exception) {
            toast("Não foi possível escutar a busca: ${e.message}")
        }
        renderList()
        refresh()
    }
}
