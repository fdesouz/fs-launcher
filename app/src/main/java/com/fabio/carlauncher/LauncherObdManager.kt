package com.fabio.carlauncher

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Canal de dados com o adaptador, seja Bluetooth classico (SPP) ou BLE (GATT). */
private class ObdLink(
    val input: InputStream,
    val output: OutputStream,
    val close: () -> Unit,
    val isUp: () -> Boolean
)

/** Adaptador ELM327 BLE: expoe as caracteristicas de notificacao e escrita como InputStream/OutputStream. */
@Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
private class ObdBleLink(
    private val context: Context,
    private val device: BluetoothDevice,
    private val log: (String) -> Unit
) {
    private val rx = LinkedBlockingQueue<Byte>()
    private val ready = CountDownLatch(1)
    private val cccdUuid: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    @Volatile var closed = false
        private set
    @Volatile private var failure: String? = null
    @Volatile private var writeDone: CountDownLatch? = null
    @Volatile private var writeChar: BluetoothGattCharacteristic? = null
    private var gatt: BluetoothGatt? = null

    private fun fail(msg: String) {
        if (failure == null) failure = msg
        closed = true
        ready.countDown()
        writeDone?.countDown()
    }

    private fun canNotify(c: BluetoothGattCharacteristic): Boolean =
        (c.properties and (BluetoothGattCharacteristic.PROPERTY_NOTIFY or BluetoothGattCharacteristic.PROPERTY_INDICATE)) != 0

    private fun canWrite(c: BluetoothGattCharacteristic): Boolean =
        (c.properties and (BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE)) != 0

    private fun choose(services: List<BluetoothGattService>): Pair<BluetoothGattCharacteristic, BluetoothGattCharacteristic>? {
        val preferred = listOf("0000fff0", "0000ffe0", "000018f0")
        val usable = services.filter {
            val id = it.uuid.toString()
            !id.startsWith("00001800") && !id.startsWith("00001801")
        }
        val ordered = usable.sortedBy { s ->
            val k = preferred.indexOfFirst { s.uuid.toString().startsWith(it) }
            if (k < 0) 99 else k
        }
        for (s in ordered) {
            val chars = s.characteristics
            val notify = chars.firstOrNull { canNotify(it) } ?: continue
            val write = chars.firstOrNull { it !== notify && canWrite(it) }
                ?: (if (canWrite(notify)) notify else null)
                ?: continue
            return Pair(notify, write)
        }
        return null
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                try {
                    if (!g.discoverServices()) fail("nao iniciou a leitura de servicos")
                } catch (e: SecurityException) {
                    fail("sem permissao Bluetooth")
                }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                fail("desconectado (status $status)")
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                fail("servicos status $status")
                return
            }
            val pick = choose(g.services ?: emptyList())
            if (pick == null) {
                fail("sem canal serial (nao e BLE ELM327)")
                return
            }
            val notify = pick.first
            val write = pick.second
            writeChar = write
            log("BLE canais: " + notify.uuid.toString().substring(4, 8) + " / " + write.uuid.toString().substring(4, 8))
            try {
                g.setCharacteristicNotification(notify, true)
                val cccd = notify.getDescriptor(cccdUuid)
                if (cccd == null) {
                    ready.countDown()
                    return
                }
                val useNotify = (notify.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0
                cccd.setValue(
                    if (useNotify) BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    else BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                )
                if (!g.writeDescriptor(cccd)) fail("nao ativou as notificacoes")
            } catch (e: SecurityException) {
                fail("sem permissao Bluetooth")
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) ready.countDown() else fail("notificacoes recusadas ($status)")
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            writeDone?.countDown()
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            c.value?.forEach { rx.offer(it) }
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            value.forEach { rx.offer(it) }
        }
    }

    fun open(timeoutMs: Long) {
        try {
            gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
        } catch (e: SecurityException) {
            throw IOException("BLE: sem permissao Bluetooth")
        }
        if (gatt == null) throw IOException("BLE: nao foi possivel abrir o GATT")
        val done = ready.await(timeoutMs, TimeUnit.MILLISECONDS)
        if (!done || failure != null || closed) {
            val reason = failure ?: if (!done) "tempo esgotado" else "cancelado"
            close()
            throw IOException("BLE: $reason")
        }
    }

    fun close() {
        closed = true
        ready.countDown()
        writeDone?.countDown()
        try { gatt?.disconnect() } catch (_: Exception) {}
        try { gatt?.close() } catch (_: Exception) {}
        gatt = null
    }

    val input: InputStream = object : InputStream() {
        override fun available(): Int = rx.size

        override fun read(): Int {
            while (!closed) {
                val v = rx.poll(200, TimeUnit.MILLISECONDS)
                if (v != null) return v.toInt() and 0xFF
            }
            return -1
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            val first = read()
            if (first < 0) return -1
            b[off] = first.toByte()
            var n = 1
            while (n < len) {
                val v = rx.poll() ?: break
                b[off + n] = v
                n++
            }
            return n
        }
    }

    val output: OutputStream = object : OutputStream() {
        override fun write(b: Int) {
            write(byteArrayOf(b.toByte()), 0, 1)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            var i = off
            val end = off + len
            while (i < end) {
                if (closed) throw IOException("BLE fechado")
                val ch = writeChar ?: throw IOException("BLE: sem canal de escrita")
                val n = minOf(20, end - i)
                val latch = CountDownLatch(1)
                writeDone = latch
                ch.setWriteType(
                    if ((ch.properties and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0)
                        BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                    else BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                )
                ch.setValue(b.copyOfRange(i, i + n))
                val ok = try {
                    gatt?.writeCharacteristic(ch) ?: false
                } catch (e: SecurityException) {
                    throw IOException("BLE: sem permissao Bluetooth")
                }
                if (!ok) throw IOException("BLE: escrita recusada")
                latch.await(1500, TimeUnit.MILLISECONDS)
                i += n
            }
        }
    }
}

class LauncherObdManager(private val context: Context) {

    data class TelemetryData(
        val speedKmh: Int = -1,
        val rpm: Int = -1,
        val coolantTempC: Int = -1,
        val batteryVoltage: Float = -1f,
        val cvtFluidTempC: Int = -1,
        val cvtDegradation: Int = -1,
        val timestamp: Long = 0L,
        val loadPct: Int = -1,
        val throttlePct: Int = -1,
        val priRpm: Int = -1,
        val secRpm: Int = -1,
        val ratio: Float = -1f,
        val cvtCounter: Int = -1
    )

    enum class ConnectionState {
        DISCONNECTED,
        CONNECTING,
        CONNECTED,
        ERROR
    }

    private val prefs = context.getSharedPreferences("launcher", Context.MODE_PRIVATE)
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    var state: ConnectionState = ConnectionState.DISCONNECTED
        private set

    @Volatile
    var latestData: TelemetryData = TelemetryData()
        private set

    @Volatile
    var lastError: String? = null
        private set

    /** Texto curto do que a conexao esta fazendo agora (mostrado na tela de conexao). */
    @Volatile
    var phase: String = ""
        private set

    @Volatile
    var cvtRaw: String = ""
        private set

    /** Contador que sobe a cada novo bloco CVT lido (para a gravação saber quando há dado novo). */
    @Volatile
    var tcmSeq: Long = 0L
        private set

    @Volatile
    var lastHex91: String = ""
        private set

    @Volatile
    var lastHex03: String = ""
        private set

    /** Resultado da varredura unica dos PIDs padrao do modo 01 (somente leitura). */
    @Volatile
    var pidScan: String = ""
        private set

    private val debugLines = ArrayDeque<String>()
    private val tcmHistory = ArrayDeque<String>()

    @Volatile
    private var lastRaw10 = ""

    @Volatile
    private var lastRaw91 = ""

    @Volatile
    private var lastRaw03 = ""

    private var workerThread: Thread? = null
    @Volatile
    private var isRunning = false

    /** Sobe a cada start/stop; so a conexao da geracao atual pode mexer no estado. */
    @Volatile
    private var generation = 0

    @Volatile
    private var closer: (() -> Unit)? = null

    private val firstById = HashMap<Int, List<Int>>()

    @Volatile
    private var cvtTempState = -1

    @Volatile
    private var priRpmState = -1

    @Volatile
    private var secRpmState = -1

    @Volatile
    private var counterState = -1

    private val sppUuid: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

    var onDataUpdated: ((TelemetryData) -> Unit)? = null
    var onStateChanged: ((ConnectionState) -> Unit)? = null

    fun getSelectedDeviceAddress(): String? = prefs.getString("obd_device_address", null)

    fun setSelectedDeviceAddress(address: String?) {
        prefs.edit().putString("obd_device_address", address).apply()
    }

    /** "auto" (classico e BLE alternados), "classic" ou "ble". */
    fun getTransportMode(): String = prefs.getString("obd_transport", "auto") ?: "auto"

    fun setTransportMode(mode: String) {
        prefs.edit().putString("obd_transport", mode).apply()
    }

    fun getBondedDevices(): List<BluetoothDevice> {
        val adapter = BluetoothAdapter.getDefaultAdapter() ?: return emptyList()
        return try {
            adapter.bondedDevices?.toList() ?: emptyList()
        } catch (_: SecurityException) {
            emptyList()
        }
    }

    fun debugSnapshot(): String = synchronized(debugLines) { debugLines.joinToString("\n") }

    private fun debug(line: String) {
        synchronized(debugLines) {
            debugLines.addLast(line.take(110))
            while (debugLines.size > 14) debugLines.removeFirst()
        }
    }

    private fun addHistory(line: String) {
        synchronized(tcmHistory) {
            tcmHistory.addLast(line)
            while (tcmHistory.size > 120) tcmHistory.removeFirst()
        }
    }

    private fun ratioOf(pri: Int, sec: Int, spd: Int): Float =
        if (pri > 0 && sec >= 300 && spd >= 5) pri.toFloat() / sec.toFloat() else -1f

    fun buildReport(): String {
        val d = latestData
        val sb = StringBuilder()
        sb.append("FS-Launcher - relatorio de telemetria CVT\n")
        sb.append(SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date())).append('\n')
        sb.append("FS-Launcher ").append(LauncherErrorLog.version(context)).append('\n')
        sb.append("Android ").append(Build.VERSION.RELEASE).append(" / API ")
            .append(Build.VERSION.SDK_INT).append('\n')
        sb.append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append('\n')
        sb.append("Leitor: ").append(getSelectedDeviceAddress() ?: "-").append('\n')
        sb.append("Estado: ").append(state).append("  erro: ").append(lastError ?: "-").append('\n')
        sb.append("Velocidade=").append(d.speedKmh).append(" km/h  RPM=").append(d.rpm)
            .append("  Motor=").append(d.coolantTempC).append("C  Bateria=")
            .append(d.batteryVoltage).append("V\n")
        sb.append("Carga=").append(d.loadPct).append("%  Acelerador=").append(d.throttlePct)
            .append("%  Polia pri=").append(d.priRpm).append(" sec=").append(d.secRpm)
            .append(" (provisorio)  Relacao=")
            .append(if (d.ratio > 0f) String.format(Locale.US, "%.2f", d.ratio) else "-").append('\n')
        sb.append("CVT no cartao=").append(d.cvtFluidTempC).append("C\n\n")
        sb.append("== Bloco CVT atual ==\n").append(cvtRaw).append("\n\n")
        sb.append("== Respostas cruas ==\n10C0: ").append(lastRaw10)
            .append("\n2191: ").append(lastRaw91)
            .append("\n2103: ").append(lastRaw03).append("\n\n")
        sb.append("== PIDs suportados (modo 01, somente leitura) ==\n")
            .append(if (pidScan.isEmpty()) "ainda nao executado nesta conexao\n" else pidScan)
            .append('\n')
        sb.append("== Historico (mais antigo primeiro) ==\n")
        synchronized(tcmHistory) {
            for (l in tcmHistory) sb.append(l).append('\n')
        }
        sb.append("\n== Ultimos comandos ==\n").append(debugSnapshot()).append('\n')
        return sb.toString().take(120000)
    }

    @Synchronized
    fun start() {
        if (isRunning) return
        val address = getSelectedDeviceAddress() ?: return
        generation++
        val gen = generation
        isRunning = true
        phase = "Iniciando..."
        workerThread = Thread({ runLoop(address, gen) }, "Launcher-OBD2-Worker").apply {
            isDaemon = true
            start()
        }
    }

    @Synchronized
    fun stop() {
        isRunning = false
        generation++
        try {
            closer?.invoke()
        } catch (_: Exception) {}
        closer = null
        workerThread?.interrupt()
        workerThread = null
        phase = ""
        updateState(ConnectionState.DISCONNECTED)
    }

    private fun alive(gen: Int): Boolean = isRunning && gen == generation

    private fun setState(gen: Int, newState: ConnectionState) {
        if (gen == generation) updateState(newState)
    }

    private fun updateState(newState: ConnectionState) {
        state = newState
        mainHandler.post { onStateChanged?.invoke(newState) }
    }

    private fun pause(gen: Int, ms: Long) {
        var left = ms
        while (left > 0 && alive(gen)) {
            SystemClock.sleep(minOf(200L, left))
            left -= 200L
        }
    }

    private fun bondName(s: Int): String = when (s) {
        BluetoothDevice.BOND_BONDED -> "pareado"
        BluetoothDevice.BOND_BONDING -> "pareando"
        else -> "nao pareado"
    }

    private fun deviceType(device: BluetoothDevice): Int = try {
        device.type
    } catch (_: SecurityException) {
        BluetoothDevice.DEVICE_TYPE_UNKNOWN
    }

    /** Escolhe classico ou BLE. No automatico, adaptador de tipo desconhecido alterna: classico, classico, BLE. */
    private fun pickTransport(device: BluetoothDevice, fails: Int): String {
        when (getTransportMode()) {
            "classic" -> return "classic"
            "ble" -> return "ble"
        }
        return when (deviceType(device)) {
            BluetoothDevice.DEVICE_TYPE_LE -> "ble"
            BluetoothDevice.DEVICE_TYPE_CLASSIC -> "classic"
            else -> if (fails % 3 == 2) "ble" else "classic"
        }
    }

    /** Pede o pareamento sozinho (uma vez por conexao) e espera ate 25 s pela resposta da central. */
    private fun ensureBond(device: BluetoothDevice, gen: Int) {
        val first = try { device.bondState } catch (_: SecurityException) { return }
        debug("pareamento: " + bondName(first) + " tipo=" + deviceType(device))
        if (first == BluetoothDevice.BOND_BONDED) return
        if (first == BluetoothDevice.BOND_NONE) {
            if (deviceType(device) == BluetoothDevice.DEVICE_TYPE_LE) return
            phase = "Pedindo pareamento: aceite o PIN (1234 ou 0000)"
            try {
                if (!device.createBond()) debug("createBond recusado")
            } catch (e: Exception) {
                debug("createBond: " + e.javaClass.simpleName)
                return
            }
        }
        val started = SystemClock.elapsedRealtime()
        var sawBonding = false
        while (alive(gen) && SystemClock.elapsedRealtime() - started < 25000L) {
            val s = try { device.bondState } catch (_: SecurityException) { return }
            if (s == BluetoothDevice.BOND_BONDED) {
                debug("pareado")
                return
            }
            if (s == BluetoothDevice.BOND_BONDING) sawBonding = true
            if (s == BluetoothDevice.BOND_NONE && (sawBonding || SystemClock.elapsedRealtime() - started > 4000L)) break
            SystemClock.sleep(500)
        }
        debug("pareamento nao concluido; tentando assim mesmo")
    }

    private fun connectClassic(device: BluetoothDevice, adapter: BluetoothAdapter, gen: Int): ObdLink {
        try {
            adapter.cancelDiscovery()
        } catch (_: SecurityException) {
        }
        val attempts = listOf<Pair<String, () -> BluetoothSocket>>(
            "padrao" to { device.createRfcommSocketToServiceRecord(sppUuid) },
            "inseguro" to { device.createInsecureRfcommSocketToServiceRecord(sppUuid) },
            "canal1" to {
                device.javaClass.getMethod("createRfcommSocket", Int::class.javaPrimitiveType)
                    .invoke(device, 1) as BluetoothSocket
            }
        )
        val failures = StringBuilder()
        var lastException: Exception? = null
        for ((name, factory) in attempts) {
            if (!alive(gen)) break
            var s: BluetoothSocket? = null
            try {
                val sock = factory()
                s = sock
                closer = { try { sock.close() } catch (_: Exception) {} }
                sock.connect()
                debug("classico $name: ok")
                return ObdLink(
                    sock.inputStream,
                    sock.outputStream,
                    { try { sock.close() } catch (_: Exception) {} },
                    { sock.isConnected }
                )
            } catch (e: Exception) {
                lastException = e
                val msg = (e.message ?: "").replace('\n', ' ').take(48)
                debug("classico $name: ${e.javaClass.simpleName} $msg")
                failures.append(name).append(": ").append(e.javaClass.simpleName)
                    .append(" - ").append(e.message).append('\n')
                try { s?.close() } catch (_: Exception) {}
                SystemClock.sleep(300)
            }
        }
        throw IOException("Todas as tentativas de conexao falharam:\n$failures", lastException)
    }

    private fun connectBle(device: BluetoothDevice, gen: Int): ObdLink {
        try {
            BluetoothAdapter.getDefaultAdapter()?.cancelDiscovery()
        } catch (_: SecurityException) {
        }
        val ble = ObdBleLink(context, device) { debug(it) }
        closer = { ble.close() }
        try {
            ble.open(12000L)
        } catch (e: IOException) {
            debug(e.message ?: "BLE falhou")
            throw e
        }
        if (!alive(gen)) {
            ble.close()
            throw IOException("cancelado")
        }
        debug("BLE: ok")
        return ObdLink(ble.input, ble.output, { ble.close() }, { !ble.closed })
    }

    private fun scanPids(out: OutputStream, inStream: InputStream, gen: Int) {
        val sb = StringBuilder()
        val supported = sortedSetOf<Int>()
        for (base in listOf(0x00, 0x20, 0x40, 0x60)) {
            if (!alive(gen)) return
            val cmd = String.format(Locale.US, "01%02X", base)
            val tag = String.format(Locale.US, "41%02X", base)
            val clean = cleanResponse(sendAndReceive(out, inStream, cmd, 3000L))
            val idx = clean.indexOf(tag)
            if (idx < 0 || clean.length < idx + tag.length + 8) {
                sb.append(cmd).append(": sem resposta\n")
                break
            }
            val hexMask = clean.substring(idx + tag.length, idx + tag.length + 8)
            val mask = hexMask.toLongOrNull(16)
            if (mask == null) {
                sb.append(cmd).append(": resposta invalida\n")
                break
            }
            for (bit in 0 until 32) {
                if (((mask shr (31 - bit)) and 1L) == 1L) supported.add(base + bit + 1)
            }
            sb.append(cmd).append(": ").append(hexMask).append('\n')
            if (!supported.contains(base + 0x20)) break
        }
        sb.append("Suportados: ")
            .append(if (supported.isEmpty()) "-" else supported.joinToString(" ") { String.format(Locale.US, "%02X", it) })
            .append('\n')
        val names = linkedMapOf(
            0x06 to "ajuste curto banco 1",
            0x07 to "ajuste longo banco 1",
            0x0B to "pressao do coletor",
            0x0F to "temperatura do ar de admissao",
            0x10 to "vazao de ar MAF",
            0x2F to "nivel de combustivel",
            0x33 to "pressao atmosferica",
            0x44 to "lambda comandado",
            0x46 to "temperatura ambiente",
            0x51 to "tipo de combustivel",
            0x52 to "percentual de etanol",
            0x5C to "temperatura do oleo",
            0x5E to "consumo de combustivel"
        )
        for ((pid, name) in names) {
            if (!alive(gen)) return
            val cmd = String.format(Locale.US, "01%02X", pid)
            if (!supported.contains(pid)) {
                sb.append(cmd).append(" (").append(name).append("): nao anunciado\n")
                continue
            }
            val answer = compact(sendAndReceive(out, inStream, cmd, 2000L))
            sb.append(cmd).append(" (").append(name).append("): ").append(answer.take(60)).append('\n')
        }
        pidScan = sb.toString()
    }

    private fun runLoop(deviceAddress: String, gen: Int) {
        val adapter = BluetoothAdapter.getDefaultAdapter()
        if (adapter == null) {
            lastError = "Bluetooth indisponivel"
            setState(gen, ConnectionState.ERROR)
            return
        }

        val retryDelays = listOf(4000L, 8000L, 15000L)
        var cycle = 0
        var fails = 0
        var bondAsked = false

        while (alive(gen)) {
            cycle++
            setState(gen, ConnectionState.CONNECTING)
            var link: ObdLink? = null

            try {
                val device = adapter.getRemoteDevice(deviceAddress)
                val mode = pickTransport(device, fails)
                phase = "Tentativa $cycle: " + (if (mode == "ble") "Bluetooth BLE" else "Bluetooth classico")
                if (mode != "ble" && !bondAsked) {
                    bondAsked = true
                    ensureBond(device, gen)
                    if (!alive(gen)) break
                    phase = "Tentativa $cycle: Bluetooth classico"
                }
                val opened = if (mode == "ble") connectBle(device, gen) else connectClassic(device, adapter, gen)
                link = opened
                if (!alive(gen)) break

                val inStream = opened.input
                val outStream = opened.output
                lastError = null
                fails = 0
                phase = "Conectado (" + (if (mode == "ble") "BLE" else "classico") + "), iniciando o adaptador"
                setState(gen, ConnectionState.CONNECTED)

                sendAndReceive(outStream, inStream, "ATZ", 3500L)
                SystemClock.sleep(300)
                for (c in listOf("ATE0", "ATL0", "ATS0", "ATH0", "ATAT1", "ATSP0")) {
                    sendAndReceive(outStream, inStream, c)
                }
                sendAndReceive(outStream, inStream, "0100", 9000L)
                sendAndReceive(outStream, inStream, "ATDPN")
                phase = "Conectado (" + (if (mode == "ble") "BLE" else "classico") + ")"
                if (pidScan.isEmpty()) {
                    try {
                        scanPids(outStream, inStream, gen)
                    } catch (e: IOException) {
                        throw e
                    } catch (e: Exception) {
                        pidScan = "falha na varredura: ${e.javaClass.simpleName}\n"
                        LauncherErrorLog.record(context, "Varredura de PIDs", e)
                    }
                }

                var lastTcmPollAt = 0L
                var emptyCycles = 0

                while (alive(gen) && opened.isUp()) {
                    var spd = latestData.speedKmh
                    var rpmVal = latestData.rpm
                    var tempVal = latestData.coolantTempC
                    var voltVal = latestData.batteryVoltage
                    var loadVal = latestData.loadPct
                    var thrVal = latestData.throttlePct
                    var gotEcu = false

                    parseSpeed(sendAndReceive(outStream, inStream, "010D"))?.let { spd = it; gotEcu = true }
                    parseRpm(sendAndReceive(outStream, inStream, "010C"))?.let { rpmVal = it; gotEcu = true }
                    parseVoltage(sendAndReceive(outStream, inStream, "ATRV"))?.let { voltVal = it }
                    parseCoolant(sendAndReceive(outStream, inStream, "0105"))?.let { tempVal = it; gotEcu = true }
                    parsePercent(sendAndReceive(outStream, inStream, "0104"), "4104")?.let { loadVal = it }
                    parsePercent(sendAndReceive(outStream, inStream, "0111"), "4111")?.let { thrVal = it }

                    if (gotEcu) {
                        emptyCycles = 0
                        lastError = null
                    } else {
                        emptyCycles++
                        if (emptyCycles >= 3) lastError = "sem resposta da ECU"
                    }

                    val now = SystemClock.elapsedRealtime()
                    if (now - lastTcmPollAt > 3000L) {
                        sendAndReceive(outStream, inStream, "ATSH7E1")
                        sendAndReceive(outStream, inStream, "ATH1")
                        val r10 = sendAndReceive(outStream, inStream, "10C0")
                        lastRaw10 = compact(r10)

                        val sbOut = StringBuilder()
                        sbOut.append("10C0: ").append(tail("10C0", r10)).append('\n')

                        val r91 = sendAndReceive(outStream, inStream, "2191", 3000L)
                        lastRaw91 = compact(r91)
                        val b91 = bytesAfter(assemblePayload(r91), "6191")
                        if (b91.isNotEmpty() && !firstById.containsKey(0x91)) firstById[0x91] = b91
                        sbOut.append("2191 (").append(b91.size).append(" B): ")
                            .append(formatBytes(b91, firstById[0x91])).append('\n')
                        val raw32 = b91.getOrNull(31)
                        var cvtT = -1
                        if (raw32 != null && raw32 in 30..220) {
                            cvtT = Math.round(0.875 * raw32 - 37.125).toInt()
                            cvtTempState = cvtT
                            sbOut.append("B32=").append(raw32)
                                .append(" -> ").append(cvtT)
                                .append("C (provisorio: 0.875*B32-37.1, ajustado com 2 pares do CVTz50)\n")
                        } else {
                            sbOut.append("B32(2191)=?\n")
                        }
                        if (b91.size > 13) {
                            priRpmState = b91[2] * 256 + b91[3]
                            secRpmState = b91[12] * 256 + b91[13]
                            sbOut.append("polias (provisorio): pri=").append(priRpmState)
                                .append(" sec=").append(secRpmState).append(" rpm\n")
                        }

                        val r03 = sendAndReceive(outStream, inStream, "2103", 3000L)
                        lastRaw03 = compact(r03)
                        val b03 = bytesAfter(assemblePayload(r03), "6103")
                        sbOut.append("2103 (").append(b03.size).append(" B): ")
                            .append(formatBytes(b03, null))
                        if (b03.size >= 4) {
                            counterState = b03[2] * 256 + b03[3]
                            sbOut.append("  C*256+D=").append(counterState)
                        }
                        sbOut.append('\n')
                        sbOut.append("legenda: * mudou, ^ perto de 146, # temp+40, $ temp+50, @ temp direta")
                        cvtRaw = sbOut.toString()

                        val ratioNow = ratioOf(priRpmState, secRpmState, spd)
                        addHistory(
                            SimpleDateFormat("HH:mm:ss", Locale.US).format(Date()) +
                                " motor=" + tempVal + " rpm=" + rpmVal + " vel=" + spd +
                                " carga=" + loadVal + " acel=" + thrVal +
                                " B32=" + (raw32 ?: -1) + " T=" + cvtT + " B7=" + (b91.getOrNull(6) ?: -1) +
                                " P=" + priRpmState + " S=" + secRpmState +
                                " rel=" + (if (ratioNow > 0f) String.format(Locale.US, "%.2f", ratioNow) else "-") +
                                "\n   2191: " + hex(b91) + "\n   2103: " + hex(b03)
                        )
                        lastHex91 = hex(b91)
                        lastHex03 = hex(b03)
                        tcmSeq++

                        sendAndReceive(outStream, inStream, "ATH0")
                        sendAndReceive(outStream, inStream, "ATSH7DF")
                        lastTcmPollAt = SystemClock.elapsedRealtime()
                    }

                    val newData = TelemetryData(
                        speedKmh = spd,
                        rpm = rpmVal,
                        coolantTempC = tempVal,
                        batteryVoltage = voltVal,
                        cvtFluidTempC = cvtTempState,
                        cvtDegradation = latestData.cvtDegradation,
                        timestamp = SystemClock.elapsedRealtime(),
                        loadPct = loadVal,
                        throttlePct = thrVal,
                        priRpm = priRpmState,
                        secRpm = secRpmState,
                        ratio = ratioOf(priRpmState, secRpmState, spd),
                        cvtCounter = counterState
                    )
                    latestData = newData
                    mainHandler.post { onDataUpdated?.invoke(newData) }

                    SystemClock.sleep(60)
                }
            } catch (e: Exception) {
                if (!alive(gen)) break
                fails++
                Log.e("LauncherObd", "Falha na conexao/leitura OBD2", e)
                lastError = "${e.javaClass.simpleName}: ${e.message}"
                if (fails <= 3) LauncherErrorLog.record(context, "OBD2 ($deviceAddress)", e)
                setState(gen, ConnectionState.ERROR)
            } finally {
                try {
                    link?.close?.invoke()
                } catch (_: Exception) {}
                if (gen == generation) closer = null
            }

            if (alive(gen)) {
                val wait = retryDelays[(fails - 1).coerceIn(0, retryDelays.size - 1)]
                phase = "Nova tentativa em ${wait / 1000} s (falhas seguidas: $fails)"
                pause(gen, wait)
            }
        }
        setState(gen, ConnectionState.DISCONNECTED)
    }

    private fun compact(raw: String): String =
        raw.replace("\r", " ").replace("\n", " ").replace(">", "").trim()

    private fun tail(cmd: String, raw: String): String =
        compact(raw).removePrefix(cmd).trim()

    private fun hex(b: List<Int>): String =
        b.joinToString(" ") { String.format(Locale.US, "%02X", it) }

    private fun assemblePayload(raw: String): String {
        val payload = StringBuilder()
        var expected = 0
        for (line in raw.split('\r', '\n')) {
            var l = line.replace(" ", "").replace(">", "").uppercase()
            if (l.isEmpty()) continue
            val colon = l.indexOf(':')
            if (colon in 1..2) {
                payload.append(l.substring(colon + 1))
                continue
            }
            if (l.startsWith("7E") && l.length > 5) {
                l = l.substring(3)
                if (l.startsWith("1") && l.length >= 4) {
                    expected = l.substring(1, 4).toIntOrNull(16) ?: 0
                    l = l.drop(4)
                } else if (l.startsWith("0")) {
                    expected = l.substring(1, 2).toIntOrNull(16) ?: 0
                    l = l.drop(2)
                } else if (l.startsWith("2")) {
                    l = l.drop(2)
                }
                payload.append(l)
            }
        }
        var p = payload.toString()
        if (expected > 0 && p.length > expected * 2) p = p.substring(0, expected * 2)
        return p
    }

    private fun bytesAfter(payload: String, prefix: String): List<Int> {
        val idx = payload.indexOf(prefix)
        if (idx < 0) return emptyList()
        val data = payload.substring(idx + prefix.length)
        val out = ArrayList<Int>()
        var i = 0
        while (i + 2 <= data.length) {
            val v = data.substring(i, i + 2).toIntOrNull(16) ?: break
            out.add(v)
            i += 2
        }
        return out
    }

    private fun letter(i: Int): String =
        if (i < 26) ('A' + i).toString() else "A" + ('A' + (i - 26))

    private fun formatBytes(b: List<Int>, ref: List<Int>?): String {
        val sb = StringBuilder()
        for (i in b.indices) {
            if (i > 0) sb.append(' ')
            val v = b[i]
            sb.append(letter(i)).append('=').append(String.format(Locale.US, "%02X", v))
            if (ref != null && i < ref.size && ref[i] != v) sb.append('*')
            when (v) {
                in 143..150 -> sb.append('^')
                in 109..115 -> sb.append('#')
                in 119..125 -> sb.append('$')
                in 69..75 -> sb.append('@')
            }
        }
        return sb.toString()
    }

    private fun sendAndReceive(
        out: OutputStream,
        inStream: InputStream,
        cmd: String,
        timeoutMs: Long = 2000L
    ): String {
        try {
            val trash = ByteArray(256)
            while (inStream.available() > 0) inStream.read(trash)
        } catch (_: IOException) {
        }

        out.write((cmd + "\r").toByteArray(Charsets.US_ASCII))
        out.flush()

        val sb = StringBuilder()
        val buffer = ByteArray(256)
        val start = SystemClock.elapsedRealtime()

        while (SystemClock.elapsedRealtime() - start < timeoutMs) {
            if (inStream.available() > 0) {
                val read = inStream.read(buffer)
                if (read > 0) {
                    sb.append(String(buffer, 0, read, Charsets.US_ASCII))
                    if (sb.indexOf(">") >= 0) break
                }
            } else {
                SystemClock.sleep(15)
            }
        }
        val text = sb.toString()
        debug("$cmd -> " + compact(text))
        return text
    }

    private fun cleanResponse(response: String): String {
        return response.replace(" ", "")
            .replace("\r", "")
            .replace("\n", "")
            .replace(">", "")
            .trim()
            .uppercase()
    }

    private fun parseSpeed(raw: String): Int? {
        val clean = cleanResponse(raw)
        val idx = clean.indexOf("410D")
        if (idx >= 0 && clean.length >= idx + 6) {
            return clean.substring(idx + 4, idx + 6).toIntOrNull(16)
        }
        return null
    }

    private fun parseRpm(raw: String): Int? {
        val clean = cleanResponse(raw)
        val idx = clean.indexOf("410C")
        if (idx >= 0 && clean.length >= idx + 8) {
            val a = clean.substring(idx + 4, idx + 6).toIntOrNull(16) ?: return null
            val b = clean.substring(idx + 6, idx + 8).toIntOrNull(16) ?: return null
            return ((a * 256) + b) / 4
        }
        return null
    }

    private fun parseCoolant(raw: String): Int? {
        val clean = cleanResponse(raw)
        val idx = clean.indexOf("4105")
        if (idx >= 0 && clean.length >= idx + 6) {
            val a = clean.substring(idx + 4, idx + 6).toIntOrNull(16) ?: return null
            return a - 40
        }
        return null
    }

    private fun parsePercent(raw: String, tag: String): Int? {
        val clean = cleanResponse(raw)
        val idx = clean.indexOf(tag)
        if (idx >= 0 && clean.length >= idx + tag.length + 2) {
            val a = clean.substring(idx + tag.length, idx + tag.length + 2).toIntOrNull(16) ?: return null
            return Math.round(a * 100f / 255f)
        }
        return null
    }

    private fun parseVoltage(raw: String): Float? {
        val clean = raw.replace("\r", "").replace("\n", "").replace(">", "").trim()
        val match = Regex("(\\d+\\.?\\d*)\\s*V", RegexOption.IGNORE_CASE).find(clean)
        return match?.groupValues?.get(1)?.toFloatOrNull()
    }
}
