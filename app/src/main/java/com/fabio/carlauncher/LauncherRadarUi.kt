package com.fabio.carlauncher

import android.Manifest
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.location.Location
import android.net.Uri
import android.os.*
import android.provider.Settings
import android.text.InputType
import android.view.*
import android.widget.*
import java.util.Date

class LauncherRadarUi(private val host: Activity, private val root: FrameLayout, private val night: () -> Boolean = { true }) {
    private val prefs=LauncherRadarStore.prefs(host)
    private val h=Handler(Looper.getMainLooper())
    private var active=false
    private var shown=0L
    private var banner:View?=null
    private var metersView:TextView?=null
    private var pinShown=0L
    private var dismissedPin=0L
    private var demo=false
    private var importing=false
    private var bannerAt=0L
    private val pardalUrl="https://raw.githubusercontent.com/Murkiriel/pardal/main/brasil/radares.csv"
    private fun dp(v:Int)=(v*host.resources.displayMetrics.density+0.5f).toInt()
    private fun dialog()=LauncherDialogs.builder(host,night())
    private fun toast(text:String)=Toast.makeText(host,text,Toast.LENGTH_LONG).show()
    private val ticker=object:Runnable {
        override fun run() {
            if(!active) return
            val now=SystemClock.elapsedRealtime()
            val pin=LauncherRadarService.pinned
            if(pin!=null) {
                // Aviso triplo: fica na tela, com a distância atualizada, até passar do ponto.
                if(pin.serial!=dismissedPin) {
                    if(banner==null || pinShown!=pin.serial) { showEvent(pin); pinShown=pin.serial; shown=pin.serial }
                    else metersView?.text=detail(pin)
                }
            } else {
                dismissedPin=0L
                if(pinShown!=0L) { pinShown=0L; hide() }
                val e=LauncherRadarService.event
                if(e!=null && e.serial!=shown && now-LauncherRadarService.eventAt<10000L) {
                    shown=e.serial; showEvent(e)
                }
            }
            if(banner!=null && pinShown==0L && now-bannerAt>10000L) hide()
            LauncherGpsMonitor.autoStart(host,false)
            h.postDelayed(this,500L)
        }
    }
    fun resume() { active=true; LauncherRadarOverlay.launcherVisible=true; LauncherRadarOverlay.remove(); h.removeCallbacks(ticker); h.post(ticker) }
    fun pause() { active=false; LauncherRadarOverlay.launcherVisible=false; h.removeCallbacks(ticker); hide(); if(demo) LauncherRadarAudio.stop(); demo=false }
    fun destroy() { pause() }
    private fun hide() { banner?.let{root.removeView(it)}; banner=null; metersView=null }
    private fun detail(e:LauncherRadarEvent):String {
        val limit=e.point.speed
        return "${e.meters} m"+(if(limit>0) " · limite $limit km/h" else " · limite não informado")
    }
    private fun showEvent(e:LauncherRadarEvent) {
        hide(); val category=if(e.demo) previewCategory else LauncherRadarStore.category(host,e.point.type)
        val limit=e.point.speed
        val row=LinearLayout(host).apply {
            orientation=LinearLayout.HORIZONTAL; gravity=Gravity.CENTER_VERTICAL
            setPadding(dp(12),dp(8),dp(16),dp(8))
            background=GradientDrawable().apply { setColor(Color.parseColor("#F020252D")); cornerRadius=dp(18).toFloat(); setStroke(dp(1),Color.parseColor("#64748B")) }
            addView(ImageView(host).apply { setImageDrawable(LauncherRadarIcon(category,limit)) },LinearLayout.LayoutParams(dp(76),dp(76)))
            addView(LinearLayout(host).apply {
                orientation=LinearLayout.VERTICAL; setPadding(dp(12),0,0,0)
                addView(TextView(host).apply { text=LauncherRadarStore.categoryName(category); textSize=21f; setTextColor(Color.WHITE); maxLines=2 })
                addView(TextView(host).apply {
                    text=detail(e)
                    textSize=17f; setTextColor(Color.parseColor("#CBD5E1"))
                    metersView=this
                })
            },LinearLayout.LayoutParams(0,-2,1f))
            isClickable=true; setOnClickListener{ hide(); dismissedPin=pinShown }
        }
        root.addView(row,FrameLayout.LayoutParams(minOf(dp(560),(host.resources.displayMetrics.widthPixels-dp(48)).coerceAtLeast(dp(300))),-2,Gravity.TOP or Gravity.START).apply{topMargin=dp(146);leftMargin=dp(30)})
        banner=row; bannerAt=SystemClock.elapsedRealtime()
    }
    private var previewCategory="fixed"
    fun monitorHeader(): View {
        val day=!night()
        val main=if(day) Color.parseColor("#161B22") else Color.WHITE
        val muted=if(day) Color.parseColor("#556070") else Color.parseColor("#A9B1BC")
        val status=TextView(host).apply { text=LauncherGpsMonitor.status(host); textSize=14f; setTextColor(muted) }
        val labels=LinearLayout(host).apply {
            orientation=LinearLayout.VERTICAL
            addView(TextView(host).apply { text="Monitor GPS"; textSize=20f; setTextColor(main) })
            addView(status)
        }
        val toggle=Switch(host).apply {
            isChecked=LauncherGpsMonitor.isOn(host)
            setOnCheckedChangeListener { _, on -> setMonitor(on); status.text=LauncherGpsMonitor.status(host) }
        }
        return LinearLayout(host).apply {
            orientation=LinearLayout.HORIZONTAL; gravity=Gravity.CENTER_VERTICAL
            setPadding(dp(24),dp(18),dp(24),dp(10))
            addView(labels,LinearLayout.LayoutParams(0,-2,1f))
            addView(toggle)
        }
    }
    private fun overlayLabel():String {
        val on=prefs.getBoolean("overlay",false)
        val state=if(!on) "desligado" else if(Settings.canDrawOverlays(host)) "ligado" else "ligado, falta a permissão"
        return "Cartão sobre outros apps: $state"
    }
    private fun overlayToggle() {
        val on=!prefs.getBoolean("overlay",false)
        prefs.edit().putBoolean("overlay",on).apply()
        if(on && !Settings.canDrawOverlays(host)) {
            toast("Permita \"Sobrepor a outros apps\" para o FS-Launcher.")
            try { host.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,Uri.parse("package:"+host.packageName))) }
            catch(_:Exception) { toast("Esta central não tem a tela dessa permissão. Ela precisa ser concedida por comando (adb).") }
        } else toast(if(on) "Cartão sobre outros apps ligado." else "Cartão sobre outros apps desligado.")
    }
    fun showMenu() {
        val options=arrayOf("Prévia dos ícones e bipes", "Importar arquivo (TXT iGO ou CSV Pardal)", "Conferir categorias TYPE", "Confirmar categorias conferidas", "Distâncias dos avisos", "Intensidade do bipe", "Informações da base", "Remover base", "Perfil MapaRadar Primo", "Categorias com aviso", overlayLabel(), "Baixar radares do Brasil (Pardal)")
        dialog().setTitle("Base de radares — experimental").setItems(options){_,i->
            when(i) {
                0->previewMenu()
                1->pickFile()
                2->mapCategories()
                3-> {
                    if(!LauncherRadarStore.file(host).isFile) toast("Importe a base primeiro.")
                    else dialog().setTitle("Categorias conferidas?").setMessage("Confirme só depois de verificar os códigos TYPE da sua exportação. Pontos sem classificação terão aviso genérico. Confira o resumo antes de ativar. A importação não confirma que os pontos estão atualizados.")
                        .setPositiveButton("Confirmar"){_,_->prefs.edit().putBoolean("mapping_confirmed",true).apply();LauncherGpsMonitor.autoStart(host,true)}.setNegativeButton("Cancelar",null).show()
                }
                4->distanceDialog()
                5->number("Intensidade relativa: 10 a 100",prefs.getInt("volume",60),10,100){prefs.edit().putInt("volume",it).apply()}
                6-> {
                    val source=if(prefs.getString("profile","")=="pardal") "\nFonte: Pardal (github.com/murkiriel/pardal): dados abertos oficiais e OpenStreetMap, licença ODbL. Não é fonte oficial; a sinalização da via prevalece." else ""
                    dialog().setTitle("Base e monitor").setMessage("Pontos: ${prefs.getInt("point_count",0)}\nImportada: ${if(prefs.getLong("imported_at",0)>0) Date(prefs.getLong("imported_at",0)).toString() else "não importada"}\nMonitor GPS: ${LauncherGpsMonitor.status(host)}\nGPS recente: ${LauncherRadarService.lastFixAt>0 && SystemClock.elapsedRealtime()-LauncherRadarService.lastFixAt<5000L}\nNão detecta fiscalização móvel em operação.$source").setPositiveButton("OK",null).show()
                }
                8->primoProfile()
                9->categorySwitches()
                10->overlayToggle()
                11->downloadPardal()
                7->dialog().setTitle("Remover base?").setPositiveButton("Remover"){_,_->host.stopService(Intent(host,LauncherRadarService::class.java)); LauncherRadarStore.file(host).delete(); prefs.edit().clear().apply(); hide()}.setNegativeButton("Cancelar",null).show()
            }
        }.show()
    }
    private fun setMonitor(on:Boolean) {
        if(!on) {
            LauncherGpsMonitor.setOn(host,false)
            prefs.edit().putBoolean("enabled",false).apply()
            host.stopService(Intent(host,LauncherRadarService::class.java))
            hide()
            toast("Monitor GPS desligado: sem avisos de radar nem limite automático por radar.")
        } else {
            LauncherGpsMonitor.setOn(host,true)
            start()
        }
    }
    private fun categorySwitches() {
        if(LauncherRadarService.running) { toast("Pare o monitor antes de alterar categorias."); return }
        val keys = LauncherRadarStore.categories
        val checked = BooleanArray(keys.size) { LauncherRadarStore.categoryEnabled(host, keys[it]) }
        dialog().setTitle("Categorias com aviso")
            .setMultiChoiceItems(keys.map { LauncherRadarStore.categoryName(it) }.toTypedArray(), checked) { _, index, enabled -> checked[index] = enabled }
            .setPositiveButton("Salvar") { _, _ ->
                val e = prefs.edit()
                keys.forEachIndexed { index, key -> e.putBoolean("alert_$key", checked[index]) }
                e.apply()
                toast("Categorias salvas. Os pontos não foram apagados.")
            }.setNegativeButton("Cancelar", null).show()
    }
    private fun primoProfile() {
        if(LauncherRadarService.running) { toast("Pare o monitor antes de aplicar o perfil."); return }
        try {
            val counts = LauncherRadarStore.load(host).groupingBy { it.type }.eachCount().toSortedMap()
            if(counts.isEmpty()) { toast("Importe a base primeiro."); return }
            if(LauncherRadarStore.isPardal(counts.keys)) { toast("A base do Pardal já tem categorias fixas; não precisa de perfil."); return }
            val summary = counts.entries.joinToString("\n") { (code, count) ->
                "TYPE $code: ${LauncherRadarStore.categoryName(LauncherRadarStore.primoTypes[code] ?: "generic")} · $count pontos"
            }
            dialog().setTitle("Perfil MapaRadar Primo").setMessage(summary + "\n\nAplicar estas associações? Códigos desconhecidos ficam genéricos. O monitor continuará parado.")
                .setPositiveButton("Aplicar e conferir") { _, _ ->
                    try {
                        LauncherRadarStore.applyPrimo(host, counts.keys)
                        confirmMapping()
                    } catch(e: Exception) { toast("Falha: ${e.message}") }
                }.setNegativeButton("Cancelar", null).show()
        } catch(e: Exception) { toast("Falha: ${e.message}") }
    }
    private fun confirmMapping() {
        dialog().setTitle("Conferência do perfil")
            .setMessage("Você conferiu as categorias? Confirme para liberar o Monitor GPS. Você pode desligar lombadas, pedágios e outras categorias em Categorias com aviso.")
            .setPositiveButton("Confirmar categorias") { _, _ -> prefs.edit().putBoolean("mapping_confirmed", true).apply(); LauncherGpsMonitor.autoStart(host,true) }
            .setNegativeButton("Conferir depois", null).show()
    }
    private fun previewMenu() {
        val keys=LauncherRadarStore.categories
        dialog().setTitle("Prévia — não são alertas reais").setItems(keys.map{LauncherRadarStore.categoryName(it)}.toTypedArray()){_,i->
            previewCategory=keys[i]
            dialog().setTitle("Escolher estágio de demonstração").setItems(arrayOf("1.000 m: um bipe", "150 m: três bipes")){_,stage->
                demo=true
                showEvent(LauncherRadarEvent(System.currentTimeMillis(),LauncherRadarPoint(-1,0.0,0.0,0,if(keys[i] in setOf("fixed","combined","mobile","section"))60 else 0,0,0),if(stage==0)1000 else 150,stage==1,true))
                LauncherRadarAudio.play(host,stage==1,true)
            }.show()
        }.show()
    }
    private fun number(title:String,value:Int,min:Int,max:Int,done:(Int)->Unit) {
        val edit=LauncherDialogs.input(host, night()).apply{inputType=InputType.TYPE_CLASS_NUMBER;setText(value.toString());selectAll()}
        val d=dialog().setTitle(title).setView(edit).setPositiveButton("Salvar",null).setNegativeButton("Cancelar",null).create()
        d.setOnShowListener{d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
            val v=edit.text.toString().toIntOrNull()
            if(v==null || v !in min..max)edit.error="Use $min a $max" else{done(v);d.dismiss()}
        }};d.show()
    }
    private fun distanceDialog() {
        dialog().setTitle("Distâncias").setItems(arrayOf("Primeiro aviso: ${prefs.getInt("far_m",1000)} m", "Aviso triplo: ${prefs.getInt("near_m",150)} m", "Restaurar 1.000 / 150 m")){_,i->
            when(i){
                0->number("Primeiro aviso (m)",prefs.getInt("far_m",1000),prefs.getInt("near_m",150)+50,3000){prefs.edit().putInt("far_m",it).apply()}
                1->number("Aviso triplo (m)",prefs.getInt("near_m",150),30,prefs.getInt("far_m",1000)-50){prefs.edit().putInt("near_m",it).apply()}
                2->prefs.edit().putInt("far_m",1000).putInt("near_m",150).apply()
            }
        }.show()
    }
    private fun mapCategories() {
        if(LauncherRadarService.running){toast("Pare o monitor antes de conferir os códigos.");return}
        try {
            val types=LauncherRadarStore.load(host).groupingBy{it.type}.eachCount().toSortedMap()
            if(types.isEmpty()){toast("Importe uma base primeiro.");return}
            if(LauncherRadarStore.isPardal(types.keys)){toast("A base do Pardal já tem categorias fixas.");return}
            val codes=types.keys.toList()
            dialog().setTitle("Não presumir o significado de TYPE").setItems(codes.map{"TYPE $it · ${types[it]} pontos · ${LauncherRadarStore.categoryName(LauncherRadarStore.category(host,it))}"}.toTypedArray()){_,i->
                val code=codes[i]
                dialog().setTitle("Classificar TYPE $code").setItems(LauncherRadarStore.categories.map{LauncherRadarStore.categoryName(it)}.toTypedArray()){_,k->prefs.edit().putString("profile","custom").putString("category_$code",LauncherRadarStore.categories[k]).putBoolean("mapping_confirmed",false).apply()}.show()
            }.show()
        }catch(e:Exception){toast("Falha: ${e.message}")}
    }
    private fun pickFile() {
        if(LauncherRadarService.running){toast("Pare o monitor antes de importar.");return}
        try{host.startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply{type="*/*";addCategory(Intent.CATEGORY_OPENABLE)},760)}catch(_:Exception){toast("Seletor indisponível")}
    }
    private fun readLimited(input:java.io.InputStream):ByteArray {
        val buffer=ByteArray(8192);val out=java.io.ByteArrayOutputStream()
        while(true){val n=input.read(buffer);if(n<0)break;require(out.size()+n<=12*1024*1024){"Limite de 12 MB"};out.write(buffer,0,n)}
        return out.toByteArray()
    }
    fun onResult(request:Int,result:Int,data:Intent?):Boolean {
        if(request!=760)return false
        if(result!=Activity.RESULT_OK)return true
        val uri=data?.data?:return true
        if(importing){toast("Importação em andamento");return true}
        importing=true
        Thread {
            try {
                val bytes=host.contentResolver.openInputStream(uri)?.use{input->readLimited(input)}?:error("Arquivo indisponível")
                val parsed=LauncherRadarStore.parse(String(bytes,Charsets.UTF_8))
                host.runOnUiThread { confirmImport(parsed) }
            }catch(e:Exception){host.runOnUiThread{importing=false;if(!host.isFinishing)toast("Não importado: ${e.message}")}}
        }.start()
        return true
    }
    private fun downloadPardal() {
        if(LauncherRadarService.running){toast("Pare o monitor antes de baixar.");return}
        if(importing){toast("Importação em andamento");return}
        importing=true
        toast("Baixando radares do Brasil (Pardal)...")
        Thread {
            var conn:java.net.HttpURLConnection?=null
            try {
                conn=java.net.URL(pardalUrl).openConnection() as java.net.HttpURLConnection
                conn.connectTimeout=15000; conn.readTimeout=30000; conn.instanceFollowRedirects=true
                conn.setRequestProperty("User-Agent","FS-Launcher")
                require(conn.responseCode==200){"servidor respondeu ${conn.responseCode}"}
                val bytes=conn.inputStream.use{readLimited(it)}
                val parsed=LauncherRadarStore.parse(String(bytes,Charsets.UTF_8))
                require(LauncherRadarStore.isPardal(parsed.types.keys)){"o arquivo baixado não é do Pardal"}
                host.runOnUiThread { confirmImport(parsed) }
            }catch(e:Exception){host.runOnUiThread{importing=false;if(!host.isFinishing)toast("Não baixado: ${e.message}")}}
            finally{try{conn?.disconnect()}catch(_:Exception){}}
        }.start()
    }
    private fun confirmImport(parsed:LauncherRadarStore.Parsed) {
        importing=false
        if(host.isFinishing || host.isDestroyed) return
        val pardal=LauncherRadarStore.isPardal(parsed.types.keys)
        val message=if(pardal) {
            val t=parsed.types
            "${parsed.points.size} radares do Pardal\nFixos: ${t[101]?:0} · Trecho: ${t[102]?:0} · Semáforo: ${t[103]?:0}\n${parsed.ignored} linhas inativas, inválidas ou duplicadas ignoradas\nRadares com sentido cadastrado só avisam quando você segue nesse sentido. Radar de trecho avisa no início do trecho. Não inclui radar móvel em tempo real."
        } else "${parsed.points.size} pontos válidos\n${parsed.ignored} linhas inválidas ou duplicadas ignoradas\nTYPE encontrados: ${parsed.types}\nVocê precisará conferir as categorias antes de ativar. Não inclui radar móvel em tempo real."
        dialog().setTitle("Confirmar importação?").setMessage(message)
            .setPositiveButton("Importar"){_,_->
                try {
                    LauncherRadarStore.save(host,parsed)
                    if(pardal) { prefs.edit().putString("profile","pardal").apply(); offerPardalActivation() }
                    else { toast("Base salva. Escolha o perfil ou classifique os códigos TYPE."); offerProfile() }
                } catch(e:Exception){toast("Falha: ${e.message}")}
            }
            .setNegativeButton("Cancelar",null).show()
    }
    private fun offerPardalActivation() {
        dialog().setTitle("Base Pardal salva")
            .setMessage("As categorias do Pardal são fixas (radar fixo, de trecho e semáforo), então não precisam de conferência manual. Ativar o Monitor GPS agora?")
            .setPositiveButton("Ativar"){_,_->prefs.edit().putString("profile","pardal").putBoolean("mapping_confirmed",true).apply();LauncherGpsMonitor.autoStart(host,true)}
            .setNegativeButton("Depois",null).show()
    }
    private fun offerProfile() {
        dialog().setTitle("Formato da exportação")
            .setMessage("Você exportou este TXT como MapaRadar Primo?")
            .setPositiveButton("Sim, Primo") { _, _ -> primoProfile() }
            .setNegativeButton("Classificar manualmente") { _, _ -> mapCategories() }.show()
    }
    private fun start() {
        if(!LauncherRadarStore.file(host).isFile || !prefs.getBoolean("mapping_confirmed",false)){toast("Importe a base e confirme os códigos TYPE antes de ativar.");return}
        if(host.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)!=PackageManager.PERMISSION_GRANTED){host.requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION,Manifest.permission.ACCESS_COARSE_LOCATION),761);toast("Conceda GPS preciso e ligue o Monitor GPS novamente.");return}
        if(Build.VERSION.SDK_INT>=33 && host.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED && !prefs.getBoolean("notified",false)){
            prefs.edit().putBoolean("notified",true).apply();host.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS),762);toast("Confira a notificação e ligue o Monitor GPS novamente.");return
        }
        val issue=LauncherForeground.preflight(host)
        if(issue!=null){toast(issue);return}
        try{prefs.edit().putBoolean("enabled",true).apply();val i=Intent(host,LauncherRadarService::class.java);if(Build.VERSION.SDK_INT>=26)host.startForegroundService(i)else host.startService(i)}catch(e:Exception){toast("Falha ao ativar: ${e.message}")}
    }
}
