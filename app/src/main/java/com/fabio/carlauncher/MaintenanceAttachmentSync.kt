package com.fabio.carlauncher

import android.accounts.Account
import android.accounts.AccountManager
import android.accounts.AccountManagerCallback
import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors

/** Sobe e baixa os anexos da manutenção: Meu Drive > FS Launcher > Anexos (um arquivo por anexo). */
object MaintenanceAttachmentSync {
    private const val SCOPE = "oauth2:https://www.googleapis.com/auth/drive.file"
    private const val FOLDER_NAME = "FS Launcher"
    private const val SUB_NAME = "Anexos"
    private const val FOLDER_MIME = "application/vnd.google-apps.folder"
    private const val MAX_FILE = 15 * 1024 * 1024
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    /** done(n): n = anexos que falharam; -1 = não foi possível verificar (sem conta, sem rede ou sem pasta). */
    fun run(a: Activity, done: (Int) -> Unit) {
        val account = a.getSharedPreferences("launcher", Context.MODE_PRIVATE).getString("drive_account", null)
        if (account == null) { done(-1); return }
        try {
            AccountManager.get(a).getAuthToken(Account(account, "com.google"), SCOPE, null, a,
                AccountManagerCallback<Bundle> { future ->
                    val token = try { future.result.getString(AccountManager.KEY_AUTHTOKEN) } catch (e: Exception) { null }
                    if (token.isNullOrEmpty()) {
                        done(-1)
                    } else {
                        io.execute {
                            val result = try { work(a, token) } catch (e: Exception) { -1 }
                            main.post { done(result) }
                        }
                    }
                }, main)
        } catch (e: Exception) { done(-1) }
    }

    private fun work(c: Context, token: String): Int {
        val data = MaintenanceStore.load(c)
        val wanted = data.records.filter { !it.deleted }.flatMap { it.attachments }
        if (wanted.isEmpty()) return 0
        val dir = MaintenanceStore.attachmentsDir(c)
        val root = firstId(token, "name='$FOLDER_NAME' and mimeType='$FOLDER_MIME' and trashed=false") ?: return -1
        val sub = firstId(token, "name='$SUB_NAME' and mimeType='$FOLDER_MIME' and '$root' in parents and trashed=false")
            ?: createFolder(token, root)
        val remote = listNames(token, sub)
        var failures = 0
        for (att in wanted) {
            val f = File(dir, att.fileName)
            try {
                if (f.isFile && f.length() > 0L) {
                    if (att.fileName !in remote) upload(token, sub, att, f)
                } else {
                    val id = remote[att.fileName] ?: continue
                    val bytes = call(token, "GET", "https://www.googleapis.com/drive/v3/files/$id?alt=media", null, null)
                    val tmp = File(dir, att.fileName + ".part")
                    tmp.writeBytes(bytes)
                    if (!tmp.renameTo(f)) { tmp.delete(); failures++ }
                }
            } catch (e: Exception) { failures++ }
        }
        return failures
    }

    private fun call(token: String, method: String, url: String, contentType: String?, body: ByteArray?): ByteArray {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15000
            c.readTimeout = 60000
            c.requestMethod = method
            c.setRequestProperty("Authorization", "Bearer $token")
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", contentType ?: "application/json")
                c.setFixedLengthStreamingMode(body.size)
                c.outputStream.use { it.write(body) }
            }
            val code = c.responseCode
            if (code !in 200..299) throw IllegalStateException("HTTP $code")
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16384)
            c.inputStream.use { input ->
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    require(out.size() + n <= MAX_FILE + 1024) { "Arquivo grande demais" }
                    out.write(buf, 0, n)
                }
            }
            return out.toByteArray()
        } finally { c.disconnect() }
    }

    private fun firstId(token: String, query: String): String? {
        val url = "https://www.googleapis.com/drive/v3/files?pageSize=1&fields=files(id)&q=" + URLEncoder.encode(query, "UTF-8")
        val files = JSONObject(String(call(token, "GET", url, null, null), Charsets.UTF_8)).getJSONArray("files")
        return if (files.length() > 0) files.getJSONObject(0).getString("id") else null
    }

    private fun createFolder(token: String, parent: String): String {
        val meta = JSONObject().put("name", SUB_NAME).put("mimeType", FOLDER_MIME).put("parents", JSONArray().put(parent))
            .toString().toByteArray(Charsets.UTF_8)
        val reply = call(token, "POST", "https://www.googleapis.com/drive/v3/files?fields=id", "application/json", meta)
        return JSONObject(String(reply, Charsets.UTF_8)).getString("id")
    }

    private fun listNames(token: String, parent: String): Map<String, String> {
        val out = HashMap<String, String>()
        var page: String? = null
        do {
            val q = URLEncoder.encode("'$parent' in parents and trashed=false", "UTF-8")
            var url = "https://www.googleapis.com/drive/v3/files?pageSize=1000&fields=nextPageToken,files(id,name)&q=$q"
            if (page != null) url += "&pageToken=" + URLEncoder.encode(page, "UTF-8")
            val j = JSONObject(String(call(token, "GET", url, null, null), Charsets.UTF_8))
            val files = j.getJSONArray("files")
            for (i in 0 until files.length()) {
                val o = files.getJSONObject(i)
                out[o.getString("name")] = o.getString("id")
            }
            page = j.optString("nextPageToken", "").ifEmpty { null }
        } while (page != null)
        return out
    }

    private fun upload(token: String, folder: String, att: MaintenanceStore.Attachment, f: File) {
        require(f.length() <= MAX_FILE) { "Anexo maior que 15 MB" }
        val boundary = "fsa" + System.currentTimeMillis()
        val meta = JSONObject().put("name", att.fileName).put("mimeType", att.mime).put("parents", JSONArray().put(folder)).toString()
        val out = ByteArrayOutputStream()
        out.write(("--$boundary\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n$meta\r\n--$boundary\r\nContent-Type: ${att.mime}\r\n\r\n").toByteArray(Charsets.UTF_8))
        out.write(f.readBytes())
        out.write("\r\n--$boundary--".toByteArray(Charsets.UTF_8))
        call(token, "POST", "https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart&fields=id",
            "multipart/related; boundary=$boundary", out.toByteArray())
    }
}
