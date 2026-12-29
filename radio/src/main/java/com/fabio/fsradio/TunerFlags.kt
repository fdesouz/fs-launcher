package com.fabio.fsradio

import android.content.Context

/**
 * Opcoes do tuner que so tem comando de escrita no servico de sistema android.radio.IRadioPlayer
 * (codigos lidos do APK da central, todos com um boolean): local 14, setTA 23, setAF 24, setEON 26.
 * O tuner nao informa o estado atual, por isso a tela mostra a ultima escolha feita aqui.
 * So reenvia ao abrir o que o usuario ja alterou alguma vez.
 */
object TunerFlags {
    class Flag(val key: String, val code: Int, val title: String)

    val all = listOf(
        Flag("rds_af", 24, "AF (seguir a emissora)"),
        Flag("rds_ta", 23, "TA (avisos de trânsito)"),
        Flag("rds_eon", 26, "EON (trânsito de outra emissora da rede)"),
        Flag("tuner_local", 14, "Só emissoras fortes (Local)")
    )

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("fsradio", Context.MODE_PRIVATE)

    fun get(ctx: Context, f: Flag) = prefs(ctx).getBoolean(f.key, false)

    fun toggle(ctx: Context, f: Flag): Boolean {
        val v = !get(ctx, f)
        prefs(ctx).edit().putBoolean(f.key, v).apply()
        Rds.send(f.code, v)
        return v
    }

    fun apply(ctx: Context) {
        val sp = prefs(ctx)
        for (f in all) if (sp.contains(f.key)) Rds.send(f.code, sp.getBoolean(f.key, false))
    }

    fun label(ctx: Context, f: Flag) = f.title + ": " + (if (get(ctx, f)) "ligado" else "desligado") + " (tocar para trocar)"
}
