package com.fabio.carlauncher

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale
import java.util.UUID

class LauncherObdManager(private val context: Context) {

    data class TelemetryData(
        val speedKmh: Int = -1,
        val rpm: Int = -1,
        val coolantTempC: Int = -1,
        val batteryVoltage: Float = -1f,
        val cvtFluidTempC: Int = -1,
        val cvtDegradation: Int = -1,
        val timestamp: Long = 0L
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

    @Volatile
    var cvtRaw: String = ""
        private set

    private val debugLines = ArrayDeque<String>()

    private var workerThread: Thread? = null
    @Volatile
    private var isRunning = false
    private var socket: BluetoothSocket? = null

    @Volatile
    private var scanDone = false
    private var foundIds: List<Int> = listOf(2, 3)
    private var scanOther = ""
    private val firstById = HashMap<Int, List<Int>>()

    private val sppUuid: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

    var onDataUpdated: ((TelemetryData) -> Unit)? = null
    var onStateChanged: ((ConnectionState) -> Unit)? = null

    fun getSelectedDeviceAddress(): String? = prefs.getString("obd_device_address", null)

    fun setSelectedDeviceAddress(address: String?) {
        prefs.edit().putString("obd_device_address", address).apply()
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
            debugLines.addLast(line.take(90))
            while (debugLines.size > 14) debugLines.removeFirst()
        }
    }

    @Synchronized
    fun start() {
        if (isRunning) return
        val address = getSelectedDeviceAddress() ?: return
        isRunning = true
        workerThread = Thread({ runLoop(address) }, "Launcher-OBD2-Worker").apply {
            isDaemon = true
            start()
        }
    }

    @Synchronized
    fun stop() {
        isRunning = false
        try {
            socket?.close()
        } catch (_: Exception) {}
        socket = null
        workerThread?.interrupt()
        workerThread = null
        updateState(ConnectionState.DISCONNECTED)
    }

    private fun updateState(newState: ConnectionState) {
        state = newState
        mainHandler.post { onStateChanged?.invoke(newState) }
    }

    private fun connectSocket(device: BluetoothDevice, adapter: BluetoothAdapter): BluetoothSocket {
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
            if (!isRunning) break
            var s: BluetoothSocket? = null
            try {
                s = factory()
                socket = s
                s.connect()
                debug("socket $name: ok")
                return s
            } catch (e: Exception) {
                lastException = e
                debug("socket $name: ${e.javaClass.simpleName}")
                failures.append(name).append(": ").append(e.javaClass.simpleName)
                    .append(" - ").append(e.message).append('\n')
                try { s?.close() } catch (_: Exception) {}
                socket = null
                SystemClock.sleep(300)
            }
        }
        throw IOException("Todas as tentativas de conexao falharam:\n$failures", lastException)
    }

    private fun runLoop(deviceAddress: String) {
        val adapter = BluetoothAdapter.getDefaultAdapter()
        if (adapter == null) {
            lastError = "Bluetooth indisponivel"
            updateState(ConnectionState.ERROR)
            return
        }

        while (isRunning) {
            updateState(ConnectionState.CONNECTING)

            try {
                val device = adapter.getRemoteDevice(deviceAddress)
                val sock = connectSocket(device, adapter)

                val inStream = sock.inputStream
                val outStream = sock.outputStream
                lastError = null
                updateState(ConnectionState.CONNECTED)

                sendAndReceive(outStream, inStream, "ATZ", 3500L)
                SystemClock.sleep(300)
                for (c in listOf("ATE0", "ATL0", "ATS0", "ATH0", "ATAT1", "ATSP0")) {
                    sendAndReceive(outStream, inStream, c)
                }
                sendAndReceive(outStream, inStream, "0100", 9000L)
                sendAndReceive(outStream, inStream, "ATDPN")

                var lastTcmPollAt = 0L
                var emptyCycles = 0

                while (isRunning && sock.isConnected) {
                    var spd = latestData.speedKmh
                    var rpmVal = latestData.rpm
                    var tempVal = latestData.coolantTempC
                    var voltVal = latestData.batteryVoltage
                    var gotEcu = false

                    parseSpeed(sendAndReceive(outStream, inStream, "010D"))?.let { spd = it; gotEcu = true }
                    parseRpm(sendAndReceive(outStream, inStream, "010C"))?.let { rpmVal = it; gotEcu = true }
                    parseVoltage(sendAndReceive(outStream, inStream, "ATRV"))?.let { voltVal = it }
                    parseCoolant(sendAndReceive(outStream, inStream, "0105"))?.let { tempVal = it; gotEcu = true }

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

                        if (!scanDone) {
                            val sbOther = StringBuilder()
                            val newFound = ArrayList<Int>(foundIds)
                            var shown = 0
                            for (id in 0x11..0xFF) {
                                if (!isRunning) break
                                cvtRaw = "Varredura 21xx em andamento: " +
                                    String.format(Locale.US, "%02X", id) + " / FF (aguarde)"
                                if (id % 8 == 0) sendAndReceive(outStream, inStream, "10C0")
                                val c = "21" + String.format(Locale.US, "%02X", id)
                                val r = sendAndReceive(outStream, inStream, c, 800L)
                                val pre = "61" + String.format(Locale.US, "%02X", id)
                                val bytes = bytesAfter(assemblePayload(r), pre)
                                if (bytes.isNotEmpty()) {
                                    newFound.add(id)
                                } else if (!cleanResponse(r).contains("7F2112") && shown < 12) {
                                    sbOther.append(c).append(": ").append(tail(c, r).take(40)).append('\n')
                                    shown++
                                }
                            }
                            foundIds = newFound
                            scanOther = sbOther.toString()
                            scanDone = true
                        }

                        val sbOut = StringBuilder()
                        sbOut.append("10C0: ").append(tail("10C0", r10)).append('\n')
                        for (id in foundIds) {
                            val c = "21" + String.format(Locale.US, "%02X", id)
                            val pre = "61" + String.format(Locale.US, "%02X", id)
                            val r = sendAndReceive(outStream, inStream, c, 3000L)
                            val b = bytesAfter(assemblePayload(r), pre)
                            if (b.isNotEmpty() && !firstById.containsKey(id)) firstById[id] = b
                            sbOut.append(c).append(" (").append(b.size).append(" B): ")
                                .append(formatBytes(b, firstById[id]))
                            if (id == 3 && b.size >= 4) {
                                sbOut.append("  C*256+D=").append(b[2] * 256 + b[3])
                            }
                            sbOut.append('\n')
                        }
                        if (scanOther.isNotEmpty()) {
                            sbOut.append("outras respostas:\n").append(scanOther)
                        }
                        sbOut.append("legenda: * mudou, ^ perto de 146, # temp+40, $ temp+50, @ temp direta")
                        cvtRaw = sbOut.toString()

                        sendAndReceive(outStream, inStream, "ATH0")
                        sendAndReceive(outStream, inStream, "ATSH7DF")
                        lastTcmPollAt = SystemClock.elapsedRealtime()
                    }

                    val newData = TelemetryData(
                        speedKmh = spd,
                        rpm = rpmVal,
                        coolantTempC = tempVal,
                        batteryVoltage = voltVal,
                        cvtFluidTempC = latestData.cvtFluidTempC,
                        cvtDegradation = latestData.cvtDegradation,
                        timestamp = SystemClock.elapsedRealtime()
                    )
                    latestData = newData
                    mainHandler.post { onDataUpdated?.invoke(newData) }

                    SystemClock.sleep(60)
                }
            } catch (e: Exception) {
                if (!isRunning) break
                Log.e("LauncherObd", "Falha na conexao/leitura OBD2", e)
                lastError = "${e.javaClass.simpleName}: ${e.message}"
                LauncherErrorLog.record(context, "OBD2 ($deviceAddress)", e)
                updateState(ConnectionState.ERROR)
            } finally {
                try {
                    socket?.close()
                } catch (_: Exception) {}
                socket = null
            }

            if (isRunning) {
                SystemClock.sleep(4000)
            }
        }
        updateState(ConnectionState.DISCONNECTED)
    }

    private fun compact(raw: String): String =
        raw.replace("\r", " ").replace("\n", " ").replace(">", "").trim()

    private fun tail(cmd: String, raw: String): String =
        compact(raw).removePrefix(cmd).trim()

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

    private fun parseVoltage(raw: String): Float? {
        val clean = raw.replace("\r", "").replace("\n", "").replace(">", "").trim()
        val match = Regex("(\\d+\\.?\\d*)\\s*V", RegexOption.IGNORE_CASE).find(clean)
        return match?.groupValues?.get(1)?.toFloatOrNull()
    }
}
