package com.fabio.carlauncher

import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/**
 * Passive Bluetooth status: no scanning, pairing or automatic connections.
 * [night] escolhe as cores do tema escuro (true) ou claro (false).
 */
class LauncherBluetoothPanel(private val host: Activity, private val night: Boolean = true) : LinearLayout(host) {
    private val cText = Color.parseColor(if (night) "#E3E7ED" else "#161B22")
    private val cMuted = Color.parseColor(if (night) "#A9B1BC" else "#556070")
    private val cAccent = Color.parseColor(if (night) "#A8C7FA" else "#1A5FB4")
    private val cDivider = Color.parseColor(if (night) "#37414F" else "#CBD4E0")

    private val status = TextView(host)
    private val deviceName = TextView(host)
    private val handler = Handler(Looper.getMainLooper())
    private val phones = linkedMapOf<String, BluetoothDevice>()
    private val profiles = mutableMapOf<Int, BluetoothProfile>()
    private val requestedProfiles = mutableSetOf<Int>()
    private var receiverRegistered = false
    private var attached = false
    private var confirmedDisconnected = false
    private var nameOnly: String? = null
    private val adapter: BluetoothAdapter?
        get() = (host.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
    private fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()
    private fun permitted() = Build.VERSION.SDK_INT < 31 ||
            host.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(12), dp(4), dp(12), dp(4))
        status.setTextColor(cMuted)
        status.gravity = Gravity.CENTER
        status.textSize = 12f
        status.maxLines = 1
        status.ellipsize = TextUtils.TruncateAt.END
        status.typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        addView(status, LayoutParams(-1, -2))
        addView(View(host).apply { setBackgroundColor(cDivider) },
            LayoutParams(-1, dp(1)).apply { topMargin = dp(7); bottomMargin = dp(7) })
        deviceName.setTextColor(cText)
        deviceName.gravity = Gravity.CENTER
        deviceName.textSize = 14f
        deviceName.maxLines = 1
        deviceName.ellipsize = TextUtils.TruncateAt.END
        deviceName.typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        addView(deviceName, LayoutParams(-1, -2))
        contentDescription = "Estado da conexão Bluetooth do celular"
        setOnClickListener {
            if (!permitted() && Build.VERSION.SDK_INT >= 31) {
                host.requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), 730)
            } else {
                try { host.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
                catch (e: Exception) { Toast.makeText(host, "Configurações Bluetooth indisponíveis.", Toast.LENGTH_LONG).show() }
            }
        }
        render("Status indisponível", "Toque para verificar", false)
    }

    private fun render(top: String, bottom: String, connected: Boolean) {
        status.text = top
        status.setTextColor(if (connected) cAccent else cMuted)
        deviceName.text = bottom
        contentDescription = "Bluetooth: $top. $bottom"
    }

    private fun phone(device: BluetoothDevice): Boolean = try {
        device.bluetoothClass?.majorDeviceClass == BluetoothClass.Device.Major.PHONE
    } catch (e: Exception) { false }

    private fun key(device: BluetoothDevice): String? = try { device.address } catch (e: Exception) { null }

    private fun label(device: BluetoothDevice): String = try {
        device.name?.takeIf { it.isNotBlank() } ?: "Celular conectado"
    } catch (e: Exception) { "Celular conectado" }

    private val serviceListener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
            if (!attached) {
                try { adapter?.closeProfileProxy(profile, proxy) } catch (e: Exception) { }
                return
            }
            profiles[profile] = proxy
            refresh()
        }
        override fun onServiceDisconnected(profile: Int) { profiles.remove(profile); requestedProfiles.remove(profile) }
    }

    private fun refresh() {
        if (!permitted()) { render("Sem permissão", "Toque para permitir", false); return }
        try {
            val bt = adapter
            if (bt == null) { render("Status indisponível", "Toque para verificar", false); return }
            if (!bt.isEnabled) {
                phones.clear()
                // A vendor Bluetooth module may be separate from the Android adapter.
                render("Bluetooth Android off", "Verifique na central", false)
                return
            }
            for (profile in intArrayOf(BluetoothProfile.HEADSET, BluetoothProfile.A2DP)) {
                if (requestedProfiles.add(profile)) {
                    if (!bt.getProfileProxy(host, serviceListener, profile)) requestedProfiles.remove(profile)
                }
            }
            val active = linkedMapOf<String, BluetoothDevice>()
            profiles.values.forEach { proxy ->
                try { proxy.connectedDevices.filter { phone(it) }.forEach { device -> key(device)?.let { active[it] = device } } }
                catch (e: Exception) { }
            }
            // ACL events represent physical links; never infer disconnection solely from an empty profile list.
            active.putAll(phones)
            val device = active.values.firstOrNull()
            when {
                device != null -> render("Conectado", label(device), true)
                confirmedDisconnected -> render("Desconectado", "Nenhum celular", false)
                else -> render("Status indisponível", "Toque para verificar", false)
            }
        } catch (e: Exception) { render("Status indisponível", "Toque para verificar", false) }
    }

    private val receiver = object : BroadcastReceiver() {
        @Suppress("DEPRECATION")
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent == null || !permitted()) return
            val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
            if (device != null) {
                val address = key(device)
                when (intent.action) {
                    BluetoothDevice.ACTION_ACL_CONNECTED -> if (phone(device) && address != null) {
                        phones[address] = device; confirmedDisconnected = false
                    }
                    BluetoothDevice.ACTION_ACL_DISCONNECTED -> if (address != null && (phones.containsKey(address) || phone(device))) {
                        phones.remove(address); confirmedDisconnected = phones.isEmpty()
                    }
                }
            }
            refresh()
        }
    }

    private val ticker = object : Runnable {
        override fun run() { if (attached) { refresh(); handler.postDelayed(this, 3000L) } }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        attached = true
        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
        }
        try {
            if (Build.VERSION.SDK_INT >= 33) host.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
            else @Suppress("DEPRECATION") host.registerReceiver(receiver, filter)
            receiverRegistered = true
        } catch (e: Exception) { }
        handler.post(ticker)
    }

    override fun onDetachedFromWindow() {
        attached = false
        handler.removeCallbacks(ticker)
        if (receiverRegistered) { try { host.unregisterReceiver(receiver) } catch (e: Exception) { }; receiverRegistered = false }
        profiles.forEach { (profile, proxy) -> try { adapter?.closeProfileProxy(profile, proxy) } catch (e: Exception) { } }
        profiles.clear(); requestedProfiles.clear(); phones.clear()
        confirmedDisconnected = false
        super.onDetachedFromWindow()
    }
}