package com.fabio.carlauncher

import android.app.AlertDialog
import android.content.Intent
import android.text.InputType

// Grupos do menu principal: Radares e velocidade, Viagem e OBD2, e diálogos de Aparência.

internal fun MainActivity.speedSourceLabel(): String = when (prefs.getString("speed_source_mode", "auto")) {
    "gps" -> "só GPS"
    "obd" -> "só OBD2"
    else -> "automático"
}

internal fun MainActivity.showRadarSpeedMenu() {
    val manual = LauncherSpeedSettings.manualLimit(this)
    val rows = listOf(
        LauncherRows.toggle(this, isNight, "Som do excesso", "Bipe quando passar do limite mais o excedente", LauncherSpeedAlert.enabled(this)) { on ->
            LauncherSpeedAlert.setEnabled(this, on)
            null
        },
        LauncherRows.nav(this, isNight, "Excedente do bipe", "${LauncherSpeedAlert.margin(this)} km/h acima do limite") { chooseOverspeedMargin() },
        LauncherRows.toggle(this, isNight, "Limite automático", "Usa o limite do último radar. Desligado usa o limite manual", LauncherSpeedSettings.mode(this) == "auto") { on ->
            LauncherSpeedSettings.setMode(this, if (on) "auto" else "manual")
            updateGpsViews()
            null
        },
        LauncherRows.nav(this, isNight, "Limite manual", if (manual > 0) "$manual km/h" else "sem limite") { chooseManualLimit() },
        LauncherRows.toggle(this, isNight, "Som dos radares", "Bipes de aviso de radar", LauncherRadarStore.prefs(this).getBoolean("sound", true)) { on ->
            LauncherRadarStore.prefs(this).edit().putBoolean("sound", on).apply()
            null
        },
        LauncherRows.nav(this, isNight, "Fonte da velocidade", speedSourceLabel()) { chooseSpeedSource() },
        LauncherRows.nav(this, isNight, "Base de radares") { radarUi.showMenu() }
    )
    LauncherRows.show(this, isNight, null, radarUi.monitorHeader(), rows)
}

internal fun MainActivity.chooseOverspeedMargin() {
    val current = LauncherSpeedAlert.margin(this)
    val values = intArrayOf(5, 10, 15, 20)
    val labels = values.map { "$it km/h acima do limite" }.toTypedArray()
    newDialog().setTitle("Excedente do bipe")
        .setSingleChoiceItems(labels, values.indexOf(current).coerceAtLeast(0)) { d, which ->
            d.dismiss()
            LauncherSpeedAlert.setMargin(this, values[which])
            toast("O bipe passará a soar a partir de ${values[which]} km/h acima do limite.")
        }.setNegativeButton("Cancelar", null).show()
}

internal fun MainActivity.chooseSpeedSource() {
    val modes = arrayOf("Automático (OBD2 com fallback GPS)", "Apenas GPS", "Apenas OBD2")
    val cur = when (prefs.getString("speed_source_mode", "auto")) {
        "gps" -> 1
        "obd" -> 2
        else -> 0
    }
    newDialog().setTitle("Fonte de velocidade")
        .setSingleChoiceItems(modes, cur) { d, which ->
            val code = when (which) {
                1 -> "gps"
                2 -> "obd"
                else -> "auto"
            }
            prefs.edit().putString("speed_source_mode", code).apply()
            d.dismiss()
            toast("Modo alterado para: ${modes[which]}")
        }
        .setNegativeButton("Cancelar", null)
        .show()
}

internal fun MainActivity.showTripObdMenu() {
    val obd = LauncherObdManager(this)
    val saved = obd.getSelectedDeviceAddress()
    val entries = listOf<Pair<String, () -> Unit>>(
        "Viagem GPS / consumo" to { extras.showTrip() },
        "Consumo de referência (km/l)" to { askPref("Referência em km/l (não é medição)", "reference_kml", 10f, 1.0, 50.0) },
        "Preço do combustível (R$/l)" to { askPref("Preço por litro", "fuel_price", 0f, 0.0, 50.0) },
        "Média do computador de bordo (km/l)" to { askPref("Média do carro: informe manualmente", "board_kml", 0f, 0.0, 50.0) },
        (if (saved == null) "Leitor OBD2: nenhum selecionado" else "Leitor OBD2: $saved") to { chooseObdReader(obd) },
        "Desconectar / limpar leitor salvo" to {
            obd.setSelectedDeviceAddress(null)
            toast("Leitor OBD2 desvinculado.")
        },
        "Telemetria CVT (JF011E)" to { telemetryUi.show() },
        "Teste CAN da central (cinto, portas, volante)" to { LauncherCanTest(this).show() }
    )
    newDialog().setTitle("Viagem e OBD2").setItems(entries.map { it.first }.toTypedArray()) { _, i -> entries[i].second() }.show()
}

private fun MainActivity.chooseObdReader(obd: LauncherObdManager) {
    val bonded = obd.getBondedDevices()
    if (bonded.isEmpty()) {
        newDialog().setTitle("Nenhum leitor pareado")
            .setMessage("Nenhum dispositivo Bluetooth encontrado. Abra os ajustes do Android, pareie seu leitor OBD2 (ex: OBDII) e tente novamente.")
            .setPositiveButton("Ajustes do Android") { _, _ -> openAndroidSettings() }
            .setNegativeButton("Fechar", null)
            .show()
    } else {
        val names = bonded.map { "${it.name ?: "Desconhecido"} (${it.address})" }.toTypedArray()
        newDialog().setTitle("Escolha o adaptador OBD2")
            .setItems(names) { _, sel ->
                val chosen = bonded[sel]
                obd.setSelectedDeviceAddress(chosen.address)
                toast("Leitor selecionado: ${chosen.name ?: chosen.address}")
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }
}

private fun MainActivity.askNumber(title: String, initial: String, min: Double, max: Double, apply: (Double) -> Unit) {
    val edit = LauncherDialogs.input(this, isNight).apply {
        inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        setText(initial); selectAll(); setSingleLine()
    }
    val d = newDialog().setTitle(title).setView(edit).setPositiveButton("Salvar", null).setNegativeButton("Cancelar", null).create()
    d.setOnShowListener {
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val value = edit.text.toString().replace(',', '.').toDoubleOrNull()
            if (value == null || !value.isFinite() || value !in min..max) edit.error = "Valor entre $min e $max"
            else { apply(value); d.dismiss() }
        }
    }
    d.show()
}

private fun MainActivity.askPref(title: String, key: String, default: Float, min: Double, max: Double) {
    askNumber(title, extras.prefs.getFloat(key, default).toString(), min, max) {
        extras.prefs.edit().putFloat(key, it.toFloat()).apply()
    }
}

internal fun MainActivity.showWallpaperMenu() {
    newDialog().setTitle("Papel de parede").setItems(arrayOf("Escolher imagem", "Escurecimento", "Restaurar fundo original")) { _, i ->
        when (i) {
            0 -> try {
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply { type = "image/*"; addCategory(Intent.CATEGORY_OPENABLE) }, 750)
            } catch (_: Exception) { toast("Seletor de arquivos indisponível.") }
            1 -> askNumber("Escurecimento de 0 a 90%", extras.prefs.getInt("wall_darkness", 65).toString(), 0.0, 90.0) {
                extras.prefs.edit().putInt("wall_darkness", it.toInt()).apply()
                extras.reloadWallpaper()
            }
            2 -> {
                extras.prefs.edit().putBoolean("wall_enabled", false).apply()
                extras.reloadWallpaper()
            }
        }
    }.show()
}

internal fun MainActivity.showParkTimeMenu() {
    val values = intArrayOf(3, 5, 10)
    val current = extras.prefs.getInt("park_minutes", 5)
    newDialog().setTitle("Tempo do modo estacionado")
        .setSingleChoiceItems(arrayOf("Após 3 minutos", "Após 5 minutos", "Após 10 minutos"), values.indexOf(current).coerceAtLeast(1)) { d, which ->
            d.dismiss()
            extras.prefs.edit().putInt("park_minutes", values[which]).apply()
            extras.interaction()
        }.setNegativeButton("Cancelar", null).show()
}
