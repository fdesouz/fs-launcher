package com.fabio.fsradio

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Toca radios da internet com o MediaPlayer do Android (sem biblioteca extra). Usar so na thread principal.
 * Ao tocar, solta o audio do radio FM da central; quem chama no caminho de volta e quem pede o audio do FM de novo.
 */
object OnlinePlayer {
    enum class Status { IDLE, LOADING, PLAYING, ERROR }

    @Volatile var status = Status.IDLE
        private set
    @Volatile var current: OnlineStations.Station? = null
        private set
    @Volatile var message = ""
        private set

    /** Aba ONLINE aberta na tela (sobrevive a recriacao da tela). */
    @Volatile var tab = false

    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private var player: MediaPlayer? = null
    private var gen = 0
    private var retries = 0
    private var app: Context? = null
    private var focusReq: AudioFocusRequest? = null

    private val attrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        .build()

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> app?.let { stop(it) }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> try { player?.pause() } catch (_: Throwable) { }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> try { player?.setVolume(0.3f, 0.3f) } catch (_: Throwable) { }
            AudioManager.AUDIOFOCUS_GAIN -> try {
                player?.let {
                    it.setVolume(1f, 1f)
                    if (status == Status.PLAYING && !it.isPlaying) it.start()
                }
            } catch (_: Throwable) { }
        }
    }

    fun addListener(l: () -> Unit) { listeners.add(l) }

    fun removeListener(l: () -> Unit) { listeners.remove(l) }

    private fun fire() { main.post { for (l in listeners) l() } }

    fun play(ctx: Context, st: OnlineStations.Station) {
        retries = 0
        start(ctx.applicationContext, st)
    }

    private fun start(ctx: Context, st: OnlineStations.Station) {
        app = ctx
        gen++
        val my = gen
        releasePlayer()
        current = st
        status = Status.LOADING
        message = ""
        fire()
        RadioClient.releaseAudio()
        try { ctx.startForegroundService(Intent(ctx, OnlineService::class.java)) } catch (_: Throwable) { }
        val p = MediaPlayer()
        player = p
        try {
            p.setAudioAttributes(attrs)
            p.setOnPreparedListener { mp ->
                if (my == gen) {
                    requestFocus(ctx)
                    mp.start()
                    status = Status.PLAYING
                    message = ""
                    retries = 0
                    fire()
                }
            }
            p.setOnInfoListener { _, what, _ ->
                if (my == gen) {
                    if (what == MediaPlayer.MEDIA_INFO_BUFFERING_START) { status = Status.LOADING; fire() }
                    else if (what == MediaPlayer.MEDIA_INFO_BUFFERING_END && player?.isPlaying == true) { status = Status.PLAYING; fire() }
                }
                false
            }
            p.setOnErrorListener { _, what, extra ->
                if (my == gen) failed(ctx, st, my, "erro " + what + "/" + extra)
                true
            }
            p.setOnCompletionListener { if (my == gen) failed(ctx, st, my, "transmissão encerrada") }
            p.setDataSource(st.url)
            p.prepareAsync()
        } catch (e: Throwable) {
            failed(ctx, st, my, e.javaClass.simpleName)
        }
    }

    private fun failed(ctx: Context, st: OnlineStations.Station, my: Int, why: String) {
        releasePlayer()
        if (retries < 3) {
            retries++
            status = Status.LOADING
            message = "Reconectando (" + retries + "/3)…"
            fire()
            main.postDelayed({ if (my == gen) start(ctx, st) }, 3000)
        } else {
            status = Status.ERROR
            message = "Não foi possível tocar esta rádio (" + why + ")."
            abandonFocus(ctx)
            try { ctx.stopService(Intent(ctx, OnlineService::class.java)) } catch (_: Throwable) { }
            fire()
        }
    }

    fun stop(ctx: Context) {
        val a = ctx.applicationContext
        gen++
        releasePlayer()
        abandonFocus(a)
        status = Status.IDLE
        message = ""
        try { a.stopService(Intent(a, OnlineService::class.java)) } catch (_: Throwable) { }
        fire()
    }

    private fun releasePlayer() {
        val p = player ?: return
        player = null
        try { p.setOnPreparedListener(null); p.setOnErrorListener(null); p.setOnCompletionListener(null); p.setOnInfoListener(null) } catch (_: Throwable) { }
        try { p.reset() } catch (_: Throwable) { }
        try { p.release() } catch (_: Throwable) { }
    }

    private fun requestFocus(ctx: Context) {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attrs)
            .setOnAudioFocusChangeListener(focusListener)
            .build()
        focusReq = req
        am.requestAudioFocus(req)
    }

    private fun abandonFocus(ctx: Context) {
        val req = focusReq ?: return
        focusReq = null
        try { (ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager).abandonAudioFocusRequest(req) } catch (_: Throwable) { }
    }
}
