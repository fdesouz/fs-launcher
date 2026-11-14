package com.fabio.carlauncher

import android.app.Application
import android.content.Context
import android.os.Build
import android.os.Process
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.system.exitProcess

class FSLauncherApplication: Application() {
    override fun onCreate() { super.onCreate(); LauncherErrorLog.install(this) }
}
object LauncherErrorLog {
    private val handling = AtomicBoolean(false)
    @Volatile private var installed = false
    private fun file(c: Context) = File(c.filesDir,"fs-last-error.txt")
    @Suppress("DEPRECATION")
    fun version(c: Context): String = try {
        val info = c.packageManager.getPackageInfo(c.packageName,0)
        val code = if(Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
        "${info.versionName ?: "?"} ($code)"
    } catch (_: Exception) { "indisponível" }
    @Synchronized fun record(c: Context, tag: String, error: Throwable) {
        try {
            val stack = StringWriter()
            error.printStackTrace(PrintWriter(stack))
            val date = SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z",Locale.US).format(Date())
            val report = "$date\nFS-Launcher ${version(c)}\nAndroid ${Build.VERSION.RELEASE} / API ${Build.VERSION.SDK_INT}\n$tag\n$stack"
            val target=file(c); val tmp=File(c.filesDir,"fs-error.tmp")
            tmp.writeText(report.take(64000),Charsets.UTF_8)
            if(!tmp.renameTo(target)) { target.writeText(report.take(64000),Charsets.UTF_8);tmp.delete() }
        } catch (_: Throwable) { }
    }
    @Synchronized fun install(c: Context) {
        if(installed)return
        installed=true
        val app=c.applicationContext
        val previous=Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread,error ->
            if(handling.compareAndSet(false,true)) record(app,"Exceção não tratada — ${thread.name}",error)
            if(previous!=null) previous.uncaughtException(thread,error)
            else { Process.killProcess(Process.myPid());exitProcess(10) }
        }
    }
    fun read(c: Context): String = try { if(file(c).isFile) file(c).readText().take(64000) else "Nenhum erro registrado." } catch (_: Exception) { "Não foi possível ler o registro." }
    fun clear(c: Context) { require(!file(c).exists() || file(c).delete()) { "Não foi possível limpar o registro" } }
}
