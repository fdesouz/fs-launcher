package com.fabio.carlauncher

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.view.Gravity
import org.json.JSONObject

class LauncherNightDimmer(private val host: Activity, private val root: View, private val night: () -> Boolean) {
    companion object {
        private fun prefs(c: Context) = c.getSharedPreferences("launcher_dimmer", Context.MODE_PRIVATE)
        fun backup(c: Context) = JSONObject().put("mode",prefs(c).getString("mode","auto")).put("intensity",prefs(c).getInt("intensity",20)).put("quick_bar",prefs(c).getBoolean("quick_bar",true))
            .put("global",LauncherDimPrefs(c).toJson())
        fun validate(obj: JSONObject) {
            if(obj.has("quick_bar"))require(obj.get("quick_bar") is Boolean) { "Visibilidade da barra inválida" }
            val mode = obj.get("mode"); val level = obj.get("intensity")
            require(mode is String && mode in listOf("off","manual","auto")) { "Modo inválido" }
            require(level is Number) { "Intensidade inválida" }
            val d=level.toDouble()
            require(d.isFinite() && d in 0.0..70.0 && d==kotlin.math.floor(d)) { "Intensidade deve estar entre 0 e 70" }
            if(obj.has("global"))LauncherDimPrefs.validate(obj.getJSONObject("global"))
        }
        fun restore(c: Context,obj: JSONObject) {
            validate(obj)
            require(prefs(c).edit().putString("mode",obj.getString("mode")).putInt("intensity",obj.getInt("intensity")).putBoolean("quick_bar",obj.optBoolean("quick_bar",true)).commit()) { "Falha ao salvar filtro" }
            if(obj.has("global"))LauncherDimPrefs(c).restore(obj.getJSONObject("global"))
        }
    }
    private val p=prefs(host)
    private val shade=ColorDrawable(Color.TRANSPARENT)
    private var closed=false
    private val layout=View.OnLayoutChangeListener { _,_,_,_,_,_,_,_,_->refresh() }
    private val changed=SharedPreferences.OnSharedPreferenceChangeListener { _,_->refresh() }
    // Pedido do botao flutuante (segurar 5 s): abre o menu do escurecimento global quando o launcher estiver na frente.
    private val globalPrefs=host.getSharedPreferences(LauncherDimPrefs.FILE,Context.MODE_PRIVATE)
    private var handledAt=0L
    private var pendingOpen=false
    private var openTries=0
    private val globalChanged=SharedPreferences.OnSharedPreferenceChangeListener { _,key->if(key==LauncherDimRequest.KEY)checkRequest() }
    init { root.overlay.add(shade);root.addOnLayoutChangeListener(layout);p.registerOnSharedPreferenceChangeListener(changed);globalPrefs.registerOnSharedPreferenceChangeListener(globalChanged);refresh();checkRequest() }
    private fun dp(n:Int)=(n*host.resources.displayMetrics.density+0.5f).toInt()
    private fun checkRequest() {
        if(closed)return
        val at=LauncherDimRequest.at(host)
        if(at<=handledAt || System.currentTimeMillis()-at>15_000L)return
        handledAt=at;pendingOpen=true;openTries=0
        root.postDelayed({openIfPending()},600)
    }
    private fun openIfPending() {
        if(!pendingOpen||closed)return
        if(!host.hasWindowFocus() && openTries<10){openTries++;root.postDelayed({openIfPending()},600);return}
        pendingOpen=false
        if(host.isFinishing||host.isDestroyed)return
        LauncherGlobalDimUi(host,night){refresh()}.show()
    }
    fun refresh() {
        if(closed)return
        val mode=p.getString("mode","auto")
        // Com o escurecimento global ligado, a camada global ja cobre a launcher: nao escurecer duas vezes.
        val globalOn=LauncherDimPrefs(host).enabled
        val level=if(!globalOn && (mode=="manual" || (mode=="auto" && night())))p.getInt("intensity",20).coerceIn(0,70) else 0
        shade.setBounds(0,0,root.width,root.height)
        shade.color=Color.argb((255*level/100f).toInt(),0,0,0);root.invalidate()
        LauncherGlobalDim.ensure(host)
    }
    fun disable(){
        p.edit().putString("mode","off").apply()
        LauncherDimPrefs(host).enabled=false
        LauncherGlobalDim.stop(host)
        refresh()
    }
    fun destroy(){if(closed)return;closed=true;p.unregisterOnSharedPreferenceChangeListener(changed);globalPrefs.unregisterOnSharedPreferenceChangeListener(globalChanged);root.removeOnLayoutChangeListener(layout);root.overlay.remove(shade)}
    fun showSettings(){
        val visible=p.getBoolean("quick_bar",true)
        val modes=arrayOf("off","manual","auto")
        val current=when(p.getString("mode","auto")){"off"->"Desligado";"manual"->"Manual";else->"Automático"}
        val global=if(LauncherDimPrefs(host).enabled)"ligado" else "desligado"
        val options=arrayOf("Modo: $current", "Intensidade do filtro", "Barra acima da mídia: "+(if(visible)"visível" else "oculta"), "Desligar filtro agora", "Escurecer todos os apps: $global")
        LauncherDialogs.builder(host,night()).setTitle("Escurecimento extra").setItems(options){_,i->
            when(i){
                0->LauncherDialogs.builder(host,night()).setTitle("Modo do filtro")
                    .setSingleChoiceItems(arrayOf("Desligado","Manual — só na launcher","Automático — tema noturno"),modes.indexOf(p.getString("mode","auto")).coerceAtLeast(0)){dialog,index->
                        p.edit().putString("mode",modes[index]).apply();dialog.dismiss()
                    }.setNegativeButton("Fechar",null).show()
                1->intensity()
                2->p.edit().putBoolean("quick_bar",!visible).apply()
                3->disable()
                4->LauncherGlobalDimUi(host,night){refresh()}.show()
            }
        }.setNegativeButton("Fechar",null).show()
    }
    private fun intensity(){
        val themed=LauncherDialogs.builder(host,night()).context
        val box=LinearLayout(themed).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(24),dp(16),dp(24),dp(12))}
        val label=TextView(themed).apply{textSize=18f;gravity=Gravity.CENTER;text="Filtro: ${p.getInt("intensity",20)}%"}
        box.addView(label,LinearLayout.LayoutParams(-1,-2))
        val slider=SeekBar(themed).apply{max=70;progress=p.getInt("intensity",20).coerceIn(0,70)}
        slider.setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener{
            override fun onProgressChanged(seekBar:SeekBar?,value:Int,fromUser:Boolean){label.text="Filtro: $value%";if(fromUser)p.edit().putInt("intensity",value).apply()}
            override fun onStartTrackingTouch(seekBar:SeekBar?){}
            override fun onStopTrackingTouch(seekBar:SeekBar?){}
        })
        box.addView(slider,LinearLayout.LayoutParams(-1,dp(48)))
        box.addView(TextView(themed).apply{text="Ajuste parado. Este filtro escurece só a launcher, não a luz física da tela; para escurecer todos os apps use Escurecer todos os apps. No Auto diurno ou desligado, use Ativar manual para testar. Segure a engrenagem na home para desligar tudo.";textSize=14f},LinearLayout.LayoutParams(-1,-2))
        LauncherDialogs.builder(host,night()).setTitle("Intensidade do filtro").setView(box).setPositiveButton("Concluir",null)
            .setNeutralButton("Ativar manual"){_,_->p.edit().putString("mode","manual").apply()}
            .setNegativeButton("Desligar"){_,_->disable()}.show()
    }
}
