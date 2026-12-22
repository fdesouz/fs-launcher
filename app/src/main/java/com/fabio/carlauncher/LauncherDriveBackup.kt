package com.fabio.carlauncher

import android.accounts.Account
import android.accounts.AccountManager
import android.accounts.AccountManagerCallback
import android.app.Activity
import android.app.Fragment
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors

/**
 * Backup no Google Drive. Usa a conta Google do aparelho (Play Services) via AccountManager,
 * sem bibliotecas novas. Escopo drive.file: o app só enxerga o que ele mesmo criou.
 * O arquivo fica visível em Meu Drive > FS Launcher > launcher-backup.json.
 */
class DriveAccountFragment : Fragment() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null && LauncherDriveBackup.onAccount != null) {
            try {
                startActivityForResult(
                    AccountManager.newChooseAccountIntent(null, null, arrayOf("com.google"), null, null, null, null), 1
                )
                return
            } catch (e: Exception) {
                LauncherDriveBackup.finishAccount(null)
            }
        }
        detach()
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        val name = if (resultCode == Activity.RESULT_OK) data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME) else null
        LauncherDriveBackup.finishAccount(name)
        detach()
    }

    private fun detach() {
        try { fragmentManager.beginTransaction().remove(this).commitAllowingStateLoss() } catch (_: Exception) {}
    }
}

object LauncherDriveBackup {
    private const val SCOPE = "oauth2:https://www.googleapis.com/auth/drive.file"
    private const val FOLDER_NAME = "FS Launcher"
    private const val FILE_NAME = "launcher-backup.json"
    private const val FOLDER_MIME = "application/vnd.google-apps.folder"
    private const val MAX_BYTES = 64 * 1024 * 1024

    internal var onAccount: ((String?) -> Unit)? = null
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    private class HttpFail(val code: Int, message: String) : Exception("HTTP $code $message")

    internal fun finishAccount(name: String?) {
        val cb = onAccount
        onAccount = null
        cb?.invoke(name)
    }

    private fun withAccount(a: MainActivity, force: Boolean, done: (String) -> Unit) {
        val saved = a.prefs.getString("drive_account", null)
        if (saved != null && !force) { done(saved); return }
        onAccount = { name ->
            if (name == null) a.toast("Nenhuma conta escolhida.")
            else {
                a.prefs.edit().putString("drive_account", name).apply()
                done(name)
            }
        }
        a.fragmentManager.beginTransaction().add(DriveAccountFragment(), "drive_account").commitAllowingStateLoss()
    }

    private fun withToken(a: MainActivity, account: String, run: (String) -> Unit) {
        try {
            AccountManager.get(a).getAuthToken(Account(account, "com.google"), SCOPE, null, a,
                AccountManagerCallback<Bundle> { future ->
                    try {
                        val token = future.result.getString(AccountManager.KEY_AUTHTOKEN)
                        if (token.isNullOrEmpty()) a.toast("O Google não liberou o acesso ao Drive.") else run(token)
                    } catch (e: Exception) { fail(a, "Autorização do Drive", e) }
                }, main)
        } catch (e: Exception) { fail(a, "Autorização do Drive", e) }
    }

    private fun fail(a: MainActivity, what: String, e: Exception) {
        main.post {
            try { LauncherErrorLog.record(a, what, e) } catch (_: Exception) {}
            a.toast("$what falhou: ${e.message}")
        }
    }

    private fun call(token: String, method: String, url: String, contentType: String?, body: ByteArray?, override: String? = null): ByteArray {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15000
            c.readTimeout = 60000
            c.requestMethod = if (override != null) "POST" else method
            if (override != null) c.setRequestProperty("X-HTTP-Method-Override", override)
            c.setRequestProperty("Authorization", "Bearer $token")
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", contentType ?: "application/json")
                c.setFixedLengthStreamingMode(body.size)
                c.outputStream.use { it.write(body) }
            }
            val code = c.responseCode
            if (code !in 200..299) {
                val err = try { c.errorStream?.use { String(it.readBytes(), Charsets.UTF_8) }?.take(300) ?: "" } catch (_: Exception) { "" }
                throw HttpFail(code, err)
            }
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            c.inputStream.use { input ->
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    require(out.size() + n <= MAX_BYTES) { "Arquivo maior que o limite permitido." }
                    out.write(buf, 0, n)
                }
            }
            return out.toByteArray()
        } finally { c.disconnect() }
    }

    private fun json(bytes: ByteArray) = JSONObject(String(bytes, Charsets.UTF_8))

    private fun firstId(token: String, query: String): String? {
        val url = "https://www.googleapis.com/drive/v3/files?pageSize=1&fields=files(id)&q=" + URLEncoder.encode(query, "UTF-8")
        val files = json(call(token, "GET", url, null, null)).getJSONArray("files")
        return if (files.length() > 0) files.getJSONObject(0).getString("id") else null
    }

    private fun findFolder(token: String): String? =
        firstId(token, "name='$FOLDER_NAME' and mimeType='$FOLDER_MIME' and trashed=false")

    private fun findFile(token: String, folder: String): String? =
        firstId(token, "name='$FILE_NAME' and '$folder' in parents and trashed=false")

    private fun createFolder(token: String): String {
        val meta = JSONObject().put("name", FOLDER_NAME).put("mimeType", FOLDER_MIME).toString().toByteArray(Charsets.UTF_8)
        return json(call(token, "POST", "https://www.googleapis.com/drive/v3/files?fields=id", "application/json", meta)).getString("id")
    }

    private fun create(token: String, folder: String, bytes: ByteArray) {
        val boundary = "fsl" + System.currentTimeMillis()
        val meta = JSONObject().put("name", FILE_NAME).put("mimeType", "application/json")
            .put("parents", JSONArray().put(folder)).toString()
        val out = ByteArrayOutputStream()
        out.write(("--$boundary\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n$meta\r\n--$boundary\r\nContent-Type: application/json\r\n\r\n").toByteArray(Charsets.UTF_8))
        out.write(bytes)
        out.write("\r\n--$boundary--".toByteArray(Charsets.UTF_8))
        call(token, "POST", "https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart&fields=id",
            "multipart/related; boundary=$boundary", out.toByteArray())
    }

    private fun update(token: String, id: String, bytes: ByteArray) {
        call(token, "POST", "https://www.googleapis.com/upload/drive/v3/files/$id?uploadType=media&fields=id",
            "application/json", bytes, override = "PATCH")
    }

    private fun background(a: MainActivity, token: String, what: String, work: () -> Unit) {
        io.execute {
            try { work() } catch (e: Exception) {
                if (e is HttpFail && e.code == 401) {
                    try { AccountManager.get(a).invalidateAuthToken("com.google", token) } catch (_: Exception) {}
                    main.post { a.toast("Autorização expirada. Tente de novo.") }
                } else fail(a, what, e)
            }
        }
    }

    fun upload(a: MainActivity) {
        val bytes = try { a.backupBytes() } catch (e: Exception) { fail(a, "Backup", e); return }
        withAccount(a, false) { account ->
            withToken(a, account) { token ->
                a.toast("Enviando backup ao Drive...")
                background(a, token, "Envio ao Drive") {
                    val folder = findFolder(token) ?: createFolder(token)
                    val existing = findFile(token, folder)
                    if (existing != null) update(token, existing, bytes) else create(token, folder, bytes)
                    main.post { a.toast("Backup enviado ao Drive: pasta $FOLDER_NAME, arquivo $FILE_NAME.") }
                }
            }
        }
    }

    fun restore(a: MainActivity) {
        withAccount(a, false) { account ->
            withToken(a, account) { token ->
                a.toast("Baixando backup do Drive...")
                background(a, token, "Download do Drive") {
                    val folder = findFolder(token) ?: error("Pasta $FOLDER_NAME não encontrada no Drive.")
                    val id = findFile(token, folder) ?: error("Arquivo $FILE_NAME não encontrado na pasta $FOLDER_NAME.")
                    val bytes = call(token, "GET", "https://www.googleapis.com/drive/v3/files/$id?alt=media", null, null)
                    main.post { confirmRestore(a, bytes) }
                }
            }
        }
    }

    private fun confirmRestore(a: MainActivity, bytes: ByteArray) {
        try {
            val header = json(bytes)
            require(header.optString("format") == "com.fabio.carlauncher.backup" && header.optInt("version") in listOf(1, 2, 3)) { "Arquivo não é um backup compatível." }
            a.newDialog().setTitle("Restaurar backup do Drive?")
                .setMessage("Restaurar os dados presentes no backup? Pare os monitores antes de continuar. Uma cópia anterior será guardada internamente.")
                .setPositiveButton("Restaurar") { _, _ ->
                    try { a.restoreBackup(bytes) } catch (e: Exception) { a.toast("Não restaurado: ${e.message}") }
                }.setNegativeButton("Cancelar", null).show()
        } catch (e: Exception) { fail(a, "Backup do Drive", e) }
    }

    fun chooseAccount(a: MainActivity) {
        withAccount(a, true) { name -> a.toast("Conta do Drive: $name") }
    }
}
