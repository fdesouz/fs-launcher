package com.fabio.carlauncher

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

/**
 * Gerenciador de conexão com scanner OBD2 Bluetooth (ELM327).
 *
 * Lê dados do motor em segundo plano via protocolo serial RFCOMM padrão (SPP):
 * - Velocidade (PID 010D)
 * - RPM (PID 010C)
 * - Temperatura do líquido de arrefecimento (PID 0105)
 * - Tensão da bateria (Comando AT RV)
 */
class LauncherObdManager(private val context: Context) {

    data class TelemetryData(
        val speedKmh: Int = -1,
        val rpm: Int = -1,
        val coolantTempC: Int = -1,
        val batteryVoltage: Float = -1f,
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

    // UUID padrão para perfil Serial Port Profile (SPP / RFCOMM)
    private val sppUuid: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

    var onDataUpdated: ((TelemetryData) -> Unit)? = null
    var onStateChanged: ((ConnectionState) -> Unit)? = null

    fun getSelectedDeviceAddress(): String? {
        return prefs.getString("obd_device_address", null)
    }

    fun setSelectedDeviceAddress(address: String?) {
        prefs.edit().putString("obd_device_address", address).apply()
    }

    fun getBondedDevices(): List<BluetoothDevice> {
        val adapter = BluetoothAdapter.getDefaultAdapter() ?: return emptyList()
        return try {
            adapter.bondedDevices?.toList() ?: emptyList()
        } catch (e: SecurityException) {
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
                sendAndReceive(outStream, inStream, "AT L0")     // Linefeeds off
                sendAndReceive(outStream, inStream, "AT SP 0")   // Auto-detect protocol

                // Loop contínuo de leitura dos PIDs principais
                while (isRunning && sock.isConnected) {
                    var spd = latestData.speedKmh
                    var rpmVal = latestData.rpm
                    var tempVal = latestData.coolantTempC
                    var voltVal = latestData.batteryVoltage

                    // 1. Velocidade (PID 010D)
                    val rawSpeed = sendAndReceive(outStream, inStream, "010D")
                    parseSpeed(rawSpeed)?.let { spd = it }

                    // 2. RPM (PID 010C)
                    val rawRpm = sendAndReceive(outStream, inStream, "010C")
                    parseRpm(rawRpm)?.let { rpmVal = it }

                    // 3. Tensão de Bateria (Comando AT RV)
                    val rawVolt = sendAndReceive(outStream, inStream, "AT RV")
                    parseVoltage(rawVolt)?.let { voltVal = it }

                    // 4. Temperatura do Motor (PID 0105)
                    val rawTemp = sendAndReceive(outStream, inStream, "0105")
                    parseCoolant(rawTemp)?.let { tempVal = it }

                    val newData = TelemetryData(
                        speedKmh = spd,
                        rpm = rpmVal,
                        coolantTempC = tempVal,
                        batteryVoltage = voltVal,
                        timestamp = SystemClock.elapsedRealtime()
                    )
                    latestData = newData
                    mainHandler.post { onDataUpdated?.invoke(newData) }

                    SystemClock.sleep(80) // Intervalo entre ciclos
                }
            } catch (e: Exception) {
                if (!isRunning) break
                updateState(ConnectionState.ERROR)
            } finally {
                try { socket?.close() } catch (_: Exception) {}
                socket = null
            }

            if (isRunning) {
                SystemClock.sleep(4000) // Aguarda antes de tentar reconectar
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
                    if (str.contains(">")) break // Caractere de pronto do ELM327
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
            val hex = clean.substring(idx + 4, idx + 6)
            return hex.toIntOrNull(16)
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
