package com.fabio.carlauncher

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import kotlin.math.pow

/**
 * Gerenciador de conexão com scanner OBD2 Bluetooth (ELM327).
 *
 * Suporta ciclo duplo inteligente:
 * 1. ECU (7E0): Velocidade, RPM, Temperatura da Água e Tensão de Bateria.
 * 2. TCM (7E1 - Jatco JF011E / Renault Fluence): Temperatura do Fluido CVT e Degradação.
 */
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

    private var workerThread: Thread? = null
    @Volatile
    private var isRunning = false
    private var socket: BluetoothSocket? = null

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

    private fun runLoop(deviceAddress: String) {
        val adapter = BluetoothAdapter.getDefaultAdapter()
        if (adapter == null) {
            updateState(ConnectionState.ERROR)
            return
        }

        while (isRunning) {
            updateState(ConnectionState.CONNECTING)
            var inStream: InputStream? = null
            var outStream: OutputStream? = null

            try {
                val device = adapter.getRemoteDevice(deviceAddress)
                val sock = device.createRfcommSocketToServiceRecord(sppUuid)
                socket = sock
                adapter.cancelDiscovery()
                sock.connect()

                inStream = sock.inputStream
                outStream = sock.outputStream
                updateState(ConnectionState.CONNECTED)

                // Inicialização do ELM327
                sendAndReceive(outStream, inStream, "AT Z")      // Reset
                SystemClock.sleep(500)
                sendAndReceive(outStream, inStream, "AT E0")     // Echo off
                sendAndReceive(outStream, inStream, "AT L0")     // Linefeed off
                sendAndReceive(outStream, inStream, "AT SP 0")   // Detecção automática de protocolo

                var lastTcmPollAt = 0L

                while (isRunning && sock.isConnected) {
                    var spd = latestData.speedKmh
                    var rpmVal = latestData.rpm
                    var tempVal = latestData.coolantTempC
                    var voltVal = latestData.batteryVoltage
                    var cvtTemp = latestData.cvtFluidTempC
                    var cvtDeg = latestData.cvtDegradation

                    // --- 1. CICLO RÁPIDO: MOTOR / ECU (7E0) ---
                    sendAndReceive(outStream, inStream, "AT SH 7E0")

                    // Velocidade (PID 010D)
                    val rawSpeed = sendAndReceive(outStream, inStream, "010D")
                    parseSpeed(rawSpeed)?.let { spd = it }

                    // RPM (PID 010C)
                    val rawRpm = sendAndReceive(outStream, inStream, "010C")
                    parseRpm(rawRpm)?.let { rpmVal = it }

                    // Tensão da Bateria
                    val rawVolt = sendAndReceive(outStream, inStream, "AT RV")
                    parseVoltage(rawVolt)?.let { voltVal = it }

                    // Temperatura da Água (Coolant PID 0105)
                    val rawCoolant = sendAndReceive(outStream, inStream, "0105")
                    parseCoolant(rawCoolant)?.let { tempVal = it }

                    // --- 2. CICLO SECUNDÁRIO: CÂMBIO JF011E / TCM (7E1) ---
                    // Consulta o câmbio a cada 3 segundos
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastTcmPollAt > 3000L) {
                        lastTcmPollAt = now
                        sendAndReceive(outStream, inStream, "AT SH 7E1")

                        // Inicia sessão de diagnóstico se necessário
                        sendAndReceive(outStream, inStream, "10C0")

                        // PID 2101: Temperatura e Sensores do CVT JF011E
                        val rawTcm2101 = sendAndReceive(outStream, inStream, "2101")
                        parseCvtTempJf011e(rawTcm2101)?.let { cvtTemp = it }

                        // PID 2110: Contador de Degradação do Fluido CVT
                        val rawTcm2110 = sendAndReceive(outStream, inStream, "2110")
                        parseCvtDegradation(rawTcm2110)?.let { cvtDeg = it }
                    }

                    val newData = TelemetryData(
                        speedKmh = spd,
                        rpm = rpmVal,
                        coolantTempC = tempVal,
                        batteryVoltage = voltVal,
                        cvtFluidTempC = cvtTemp,
                        cvtDegradation = cvtDeg,
                        timestamp = SystemClock.elapsedRealtime()
                    )
                    latestData = newData
                    mainHandler.post { onDataUpdated?.invoke(newData) }

                    SystemClock.sleep(60)
                }
            } catch (e: Exception) {
                Log.e("LauncherObd", "Falha na conexão/leitura OBD2", e)
                if (!isRunning) break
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

    private fun sendAndReceive(out: OutputStream, inStream: InputStream, cmd: String): String {
        out.write((cmd + "\r").toByteArray(Charsets.US_ASCII))
        out.flush()

        val sb = StringBuilder()
        val buffer = ByteArray(128)
        val start = SystemClock.elapsedRealtime()

        while (SystemClock.elapsedRealtime() - start < 1200) {
            if (inStream.available() > 0) {
                val read = inStream.read(buffer)
                if (read > 0) {
                    val str = String(buffer, 0, read, Charsets.US_ASCII)
                    sb.append(str)
                    if (str.contains(">")) break
                }
            } else {
                SystemClock.sleep(15)
            }
        }
        return sb.toString()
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

    /**
     * Decodifica a temperatura do fluido do câmbio Jatco JF011E (Renault Fluence).
     * Usa o algoritmo polinomial do sensor NTC da Jatco sobre a contagem AD.
     */
    private fun parseCvtTempJf011e(raw: String): Int? {
        val clean = cleanResponse(raw)
        val idx = clean.indexOf("6101")
        if (idx >= 0 && clean.length >= idx + 64) {
            // Byte do AD count (posição AD no frame 2101)
            val byteHex = clean.substring(idx + 58, idx + 60)
            val ad = byteHex.toIntOrNull(16)?.toDouble() ?: return null
            val temp = (0.000000002344 * ad.pow(5.0)) +
                    (-0.000001387 * ad.pow(4.0)) +
                    (0.0003193 * ad.pow(3.0)) +
                    (-0.03501 * ad.pow(2.0)) +
                    (2.302 * ad) + (-36.6)
            return temp.toInt().coerceIn(-40, 200)
        }
        return null
    }

    /**
     * Decodifica o contador de deterioração térmica do fluido CVT Jatco (PID 2110).
     */
    private fun parseCvtDegradation(raw: String): Int? {
        val clean = cleanResponse(raw)
        val idx = clean.indexOf("6110")
        if (idx >= 0 && clean.length >= idx + 10) {
            val a = clean.substring(idx + 4, idx + 6).toIntOrNull(16) ?: return null
            val b = clean.substring(idx + 6, idx + 8).toIntOrNull(16) ?: return null
            val c = clean.substring(idx + 8, idx + 10).toIntOrNull(16) ?: return null
            return (a * 65536) + (b * 256) + c
        }
        return null
    }
}
