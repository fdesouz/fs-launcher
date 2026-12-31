package com.fabio.carlauncher

import android.app.AlertDialog
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.location.LocationManager
import android.media.MediaMetadata
import android.media.session.MediaSessionManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.InputType
import android.util.TypedValue
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

// Parte da MainActivity separada em arquivo próprio (funções de extensão).

// ------------------------------------------------------------------ menu e diagnóstico

/**
 * Bloqueio opcional do menu de ajustes com o carro em movimento (desligado por padrão).
 * Usa a velocidade mostrada na placa; sem velocidade válida (--), não bloqueia.
 */
internal fun MainActivity.movingLocked(): Boolean {
    if (!prefs.getBoolean("ui_lock_moving", false)) return false
    val speed = tvSpeed.text.toString().trim().toIntOrNull() ?: return false
    if (speed < 5) return false
    toast("Disponível com o carro parado.")
    return true
}

internal fun MainActivity.toggleMovingLock() {
    val on = !prefs.getBoolean("ui_lock_moving", false)
    prefs.edit().putBoolean("ui_lock_moving", on).apply()
    toast(if (on) "Bloqueio ligado: com 5 km/h ou mais, o menu de ajustes não abre." else "Bloqueio desligado.")
}

internal fun MainActivity.showMenu() {
    if (movingLocked()) return
    val groups = arrayOf("Aparência", "Radares e velocidade", "Viagem e OBD2", "Manutenção", "Sistema")
    newDialog().setTitle("FS-Launcher").setItems(groups) { _, index ->
        when(index) {
            0 -> showAppearance()
            1 -> showRadarSpeedMenu()
            2 -> showTripObdMenu()
            3 -> startActivity(Intent(this, MaintenanceActivity::class.java))
            4 -> showSystemMenu()
        }
    }.show()
}

internal fun MainActivity.maintenanceIcon() = ComponentName(this, "com.fabio.carlauncher.MaintenanceIcon")

internal fun MainActivity.maintenanceIconVisible(): Boolean =
    packageManager.getComponentEnabledSetting(maintenanceIcon()) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED

internal fun MainActivity.toggleMaintenanceIcon() {
    val show = !maintenanceIconVisible()
    try {
        packageManager.setComponentEnabledSetting(
            maintenanceIcon(),
            if (show) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP
        )
        toast(if (show) "Ícone FS Manutenção ativado. Pode levar alguns segundos para aparecer." else "Ícone FS Manutenção oculto.")
    } catch (e: Exception) {
        toast("Não foi possível alterar o ícone: ${e.message}")
    }
}

internal fun MainActivity.showBackupMenu() {
    val entries = listOf<Pair<String, () -> Unit>>(
        "Exportar backup" to { exportBackup() },
        "Restaurar backup" to { importBackup() },
        "Enviar backup ao Drive" to { LauncherDriveBackup.upload(this) },
        "Restaurar backup do Drive" to { LauncherDriveBackup.restore(this) },
        "Trocar conta do Drive" to { LauncherDriveBackup.chooseAccount(this) }
    )
    newDialog().setTitle("Backup").setItems(entries.map { it.first }.toTypedArray()) { _, index -> entries[index].second() }.show()
}

internal fun MainActivity.showDiagnosticsMenu() {
    val entries = listOf<Pair<String, () -> Unit>>(
        "Diagnóstico da central" to { showDiagnostics() },
        "Registro de erros" to { showErrorLog() }
    )
    newDialog().setTitle("Diagnóstico e erros").setItems(entries.map { it.first }.toTypedArray()) { _, index -> entries[index].second() }.show()
}

internal fun MainActivity.showAndroidMenu() {
    val entries = listOf<Pair<String, () -> Unit>>(
        "Definir como launcher padrão" to { openDefaultHomeSettings() },
        "Permissões de localização" to { openAppDetails() },
        "Controle de mídia (acesso a notificações)" to { openNotificationAccessSettings() },
        "Configurações do Android" to { openAndroidSettings() }
    )
    newDialog().setTitle("Android e permissões").setItems(entries.map { it.first }.toTypedArray()) { _, index -> entries[index].second() }.show()
}

internal fun MainActivity.showSystemMenu() {
    val iconLabel = if (maintenanceIconVisible()) "Ocultar ícone separado da manutenção" else "Mostrar ícone separado da manutenção"
    val lockLabel = if (prefs.getBoolean("ui_lock_moving", false)) "Bloqueio em movimento: ligado (tocar para desligar)" else "Bloqueio em movimento: desligado (tocar para ligar)"
    val entries = listOf<Pair<String, () -> Unit>>(
        "Diagnóstico e erros" to { showDiagnosticsMenu() },
        "Backup" to { showBackupMenu() },
        "Android e permissões" to { showAndroidMenu() },
        "Todos os apps" to { showDrawer() },
        lockLabel to { toggleMovingLock() },
        iconLabel to { toggleMaintenanceIcon() },
        "Atualizar o app" to { showUpdateDialog() },
        "Atualizar previsão do tempo" to { weatherAt=0L;weatherFailed=false;maybeFetchWeather() },
        "Restaurar atalhos originais" to {
            newDialog().setTitle("Restaurar atalhos?").setMessage("Os atalhos e seus nomes personalizados serão redefinidos.")
                .setPositiveButton("Restaurar") { _, _ ->
                    val e=prefs.edit();allTiles.forEach { e.remove("tile_"+it.key);e.remove("tile_name_"+it.key) };e.apply();refreshTiles()
                }.setNegativeButton("Cancelar",null).show()
        }
    )
    newDialog().setTitle("Sistema").setItems(entries.map { it.first }.toTypedArray()) { _, index -> entries[index].second() }.show()
}

internal fun MainActivity.showErrorLog() {
    val view=TextView(this).apply {
        text=LauncherErrorLog.read(this@showErrorLog)
        textSize=14f;setTextIsSelectable(true);setPadding(dp(20),dp(12),dp(20),dp(12))
        setTextColor(colText)
    }
    newDialog().setTitle("Último erro registrado").setView(ScrollView(this).apply { addView(view) })
        .setPositiveButton("Fechar",null)
        .setNeutralButton("Exportar") { _, _ ->
            try {
                startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE);type="text/plain";putExtra(Intent.EXTRA_TITLE,"FS-Launcher-erro.txt")
                },770)
            } catch(e: Exception) { toast("Não foi possível abrir o seletor: ${e.message}") }
        }.setNegativeButton("Limpar") { _, _ ->
            newDialog().setTitle("Limpar registro?").setPositiveButton("Limpar") { _, _ ->
                try { LauncherErrorLog.clear(this);toast("Registro limpo.") } catch(e: Exception) { toast(e.message ?: "Falha ao limpar") }
            }.setNegativeButton("Cancelar",null).show()
        }.show()
}

internal fun MainActivity.chooseSpeedLimit() {
    val current = LauncherSpeedSettings.mode(this)
    val options = arrayOf("Automático — usar o último radar", "Manual — definir velocidade")
    newDialog()
        .setTitle("Limite da via")
        .setSingleChoiceItems(options, if (current == "auto") 0 else 1) { d, which ->
            d.dismiss()
            if (which == 0) {
                LauncherSpeedSettings.setMode(this, "auto")
                updateGpsViews()
            } else {
                chooseManualLimit()
            }
        }
        .setNegativeButton("Cancelar", null)
        .show()
}

internal fun MainActivity.chooseManualLimit() {
    val input = LauncherDialogs.input(this, isNight).apply {
        inputType = InputType.TYPE_CLASS_NUMBER
        setText(LauncherSpeedSettings.manualLimit(this@chooseManualLimit).let { if (it > 0) it.toString() else "" })
        hint = "0 = sem limite manual"
    }
    val d = newDialog().setTitle("Limite manual")
        .setMessage("No modo manual, os radares continuam avisando, mas não alteram este limite.")
        .setView(input)
        .setPositiveButton("Salvar", null)
        .setNegativeButton("Cancelar", null)
        .create()
    d.setOnShowListener {
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val value = input.text.toString().toIntOrNull() ?: 0
            if (value != 0 && value !in 20..250) input.error = "Use 0 ou 20 a 250"
            else {
                LauncherSpeedSettings.setMode(this, "manual")
                LauncherSpeedSettings.setManual(this, value)
                updateGpsViews()
                d.dismiss()
            }
        }
    }
    d.show()
}

internal fun MainActivity.openDateSettings() {
    try {
        startActivity(Intent(Settings.ACTION_DATE_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (e: Exception) {
        toast("Esta central não oferece a tela de data e hora.")
    }
}

internal fun MainActivity.openDefaultHomeSettings() {
    try {
        startActivity(Intent(Settings.ACTION_HOME_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (e: Exception) {
        Toast.makeText(
            this,
            "Sem tela de launcher padrão nesta central. Aperte Home e escolha este launcher com \"Sempre\".",
            Toast.LENGTH_LONG
        ).show()
    }
}

internal fun MainActivity.openAppDetails() {
    try {
        startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                .setData(Uri.parse("package:$packageName"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    } catch (e: Exception) {
        Toast.makeText(this, "Não consegui abrir as permissões do app", Toast.LENGTH_LONG).show()
    }
}

internal fun MainActivity.openAndroidSettings() {
    try {
        startActivity(Intent(Settings.ACTION_SETTINGS))
    } catch (e: Exception) {
        Toast.makeText(this, "Não achei as configurações do Android", Toast.LENGTH_SHORT).show()
    }
}

internal fun MainActivity.sysProp(key: String): String = try {
    val c = Class.forName("android.os.SystemProperties")
    val m = c.getMethod("get", String::class.java, String::class.java)
    (m.invoke(null, key, "") as String).ifEmpty { "-" }
} catch (e: Exception) {
    "?"
}

internal fun MainActivity.showDiagnostics() {
    val dm = resources.displayMetrics
    val sb = StringBuilder()
    sb.append("FS-Launcher ${LauncherErrorLog.version(this)}\n")
    sb.append("Tema: ${themeLabel()} (agora: ${if (isNight) "escuro" else "claro"})\n")
    sb.append("Tela: ${dm.widthPixels} x ${dm.heightPixels} px, densidade ${dm.densityDpi} dpi\n")
    sb.append("Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n")
    sb.append("Placa: ${sysProp("ro.product.board")}  SoC: ${sysProp("ro.board.platform")}\n")
    sb.append("Firmware: ${sysProp("ro.build.display.id")}\n")
    sb.append("Modelo: ${sysProp("ro.product.model")}\n")

    val home = packageManager.resolveActivity(
        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0
    )
    sb.append("Home atual: ${home?.activityInfo?.packageName ?: "-"}\n")

    sb.append("Localização: permissão ${if (hasLocationPermission()) "ok" else "NEGADA"}")
    try {
        val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val gps = lm.allProviders.contains(LocationManager.GPS_PROVIDER) &&
                lm.isProviderEnabled(LocationManager.GPS_PROVIDER)
        sb.append(", GPS ${if (gps) "ligado" else "indisponível"}")
    } catch (e: Exception) {
        sb.append(", erro ao ler provedores")
    }
    sb.append(", fix recente: ${if (gpsFixFresh()) "sim" else "não"}\n")
    sb.append("Monitor GPS: ${LauncherGpsMonitor.status(this)}\n")
    sb.append("Previsão: ${if (weather != null) "ok" else if (weatherFailed) "falhou" else "pendente"}\n")
    val rise = prefs.getInt("sun_rise_min", -1)
    val set = prefs.getInt("sun_set_min", -1)
    if (rise >= 0 && set >= 0) {
        sb.append(String.format(Locale.US, "Sol: nasce %02d:%02d, põe %02d:%02d\n", rise / 60, rise % 60, set / 60, set % 60))
    } else {
        sb.append("Sol: sem dados, usando 06:00 e 18:00\n")
    }
    sb.append("Mídia: acesso a notificações ${if (notificationAccessEnabled()) "ativo" else "DESLIGADO"}\n")
    if (notificationAccessEnabled()) {
        try {
            val msm = getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
            val list = msm.getActiveSessions(ComponentName(this, MediaListener::class.java))
            if (list.isEmpty()) sb.append("  nenhuma sessão de mídia ativa\n")
            for (m in list) {
                sb.append("  ${m.packageName}: estado ${m.playbackState?.state ?: "-"}, faixa ${m.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: "-"}\n")
            }
        } catch (e: Exception) {
            sb.append("  erro ao ler sessões: ${e.message}\n")
        }
    }
    sb.append("\n")

    sb.append("Pacotes de interesse (pacote -> tela que abre):\n")
    val re = Regex("hcn|radio|tuner|mcu|canbus|swc|steer|sprd|launcher|autochips|auto\\.")
    try {
        val pkgs = packageManager.getInstalledPackages(0)
            .map { it.packageName }
            .filter { re.containsMatchIn(it.lowercase()) }
            .sorted()
        for (p in pkgs) {
            val cls = packageManager.getLaunchIntentForPackage(p)?.component?.className
            sb.append("• $p -> ${cls ?: "(sem ícone)"}\n")
        }
    } catch (e: Exception) {
        sb.append("Erro ao listar: ${e.message}\n")
    }

    sb.append("\nÚltimo erro registrado:\n${LauncherErrorLog.read(this).take(8000)}\n")
    val tv = TextView(this).apply {
        text = sb.toString()
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        typeface = Typeface.MONOSPACE
        setTextIsSelectable(true)
        setPadding(dp(20), dp(12), dp(20), dp(12))
    }
    val scroll = ScrollView(this).apply { addView(tv) }
    newDialog()
        .setTitle("Diagnóstico")
        .setView(scroll)
        .setPositiveButton("Fechar", null)
        .show()
}
