package com.fabio.carlauncher

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.location.Geocoder
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextClock
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Calendar
import java.util.Locale
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

// Parte da MainActivity separada em arquivo próprio (funções de extensão).

// ------------------------------------------------------------------ menu e diagnóstico

internal fun MainActivity.showMenu() {
    val groups = arrayOf("Aparência", "Radares e sons", "Viagem e personalização", "Scanner OBD2 / Telemetria", "Dados e backup", "Sistema e diagnóstico")
    newDialog().setTitle("FS-Launcher").setItems(groups) { _, index ->
        when(index) {
            0 -> showAppearance()
            1 -> radarUi.showMenu()
            2 -> extras.showSettings()
            3 -> showObdMenu()
            4 -> showBackupMenu()
            5 -> showSystemMenu()
        }
    }.show()
}

/** Menu de pareamento e configuração do leitor OBD2 Bluetooth. */
internal fun MainActivity.showObdMenu() {
    val obdManager = LauncherObdManager(this)
    val savedAddr = obdManager.getSelectedDeviceAddress()
    val bonded = obdManager.getBondedDevices()

    val options = arrayOf(
        if (savedAddr == null) "Selecionar leitor Bluetooth (Nenhum)" else "Leitor selecionado: $savedAddr",
        "Modo de velocidade: ${prefs.getString("speed_source_mode", "auto")}",
        "Desconectar / Limpar leitor salvo"
    )

    newDialog().setTitle("Scanner OBD2 (ELM327)").setItems(options) { _, index ->
        when (index) {
            0 -> {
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
                            obdManager.setSelectedDeviceAddress(chosen.address)
                            toast("Leitor selecionado: ${chosen.name ?: chosen.address}")
                        }
                        .setNegativeButton("Cancelar", null)
                        .show()
                }
            }
            1 -> {
                val modes = arrayOf("Automático (OBD2 com fallback GPS)", "Apenas GPS", "Apenas OBD2")
                val curVal = when (prefs.getString("speed_source_mode", "auto")) {
                    "gps" -> 1
                    "obd" -> 2
                    else -> 0
                }
                newDialog().setTitle("Fonte de velocidade")
                    .setSingleChoiceItems(modes, curVal) { d, which ->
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
            2 -> {
                obdManager.setSelectedDeviceAddress(null)
                toast("Leitor OBD2 desvinculado.")
            }
        }
    }.show()
}

internal fun MainActivity.showBackupMenu() {
    newDialog().setTitle("Dados e backup").setItems(arrayOf("Exportar backup", "Restaurar backup")) { _, index ->
        if(index == 0) exportBackup() else importBackup()
    }.show()
}

internal fun MainActivity.showSystemMenu() {
    val entries = listOf<Pair<String, () -> Unit>>(
        "Diagnóstico da central" to { showDiagnostics() },
        "Telemetria CVT (JF011E)" to { telemetryUi.show() },
        "Registro de erros" to { showErrorLog() },
        "Definir como launcher padrão" to { openDefaultHomeSettings() },
        "Abrir todos os apps" to { showDrawer() },
        "Ativar controle de mídia" to { openNotificationAccessSettings() },
        "Permissões de localização" to { openAppDetails() },
        "Atualizar previsão do tempo" to { weatherAt=0L;weatherFailed=false;maybeFetchWeather() },
        "Configurações do Android" to { openAndroidSettings() },
        "Restaurar atalhos originais" to {
            newDialog().setTitle("Restaurar atalhos?").setMessage("Os atalhos e seus nomes personalizados serão redefinidos.")
                .setPositiveButton("Restaurar") { _, _ ->
                    val e=prefs.edit();allTiles.forEach { e.remove("tile_"+it.key);e.remove("tile_name_"+it.key) };e.apply();refreshTiles()
                }.setNegativeButton("Cancelar",null).show()
        }
    )
    newDialog().setTitle("Sistema e diagnóstico").setItems(entries.map { it.first }.toTypedArray()) { _, index -> entries[index].second() }.show()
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
    sb.append("FS-Launcher ${LauncherErrorLog.version(this)}\\n")
    sb.append("Tema: ${themeLabel()} (agora: ${if (isNight) "escuro" else "claro"})\\n")
    sb.append("Tela: ${dm.widthPixels} x ${dm.heightPixels} px, densidade ${dm.densityDpi} dpi\\n")
    sb.append("Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\\n")
    sb.append("Placa: ${sysProp("ro.product.board")}  SoC: ${sysProp("ro.board.platform")}\\n")
    sb.append("Firmware: ${sysProp("ro.build.display.id")}\\n")
    sb.append("Modelo: ${sysProp("ro.product.model")}\\n")

    val home = packageManager.resolveActivity(
        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0
    )
    sb.append("Home atual: ${home?.activityInfo?.packageName ?: "-"}\\n")

    sb.append("Localização: permissão ${if (hasLocationPermission()) "ok" else "NEGADA"}")
    try {
        val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val gps = lm.allProviders.contains(LocationManager.GPS_PROVIDER) &&
                lm.isProviderEnabled(LocationManager.GPS_PROVIDER)
        sb.append(", GPS ${if (gps) "ligado" else "indisponível"}")
    } catch (e: Exception) {
        sb.append(", erro ao ler provedores")
    }
    sb.append(", fix recente: ${if (gpsFixFresh()) "sim" else "não"}\\n")
    sb.append("Previsão: ${if (weather != null) "ok" else if (weatherFailed) "falhou" else "pendente"}\\n")
    val rise = prefs.getInt("sun_rise_min", -1)
    val set = prefs.getInt("sun_set_min", -1)
    if (rise >= 0 && set >= 0) {
        sb.append(String.format(Locale.US, "Sol: nasce %02d:%02d, põe %02d:%02d\\n", rise / 60, rise % 60, set / 60, set % 60))
    } else {
        sb.append("Sol: sem dados, usando 06:00 e 18:00\\n")
    }
    sb.append("Mídia: acesso a notificações ${if (notificationAccessEnabled()) "ativo" else "DESLIGADO"}\\n")
    if (notificationAccessEnabled()) {
        try {
            val msm = getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
            val list = msm.getActiveSessions(ComponentName(this, MediaListener::class.java))
            if (list.isEmpty()) sb.append("  nenhuma sessão de mídia ativa\\n")
            for (m in list) {
                sb.append("  ${m.packageName}: estado ${m.playbackState?.state ?: "-"}, faixa ${m.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: "-"}\\n")
            }
        } catch (e: Exception) {
            sb.append("  erro ao ler sessões: ${e.message}\\n")
        }
    }
    sb.append("\\n")

    sb.append("Pacotes de interesse (pacote -> tela que abre):\\n")
    val re = Regex("hcn|radio|tuner|mcu|canbus|swc|steer|sprd|launcher|autochips|auto\\\\.")
    try {
        val pkgs = packageManager.getInstalledPackages(0)
            .map { it.packageName }
            .filter { re.containsMatchIn(it.lowercase()) }
            .sorted()
        for (p in pkgs) {
            val cls = packageManager.getLaunchIntentForPackage(p)?.component?.className
            sb.append("• $p -> ${cls ?: "(sem ícone)"}\\n")
        }
    } catch (e: Exception) {
        sb.append("Erro ao listar: ${e.message}\\n")
    }

    sb.append("\\nÚltimo erro registrado:\\n${LauncherErrorLog.read(this).take(8000)}\\n")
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
