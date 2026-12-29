package com.fabio.carlauncher

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import org.json.JSONArray
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Uma versao publicada no GitHub (release). run = numero da tag v0.7.N = versionCode do APK. */
internal class UpdateRelease(
    val run: Int,
    val version: String,
    val url: String,
    val size: Long,
    val test: Boolean,
    val notes: String
)

/**
 * Atualizador: consulta as releases publicas do repositorio, baixa o APK e entrega ao instalador do Android.
 * Nao guarda senha nenhuma. O Android so aceita se o APK novo tiver a mesma assinatura do instalado.
 */
internal object LauncherUpdater {
    private const val API = "https://api.github.com/repos/fdesouz/fs-launcher/releases?per_page=20"
    private const val ACTION = "com.fabio.carlauncher.UPDATE_RESULT"

    private fun prefs(c: Context) = c.getSharedPreferences("launcher", Context.MODE_PRIVATE)

    fun testsEnabled(c: Context): Boolean = prefs(c).getBoolean("update_tests", false)

    fun setTests(c: Context, on: Boolean) {
        prefs(c).edit().putBoolean("update_tests", on).apply()
    }

    @Suppress("DEPRECATION")
    fun installedRun(c: Context): Int {
        val info = c.packageManager.getPackageInfo(c.packageName, 0)
        return if (Build.VERSION.SDK_INT >= 28) info.longVersionCode.toInt() else info.versionCode
    }

    fun installedName(c: Context): String =
        try { c.packageManager.getPackageInfo(c.packageName, 0).versionName ?: "?" } catch (_: Exception) { "?" }

    /** Bloqueante: chamar fora da thread principal. */
    fun fetchLatest(includeTests: Boolean): UpdateRelease? {
        val conn = URL(API).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 10000
            conn.readTimeout = 20000
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            conn.setRequestProperty("User-Agent", "FS-Launcher")
            if (conn.responseCode != 200) throw IOException("GitHub respondeu " + conn.responseCode)
            val arr = JSONArray(conn.inputStream.bufferedReader().use { it.readText() })
            var best: UpdateRelease? = null
            for (i in 0 until arr.length()) {
                val r = arr.getJSONObject(i)
                if (r.optBoolean("draft")) continue
                val test = r.optBoolean("prerelease")
                if (test && !includeTests) continue
                val tag = r.optString("tag_name")
                val run = Regex("""(\d+)$""").find(tag)?.value?.toIntOrNull() ?: continue
                val assets = r.optJSONArray("assets") ?: continue
                var url = ""
                var size = 0L
                for (j in 0 until assets.length()) {
                    val a = assets.getJSONObject(j)
                    if (a.optString("name").endsWith(".apk")) {
                        url = a.optString("browser_download_url")
                        size = a.optLong("size")
                        break
                    }
                }
                if (url.isEmpty()) continue
                val current = best
                if (current == null || run > current.run) {
                    best = UpdateRelease(run, tag.removePrefix("v"), url, size, test, r.optString("body"))
                }
            }
            return best
        } finally {
            conn.disconnect()
        }
    }

    /** Bloqueante: baixa para a pasta de cache do app e devolve o arquivo. */
    fun download(c: Context, r: UpdateRelease, onProgress: (Int) -> Unit): File {
        val dir = File(c.cacheDir, "update").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val out = File(dir, "fs-launcher-" + r.version + ".apk")
        val conn = URL(r.url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 15000
            conn.readTimeout = 30000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", "FS-Launcher")
            if (conn.responseCode != 200) throw IOException("Download respondeu " + conn.responseCode)
            val total = if (conn.contentLengthLong > 0) conn.contentLengthLong else r.size
            var done = 0L
            var lastPct = -1
            conn.inputStream.use { input ->
                out.outputStream().use { o ->
                    val buf = ByteArray(32 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        o.write(buf, 0, n)
                        done += n
                        if (total > 0) {
                            val p = (done * 100 / total).toInt()
                            if (p != lastPct) { lastPct = p; onProgress(p) }
                        }
                    }
                }
            }
            if (r.size > 0 && out.length() != r.size) throw IOException("Download incompleto")
        } finally {
            conn.disconnect()
        }
        return out
    }

    fun canInstall(c: Context): Boolean = c.packageManager.canRequestPackageInstalls()

    fun openInstallPermission(c: Context) {
        try {
            c.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + c.packageName))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (e: Exception) {
            Toast.makeText(c, "Esta central não abriu a tela de fontes desconhecidas.", Toast.LENGTH_LONG).show()
        }
    }

    /** Entrega o APK ao instalador do sistema; o Android pede a confirmacao e reinicia o app ao terminar. */
    fun install(c: Context, file: File, onResult: (String) -> Unit) {
        val app = c.applicationContext
        val installer = app.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(app.packageName)
        val id = installer.createSession(params)
        val receiver = object : BroadcastReceiver() {
            @Suppress("DEPRECATION")
            override fun onReceive(ctx: Context, intent: Intent) {
                when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -1)) {
                    PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                        val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                        if (confirm != null) {
                            confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            ctx.startActivity(confirm)
                        }
                    }
                    PackageInstaller.STATUS_SUCCESS -> {
                        try { app.unregisterReceiver(this) } catch (_: Exception) { }
                        file.delete()
                        onResult("Atualizado.")
                    }
                    else -> {
                        try { app.unregisterReceiver(this) } catch (_: Exception) { }
                        onResult("Instalação não concluída: " + (intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "sem detalhe"))
                    }
                }
            }
        }
        app.registerReceiver(receiver, IntentFilter(ACTION))
        try {
            installer.openSession(id).use { s ->
                file.inputStream().use { input ->
                    s.openWrite("fs-launcher.apk", 0, file.length()).use { o ->
                        input.copyTo(o)
                        s.fsync(o)
                    }
                }
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                val pending = PendingIntent.getBroadcast(app, id, Intent(ACTION).setPackage(app.packageName), flags)
                s.commit(pending.intentSender)
            }
        } catch (e: Exception) {
            try { app.unregisterReceiver(receiver) } catch (_: Exception) { }
            try { installer.abandonSession(id) } catch (_: Exception) { }
            throw e
        }
    }
}

/** Menu Sistema > Atualizar o app: consulta, mostra a versao nova, baixa e instala. */
internal fun MainActivity.showUpdateDialog() {
    val tests = LauncherUpdater.testsEnabled(this)
    val checking = newDialog().setTitle("Atualizar o app").setMessage("Procurando versão nova…")
        .setNegativeButton("Cancelar", null).show()
    Thread {
        var latest: UpdateRelease? = null
        var error: String? = null
        try {
            latest = LauncherUpdater.fetchLatest(tests)
        } catch (e: Exception) {
            error = e.message ?: e.javaClass.simpleName
        }
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            try { checking.dismiss() } catch (_: Exception) { }
            val toggleLabel = if (tests) "Só versões estáveis" else "Incluir versões de teste"
            val installed = LauncherUpdater.installedRun(this)
            val current = LauncherUpdater.installedName(this)
            val found = latest
            when {
                error != null -> toast("Não consegui consultar as versões: " + error)
                found == null || found.run <= installed -> newDialog().setTitle("App atualizado")
                    .setMessage("Você já está na versão mais nova (" + current + ")." + (if (tests) "" else "\nVersões de teste não entram na busca."))
                    .setPositiveButton("OK", null)
                    .setNeutralButton(toggleLabel) { _, _ -> LauncherUpdater.setTests(this, !tests); showUpdateDialog() }
                    .show()
                else -> {
                    val mb = String.format(java.util.Locale.US, "%.1f MB", found.size / 1048576.0)
                    val notes = found.notes.trim().take(300)
                    newDialog().setTitle("Versão nova: " + found.version + (if (found.test) " (teste)" else ""))
                        .setMessage("Instalada: " + current + "\nDisponível: " + found.version + " (" + mb + ")" + (if (notes.isNotEmpty()) "\n\n" + notes else ""))
                        .setPositiveButton("Baixar e instalar") { _, _ -> downloadAndInstall(found) }
                        .setNegativeButton("Agora não", null)
                        .setNeutralButton(toggleLabel) { _, _ -> LauncherUpdater.setTests(this, !tests); showUpdateDialog() }
                        .show()
                }
            }
        }
    }.start()
}

internal fun MainActivity.downloadAndInstall(r: UpdateRelease) {
    if (!LauncherUpdater.canInstall(this)) {
        newDialog().setTitle("Permitir instalação")
            .setMessage("O Android precisa de permissão para este app instalar atualizações. Ative \"Permitir desta fonte\" na próxima tela e volte para tentar de novo.")
            .setPositiveButton("Abrir") { _, _ -> LauncherUpdater.openInstallPermission(this) }
            .setNegativeButton("Cancelar", null).show()
        return
    }
    val progress = newDialog().setTitle("Baixando " + r.version).setMessage("0%").setCancelable(false).show()
    val app = applicationContext
    Thread {
        try {
            val file = LauncherUpdater.download(app, r) { p -> runOnUiThread { try { progress.setMessage(p.toString() + "%") } catch (_: Exception) { } } }
            runOnUiThread {
                try { progress.dismiss() } catch (_: Exception) { }
                try {
                    LauncherUpdater.install(app, file) { msg -> Toast.makeText(app, msg, Toast.LENGTH_LONG).show() }
                } catch (e: Exception) {
                    toast("Não consegui iniciar a instalação: " + (e.message ?: e.javaClass.simpleName))
                }
            }
        } catch (e: Exception) {
            runOnUiThread {
                try { progress.dismiss() } catch (_: Exception) { }
                toast("Falha no download: " + (e.message ?: e.javaClass.simpleName))
            }
        }
    }.start()
}
