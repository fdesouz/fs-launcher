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

/**
 * Launcher para central multimídia Android (landscape, toque), visual de central OEM.
 *
 * Home: faixa de informações (tempo, temperatura e cidade; mídia; velocidade e relógio)
 * e 5 cartões, todos editáveis. Toque abre; segurar um cartão escolhe outro app.
 * Segurar a faixa de tempo abre o diagnóstico.
 * Segurar uma área vazia abre as configurações do Android (saída de emergência).
 *
 * Tema claro/escuro: chave "Tema" no topo e em Ajustes. Modo Auto troca no nascer e no pôr do sol.
 *
 * Não mexe em volume, rádio, volante nem câmera de ré: isso continua com o sistema da central.
 */
class MainActivity : Activity() {
    private lateinit var radarUi: LauncherRadarUi
    // fs-night-filter-013
    private lateinit var nightDimmer: LauncherNightDimmer
    private lateinit var extras: LauncherExtras

    private data class Tile(val key: String, val label: String, val defaultPkg: String?)
    private data class AppEntry(val label: String, val pkg: String)
    private data class Weather(
        val temp: Double, val code: Int, val min: Double, val max: Double,
        val sunriseMin: Int, val sunsetMin: Int
    )

    companion object {
        // Sobrevivem ao recreate() (troca de tema) para a tela não "piscar" sem dados.
        private var cachedWeather: Weather? = null
        private var cachedWeatherAt = 0L
        private var cachedCity: String? = null
    }

    private val APPS = "@apps" // valor especial: abre a gaveta de apps

    private val tRadio = Tile("radio", "Rádio", "com.hcn.autoradio")
    private val tMusic = Tile("music", "Música", "com.hcn.AutoMediaPlayer")
    private val tNav = Tile("nav", "Navegação", null)
    private val tPhone = Tile("phone", "Telefone", null)
    private val tApps = Tile("apps", "Apps", APPS)
    private val cardTiles = listOf(tRadio, tMusic, tNav, tPhone, tApps)

    // barra de atalhos pequenos (embaixo)
    private val tEq = Tile("eq", "Equalizador", "com.hcn.autoeq")
    private val tCamera = Tile("camera", "Câmera", "com.auto.hcamera")
    private val tGallery = Tile("gallery", "Galeria", "com.hcn.gallery")
    private val tSettings = Tile("settings", "Ajustes", "com.hcn.autosetting")
    private val tFiles = Tile("files", "Arquivos", "com.mediatek.filemanager")
    private val dockTiles = listOf(tEq, tCamera, tGallery, tSettings, tFiles)

    private val allTiles = cardTiles + dockTiles

    // ---- cores do tema (preenchidas por applyPalette, escuro por padrão)
    private var isNight = true
    private var colBg = Color.parseColor("#111418")
    private var colTop = Color.parseColor("#20252D")
    private var colBottom = Color.parseColor("#20252D")
    private var colPressTop = Color.parseColor("#35475C")
    private var colPressBottom = Color.parseColor("#35475C")
    private var colBorder = Color.TRANSPARENT
    private var colAccent = Color.parseColor("#A8C7FA")
    private var colText = Color.parseColor("#E3E7ED")
    private var colMuted = Color.parseColor("#A9B1BC")
    private var colMedia = Color.parseColor("#242A32")
    private var colIconBg = Color.parseColor("#2C394B")
    private var colRipple = Color.argb(45, 168, 199, 250)
    private var colDivider = Color.parseColor("#37414F")

    private lateinit var prefs: SharedPreferences
    private lateinit var homeView: LinearLayout
    private lateinit var drawerView: LinearLayout
    private lateinit var drawerGrid: GridView
    private lateinit var floatingMenu: LinearLayout
    private lateinit var cardsRow: LinearLayout
    private lateinit var dockRow: LinearLayout

    // cabeçalho de informações
    private lateinit var weatherIcon: WeatherGlyphView
    private lateinit var tvTemp: TextView
    private lateinit var tvCond: TextView
    private lateinit var tvCity: TextView
    private lateinit var tvSpeed: TextView
    private lateinit var tvAlt: TextView
    private lateinit var tvAltLabel: TextView

    // widget de mídia (centro da faixa de informações)
    private lateinit var mediaArt: ImageView
    private lateinit var tvMediaTitle: TextView
    private lateinit var tvMediaSub: TextView
    private lateinit var btnPlay: MediaButtonView
    private var controller: MediaController? = null
    private var lastMediaKey = ""

    // estado de localização e tempo
    private val handler = Handler(Looper.getMainLooper())
    private var locationActive = false
    private var askedPermission = false
    private var gpsLoc: Location? = null
    private var anyLoc: Location? = null
    private var lastGpsFixAt = 0L
    private var weather: Weather? = null
    private var weatherAt = 0L
    private var weatherLoading = false
    private var weatherFailed = false
    private var cityText: String? = null
    private var geoLoading = false
    private var lastGeoLoc: Location? = null
    private var lastGeoAt = 0L
    private var themeRecreating = false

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

        floatingMenu = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        floatingMenu.addView(iconButton(ThemeModeIcon(this).apply { mode = themeMode(); tint = colMuted }) { cycleTheme() })
        floatingMenu.addView(iconButton(GearIconView(this).apply { tint = colMuted }) { showMenu() }.apply {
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
        if (!hasLocationPermission() && !askedPermission) {
            askedPermission = true
            requestPermissions(
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), 1
            )
        }
        startLocation()
        pollSessions()
        handler.removeCallbacks(ticker)
        handler.post(ticker)
    }

    override fun onPause() {
        super.onPause()
        if (::radarUi.isInitialized) radarUi.pause()
        if (::extras.isInitialized) extras.pause()
        handler.removeCallbacks(ticker)
        stopLocation()
        stopMedia()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        startLocation()
        updateGpsViews()
    }

    override fun recreate() {
        LauncherDialogs.dismissAll(this)
        super.recreate()
    }

    override fun onDestroy() {
        LauncherDialogs.dismissAll(this)
        if (::nightDimmer.isInitialized) nightDimmer.destroy()
        if (::radarUi.isInitialized) radarUi.destroy()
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
        if (drawerView.visibility == View.VISIBLE) showHome()
    }

    private val ticker = object : Runnable {
        override fun run() {
            checkTheme()
            updateGpsViews()
            maybeFetchWeather()
            pollSessions()
            if (::extras.isInitialized) extras.parkingTick(homeView.visibility == View.VISIBLE)
            handler.postDelayed(this, 2000)
        }
    }

    // ------------------------------------------------------------------ tema claro / escuro

    private fun themeMode(): String = prefs.getString("ui_theme_mode", "auto") ?: "auto"

    private fun minutesOf(iso: String): Int = try {
        iso.substring(11, 13).toInt() * 60 + iso.substring(14, 16).toInt()
    } catch (e: Exception) {
        -1
    }

    /** Auto: escuro entre o pôr e o nascer do sol (vindos da previsão); sem dados, das 18h às 6h. */
    private fun computeNight(): Boolean = when (themeMode()) {
        "day" -> false
        "night" -> true
        else -> {
            val cal = Calendar.getInstance()
            val now = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
            val rise = prefs.getInt("sun_rise_min", 6 * 60)
            val set = prefs.getInt("sun_set_min", 18 * 60)
            now < rise || now >= set
        }
    }

    private fun applyPalette(night: Boolean) {
        if (night) {
            colBg = Color.parseColor("#111418")
            colTop = Color.parseColor("#20252D")
            colBottom = Color.parseColor("#20252D")
            colPressTop = Color.parseColor("#35475C")
            colPressBottom = Color.parseColor("#35475C")
            colBorder = Color.TRANSPARENT
            colAccent = Color.parseColor("#A8C7FA")
            colText = Color.parseColor("#E3E7ED")
            colMuted = Color.parseColor("#A9B1BC")
            colMedia = Color.parseColor("#242A32")
            colIconBg = Color.parseColor("#2C394B")
            colRipple = Color.argb(45, 168, 199, 250)
            colDivider = Color.parseColor("#37414F")
        } else {
            colBg = Color.parseColor("#EDF0F5")
            colTop = Color.parseColor("#FFFFFF")
            colBottom = Color.parseColor("#FFFFFF")
            colPressTop = Color.parseColor("#DCE6F4")
            colPressBottom = Color.parseColor("#DCE6F4")
            colBorder = Color.parseColor("#D7DEE8")
            colAccent = Color.parseColor("#1A5FB4")
            colText = Color.parseColor("#161B22")
            colMuted = Color.parseColor("#556070")
            colMedia = Color.parseColor("#FFFFFF")
            colIconBg = Color.parseColor("#E4EDF9")
            colRipple = Color.argb(40, 26, 95, 180)
            colDivider = Color.parseColor("#CBD4E0")
        }
    }

    /** Se o tema pedido (ou o horário, no modo Auto) mudou, recria a tela com as cores novas. */
    private fun checkTheme() {
        if (!themeRecreating && computeNight() != isNight && !LauncherDialogs.hasOpen(this)) {
            themeRecreating = true
            recreate()
        }
    }

    private fun themeLabel(): String = when (themeMode()) {
        "day" -> "Tema: Claro"
        "night" -> "Tema: Escuro"
        else -> "Tema: Auto"
    }

    private fun setThemeMode(mode: String) {
        prefs.edit().putString("ui_theme_mode", mode).apply()
        if (!themeRecreating) {
            themeRecreating = true
            recreate()
        }
    }

    private fun cycleTheme() {
        setThemeMode(
            when (themeMode()) {
                "auto" -> "day"
                "day" -> "night"
                else -> "auto"
            }
        )
    }

    private fun showThemeChooser() {
        val modes = arrayOf("auto", "day", "night")
        val names = arrayOf("Automático (nascer e pôr do sol)", "Sempre claro", "Sempre escuro")
        val current = modes.indexOf(themeMode()).coerceAtLeast(0)
        newDialog().setTitle("Tema")
            .setSingleChoiceItems(names, current) { d, which ->
                d.dismiss()
                setThemeMode(modes[which])
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun floatButton(text: String, action: () -> Unit): TextView = TextView(this).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        setTextColor(colMuted)
        setPadding(dp(14), dp(8), dp(14), dp(8))
        isClickable = true
        setOnClickListener { action() }
    }

    private fun iconButton(view: View, action: () -> Unit): View = view.apply {
        layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
        background = pressable(Color.TRANSPARENT, colRipple, dp(20).toFloat())
        setPadding(dp(6), dp(6), dp(6), dp(6))
        isClickable = true
        setOnClickListener { action() }
    }

    private fun newDialog(): AlertDialog.Builder = LauncherDialogs.builder(this, isNight)

    // ------------------------------------------------------------------ home

    private fun buildHome() {
        homeView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL

            // Menos espaço nas bordas superior e inferior.
            // Mantém o recuo horizontal usado pelo cabeçalho.
            setPadding(dp(24), dp(28), dp(24), dp(6))
        }

        // A faixa superior fica com 92 dp para acomodar o velocímetro maior.
        homeView.addView(
            buildInfoBar().apply { minimumHeight = dp(104) },
            LinearLayout.LayoutParams(-1, -2)
        )

        // Uma única linha de cartões, ocupando a altura restante.
        cardsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }

        homeView.addView(
            cardsRow,
            LinearLayout.LayoutParams(-1, 0, 1f).apply {
                topMargin = dp(6)
                bottomMargin = dp(6)
            }
        )

        // Dock inferior mais compacto.
        dockRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        homeView.addView(
            dockRow,
            LinearLayout.LayoutParams(-1, dp(56))
        )
    }


    /** Esquerda: relógio e velocidade. Centro: mídia e Bluetooth. Direita: tempo, temperatura e cidade. */
    private fun buildInfoBar(): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBaselineAligned(false)
            // fs-header-three-blocks-0151
        }

        val left = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            setOnClickListener {
                weatherAt = 0L
                weatherFailed = false
                maybeFetchWeather()
            }
            setOnLongClickListener {
                showDiagnostics()
                true
            }
        }
        weatherIcon = WeatherGlyphView(this)
        weatherIcon.night = isNight
        left.addView(weatherIcon, LinearLayout.LayoutParams(dp(44), dp(44)))

        val info = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(6), 0, 0, 0)
        }
        val line1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
        }
        tvTemp = label("--°", 28f, colText, light = true)
        tvCond = label("", 11f, colMuted).apply { maxLines = 1; maxWidth = dp(88); ellipsize = TextUtils.TruncateAt.END; setPadding(dp(6), 0, 0, dp(4)) }
        line1.addView(tvTemp)
        line1.addView(tvCond)
        tvCity = label("", 12f, colMuted)
        info.addView(line1, LinearLayout.LayoutParams(-2, -2))
        info.addView(tvCity, LinearLayout.LayoutParams(-2, -2))
        left.addView(info)

        val right = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            setOnClickListener { if (!hasLocationPermission()) openAppDetails() }
        }
        val speedCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        tvSpeed = SpeedPlateView(this).apply {
            text = "--"
            maxLines = 1
            gravity = Gravity.CENTER
            includeFontPadding = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 34f)
            setTextColor(Color.BLACK)
            typeface = selectedTypeface()
            contentDescription = "Velocidade atual por GPS"
        }
        speedCol.addView(tvSpeed, LinearLayout.LayoutParams(dp(84), dp(84)))
        // fs-speed-unit-fit-0141
        speedCol.addView(label("km/h", 11f, colMuted).apply {
            includeFontPadding = true
            gravity = Gravity.CENTER
            setSingleLine(true)
            minimumHeight = dp(18)
            setPadding(0, dp(2), 0, dp(2))
        }, LinearLayout.LayoutParams(dp(84), -2))
        right.addView(speedCol)
        // placa-click-011b
        tvSpeed.isClickable = true
        tvSpeed.setOnClickListener { chooseSpeedLimit() }
        speedCol.isClickable = true
        speedCol.setOnClickListener { chooseSpeedLimit() }

        right.addView(
            View(this).apply { setBackgroundColor(Color.TRANSPARENT) },
            LinearLayout.LayoutParams(dp(1), dp(38)).apply {
                leftMargin = dp(8)
                rightMargin = dp(8)
            }
        )

        val altCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (prefs.getBoolean("ui_altitude", true)) View.VISIBLE else View.GONE
            isClickable = true
            setOnClickListener { openDateSettings() }
            contentDescription = "Abrir configurações de data e hora"
        }
        tvAlt = label("--", 26f, colText, light = true)
        tvAltLabel = label("altitude (m)", 13f, colMuted)
        // Relógio e data no lugar da altitude.
        altCol.visibility = View.VISIBLE
        altCol.gravity = Gravity.CENTER

        val clock = TextClock(this).apply {
            format12Hour = "HH:mm"
            format24Hour = "HH:mm"

            setTextSize(TypedValue.COMPLEX_UNIT_SP, 28f)
            setTextColor(colText)
            gravity = Gravity.CENTER
            includeFontPadding = false
            typeface = tvSpeed.typeface
        }

        altCol.addView(
            clock,
            LinearLayout.LayoutParams(dp(104), -2)
        )

        // Divisória discreta, seguindo a ideia do bloco Bluetooth.
        altCol.addView(
            View(this).apply {
                setBackgroundColor(colDivider)
            },
            LinearLayout.LayoutParams(dp(80), dp(1)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(5)
                bottomMargin = dp(5)
            }
        )

        val dateClock = TextClock(this).apply {
            format12Hour = "dd/MM"
            format24Hour = "dd/MM"

            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(colMuted)
            gravity = Gravity.CENTER
            includeFontPadding = false
            typeface = tvSpeed.typeface
        }

        altCol.addView(
            dateClock,
            LinearLayout.LayoutParams(dp(104), -2)
        )
        right.addView(altCol)
        // Three sibling containers share the full measured height of the row.
        // Their contents are centered as groups, not aligned individually.
        val speedAndDate = FrameLayout(this).apply {
            addView(right, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        }
        val brightnessAndMedia = FrameLayout(this).apply {
            addView(buildMediaWidget(), FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        }
        val connectionAndWeather = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBaselineAligned(false)
            addView(LauncherBluetoothPanel(this@MainActivity, isNight),
                LinearLayout.LayoutParams(dp(140), -2).apply { rightMargin = dp(8) })
            addView(left, LinearLayout.LayoutParams(-2, -2))
        }
        val connectionAndWeatherBlock = FrameLayout(this).apply {
            addView(connectionAndWeather, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        }
        bar.addView(speedAndDate, LinearLayout.LayoutParams(-2, -1))
        bar.addView(brightnessAndMedia, LinearLayout.LayoutParams(0, -1, 1f).apply {
            leftMargin = dp(8)
            rightMargin = dp(8)
        })
        bar.addView(connectionAndWeatherBlock, LinearLayout.LayoutParams(-2, -1))
        return bar
    }

    private fun refreshTiles() {
        cardsRow.removeAllViews()
        for (t in cardTiles) {
            cardsRow.addView(shortcutCard(t), LinearLayout.LayoutParams(0, -1, 1f).apply {
                setMargins(dp(6), 0, dp(6), 0)
            })
        }
        dockRow.removeAllViews()
        for (t in dockTiles) {
            dockRow.addView(dockItem(t), LinearLayout.LayoutParams(0, -1, 1f).apply {
                setMargins(dp(4), dp(4), dp(4), dp(2))
            })
        }
    }

    private fun assignedPackage(t: Tile): String? {
        val saved = prefs.getString("tile_" + t.key, null)
        val pkg = saved ?: t.defaultPkg
        return if (pkg.isNullOrEmpty()) null else pkg
    }

    private fun iconFor(pkg: String?): Drawable? {
        if (pkg == null || pkg == APPS) return null
        return try {
            packageManager.getApplicationIcon(pkg)
        } catch (e: Exception) {
            null
        }
    }

    private fun appLabel(pkg: String): String? = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (e: Exception) {
        null
    }

    private fun automaticTileTitle(t: Tile, pkg: String?): String = when {
        pkg == APPS -> "Apps"
        pkg == null || pkg == t.defaultPkg -> t.label
        else -> appLabel(pkg) ?: t.label
    }
    private fun tileTitle(t: Tile, pkg: String?): String =
        prefs.getString("tile_name_"+t.key,null)?.takeIf { it.isNotBlank() } ?: automaticTileTitle(t,pkg)

    private fun showTileOptions(t: Tile) {
        newDialog().setTitle(tileTitle(t,assignedPackage(t)))
            .setItems(arrayOf("Trocar aplicativo", "Renomear", "Restaurar nome automático")) { _, index ->
                when(index) {
                    0 -> pickApp(t,false)
                    1 -> renameTile(t)
                    2 -> { prefs.edit().remove("tile_name_"+t.key).apply();refreshTiles() }
                }
            }.show()
    }
    private fun renameTile(t: Tile) {
        val input=LauncherDialogs.input(this,isNight).apply {
            setSingleLine(true)
            inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            filters=arrayOf(android.text.InputFilter.LengthFilter(30))
            setText(prefs.getString("tile_name_"+t.key,"") ?: "")
            hint=automaticTileTitle(t,assignedPackage(t))
            selectAll()
        }
        val dialog=newDialog().setTitle("Nome do card")
            .setMessage("Até 30 caracteres. Deixe vazio para usar o nome automático. Não altera o nome do aplicativo no Android.")
            .setView(input).setPositiveButton("Salvar",null).setNegativeButton("Cancelar",null).create()
        dialog.setOnShowListener { dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val name=input.text.toString().trim()
            if(name.any { Character.isISOControl(it) })input.error="Use um nome em uma linha"
            else {
                val e=prefs.edit()
                if(name.isEmpty())e.remove("tile_name_"+t.key) else e.putString("tile_name_"+t.key,name)
                e.apply();refreshTiles();dialog.dismiss()
            }
        } }
        dialog.show()
    }

    private fun tileIcon(t: Tile, pkg: String?): Drawable {
        if (prefs.getBoolean("ui_app_icons", false)) iconFor(pkg)?.let { return it }
        return OemSymbol(if (pkg == APPS) "apps" else t.key, colAccent)
    }

    private fun activateTile(t: Tile) {
        val pkg = assignedPackage(t)
        when {
            pkg == APPS -> showDrawer()
            pkg == null -> pickApp(t, false)
            else -> if (!launchPackage(pkg)) pickApp(t, false)
        }
    }

    private fun dockItem(t: Tile): View {
        val pkg = assignedPackage(t)
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = pressable(Color.TRANSPARENT, colRipple, dp(24).toFloat())
            contentDescription = tileTitle(t, pkg)
            addView(ImageView(this@MainActivity).apply {
                setImageDrawable(tileIcon(t, pkg))
                scaleType = ImageView.ScaleType.FIT_CENTER
            }, LinearLayout.LayoutParams(dp(30), dp(30)))
            if (prefs.getBoolean("ui_dock_labels", true)) addView(label(tileTitle(t, pkg), 11f, colMuted).apply {
                maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
            setOnClickListener { activateTile(t) }
            setOnLongClickListener { showTileOptions(t); true }
        }
    }

    private fun shortcutCard(t: Tile): View {
        val pkg = assignedPackage(t)
        return card().apply {
            setPadding(dp(8), dp(8), dp(8), dp(8))
            addView(View(this@MainActivity), LinearLayout.LayoutParams(1, 0, 1f))
            addView(ImageView(this@MainActivity).apply {
                setImageDrawable(tileIcon(t, pkg))
                scaleType = ImageView.ScaleType.FIT_CENTER
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(colIconBg) }
                setPadding(dp(13), dp(13), dp(13), dp(13))
            }, LinearLayout.LayoutParams(dp(72), dp(72)))
            addView(label(tileTitle(t, pkg), 18f, colText).apply {
                maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
            addView(View(this@MainActivity), LinearLayout.LayoutParams(1, 0, 1f))
            setOnClickListener { activateTile(t) }
            setOnLongClickListener { showTileOptions(t); true }
        }
    }

    // ------------------------------------------------------------------ gaveta de apps

    private fun buildDrawer() {
        drawerView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(28), dp(34), dp(28), dp(12))
            visibility = View.GONE
        }

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        bar.addView(TextView(this).apply {
            text = "Voltar"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setTextColor(colText)
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(12), dp(24), dp(12))
            background = cardBg(dp(14).toFloat())
            isClickable = true
            setOnClickListener { showHome() }
        })
        bar.addView(TextView(this).apply {
            text = "Todos os apps"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
            setTextColor(colText)
            setPadding(dp(20), 0, 0, 0)
        })
        drawerView.addView(bar, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })

        drawerGrid = GridView(this).apply {
            numColumns = GridView.AUTO_FIT
            columnWidth = dp(150)
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            verticalSpacing = dp(10)
            horizontalSpacing = dp(10)
            selector = ColorDrawable(Color.TRANSPARENT)
            setOnItemClickListener { _, _, position, _ ->
                val a = adapter as? AppAdapter
                a?.let { launchPackage(it.apps[position].pkg) }
            }
        }
        drawerView.addView(drawerGrid, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    private inner class AppAdapter(val apps: List<AppEntry>) : BaseAdapter() {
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
                img.setImageDrawable(packageManager.getApplicationIcon(app.pkg))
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

    private fun showDrawer() {
        drawerGrid.adapter = AppAdapter(loadApps(false))
        homeView.visibility = View.GONE
        floatingMenu.visibility = View.GONE
        drawerView.visibility = View.VISIBLE
    }

    private fun showHome() {
        drawerView.visibility = View.GONE
        homeView.visibility = View.VISIBLE
        floatingMenu.visibility = View.VISIBLE
    }

    // ------------------------------------------------------------------ apps

    private fun loadApps(showAll: Boolean): List<AppEntry> {
        val pm = packageManager
        val list: List<AppEntry> = try {
            if (!showAll) {
                val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                pm.queryIntentActivities(i, 0).map {
                    AppEntry(it.loadLabel(pm).toString(), it.activityInfo.packageName)
                }
            } else {
                pm.getInstalledPackages(PackageManager.GET_ACTIVITIES)
                    .filter { p -> p.activities?.any { it.exported } == true }
                    .map { p -> AppEntry(p.applicationInfo?.loadLabel(pm)?.toString() ?: p.packageName, p.packageName) }
            }
        } catch (e: Exception) {
            Toast.makeText(this, "Não consegui listar os apps: " + e.message, Toast.LENGTH_LONG).show()
            emptyList()
        }
        return list
            .filter { it.pkg != packageName }
            .distinctBy { it.pkg }
            .sortedBy { it.label.lowercase() }
    }

    /** Abre um app pelo pacote. Tenta o ícone normal, depois qualquer tela MAIN, depois a primeira tela exportada. */
    private fun launchPackage(pkg: String): Boolean {
        if (pkg == APPS) {
            showDrawer()
            return true
        }
        val pm = packageManager
        var intent: Intent? = pm.getLaunchIntentForPackage(pkg)

        if (intent == null) {
            val ri = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).setPackage(pkg), 0).firstOrNull()
            if (ri != null) {
                intent = Intent(Intent.ACTION_MAIN).setClassName(pkg, ri.activityInfo.name)
            }
        }
        if (intent == null) {
            try {
                val info = pm.getPackageInfo(pkg, PackageManager.GET_ACTIVITIES)
                val act = info.activities?.firstOrNull { it.exported }
                if (act != null) intent = Intent().setClassName(pkg, act.name)
            } catch (e: Exception) {
            }
        }
        if (intent == null) {
            Toast.makeText(this, "Não achei uma tela para abrir em $pkg", Toast.LENGTH_LONG).show()
            return false
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            startActivity(intent)
            true
        } catch (e: Exception) {
            Toast.makeText(this, "Falhou ao abrir $pkg: " + e.message, Toast.LENGTH_LONG).show()
            false
        }
    }

    private fun saveTile(t: Tile, pkg: String) {
        prefs.edit().putString("tile_" + t.key, pkg).apply()
        refreshTiles()
    }

    private fun pickApp(t: Tile, showAll: Boolean) {
        val apps = listOf(AppEntry("Todos os apps (gaveta)", APPS)) + loadApps(showAll)
        val names = apps.map { if (it.pkg == APPS) it.label else it.label + "   (" + it.pkg + ")" }.toTypedArray()
        newDialog()
            .setTitle("Escolher app para " + t.label)
            .setItems(names) { _, i -> saveTile(t, apps[i].pkg) }
            .setPositiveButton("Digitar pacote") { _, _ -> typePackage(t) }
            .setNeutralButton(if (showAll) "Só com ícone" else "Todos os pacotes") { _, _ -> pickApp(t, !showAll) }
            .setNegativeButton("Limpar") { _, _ -> saveTile(t, "") }
            .show()
    }

    private fun typePackage(t: Tile) {
        val input = LauncherDialogs.input(this, isNight).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            hint = "ex.: com.hcn.autoradio"
            setSingleLine()
        }
        newDialog()
            .setTitle("Pacote para " + t.label)
            .setView(input)
            .setPositiveButton("Salvar") { _, _ ->
                val p = input.text.toString().trim()
                if (p.isNotEmpty()) saveTile(t, p)
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    // ------------------------------------------------------------------ localização

    private fun hasLocationPermission() =
        checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private val locListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            handleLocation(location)
        }

        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}

        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {
        }
    }

    private fun startLocation() {
        if (!hasLocationPermission() || locationActive) return
        val lm = getSystemService(LOCATION_SERVICE) as LocationManager
        try {
            val providers = lm.allProviders
            if (providers.contains(LocationManager.GPS_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, locListener)
            }
            if (providers.contains(LocationManager.NETWORK_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 10000L, 0f, locListener)
            }
            locationActive = true
            for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)) {
                val l = lm.getLastKnownLocation(p)
                val cur = anyLoc
                if (l != null && (cur == null || l.time > cur.time)) anyLoc = l
            }
        } catch (e: SecurityException) {
        } catch (e: IllegalArgumentException) {
        }
    }

    private fun stopLocation() {
        if (!locationActive) return
        try {
            (getSystemService(LOCATION_SERVICE) as LocationManager).removeUpdates(locListener)
        } catch (e: Exception) {
        }
        locationActive = false
    }

    private fun gpsFixFresh(): Boolean =
        lastGpsFixAt != 0L && SystemClock.elapsedRealtime() - lastGpsFixAt < 10_000L

    private fun handleLocation(loc: Location) {
        if (loc.provider == LocationManager.GPS_PROVIDER) {
            gpsLoc = loc
            lastGpsFixAt = SystemClock.elapsedRealtime()
            anyLoc = loc
        } else if (!gpsFixFresh()) {
            anyLoc = loc
        }
        maybeFetchWeather()
        maybeGeocode()
        updateGpsViews()
    }

    private fun compass(deg: Float): String {
        val dirs = arrayOf("N", "NE", "L", "SE", "S", "SO", "O", "NO")
        return dirs[((deg + 22.5f) / 45f).toInt() % 8]
    }

    private fun updateGpsViews() {
        (tvSpeed as? SpeedPlateView)?.limit = LauncherSpeedSettings.limit(this)
        (tvSpeed as? SpeedPlateView)?.limitMode = LauncherSpeedSettings.mode(this)
        val fresh = gpsFixFresh()
        val g = gpsLoc
        val speed = if (fresh && g != null && g.hasSpeed()) g.speed * 3.6f else -1f
        tvSpeed.text = if(speed >= 0f) speed.roundToInt().toString() else "--"
        if (::extras.isInitialized) {
            extras.sample(speed, fresh && speed >= 0f)
            (tvSpeed as? SpeedPlateView)?.exceeded = extras.speedColor(Color.BLACK) != Color.BLACK
        }

        if (fresh && g != null && g.hasAltitude()) {
            tvAlt.text = g.altitude.roundToInt().toString()
            tvAltLabel.text = "altitude (m)"
        } else {
            tvAlt.text = "--"
            tvAltLabel.text = when {
                !hasLocationPermission() -> "sem permissão (toque)"
                gpsEnabled() -> "procurando GPS"
                else -> "GPS sem sinal"
            }
        }

        tvCity.text = when {
            cityText != null -> cityText
            !hasLocationPermission() -> "Sem localização"
            else -> "Localizando..."
        }
    }

    private fun gpsEnabled(): Boolean = try {
        (getSystemService(LOCATION_SERVICE) as LocationManager).isProviderEnabled(LocationManager.GPS_PROVIDER)
    } catch (e: Exception) {
        false
    }

    // ------------------------------------------------------------------ endereço

    private fun maybeGeocode() {
        val a = anyLoc ?: return
        val now = SystemClock.elapsedRealtime()
        val last = lastGeoLoc
        val moved = last == null || a.distanceTo(last) > 150f
        if (geoLoading || !moved || (lastGeoAt != 0L && now - lastGeoAt < 60_000L)) return
        geoLoading = true
        lastGeoLoc = a
        lastGeoAt = now
        Thread {
            val city = lookupCity(a.latitude, a.longitude)
            runOnUiThread {
                geoLoading = false
                if (city != null) {
                    cityText = city
                    cachedCity = city
                }
                updateGpsViews()
            }
        }.start()
    }

    private fun lookupCity(lat: Double, lon: Double): String? {
        try {
            if (Geocoder.isPresent()) {
                @Suppress("DEPRECATION")
                val a = Geocoder(this, Locale("pt", "BR")).getFromLocation(lat, lon, 1)?.firstOrNull()
                val c = a?.locality ?: a?.subAdminArea
                if (!c.isNullOrEmpty()) return c
            }
        } catch (e: Exception) {
        }
        // Plano B: OpenStreetMap (uso leve, uma consulta por minuto no máximo)
        try {
            val url = URL(
                String.format(
                    Locale.US,
                    "https://nominatim.openstreetmap.org/reverse?format=jsonv2&lat=%.5f&lon=%.5f&zoom=12&accept-language=pt-BR",
                    lat, lon
                )
            )
            val ad = JSONObject(httpGet(url)).getJSONObject("address")
            return listOf("city", "town", "village", "municipality")
                .map { ad.optString(it) }.firstOrNull { it.isNotEmpty() }
        } catch (e: Exception) {
        }
        return null
    }

    private fun httpGet(url: URL): String {
        val conn = url.openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 8000
            conn.readTimeout = 8000
            conn.setRequestProperty("User-Agent", "CarLauncher/0.8 (uso pessoal)")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    // ------------------------------------------------------------------ tempo

    private fun maybeFetchWeather() {
        val a = anyLoc ?: return
        val now = SystemClock.elapsedRealtime()
        val stale = weatherAt == 0L || now - weatherAt > (if (weatherFailed) 60_000L else 20 * 60_000L)
        if (weatherLoading || !stale) return
        if (weatherFailed && weatherAt != 0L && now - weatherAt < 60_000L) return
        weatherLoading = true
        Thread {
            val w = requestWeather(a.latitude, a.longitude)
            runOnUiThread {
                weatherLoading = false
                weatherAt = SystemClock.elapsedRealtime()
                if (w != null) {
                    weather = w
                    weatherFailed = false
                    cachedWeather = w
                    cachedWeatherAt = weatherAt
                    if (w.sunriseMin in 0 until w.sunsetMin) {
                        prefs.edit().putInt("sun_rise_min", w.sunriseMin).putInt("sun_set_min", w.sunsetMin).apply()
                    }
                } else {
                    weatherFailed = true
                }
                updateWeatherViews()
            }
        }.start()
        updateWeatherViews()
    }

    private fun requestWeather(lat: Double, lon: Double): Weather? {
        return try {
            val url = URL(
                String.format(
                    Locale.US,
                    "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f" +
                            "&current=temperature_2m,weather_code" +
                            "&daily=temperature_2m_max,temperature_2m_min,sunrise,sunset" +
                            "&timezone=auto&forecast_days=1",
                    lat, lon
                )
            )
            val root = JSONObject(httpGet(url))
            val cur = root.getJSONObject("current")
            val daily = root.getJSONObject("daily")
            Weather(
                cur.getDouble("temperature_2m"),
                cur.getInt("weather_code"),
                daily.getJSONArray("temperature_2m_min").getDouble(0),
                daily.getJSONArray("temperature_2m_max").getDouble(0),
                minutesOf(daily.optJSONArray("sunrise")?.optString(0) ?: ""),
                minutesOf(daily.optJSONArray("sunset")?.optString(0) ?: "")
            )
        } catch (e: Exception) {
            null
        }
    }

    private fun weatherKind(code: Int): Int = when (code) {
        0 -> 0
        1, 2 -> 1
        3 -> 2
        45, 48 -> 5
        in 51..67 -> 3
        in 71..77 -> 2
        in 80..82 -> 3
        85, 86 -> 2
        95, 96, 99 -> 4
        else -> 6
    }

    private fun weatherText(code: Int): String = when (code) {
        0 -> "Céu limpo"
        1 -> "Predomínio de sol"
        2 -> "Parcialmente nublado"
        3 -> "Nublado"
        45, 48 -> "Neblina"
        51, 53, 55, 56, 57 -> "Garoa"
        61, 80 -> "Chuva fraca"
        63, 81 -> "Chuva"
        65, 82 -> "Chuva forte"
        66, 67 -> "Chuva congelante"
        71, 73, 75, 77, 85, 86 -> "Neve"
        95 -> "Trovoada"
        96, 99 -> "Trovoada com granizo"
        else -> "Tempo variável"
    }

    private fun updateWeatherViews() {
        val w = weather
        if (w == null) {
            weatherIcon.kind = 6
            tvTemp.text = "--°"
            tvCond.text = when {
                anyLoc == null -> "Aguardando localização"
                weatherFailed -> "Sem internet para a previsão"
                else -> "Buscando previsão..."
            }
        } else {
            weatherIcon.kind = weatherKind(w.code)
            tvTemp.text = w.temp.roundToInt().toString() + "°"
            tvCond.text = weatherText(w.code)
        }
    }

    // ------------------------------------------------------------------ mídia (tocando agora)

    private fun buildMediaWidget(): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(8), dp(8), dp(8))
            background = GradientDrawable().apply {
                setColor(colMedia)
                cornerRadius = dp(24).toFloat()
                if (!isNight) setStroke(dp(1).coerceAtLeast(1), colBorder)
            }
        }
        mediaArt = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setImageDrawable(OemSymbol("music", colAccent))
            background = GradientDrawable().apply {
                setColor(colIconBg)
                cornerRadius = dp(10).toFloat()
            }
            clipToOutline = true
            outlineProvider = ViewOutlineProvider.BACKGROUND
        }
        box.addView(mediaArt, LinearLayout.LayoutParams(dp(50), dp(50)))

        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), 0, dp(6), 0)
            isClickable = true
            setOnClickListener { mediaTextClick() }
            setOnLongClickListener {
                openNotificationAccessSettings()
                true
            }
        }
        tvMediaTitle = label("Nada tocando", 16f, colText, bold = true).apply {
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.MARQUEE
            marqueeRepeatLimit = -1
            isSelected = true
            isHorizontalFadingEdgeEnabled = true
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
        }
        tvMediaSub = label("", 13f, colMuted).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.START
        }
        texts.addView(tvMediaTitle, LinearLayout.LayoutParams(-1, -2))
        texts.addView(tvMediaSub, LinearLayout.LayoutParams(-1, -2))
        box.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))

        val prev = MediaButtonView(this, 0)
        btnPlay = MediaButtonView(this, 1)
        val next = MediaButtonView(this, 3)
        for ((view, kind) in listOf(prev to 0, btnPlay to 1, next to 3)) {
            view.glyphColor = colText
            view.accentColor = colAccent
            view.background = pressable(Color.TRANSPARENT, colRipple, dp(23).toFloat())
            view.isClickable = true
            view.setOnClickListener { mediaAction(kind) }
            box.addView(view, LinearLayout.LayoutParams(dp(46), dp(46)).apply { leftMargin = dp(2) })
        }
        val brightness=LauncherBrightnessBar(this) { isNight }
        return LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL
            addView(brightness,LinearLayout.LayoutParams(-1,-2))
            addView(box,LinearLayout.LayoutParams(-1,-2))
        }
    }

    private val controllerCallback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) {
            updateMediaViews()
        }

        override fun onMetadataChanged(metadata: MediaMetadata?) {
            updateMediaViews()
        }
    }

    private fun notificationAccessEnabled(): Boolean {
        val flat = Settings.Secure.getString(contentResolver, "enabled_notification_listeners") ?: return false
        return flat.contains(packageName)
    }

    private fun openNotificationAccessSettings() {
        try {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            Toast.makeText(
                this,
                "Esta central não tem a tela de acesso a notificações. Os botões ainda enviam teclas de mídia.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun pollSessions() {
        if (!notificationAccessEnabled()) {
            pickController(null)
            return
        }
        try {
            val msm = getSystemService(MEDIA_SESSION_SERVICE) as MediaSessionManager
            pickController(msm.getActiveSessions(ComponentName(this, MediaListener::class.java)))
        } catch (e: SecurityException) {
            pickController(null)
        } catch (e: Exception) {
        }
    }

    private fun pickController(list: List<MediaController>?) {
        val chosen = list?.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
            ?: list?.firstOrNull()
        if (chosen?.sessionToken != controller?.sessionToken) {
            try {
                controller?.unregisterCallback(controllerCallback)
            } catch (e: Exception) {
            }
            controller = chosen
            try {
                chosen?.registerCallback(controllerCallback)
            } catch (e: Exception) {
            }
        }
        updateMediaViews()
    }

    private fun stopMedia() {
        try {
            controller?.unregisterCallback(controllerCallback)
        } catch (e: Exception) {
        }
        controller = null
    }

    private fun updateMediaViews() {
        val c = controller
        if (c == null) {
            tvMediaTitle.text = "Nada tocando"
            tvMediaSub.text = if (notificationAccessEnabled()) "toque para abrir a Música" else "toque para ativar o controle de mídia"
            btnPlay.kind = 1
            if (lastMediaKey != "") {
                mediaArt.setImageDrawable(OemSymbol("music", colAccent))
                lastMediaKey = ""
            }
            return
        }
        val md = c.metadata
        val app = appLabel(c.packageName) ?: c.packageName
        val title = md?.getString(MediaMetadata.METADATA_KEY_TITLE)
        val artist = md?.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: md?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
        tvMediaTitle.text = title ?: app
        tvMediaSub.text = if (artist != null) "$artist  ·  $app" else app
        btnPlay.kind = if (c.playbackState?.state == PlaybackState.STATE_PLAYING) 2 else 1

        val key = c.packageName + "|" + (title ?: "")
        if (key != lastMediaKey) {
            lastMediaKey = key
            val bmp = md?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: md?.getBitmap(MediaMetadata.METADATA_KEY_ART)
            if (bmp != null) mediaArt.setImageBitmap(bmp) else mediaArt.setImageDrawable(iconFor(c.packageName) ?: OemSymbol("music", colAccent))
        }
    }

    private fun mediaTextClick() {
        val c = controller
        when {
            c != null -> launchPackage(c.packageName)
            !notificationAccessEnabled() -> openNotificationAccessSettings()
            else -> assignedPackage(tMusic)?.let { launchPackage(it) }
        }
    }

    /** 0 anterior, 1/2 tocar-pausar, 3 próxima. Usa a sessão de mídia; se não houver, manda a tecla de mídia. */
    private fun mediaAction(kind: Int) {
        val c = controller
        if (c != null) {
            try {
                val tc = c.transportControls
                when (kind) {
                    0 -> tc.skipToPrevious()
                    3 -> tc.skipToNext()
                    else -> if (c.playbackState?.state == PlaybackState.STATE_PLAYING) tc.pause() else tc.play()
                }
                return
            } catch (e: Exception) {
            }
        }
        val code = when (kind) {
            0 -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            3 -> KeyEvent.KEYCODE_MEDIA_NEXT
            else -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
        }
        val am = getSystemService(AUDIO_SERVICE) as AudioManager
        val now = SystemClock.uptimeMillis()
        am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0))
        am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0))
    }

    // ------------------------------------------------------------------ menu e diagnóstico

    private fun showMenu() {
        val groups = arrayOf("Aparência", "Radares e sons", "Viagem e personalização", "Dados e backup", "Sistema e diagnóstico")
        newDialog().setTitle("FS-Launcher").setItems(groups) { _, index ->
            when(index) {
                0 -> showAppearance()
                1 -> radarUi.showMenu()
                2 -> extras.showSettings()
                3 -> showBackupMenu()
                4 -> showSystemMenu()
            }
        }.show()
    }
    private fun showBackupMenu() {
        newDialog().setTitle("Dados e backup").setItems(arrayOf("Exportar backup", "Restaurar backup")) { _, index ->
            if(index == 0) exportBackup() else importBackup()
        }.show()
    }
    private fun showSystemMenu() {
        val entries = listOf<Pair<String, () -> Unit>>(
            "Diagnóstico da central" to { showDiagnostics() },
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
    private fun showErrorLog() {
        val view=TextView(this).apply {
            text=LauncherErrorLog.read(this@MainActivity)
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

    private fun chooseSpeedLimit() {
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

    private fun chooseManualLimit() {
        val input = LauncherDialogs.input(this, isNight).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(LauncherSpeedSettings.manualLimit(this@MainActivity).let { if (it > 0) it.toString() else "" })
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

    private fun openDateSettings() {
        try {
            startActivity(Intent(Settings.ACTION_DATE_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            toast("Esta central não oferece a tela de data e hora.")
        }
    }

    private fun openDefaultHomeSettings() {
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

    private fun openAppDetails() {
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

    private fun openAndroidSettings() {
        try {
            startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            Toast.makeText(this, "Não achei as configurações do Android", Toast.LENGTH_SHORT).show()
        }
    }

    private fun sysProp(key: String): String = try {
        val c = Class.forName("android.os.SystemProperties")
        val m = c.getMethod("get", String::class.java, String::class.java)
        (m.invoke(null, key, "") as String).ifEmpty { "-" }
    } catch (e: Exception) {
        "?"
    }

    private fun showDiagnostics() {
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
            val lm = getSystemService(LOCATION_SERVICE) as LocationManager
            val gps = lm.allProviders.contains(LocationManager.GPS_PROVIDER) &&
                    lm.isProviderEnabled(LocationManager.GPS_PROVIDER)
            sb.append(", GPS ${if (gps) "ligado" else "indisponível"}")
        } catch (e: Exception) {
            sb.append(", erro ao ler provedores")
        }
        sb.append(", fix recente: ${if (gpsFixFresh()) "sim" else "não"}\n")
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
                val msm = getSystemService(MEDIA_SESSION_SERVICE) as MediaSessionManager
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

    // ------------------------------------------------------------------ utilidades

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

    private var loadedTypeface: Typeface? = null
    private fun selectedTypeface(): Typeface {
        loadedTypeface?.let { return it }
        val slot = prefs.getString("ui_font", "system") ?: "system"
        val file = java.io.File(filesDir, "launcher_fonts/$slot.ttf")
        val face = try {
            if (slot != "system" && file.isFile) Typeface.createFromFile(file) else Typeface.SANS_SERIF
        } catch (e: Exception) { Typeface.SANS_SERIF }
        loadedTypeface = face
        return face
    }

    private fun label(text: String, sp: Float, color: Int, light: Boolean = false, bold: Boolean = false): TextView =
        TextView(this).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp * prefs.getFloat("ui_scale", 1f))
            setTextColor(color)
            gravity = Gravity.CENTER
            includeFontPadding = false
            val weight = prefs.getInt("ui_weight", 400)
            typeface = if (Build.VERSION.SDK_INT >= 28) Typeface.create(selectedTypeface(), weight, false)
            else Typeface.create(selectedTypeface(), if (weight >= 600) Typeface.BOLD else Typeface.NORMAL)
        }

    private fun applyTypography(view: View) {
        if (view is TextView) {
            val weight = prefs.getInt("ui_weight", 400)
            view.typeface = if (Build.VERSION.SDK_INT >= 28) Typeface.create(selectedTypeface(), weight, false)
            else Typeface.create(selectedTypeface(), if (weight >= 600) Typeface.BOLD else Typeface.NORMAL)
        }
        if (view is ViewGroup) for (i in 0 until view.childCount) applyTypography(view.getChildAt(i))
    }

    private fun showAppearance() {
        val names = arrayOf("Tema claro/escuro", "Fonte", "Peso da fonte", "Tamanho dos textos", "Ícones e informações", "Escurecimento extra")
        newDialog().setTitle("Aparência").setItems(names) { _, i ->
            when (i) {
                5 -> nightDimmer.showSettings()
                0 -> showThemeChooser()
                1 -> showFontChoices()
                2 -> newDialog().setTitle("Peso da fonte")
                    .setItems(arrayOf("Regular", "Médio", "Negrito")) { _, choice ->
                        prefs.edit().putInt("ui_weight", intArrayOf(400, 500, 700)[choice]).apply(); recreate()
                    }.show()
                3 -> newDialog().setTitle("Tamanho dos textos")
                    .setItems(arrayOf("Compacto", "Padrão", "Grande")) { _, choice ->
                        prefs.edit().putFloat("ui_scale", floatArrayOf(0.9f, 1f, 1.1f)[choice]).apply(); recreate()
                    }.show()
                4 -> {
                    val keys = arrayOf("ui_app_icons", "ui_dock_labels")
                    val checked = booleanArrayOf(prefs.getBoolean(keys[0], false), prefs.getBoolean(keys[1], true))
                    newDialog().setTitle("Ícones e informações")
                        .setMultiChoiceItems(arrayOf("Usar ícones dos apps", "Nomes no dock"), checked) { _, index, enabled ->
                            checked[index] = enabled
                        }.setPositiveButton("Aplicar") { _, _ ->
                            val edit = prefs.edit()
                            keys.forEachIndexed { index, key -> edit.putBoolean(key, checked[index]) }
                            edit.apply(); recreate()
                        }.setNegativeButton("Cancelar", null).show()
                }
            }
        }.show()
    }

    private val fontSlots = arrayOf("google", "samsung", "custom")
    private fun fontFile(slot: String) = java.io.File(filesDir, "launcher_fonts/$slot.ttf")

    private fun showFontChoices() {
        val names = arrayOf("Padrão do Android", "Google Sans", "Samsung Sans", "Fonte personalizada")
        val labels = names.mapIndexed { index, name ->
            if (index == 0 || fontFile(fontSlots[index - 1]).isFile) name else "$name — importar arquivo"
        }.toTypedArray()
        newDialog().setTitle("Escolher fonte").setItems(labels) { _, index ->
            if (index == 0) { prefs.edit().putString("ui_font", "system").apply(); recreate() }
            else {
                val slot = fontSlots[index - 1]
                if (fontFile(slot).isFile) {
                    newDialog().setTitle(names[index]).setItems(arrayOf("Usar fonte", "Substituir arquivo")) { _, choice ->
                        if (choice == 0) { prefs.edit().putString("ui_font", slot).apply(); recreate() }
                        else pickFont(index - 1)
                    }.show()
                } else pickFont(index - 1)
            }
        }.show()
    }

    private fun pickFont(index: Int) {
        try {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE); type = "*/*"
            }, 720 + index)
        } catch (e: Exception) { toast("O sistema não oferece um seletor de arquivos.") }
    }

    private fun exportBackup() {
        try {
            startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE); type = "application/json"
                putExtra(Intent.EXTRA_TITLE, "launcher-backup.json")
            }, 710)
        } catch (e: Exception) { toast("O sistema não oferece um seletor para salvar arquivos.") }
    }

    private fun importBackup() {
        try {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE); type = "*/*"
            }, 711)
        } catch (e: Exception) { toast("O sistema não oferece um seletor de arquivos.") }
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    private fun readLimited(uri: Uri, limit: Int): ByteArray {
        return contentResolver.openInputStream(uri)?.use { input ->
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                require(output.size() + count <= limit) { "Arquivo maior que o limite permitido." }
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        } ?: error("Não foi possível abrir o arquivo.")
    }

    private fun backupBytes(): ByteArray {
        val values = JSONObject()
        allTiles.forEach { t -> val key = "tile_" + t.key; if (prefs.contains(key)) values.put(key, prefs.getString(key, "")) }
        allTiles.forEach { t ->
            val key="tile_name_"+t.key
            if(prefs.contains(key))values.put(key,prefs.getString(key,""))
        }
        values.put("ui_font", prefs.getString("ui_font", "system"))
        values.put("ui_weight", prefs.getInt("ui_weight", 400))
        values.put("ui_scale", prefs.getFloat("ui_scale", 1f).toDouble())
        values.put("ui_app_icons", prefs.getBoolean("ui_app_icons", false))
        values.put("ui_dock_labels", prefs.getBoolean("ui_dock_labels", true))
        values.put("ui_altitude", prefs.getBoolean("ui_altitude", true))
        values.put("ui_theme_mode", themeMode())
        val fonts = JSONObject()
        fontSlots.forEach { slot ->
            val file = fontFile(slot)
            if (file.isFile) fonts.put(slot, android.util.Base64.encodeToString(file.readBytes(), android.util.Base64.NO_WRAP))
        }
        return JSONObject().put("format", "com.fabio.carlauncher.backup").put("version", 3)
            .put("settings", values).put("fonts", fonts)
            .put("modules", LauncherDataBackup.export(this, extras))
            .toString().toByteArray(Charsets.UTF_8)
    }

    private fun restoreBackup(bytes: ByteArray) {
        require(!LauncherRadarService.running && !LauncherTripService.live) { "Pare os monitores de radar e viagem antes de restaurar." }
        LauncherDataBackup.validate(this, extras, JSONObject(String(bytes, Charsets.UTF_8)))
        val liveWallpaper=java.io.File(filesDir,"launcher-wallpaper.jpg")
        val recoveryWallpaper=java.io.File(filesDir,"before-restore-wallpaper.jpg")
        val hadWallpaper=liveWallpaper.isFile
        val wasWallpaperEnabled=extras.prefs.getBoolean("wall_enabled",false)
        if(hadWallpaper)liveWallpaper.copyTo(recoveryWallpaper,overwrite=true)
        else if(recoveryWallpaper.exists())require(recoveryWallpaper.delete()) { "Falha ao preparar recuperação" }
        val previous = backupBytes()
        java.io.File(filesDir, "before-restore.json").writeBytes(previous)
        try {
            restoreBackupValidated(bytes)
        } catch (failure: Exception) {
            try {
                restoreBackupValidated(previous)
                if(hadWallpaper)recoveryWallpaper.copyTo(liveWallpaper,overwrite=true)
                else if(liveWallpaper.exists())require(liveWallpaper.delete())
                require(extras.prefs.edit().putBoolean("wall_enabled",wasWallpaperEnabled).commit())
                extras.reloadWallpaper()
            } catch (rollback: Exception) {
                throw IllegalStateException("Falha ao restaurar e reverter. Cópia anterior em before-restore.json. ${rollback.message}", failure)
            }
            LauncherErrorLog.record(this,"Restauração do backup",failure)
            throw failure
        }
        toast("Backup restaurado. Monitores continuam parados.")
        recreate()
    }

    private fun restoreBackupValidated(bytes: ByteArray) {
        val root = JSONObject(String(bytes, Charsets.UTF_8))
        require(root.getString("format") == "com.fabio.carlauncher.backup" && root.getInt("version") in listOf(1, 2, 3)) { "Formato de backup incompatível." }
        val settings = root.getJSONObject("settings")
        val restoredNames=mutableMapOf<String,String>()
        allTiles.forEach { tile ->
            val key="tile_name_"+tile.key
            if(settings.has(key)) {
                val name=settings.get(key)
                require(name is String && name.length <= 30 && name.none { Character.isISOControl(it) }) { "Nome de card inválido" }
                if(name.isNotBlank())restoredNames[key]=name.trim()
            }
        }
        val slot = settings.getString("ui_font")
        require(slot == "system" || slot in fontSlots) { "Fonte inválida." }
        val weight = settings.getInt("ui_weight")
        val scale = settings.getDouble("ui_scale").toFloat()
        require(weight in listOf(400, 500, 700) && scale.isFinite() && scale in 0.8f..1.2f) { "Tipografia inválida." }
        val themeMode = if (settings.has("ui_theme_mode")) settings.getString("ui_theme_mode") else null
        require(themeMode == null || themeMode in listOf("auto", "day", "night")) { "Tema inválido." }
        val fonts = root.getJSONObject("fonts")
        val staged = mutableMapOf<String, ByteArray>()
        val testFile = java.io.File(cacheDir, "font-validation.tmp")
        try {
            fontSlots.forEach { name ->
                if (fonts.has(name)) {
                    val data = android.util.Base64.decode(fonts.getString(name), android.util.Base64.DEFAULT)
                    require(data.isNotEmpty() && data.size <= 4 * 1024 * 1024) { "Fonte excede 4 MB." }
                    testFile.writeBytes(data); Typeface.createFromFile(testFile)
                    staged[name] = data
                }
            }
        } finally { testFile.delete() }
        require(slot == "system" || staged.containsKey(slot)) { "Backup não contém a fonte selecionada." }
        val edit = prefs.edit()
        allTiles.forEach { tile ->
            val nameKey="tile_name_"+tile.key
            val name=restoredNames[nameKey]
            if(name==null)edit.remove(nameKey) else edit.putString(nameKey,name)
        }
        allTiles.forEach { tile ->
            val key = "tile_" + tile.key
            if (settings.has(key)) {
                val value = settings.get(key)
                require(value is String && value.length <= 255) { "Atalho inválido." }
                edit.putString(key, value)
            } else edit.remove(key)
        }
        arrayOf("ui_app_icons", "ui_dock_labels", "ui_altitude").forEach { key ->
            val value = settings.get(key)
            require(value is Boolean) { "Configuração inválida." }
            edit.putBoolean(key, value)
        }
        if (themeMode != null) edit.putString("ui_theme_mode", themeMode)
        // Preserve the previous state before applying a validated backup.
        // Recovery snapshot is written once by restoreBackup().
        staged.forEach { (name, data) ->
            val file = fontFile(name); file.parentFile?.mkdirs(); file.writeBytes(data)
        }
        require(edit.putString("ui_font", slot).putInt("ui_weight", weight).putFloat("ui_scale", scale).commit()) { "Falha ao gravar configurações." }
        LauncherDataBackup.restore(this, extras, root)
        // Success feedback is handled only after all modules were restored.
    }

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

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        background = cardBg(dp(22).toFloat())
        isClickable = true
    }

    private fun cardBg(radius: Float): StateListDrawable {
        fun shape(top: Int, bottom: Int) =
            GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(top, bottom)).apply {
                cornerRadius = radius
                setStroke(dp(1).coerceAtLeast(1), colBorder)
            }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), shape(colPressTop, colPressBottom))
            addState(intArrayOf(), shape(colTop, colBottom))
        }
    }

    private fun pressable(normal: Int, pressed: Int, radius: Float): StateListDrawable {
        fun shape(color: Int) = GradientDrawable().apply {
            setColor(color)
            cornerRadius = radius
        }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), shape(pressed))
            addState(intArrayOf(), shape(normal))
        }
    }
}


/** Serviço vazio: só existe para o Android liberar a leitura das sessões de mídia ("acesso a notificações"). */
/** Placa de velocidade: fundo branco, aro vermelho; âmbar quando acima do limite configurado. */
class SpeedPlateView(context: Context) : TextView(context) {
    var exceeded = false
        set(value) { if(field != value) { field = value; invalidate() } }
    private val plate = Paint(Paint.ANTI_ALIAS_FLAG)
    private val badge = Paint(Paint.ANTI_ALIAS_FLAG)
    var limit = 0
        set(value) { field = value; invalidate() }
    var limitMode = "manual"
        set(value) { field = value; invalidate() }

    override fun onDraw(canvas: Canvas) {
        val d = resources.displayMetrics.density
        val radius = (minOf(width, height) / 2f - 2.5f * d).coerceAtLeast(0f)
        val speed = text.toString().trim().toIntOrNull()
        val over = speed != null && limit in 20..250 && exceeded
        plate.style = Paint.Style.FILL
        plate.color = if (over) Color.parseColor("#FFB74D") else Color.WHITE
        canvas.drawCircle(width / 2f, height / 2f, radius, plate)
        plate.style = Paint.Style.STROKE
        plate.strokeWidth = 3f * d
        plate.color = Color.parseColor("#D32F2F")
        canvas.drawCircle(width / 2f, height / 2f, radius, plate)

        val badgeStroke = 2f * d
        val inset = badgeStroke / 2f + 1f * d
        val badgeSize = minOf(radius * 0.72f, minOf(width, height).toFloat() - 2f * inset).coerceAtLeast(0f)
        if (badgeSize > 0f) {
            val bounds = RectF(inset, inset, inset + badgeSize, inset + badgeSize)
            val corner = minOf(4f * d, badgeSize * 0.15f)
            badge.style = Paint.Style.FILL
            badge.color = Color.WHITE
            canvas.drawRoundRect(bounds, corner, corner, badge)
            badge.style = Paint.Style.STROKE
            badge.strokeWidth = badgeStroke
            badge.color = when {
                limit !in 20..250 -> Color.parseColor("#94A3B8")
                limitMode == "auto" -> Color.parseColor("#E8A317")
                else -> Color.parseColor("#2F7BD6")
            }
            canvas.drawRoundRect(bounds, corner, corner, badge)
            val hasLimit = limit in 20..250
            val label = if (hasLimit) limit.toString() else "—"
            badge.style = Paint.Style.FILL
            badge.color = Color.parseColor(if (hasLimit) "#111827" else "#64748B")
            badge.typeface = Typeface.create("sans-serif", Typeface.BOLD)
            badge.textAlign = Paint.Align.CENTER
            badge.textSize = badgeSize * 0.48f
            val available = (badgeSize - 2f * (badgeStroke + 2f * d)).coerceAtLeast(0f)
            val textWidth = badge.measureText(label)
            if (textWidth > available && textWidth > 0f) badge.textSize *= available / textWidth
            val metrics = badge.fontMetrics
            val textHeight = metrics.descent - metrics.ascent
            if (textHeight > available && textHeight > 0f) badge.textSize *= available / textHeight
            val fittedMetrics = badge.fontMetrics
            val baseline = bounds.centerY() - (fittedMetrics.ascent + fittedMetrics.descent) / 2f
            canvas.drawText(label, bounds.centerX(), baseline, badge)
        }
        super.onDraw(canvas)
    }
}

/** Ícone do tema: sol, lua ou A dentro de círculo para automático. */
class ThemeModeIcon(context: Context) : View(context) {
    var tint: Int = Color.parseColor("#CBD5E1")
        set(value) { field=value;invalidate() }
    var mode = "auto"
        set(value) {
            field = value
            contentDescription = when (value) {
                "day" -> "Tema claro"
                "night" -> "Tema escuro"
                else -> "Tema automático"
            }
            invalidate()
        }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(canvas: Canvas) {
        // icon-compact-011b
        val size = minOf(width, height).toFloat() * 0.70f
        if (size <= 0f) return
        val save = canvas.save()
        canvas.translate((width - size) / 2f, (height - size) / 2f)
        canvas.scale(size / 100f, size / 100f)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 7f
        paint.strokeCap = Paint.Cap.ROUND
        paint.color = tint
        when (mode) {
            "day" -> {
                paint.style = Paint.Style.FILL
                paint.color = Color.parseColor("#F2A93B")
                canvas.drawCircle(50f, 50f, 17f, paint)
                paint.style = Paint.Style.STROKE
                paint.color = Color.parseColor("#F2A93B")
                for (i in 0 until 8) {
                    val a = Math.toRadians((i * 45).toDouble())
                    canvas.drawLine(
                        50f + 26f * Math.cos(a).toFloat(), 50f + 26f * Math.sin(a).toFloat(),
                        50f + 34f * Math.cos(a).toFloat(), 50f + 34f * Math.sin(a).toFloat(), paint
                    )
                }
            }
            "night" -> {
                paint.style = Paint.Style.FILL
                paint.color = tint
                val moon = Path().apply {
                    addCircle(50f, 50f, 24f, Path.Direction.CW)
                    addCircle(63f, 42f, 20f, Path.Direction.CW)
                    fillType = Path.FillType.EVEN_ODD
                }
                canvas.drawPath(moon, paint)
            }
            else -> {
                canvas.drawCircle(50f, 50f, 32f, paint)
                paint.style = Paint.Style.FILL
                paint.textAlign = Paint.Align.CENTER
                paint.textSize = 38f
                paint.typeface = Typeface.DEFAULT_BOLD
                canvas.drawText("A", 50f, 63f, paint)
            }
        }
        canvas.restoreToCount(save)
    }

}

/** Engrenagem desenhada, no mesmo traço dos demais símbolos. */
class GearIconView(context: Context) : View(context) {
    var tint: Int = Color.parseColor("#CBD5E1")
        set(value) { field=value;invalidate() }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#CBD5E1")
        style = Paint.Style.STROKE
        strokeWidth = 7f
        strokeCap = Paint.Cap.ROUND
    }

    init { contentDescription = "Ajustes" }

    override fun onDraw(canvas: Canvas) {
        // icon-compact-011b
        val size = minOf(width, height).toFloat() * 0.70f
        if (size <= 0f) return
        val save = canvas.save()
        canvas.translate((width - size) / 2f, (height - size) / 2f)
        canvas.scale(size / 100f, size / 100f)
        paint.color = tint
        canvas.drawCircle(50f, 50f, 24f, paint)
        canvas.drawCircle(50f, 50f, 8f, paint)
        for (i in 0 until 8) {
            val n = canvas.save()
            canvas.rotate(i * 45f, 50f, 50f)
            canvas.drawLine(50f, 14f, 50f, 27f, paint)
            canvas.restoreToCount(n)
        }
        canvas.restoreToCount(save)
    }

}

class MediaListener : NotificationListenerService()

/** Botão de mídia desenhado: 0 anterior, 1 tocar, 2 pausar, 3 próxima. */
class MediaButtonView(context: Context, kind: Int) : View(context) {
    var kind: Int = kind
        set(value) {
            field = value
            invalidate()
        }
    var glyphColor: Int = Color.parseColor("#E3E7ED")
    var accentColor: Int = Color.parseColor("#A8C7FA")

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val path = Path()

    override fun onDraw(c: Canvas) {
        val s = min(width, height).toFloat()
        val cx = width / 2f
        val cy = height / 2f
        val u = s * 0.24f
        paint.color = if (kind == 1 || kind == 2) accentColor else glyphColor
        path.reset()
        when (kind) {
            0 -> {
                c.drawRect(cx - u * 1.15f, cy - u, cx - u * 0.8f, cy + u, paint)
                path.moveTo(cx + u * 1.0f, cy - u)
                path.lineTo(cx + u * 1.0f, cy + u)
                path.lineTo(cx - u * 0.55f, cy)
                path.close()
                c.drawPath(path, paint)
            }
            3 -> {
                c.drawRect(cx + u * 0.8f, cy - u, cx + u * 1.15f, cy + u, paint)
                path.moveTo(cx - u * 1.0f, cy - u)
                path.lineTo(cx - u * 1.0f, cy + u)
                path.lineTo(cx + u * 0.55f, cy)
                path.close()
                c.drawPath(path, paint)
            }
            2 -> {
                c.drawRect(cx - u * 0.9f, cy - u * 1.05f, cx - u * 0.3f, cy + u * 1.05f, paint)
                c.drawRect(cx + u * 0.3f, cy - u * 1.05f, cx + u * 0.9f, cy + u * 1.05f, paint)
            }
            else -> {
                path.moveTo(cx - u * 0.7f, cy - u * 1.1f)
                path.lineTo(cx - u * 0.7f, cy + u * 1.1f)
                path.lineTo(cx + u * 1.1f, cy)
                path.close()
                c.drawPath(path, paint)
            }
        }
    }
}

/**
 * Ícone de tempo desenhado, com cores para tema escuro e claro.
 * kind: 0 sol, 1 parcialmente nublado, 2 nublado, 3 chuva, 4 tempestade, 5 neblina, 6 sem dado.
 */
class WeatherGlyphView(context: Context) : View(context) {
    var kind: Int = 6
        set(value) {
            field = value
            invalidate()
        }
    var night: Boolean = true
        set(value) {
            field = value
            invalidate()
        }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val bolt = Path()

    private fun sunColor() = if (night) Color.parseColor("#F2A93B") else Color.parseColor("#E8960C")
    private fun cloudColor() = if (night) Color.parseColor("#C9D1DB") else Color.parseColor("#7F8EA3")

    override fun onDraw(c: Canvas) {
        val s = min(width, height).toFloat()
        val cx = width / 2f
        val cy = height / 2f
        line.strokeWidth = s * 0.045f
        when (kind) {
            0 -> sun(c, cx, cy, s * 0.20f)
            1 -> {
                sun(c, cx - s * 0.12f, cy - s * 0.12f, s * 0.15f)
                cloud(c, cx + s * 0.05f, cy + s * 0.10f, s * 0.85f)
            }
            2 -> cloud(c, cx, cy, s)
            3 -> {
                cloud(c, cx, cy - s * 0.10f, s)
                drops(c, cx, cy + s * 0.22f, s)
            }
            4 -> {
                cloud(c, cx, cy - s * 0.12f, s)
                bolt.reset()
                bolt.moveTo(cx + s * 0.04f, cy + s * 0.08f)
                bolt.lineTo(cx - s * 0.08f, cy + s * 0.28f)
                bolt.lineTo(cx, cy + s * 0.28f)
                bolt.lineTo(cx - s * 0.05f, cy + s * 0.44f)
                bolt.lineTo(cx + s * 0.12f, cy + s * 0.20f)
                bolt.lineTo(cx + s * 0.03f, cy + s * 0.20f)
                bolt.close()
                fill.color = sunColor()
                c.drawPath(bolt, fill)
            }
            5 -> {
                line.color = if (night) Color.parseColor("#9AA6B5") else Color.parseColor("#7A8797")
                for (i in 0 until 4) {
                    val y = cy - s * 0.18f + i * s * 0.12f
                    c.drawLine(cx - s * 0.28f, y, cx + s * 0.28f, y, line)
                }
            }
            else -> Unit
        }
    }

    private fun sun(c: Canvas, x: Float, y: Float, r: Float) {
        fill.color = sunColor()
        c.drawCircle(x, y, r, fill)
        line.color = sunColor()
        for (i in 0 until 8) {
            val a = Math.toRadians(i * 45.0)
            c.drawLine(
                x + (r * 1.45f * cos(a)).toFloat(), y + (r * 1.45f * sin(a)).toFloat(),
                x + (r * 1.85f * cos(a)).toFloat(), y + (r * 1.85f * sin(a)).toFloat(), line
            )
        }
    }

    private fun cloud(c: Canvas, x: Float, y: Float, s: Float) {
        fill.color = cloudColor()
        c.drawCircle(x - s * 0.18f, y, s * 0.17f, fill)
        c.drawCircle(x + s * 0.02f, y - s * 0.08f, s * 0.22f, fill)
        c.drawCircle(x + s * 0.22f, y + s * 0.02f, s * 0.16f, fill)
        c.drawRoundRect(RectF(x - s * 0.35f, y, x + s * 0.38f, y + s * 0.17f), s * 0.08f, s * 0.08f, fill)
    }

    private fun drops(c: Canvas, x: Float, y: Float, s: Float) {
        line.color = if (night) Color.parseColor("#6FB1FF") else Color.parseColor("#2F7BD6")
        for (i in -1..1) {
            val dx = x + i * s * 0.16f
            c.drawLine(dx, y, dx - s * 0.04f, y + s * 0.13f, line)
        }
    }
}

private class OemSymbol(private val kind: String, tint: Int) : Drawable() {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = tint; strokeWidth = 4.5f; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private fun line(c: Canvas, x: Float, y: Float, a: Float, b: Float) = c.drawLine(x, y, a, b, p)
    private fun box(c: Canvas, x: Float, y: Float, a: Float, b: Float) = c.drawRoundRect(x, y, a, b, 6f, 6f, p)
    override fun draw(c: Canvas) {
        val size = min(bounds.width(), bounds.height()).toFloat()
        if (size <= 0f) return
        val save = c.save()
        c.translate(bounds.left + (bounds.width() - size) / 2f, bounds.top + (bounds.height() - size) / 2f)
        c.scale(size / 100f, size / 100f)
        p.style = Paint.Style.STROKE
        when (kind) {
            "radio" -> {
                box(c, 14f, 35f, 86f, 79f); line(c, 24f, 35f, 72f, 17f)
                c.drawCircle(34f, 57f, 11f, p)
                line(c, 57f, 50f, 74f, 50f); line(c, 57f, 63f, 74f, 63f)
            }
            "music" -> {
                line(c, 39f, 70f, 39f, 28f); line(c, 39f, 28f, 76f, 19f)
                line(c, 76f, 19f, 76f, 61f); line(c, 39f, 40f, 76f, 31f)
                p.style = Paint.Style.FILL
                c.drawOval(18f, 63f, 40f, 80f, p); c.drawOval(55f, 54f, 77f, 71f, p)
            }
            "nav" -> c.drawPath(Path().apply {
                moveTo(50f, 14f); lineTo(80f, 83f); lineTo(50f, 66f); lineTo(20f, 83f); close()
            }, p)
            "phone" -> c.drawPath(Path().apply {
                moveTo(26f, 18f); lineTo(40f, 35f); lineTo(31f, 45f)
                cubicTo(37f, 56f, 45f, 64f, 57f, 69f)
                lineTo(66f, 60f); lineTo(83f, 72f)
                cubicTo(82f, 94f, 58f, 85f, 38f, 68f)
                cubicTo(16f, 48f, 10f, 25f, 26f, 18f); close()
            }, p)
            "apps" -> {
                p.style = Paint.Style.FILL
                for (r in 0..2) for (col in 0..2) c.drawCircle(26f + col * 24f, 26f + r * 24f, 5.5f, p)
            }
            "eq" -> for (i in 0..2) {
                val x = 25f + i * 25f; val y = if (i == 1) 63f else 36f
                line(c, x, 18f, x, 82f); line(c, x - 8f, y, x + 8f, y)
            }
            "camera" -> {
                box(c, 14f, 33f, 86f, 78f); line(c, 32f, 33f, 40f, 22f)
                line(c, 40f, 22f, 60f, 22f); line(c, 60f, 22f, 68f, 33f)
                c.drawCircle(50f, 55f, 15f, p)
            }
            "gallery" -> {
                box(c, 17f, 20f, 83f, 80f); c.drawCircle(64f, 37f, 6f, p)
                c.drawPath(Path().apply {
                    moveTo(20f, 69f); lineTo(39f, 46f); lineTo(56f, 66f); lineTo(66f, 55f); lineTo(81f, 72f)
                }, p)
            }
            "settings" -> {
                c.drawCircle(50f, 50f, 23f, p); c.drawCircle(50f, 50f, 8f, p)
                for (i in 0..7) {
                    val n = c.save(); c.rotate(i * 45f, 50f, 50f)
                    line(c, 50f, 16f, 50f, 27f); c.restoreToCount(n)
                }
            }
            "files" -> {
                c.drawPath(Path().apply {
                    moveTo(16f, 25f); lineTo(40f, 25f); lineTo(50f, 35f)
                    lineTo(84f, 35f); lineTo(84f, 78f); lineTo(16f, 78f); close()
                }, p)
                line(c, 17f, 45f, 83f, 45f)
            }
            else -> c.drawCircle(50f, 50f, 24f, p)
        }
        c.restoreToCount(save)
    }
    override fun setAlpha(alpha: Int) { p.alpha = alpha; invalidateSelf() }
    override fun setColorFilter(filter: android.graphics.ColorFilter?) { p.colorFilter = filter; invalidateSelf() }
    @Suppress("DEPRECATION")
    override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
}