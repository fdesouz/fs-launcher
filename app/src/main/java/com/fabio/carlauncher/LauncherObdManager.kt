package com.fabio.carlauncher

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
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
    private var socket: BluetoothSocket? = null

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

    private fun scanPids(out: OutputStream, inStream: InputStream) {
        val sb = StringBuilder()
        val supported = sortedSetOf<Int>()
        for (base in listOf(0x00, 0x20, 0x40, 0x60)) {
            if (!isRunning) return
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
            if (!isRunning) return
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
                if (pidScan.isEmpty()) {
                    try {
                        scanPids(outStream, inStream)
                    } catch (e: IOException) {
                        throw e
                    } catch (e: Exception) {
                        pidScan = "falha na varredura: ${e.javaClass.simpleName}\n"
                        LauncherErrorLog.record(context, "Varredura de PIDs", e)
                    }
                }

                var lastTcmPollAt = 0L
                var emptyCycles = 0

                while (isRunning && sock.isConnected) {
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
