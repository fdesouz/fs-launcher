package com.fabio.carlauncher

import android.Manifest
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.graphics.*
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.*
import android.text.InputType
import android.view.*
import android.widget.*
import org.json.JSONObject
import java.io.File
import java.util.Locale

class LauncherExtras(private val host: Activity, private val root: FrameLayout, private val night: Boolean) {
    val prefs = host.getSharedPreferences("launcher_extras", Context.MODE_PRIVATE)
    private val color = Color.parseColor(if (night) "#E3E7ED" else "#161B22")
    private val bg = Color.parseColor(if (night) "#111418" else "#EDF0F5")
    private var overlay: View? = null
    private var stationaryAt = 0L
    private var interactionAt = SystemClock.elapsedRealtime()
    private var validAt = 0L
    private var lastSpeed = -1f
    private var alerted = false
    private var lastAlertLimit = -1
    private var lastAlertMode = ""
    private val wallpaper = File(host.filesDir, "launcher-wallpaper.jpg")
    private val image = ImageView(host)
    private val shade = View(host)
    private fun dp(v: Int) = (v * host.resources.displayMetrics.density + 0.5f).toInt()
    private fun dialog() = LauncherDialogs.builder(host, night)
    private fun toast(s: String) = Toast.makeText(host, s, Toast.LENGTH_LONG).show()
    init {
        image.scaleType = ImageView.ScaleType.CENTER_CROP
        root.addView(image, 1, FrameLayout.LayoutParams(-1, -1))
        root.addView(shade, 2, FrameLayout.LayoutParams(-1, -1))
        refreshWallpaper()
    }
    private fun refreshWallpaper() {
        if (prefs.getBoolean("wall_enabled", false) && wallpaper.isFile) {
            image.setImageURI(null); image.setImageURI(Uri.fromFile(wallpaper))
            shade.setBackgroundColor(Color.argb(prefs.getInt("wall_darkness", 65) * 255 / 100, 0, 0, 0))
            image.visibility = View.VISIBLE; shade.visibility = View.VISIBLE
        } else { image.visibility = View.GONE; shade.visibility = View.GONE }
    }
    fun interaction() { interactionAt = SystemClock.elapsedRealtime(); hidePark() }
    fun pause() {
        hidePark(); stationaryAt = 0L; validAt = 0L; lastSpeed = -1f
        alerted = false; lastAlertLimit = -1; lastAlertMode = ""
    }
    fun sample(speed: Float, fresh: Boolean) {
        val now = SystemClock.elapsedRealtime()
        if (!fresh || !speed.isFinite() || speed < 0f) {
            validAt = 0L; lastSpeed = -1f; stationaryAt = 0L
            alerted = false; lastAlertLimit = -1; lastAlertMode = ""
            hidePark(); return
        }
        lastSpeed = speed; validAt = now
        if (speed >= 4f) { stationaryAt = 0L; hidePark() }
        else if (stationaryAt == 0L) stationaryAt = now
        val limit = LauncherSpeedSettings.limit(host)
        val mode = LauncherSpeedSettings.mode(host)
        LauncherSpeedAlert.check(host, speed, limit)
        val changed = limit != lastAlertLimit || mode != lastAlertMode
        if (limit !in 20..250) alerted = false
        else if (changed) alerted = speed > limit
        else if (speed > limit) alerted = true
        else if (speed <= limit - 3) alerted = false
        lastAlertLimit = limit
        lastAlertMode = mode
    }
    fun speedColor(normal: Int): Int = if (alerted && validAt > 0L) Color.parseColor("#FFB74D") else normal
    fun parkingTick(visibleHome: Boolean) {
        val now = SystemClock.elapsedRealtime()
        val delay = prefs.getInt("park_minutes", 5) * 60_000L
        if (!visibleHome || !prefs.getBoolean("park_enabled", false) || validAt == 0L || now - validAt > 5000L || lastSpeed >= 4f) {
            hidePark(); return
        }
        if (stationaryAt > 0 && now - stationaryAt >= delay && now - interactionAt >= delay && overlay == null) showPark()
    }
    private fun showPark() {
        val panel = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setBackgroundColor(bg)
            addView(TextClock(host).apply {
                format12Hour = "HH:mm"; format24Hour = "HH:mm"; textSize = 72f; setTextColor(color); gravity = Gravity.CENTER
            }, LinearLayout.LayoutParams(-1, -2))
            addView(TextView(host).apply {
                text = "Toque para voltar"; textSize = 16f; setTextColor(color); gravity = Gravity.CENTER
            })
            isClickable = true; setOnClickListener { interaction() }
        }
        root.addView(panel, FrameLayout.LayoutParams(-1, -1)); overlay = panel
    }
    private fun hidePark() { overlay?.let { root.removeView(it) }; overlay = null }
    private fun askNumber(title: String, initial: String, min: Double, max: Double, apply: (Double) -> Unit) {
        val edit = LauncherDialogs.input(host, night).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText(initial); selectAll(); setSingleLine()
        }
        val d = dialog().setTitle(title).setView(edit).setPositiveButton("Salvar", null).setNegativeButton("Cancelar", null).create()
        d.setOnShowListener { d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val value = edit.text.toString().replace(',', '.').toDoubleOrNull()
            if (value == null || !value.isFinite() || value !in min..max) edit.error = "Valor entre $min e $max"
            else { apply(value); d.dismiss() }
        } }; d.show()
    }
    private fun speedSettings() {
        val mode = LauncherSpeedSettings.mode(host)
        dialog().setTitle("Limite da via")
            .setMessage("Automático mantém o limite do último radar válido. Manual usa o valor definido aqui ou na plaquinha. Não é reconhecimento contínuo da sinalização.")
            .setSingleChoiceItems(arrayOf("Automático — último radar", "Manual — definir limite"), if (mode == "auto") 0 else 1) { d, which ->
                d.dismiss()
                if (which == 0) {
                    LauncherSpeedSettings.setMode(host, "auto")
                    refreshSpeedAlert()
                } else manualSpeedSettings()
            }.setNegativeButton("Cancelar", null).show()
    }
    private fun manualSpeedSettings() {
        val edit = LauncherDialogs.input(host, night).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setSingleLine()
            setText(LauncherSpeedSettings.manualLimit(host).toString())
            selectAll()
        }
        val d = dialog().setTitle("Limite manual")
            .setMessage("Use 0 para ficar sem limite e sem aviso de excesso no modo manual. Os alertas de radar continuam independentes.")
            .setView(edit).setPositiveButton("Salvar", null).setNegativeButton("Cancelar", null).create()
        d.setOnShowListener {
            d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val value = edit.text.toString().toIntOrNull() ?: 0
                if (value == null || (value != 0 && value !in 20..250)) edit.error = "Use 0 ou 20 a 250"
                else {
                    LauncherSpeedSettings.setManual(host, value)
                    LauncherSpeedSettings.setMode(host, "manual")
                    refreshSpeedAlert()
                    d.dismiss()
                }
            }
        }
        d.show()
    }
    private fun refreshSpeedAlert() {
        sample(lastSpeed, validAt > 0L && SystemClock.elapsedRealtime() - validAt <= 5000L)
    }
    private fun overspeedSoundMenu() {
        val on = LauncherSpeedAlert.enabled(host)
        dialog().setTitle("Som do excesso")
            .setMessage("Bipe quando a velocidade ficar acima do limite mais o excedente escolhido. Repete no máximo a cada 15 segundos enquanto continuar acima.")
            .setSingleChoiceItems(arrayOf("Ligado", "Desligado"), if (on) 0 else 1) { d, which ->
                d.dismiss()
                LauncherSpeedAlert.setEnabled(host, which == 0)
                toast("Som do excesso ${if (which == 0) "ligado" else "desligado"}.")
            }.setNegativeButton("Cancelar", null).show()
    }
    private fun overspeedMarginMenu() {
        val current = LauncherSpeedAlert.margin(host)
        val values = intArrayOf(5, 10, 15, 20)
        val labels = values.map { "$it km/h acima do limite" }.toTypedArray()
        dialog().setTitle("Excedente do bipe")
            .setSingleChoiceItems(labels, values.indexOf(current).coerceAtLeast(0)) { d, which ->
                d.dismiss()
                LauncherSpeedAlert.setMargin(host, values[which])
                toast("O bipe passará a soar a partir de ${values[which]} km/h acima do limite.")
            }.setNegativeButton("Cancelar", null).show()
    }
    fun showSettings() {
        val options = arrayOf("Viagem GPS / consumo", "Alerta de velocidade", "Som do excesso: " + (if (LauncherSpeedAlert.enabled(host)) "ligado" else "desligado"), "Excedente do bipe: ${LauncherSpeedAlert.margin(host)} km/h", "Consumo de referência (km/l)", "Preço do combustível (R$/l)", "Média do computador de bordo (km/l)", "Papel de parede", "Modo estacionado")
        dialog().setTitle("Viagem e personalização").setItems(options) { _, i ->
            when (i) {
                0 -> showTrip()
                1 -> speedSettings()
                2 -> overspeedSoundMenu()
                3 -> overspeedMarginMenu()
                4 -> askNumber("Referência em km/l (não é medição)", prefs.getFloat("reference_kml", 10f).toString(), 1.0, 50.0) { prefs.edit().putFloat("reference_kml", it.toFloat()).apply() }
                5 -> askNumber("Preço por litro", prefs.getFloat("fuel_price", 0f).toString(), 0.0, 50.0) { prefs.edit().putFloat("fuel_price", it.toFloat()).apply() }
                6 -> askNumber("Média do carro: informe manualmente", prefs.getFloat("board_kml", 0f).toString(), 0.0, 50.0) { prefs.edit().putFloat("board_kml", it.toFloat()).apply() }
                7 -> wallpaperMenu()
                8 -> dialog().setTitle("Modo estacionado — opcional").setItems(arrayOf("Desativado", "Após 3 minutos", "Após 5 minutos", "Após 10 minutos")) { _, which ->
                    prefs.edit().putBoolean("park_enabled", which != 0).putInt("park_minutes", intArrayOf(5, 3, 5, 10)[which]).apply()
                    interaction()
                }.show()
            }
        }.show()
    }
    fun showTrip() {
        val p = host.getSharedPreferences("launcher_trip", Context.MODE_PRIVATE)
        val distance = java.lang.Double.longBitsToDouble(p.getLong("meters", 0L)) / 1000.0
        val total = p.getLong("total_ms", 0L); val moving = p.getLong("moving_ms", 0L)
        val observed = p.getLong("observed_ms", 0L)
        val ref = prefs.getFloat("reference_kml", 10f).coerceAtLeast(1f)
        val liters = distance / ref
        val board = prefs.getFloat("board_kml", 0f)
        fun time(ms: Long): String { val secs = ms / 1000; return String.format(Locale("pt", "BR"), "%02d:%02d:%02d", secs / 3600, secs / 60 % 60, secs % 60) }
        val text = buildString {
            append(if (LauncherTripService.live) "EM REGISTRO\n" else "PAUSADA\n")
            append(String.format(Locale("pt", "BR"), "Distância GPS estimada: %.2f km\n", distance))
            append("Tempo total registrado: ${time(total)}\nEm movimento válido: ${time(moving)}\n")
            append(String.format(Locale("pt", "BR"), "Média total*: %.1f km/h\nMédia em movimento*: %.1f km/h\nMáxima filtrada: %.0f km/h\n", if(total > 0) distance * 3600000 / total else 0.0, if(moving > 0) distance * 3600000 / moving else 0.0, p.getFloat("max_kmh", 0f)))
            append("GPS observado: ${time(observed)}\n* Perdas de GPS/subidas lentas podem subestimar distância e médias.\n\n")
            append(String.format(Locale("pt", "BR"), "Referência: %.1f km/l\nCombustível projetado: %.2f l\nCusto projetado: R$ %.2f\n", ref, liters, liters * prefs.getFloat("fuel_price", 0f)))
            if (board > 0f) append(String.format(Locale("pt", "BR"), "Computador de bordo (manual): %.1f km/l\nDiferença para referência: %+.1f km/l\n", board, board-ref))
            append("Não mede consumo real. Pausar exclui o tempo da pausa. Os números são atualizados ao reabrir esta tela (persistência a cada 5 s).")
        }
        val scroll = ScrollView(host).apply { addView(TextView(host).apply { this.text = text; textSize = 16f; setPadding(dp(20), dp(12), dp(20), dp(12)); setTextColor(color) }) }
        dialog().setTitle("Viagem GPS").setView(scroll)
            .setPositiveButton(if (LauncherTripService.live) "Pausar" else "Iniciar / continuar") { _, _ ->
                if (LauncherTripService.live) host.startService(Intent(host, LauncherTripService::class.java).setAction(LauncherTripService.ACTION_PAUSE))
                else startTrip()
            }.setNeutralButton("Zerar") { _, _ ->
                dialog().setTitle("Zerar viagem?").setMessage("Apaga os totais e pausa o registro.")
                    .setPositiveButton("Zerar") { _, _ ->
                        if (LauncherTripService.live) host.startService(Intent(host, LauncherTripService::class.java).setAction(LauncherTripService.ACTION_RESET))
                        else host.getSharedPreferences("launcher_trip", Context.MODE_PRIVATE).edit().clear().apply()
                    }.setNegativeButton("Cancelar", null).show()
            }.setNegativeButton("Fechar", null).show()
    }
    private fun startTrip() {
        if (host.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            host.requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), 741)
            toast("Conceda localização precisa e toque em Iniciar novamente."); return
        }
        val runtime = host.getSharedPreferences("launcher_runtime", Context.MODE_PRIVATE)
        if (Build.VERSION.SDK_INT >= 33 && host.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED && !runtime.getBoolean("notification_asked", false)) {
            runtime.edit().putBoolean("notification_asked", true).apply()
            host.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 742)
            toast("Confira a permissão de notificação e toque em Iniciar novamente."); return
        }
        try {
            val issue=LauncherForeground.preflight(host)
            if(issue!=null){toast(issue);return}
            val i = Intent(host, LauncherTripService::class.java)
            if (Build.VERSION.SDK_INT >= 26) host.startForegroundService(i) else host.startService(i)
        } catch (e: Exception) { toast("Não foi possível iniciar: ${e.message}") }
    }
    private fun wallpaperMenu() {
        dialog().setTitle("Papel de parede").setItems(arrayOf("Escolher imagem", "Escurecimento", "Restaurar fundo original")) { _, i ->
            when (i) {
                0 -> try { host.startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply { type = "image/*"; addCategory(Intent.CATEGORY_OPENABLE) }, 750) } catch (_: Exception) { toast("Seletor de arquivos indisponível.") }
                1 -> askNumber("Escurecimento de 0 a 90%", prefs.getInt("wall_darkness", 65).toString(), 0.0, 90.0) { prefs.edit().putInt("wall_darkness", it.toInt()).apply(); refreshWallpaper() }
                2 -> { prefs.edit().putBoolean("wall_enabled", false).apply(); refreshWallpaper() }
            }
        }.show()
    }
    fun importWallpaper(uri: Uri) {
        try {
            val data = host.contentResolver.openInputStream(uri)?.use { stream ->
                val out = java.io.ByteArrayOutputStream(); val buf = ByteArray(8192)
                while (true) { val n = stream.read(buf);if(n<0)break; require(out.size()+n<=12*1024*1024) { "Imagem maior que 12 MB" }; out.write(buf, 0, n) }; out.toByteArray()
            } ?: error("Imagem indisponível")
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(data, 0, data.size, options)
            require(options.outWidth > 0 && options.outHeight > 0) { "Imagem inválida" }
            options.inSampleSize = 1
            while (options.outWidth / options.inSampleSize > 1920 || options.outHeight / options.inSampleSize > 1080) options.inSampleSize *= 2
            options.inJustDecodeBounds = false
            val bitmap = BitmapFactory.decodeByteArray(data, 0, data.size, options) ?: error("Imagem inválida")
            try { wallpaper.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it) } } finally { bitmap.recycle() }
            prefs.edit().putBoolean("wall_enabled", true).apply(); refreshWallpaper()
        } catch (e: Exception) { toast("Falha ao importar: ${e.message}") }
    }
    fun reloadWallpaper() { refreshWallpaper() }
    private fun wallpaperForBackup(): ByteArray? {
        if(!wallpaper.isFile)return null
        val bounds=BitmapFactory.Options().apply { inJustDecodeBounds=true }
        BitmapFactory.decodeFile(wallpaper.absolutePath,bounds)
        if(bounds.outWidth <= 0 || bounds.outHeight <= 0)return null
        if(wallpaper.length() <= 3*1024*1024 && bounds.outWidth <= 4096 && bounds.outHeight <= 4096)return wallpaper.readBytes()
        val opts=BitmapFactory.Options().apply { inSampleSize=1 }
        while(bounds.outWidth/opts.inSampleSize > 1280 || bounds.outHeight/opts.inSampleSize > 720)opts.inSampleSize *= 2
        val bitmap=BitmapFactory.decodeFile(wallpaper.absolutePath,opts) ?: return null
        try {
            for(quality in intArrayOf(85,65,45)) {
                val out=java.io.ByteArrayOutputStream()
                if(bitmap.compress(Bitmap.CompressFormat.JPEG,quality,out) && out.size() <= 3*1024*1024)return out.toByteArray()
            }
            return null
        } finally { bitmap.recycle() }
    }
    fun backup(): JSONObject {
        val obj=JSONObject()
        prefs.all.forEach { (k,value) -> if(value is Boolean || value is Int || value is Float)obj.put(k,value) }
        val result=JSONObject().put("prefs",obj)
        val data=try { wallpaperForBackup() } catch(e: Exception) { LauncherErrorLog.record(host,"Preparação da imagem para backup",e);null }
        if(data != null)result.put("wallpaper",android.util.Base64.encodeToString(data,android.util.Base64.NO_WRAP))
        else if(wallpaper.isFile || prefs.getBoolean("wall_enabled",false)) {
            obj.put("wall_enabled",false)
            result.put("wallpaper_omitted",true)
        }
        return result
    }
    fun validateBackup(obj: JSONObject) {
        val p = obj.getJSONObject("prefs")
        val bools = setOf("speed_alert", "park_enabled", "wall_enabled")
        val bounds = mapOf("speed_limit" to 20.0..250.0, "park_minutes" to 1.0..60.0, "wall_darkness" to 0.0..90.0, "reference_kml" to 1.0..50.0, "fuel_price" to 0.0..50.0, "board_kml" to 0.0..50.0, "page" to 0.0..1.0)
        val keys = p.keys()
        while (keys.hasNext()) {
            val key = keys.next(); val value = p.get(key)
            if (key in bools) require(value is Boolean) { "Opção inválida: $key" }
            else { require(key in bounds && value is Number) { "Opção inválida: $key" }; val v = (value as Number).toDouble(); require(v.isFinite() && v in bounds.getValue(key)) { "Valor inválido: $key" }; if (key !in setOf("reference_kml", "fuel_price", "board_kml")) require(v == kotlin.math.floor(v)) { "Valor inteiro esperado: $key" } }
        }
        if (obj.has("wallpaper")) {
            val data = android.util.Base64.decode(obj.getString("wallpaper"), android.util.Base64.DEFAULT)
            require(data.size <= 3*1024*1024)
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(data, 0, data.size, opts)
            require(opts.outWidth in 1..4096 && opts.outHeight in 1..4096) { "Imagem do backup inválida" }
        } else require(!p.optBoolean("wall_enabled", false)) { "Backup sem papel de parede" }
    }
    fun restore(obj: JSONObject) {
        validateBackup(obj)
        val p = obj.getJSONObject("prefs"); val e = prefs.edit().clear()
        val keys = p.keys()
        while (keys.hasNext()) {
            val k = keys.next(); val v = p.get(k)
            when {
                v is Boolean -> e.putBoolean(k, v)
                k in setOf("reference_kml", "fuel_price", "board_kml") -> e.putFloat(k, (v as Number).toFloat())
                else -> e.putInt(k, (v as Number).toInt())
            }
        }
        if (obj.has("wallpaper")) wallpaper.writeBytes(android.util.Base64.decode(obj.getString("wallpaper"), android.util.Base64.DEFAULT))
        else require(!wallpaper.exists() || wallpaper.delete()) { "Não foi possível remover a imagem anterior" }
        require(e.commit()) { "Falha ao restaurar personalização" }
        refreshWallpaper()
    }
}

/** Intercepts only predominantly horizontal gestures; taps and long-presses remain on cards. */
class LauncherSwipeRow(context: Context, private val onSwipe: (Int) -> Unit) : LinearLayout(context) {
    private var x = 0f; private var y = 0f; private var swiping = false
    private val threshold = 40 * resources.displayMetrics.density
    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { x = e.x; y = e.y; swiping = false }
            MotionEvent.ACTION_MOVE -> if (kotlin.math.abs(e.x-x) > threshold && kotlin.math.abs(e.x-x) > 1.5f*kotlin.math.abs(e.y-y)) { swiping = true; return true }
        }
        return false
    }
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_UP && swiping) { onSwipe(if (e.x < x) 1 else -1); swiping = false }
        if (e.actionMasked == MotionEvent.ACTION_CANCEL) swiping = false
        return true
    }
}
