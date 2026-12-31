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
import android.view.MotionEvent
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

/**
 * Launcher para central multimídia Android (landscape, toque), visual de central OEM.
 *
 * Home: faixa de informações (tempo, temperatura e cidade; mídia; velocidade e relógio)
 * e 5 cartões, todos editáveis. Toque abre; segurar um cartão escolhe outro app.
 * Segurar a faixa de tempo abre o diagnóstico.
 * Segurar uma área vazia abre as configurações do Android (saída de emergência).
 *
 * Página Carro: atalho "Carro" no dock ou deslizar a Home para a esquerda.
 *
 * Tema claro/escuro: chave "Tema" no topo e em Ajustes. Modo Auto troca no nascer e no pôr do sol.
 *
 * Não mexe em volume, rádio, volante nem câmera de ré: isso continua com o sistema da central.
 */
class MainActivity : Activity() {
    internal lateinit var radarUi: LauncherRadarUi
    // fs-night-filter-013
    internal lateinit var nightDimmer: LauncherNightDimmer
    internal lateinit var extras: LauncherExtras
    internal var obdManager: LauncherObdManager? = null
    internal val obdCallback: (LauncherObdManager.TelemetryData) -> Unit = { updateGpsViews() }
    internal lateinit var telemetryUi: LauncherTelemetryUi
    internal var carPage: LauncherCarPage? = null
    internal var swipeX = 0f
    internal var swipeY = 0f

    companion object {
        // Sobrevivem ao recreate() (troca de tema) para a tela não "piscar" sem dados.
        internal var cachedWeather: Weather? = null
        internal var cachedWeatherAt = 0L
        internal var cachedCity: String? = null
    }

    internal val APPS = "@apps" // valor especial: abre a gaveta de apps
    internal val CAR = "@car" // valor especial: abre a página Carro

    internal val tRadio = Tile("radio", "Rádio", "com.hcn.autoradio")
    internal val tMusic = Tile("music", "Música", "com.hcn.AutoMediaPlayer")
    internal val tNav = Tile("nav", "Navegação", null)
    internal val tPhone = Tile("phone", "Telefone", null)
    internal val tApps = Tile("apps", "Apps", APPS)
    internal val cardTiles = listOf(tRadio, tMusic, tNav, tPhone, tApps)

    // barra de atalhos pequenos (embaixo)
    internal val tEq = Tile("eq", "Equalizador", "com.hcn.autoeq")
    internal val tCamera = Tile("camera", "Câmera", "com.auto.hcamera")
    internal val tGallery = Tile("gallery", "Galeria", "com.hcn.gallery")
    internal val tSettings = Tile("settings", "Ajustes", "com.hcn.autosetting")
    internal val tFiles = Tile("files", "Arquivos", "com.mediatek.filemanager")
    internal val tCar = Tile("car", "Carro", CAR)
    internal val dockTiles = listOf(tEq, tCamera, tGallery, tSettings, tFiles, tCar)

    internal val allTiles = cardTiles + dockTiles

    // ---- cores do tema (preenchidas por applyPalette, escuro por padrão)
    internal var isNight = true
    internal var colBg = Color.parseColor("#111418")
    internal var colTop = Color.parseColor("#20252D")
    internal var colBottom = Color.parseColor("#20252D")
    internal var colPressTop = Color.parseColor("#35475C")
    internal var colPressBottom = Color.parseColor("#35475C")
    internal var colBorder = Color.TRANSPARENT
    internal var colAccent = Color.parseColor("#A8C7FA")
    internal var colText = Color.parseColor("#E3E7ED")
    internal var colMuted = Color.parseColor("#A9B1BC")
    internal var colMedia = Color.parseColor("#242A32")
    internal var colIconBg = Color.parseColor("#2C394B")
    internal var colRipple = Color.argb(45, 168, 199, 250)
    internal var colDivider = Color.parseColor("#37414F")

    internal lateinit var prefs: SharedPreferences
    internal lateinit var homeView: LinearLayout
    internal lateinit var drawerView: LinearLayout
    internal lateinit var drawerGrid: GridView
    internal lateinit var floatingMenu: LinearLayout
    internal lateinit var cardsRow: LinearLayout
    internal lateinit var dockRow: LinearLayout

    // cabeçalho de informações
    internal lateinit var weatherIcon: WeatherGlyphView
    internal lateinit var tvTemp: TextView
    internal lateinit var tvCond: TextView
    internal lateinit var tvCity: TextView
    internal lateinit var tvWeatherRisk: TextView
    internal lateinit var tvSpeed: TextView
    internal lateinit var tvAlt: TextView
    internal lateinit var tvAltLabel: TextView

    // widget de mídia (centro da faixa de informações)
    internal lateinit var mediaArt: ImageView
    internal lateinit var tvMediaTitle: TextView
    internal lateinit var tvMediaSub: TextView
    internal lateinit var btnPlay: MediaButtonView
    internal var controller: MediaController? = null
    internal var lastMediaKey = ""

    // estado de localização e tempo
    internal val handler = Handler(Looper.getMainLooper())
    internal var locationActive = false
    internal var askedPermission = false
    internal var gpsLoc: Location? = null
    internal var anyLoc: Location? = null
    internal var lastGpsFixAt = 0L
    internal var weather: Weather? = null
    internal var weatherAt = 0L
    internal var weatherLoading = false
    internal var weatherFailed = false
    internal var cityText: String? = null
    internal var geoLoading = false
    internal var lastGeoLoc: Location? = null
    internal var lastGeoAt = 0L
    internal var themeRecreating = false

    // ------------------------------------------------------------------ ciclo de vida

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        LauncherErrorLog.install(applicationContext)
        prefs = getSharedPreferences("launcher", MODE_PRIVATE)
        LauncherSpeedSettings.migrate(this)
        if (!prefs.contains("ui_app_icons") && prefs.contains("appearance_app_icons")) prefs.edit()
            .putBoolean("ui_app_icons", prefs.getBoolean("appearance_app_icons", false)).apply()
        if (!prefs.contains("ui_dock_labels") && prefs.contains("appearance_dock_labels")) prefs.edit()
            .putBoolean("ui_dock_labels", prefs.getBoolean("appearance_dock_labels", true)).apply()

        isNight = computeNight()
        applyPalette(isNight)
        weather = cachedWeather
        weatherAt = cachedWeatherAt
        cityText = cachedCity

        val root = FrameLayout(this)
        root.addView(View(this).apply { setBackgroundColor(colBg) }, FrameLayout.LayoutParams(-1, -1))
        buildHome()
        buildDrawer()
        root.addView(homeView, FrameLayout.LayoutParams(-1, -1))
        root.addView(drawerView, FrameLayout.LayoutParams(-1, -1))

        // Botões do topo com 64 dp de alvo de toque; o desenho fica no mesmo lugar e a área cresce para baixo.
        fun topButton(v: View, action: () -> Unit): View = v.apply {
            layoutParams = LinearLayout.LayoutParams(dp(64), dp(64)).apply { leftMargin = dp(8) }
            background = pressable(Color.TRANSPARENT, colRipple, dp(24).toFloat())
            setPadding(dp(10), dp(2), dp(10), dp(18))
            isClickable = true
            setOnClickListener { action() }
        }
        floatingMenu = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        floatingMenu.addView(topButton(ThemeModeIcon(this).apply { mode = themeMode(); tint = colMuted }) { cycleTheme() })
        floatingMenu.addView(topButton(GearIconView(this).apply { tint = colMuted }) { showMenu() }.apply {
            setOnLongClickListener {
                if (::nightDimmer.isInitialized) nightDimmer.disable()
                toast("Escurecimento extra desligado.")
                true
            }
        })
        root.addView(
            floatingMenu,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.END
            ).apply {
                topMargin = dp(4)
                rightMargin = dp(18)
            }
        )

        root.setOnLongClickListener {
            openAndroidSettings()
            true
        }
        extras = LauncherExtras(this, root, isNight)
        radarUi = LauncherRadarUi(this, root) { isNight }
        nightDimmer = LauncherNightDimmer(this, root) { isNight }
        telemetryUi = LauncherTelemetryUi(this, root, { obdManager }, { isNight })
        carPage = LauncherCarPage(this, root)

        obdManager = LauncherObdHolder.get(this).apply {
            onDataUpdated = obdCallback
        }

        setContentView(root)
        applyTypography(root)
        showHome()
    }

    override fun onResume() {
        super.onResume()
        if (::radarUi.isInitialized) radarUi.resume()
        if (::nightDimmer.isInitialized) nightDimmer.refresh()
        checkTheme()
        refreshTiles()
        updateWeatherViews()
        updateGpsViews()
        if (!askedPermission) {
            askedPermission = true
            val perms = mutableListOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                perms.add(Manifest.permission.BLUETOOTH_CONNECT)
            }
            requestPermissions(perms.toTypedArray(), 1)
        }
        startLocation()
        LauncherObdHolder.uiVisible = true
        obdManager?.start()
        pollSessions()
        carPage?.resume()
        handler.removeCallbacks(ticker)
        handler.post(ticker)
    }

    override fun onPause() {
        super.onPause()
        if (::radarUi.isInitialized) radarUi.pause()
        if (::extras.isInitialized) extras.pause()
        carPage?.pause()
        LauncherObdHolder.uiVisible = false
        if (!LauncherRecordService.live) obdManager?.stop()
        handler.removeCallbacks(ticker)
        stopLocation()
        stopMedia()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        startLocation()
        updateGpsViews()
        obdManager?.start()
    }

    override fun recreate() {
        LauncherDialogs.dismissAll(this)
        super.recreate()
    }

    override fun onDestroy() {
        LauncherDialogs.dismissAll(this)
        if (::nightDimmer.isInitialized) nightDimmer.destroy()
        if (::radarUi.isInitialized) radarUi.destroy()
        carPage?.pause()
        if (obdManager?.onDataUpdated === obdCallback) obdManager?.onDataUpdated = null
        if (!LauncherRecordService.live) obdManager?.stop()
        handler.removeCallbacks(ticker)
        super.onDestroy()
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        if (::extras.isInitialized) extras.interaction()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        showHome() // botão Home pressionado
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        if (::telemetryUi.isInitialized && telemetryUi.isOpen()) {
            telemetryUi.hide()
            return
        }
        if (carPage?.isOpen() == true) {
            carPage?.hide()
            return
        }
        if (drawerView.visibility == View.VISIBLE) showHome()
    }

    /** Deslizar a Home para a esquerda abre a página Carro; para a direita volta. */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                swipeX = ev.rawX
                swipeY = ev.rawY
            }
            MotionEvent.ACTION_UP -> {
                val dx = ev.rawX - swipeX
                val dy = ev.rawY - swipeY
                val page = carPage
                val telemetryOpen = ::telemetryUi.isInitialized && telemetryUi.isOpen()
                if (page != null && !telemetryOpen &&
                    Math.abs(dx) > dp(140) && Math.abs(dx) > Math.abs(dy) * 2
                ) {
                    if (dx < 0 && !page.isOpen() && homeView.visibility == View.VISIBLE && swipeY > dp(140)) {
                        page.show()
                    } else if (dx > 0 && page.isOpen()) {
                        page.hide()
                    }
                }
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    internal val ticker = object : Runnable {
        override fun run() {
            checkTheme()
            updateGpsViews()
            if (::telemetryUi.isInitialized && telemetryUi.isOpen()) telemetryUi.updateValues()
            maybeFetchWeather()
            pollSessions()
            if (::extras.isInitialized) extras.parkingTick(homeView.visibility == View.VISIBLE)
            handler.postDelayed(this, 2000)
        }
    }

    internal inner class AppAdapter(val apps: List<AppEntry>) : BaseAdapter() {
        override fun getCount() = apps.size
        override fun getItem(position: Int) = apps[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val app = apps[position]
            val cell = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(6), dp(12), dp(6), dp(10))
                background = pressable(Color.TRANSPARENT, colRipple, dp(14).toFloat())
            }
            val img = ImageView(this@MainActivity)
            try {
                // Ícone escolhido, do launcher ou original do app (ver LauncherIcons).
                drawerIcon(app.pkg)?.let { img.setImageDrawable(it) }
            } catch (e: Exception) {
            }
            cell.addView(img, LinearLayout.LayoutParams(dp(68), dp(68)))
            cell.addView(TextView(this@MainActivity).apply {
                text = app.label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                setTextColor(colText)
                gravity = Gravity.CENTER
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
            return cell
        }
    }

    internal val locListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            handleLocation(location)
        }

        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}

        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {
        }
    }

    internal val controllerCallback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) {
            updateMediaViews()
        }

        override fun onMetadataChanged(metadata: MediaMetadata?) {
            updateMediaViews()
        }
    }

    internal var loadedTypeface: Typeface? = null
    internal val fontSlots = arrayOf("google", "samsung", "custom")
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (::radarUi.isInitialized && radarUi.onResult(requestCode, resultCode, data)) return
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        try {
            when (requestCode) {
                770 -> {
                    val stream=contentResolver.openOutputStream(uri,"wt") ?: error("Não foi possível salvar o registro")
                    stream.use { it.write(LauncherErrorLog.read(this).toByteArray(Charsets.UTF_8)) }
                    toast("Registro exportado.")
                }
                750 -> extras.importWallpaper(uri)
                710 -> {
                    val bytes = backupBytes()
                    val stream = contentResolver.openOutputStream(uri, "wt") ?: error("Não foi possível salvar.")
                    stream.use { it.write(bytes) }
                    val omitted=JSONObject(String(bytes,Charsets.UTF_8)).getJSONObject("modules").getJSONObject("extras").optBoolean("wallpaper_omitted",false)
                    if(omitted)newDialog().setTitle("Backup salvo sem imagem")
                        .setMessage("O restante dos dados foi salvo. Não foi possível incluir o papel de parede; a imagem original não foi alterada.")
                        .setPositiveButton("OK",null).show()
                    else toast("Backup exportado: aparência, fontes, personalização e radares.")
                }
                711 -> {
                    val bytes = readLimited(uri, 64 * 1024 * 1024)
                    val header = JSONObject(String(bytes, Charsets.UTF_8))
                    require(header.optString("format") == "com.fabio.carlauncher.backup" && header.optInt("version") in listOf(1, 2, 3)) { "Arquivo não é um backup compatível." }
                    newDialog().setTitle("Restaurar backup?")
                        .setMessage("Restaurar os dados presentes no backup? Pare os monitores antes de continuar. Uma cópia anterior será guardada internamente.")
                        .setPositiveButton("Restaurar") { _, _ ->
                            try { restoreBackup(bytes) } catch (e: Exception) { toast("Não restaurado: ${e.message}") }
                        }.setNegativeButton("Cancelar", null).show()
                }
                in 720..722 -> {
                    val bytes = readLimited(uri, 4 * 1024 * 1024)
                    require(bytes.isNotEmpty()) { "Arquivo vazio." }
                    val test = java.io.File(cacheDir, "import-font.tmp")
                    try { test.writeBytes(bytes); Typeface.createFromFile(test) } finally { test.delete() }
                    val slot = fontSlots[requestCode - 720]
                    val file = fontFile(slot); file.parentFile?.mkdirs(); file.writeBytes(bytes)
                    prefs.edit().putString("ui_font", slot).apply()
                    toast("Fonte importada. O nome escolhido não verifica a identidade do arquivo."); recreate()
                }
            }
        } catch (e: Exception) { toast("Falha: ${e.message}") }
    }

    internal val extrasReady: Boolean get() = ::extras.isInitialized

    internal fun newAppAdapter(apps: List<AppEntry>): BaseAdapter = AppAdapter(apps)
}
