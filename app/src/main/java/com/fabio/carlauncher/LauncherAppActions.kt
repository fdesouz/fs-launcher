package com.fabio.carlauncher

import android.app.AlertDialog
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import android.text.InputType
import android.widget.Toast
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.OutputStream
import java.util.Locale
import java.util.zip.ZipFile

// Acoes ao segurar um app na gaveta: abrir, colocar em card/atalho, renomear, trocar icone, informacoes, exportar e desinstalar.

internal fun MainActivity.appAlias(pkg: String): String? =
    prefs.getString("app_name_$pkg", null)?.takeIf { it.isNotBlank() }

internal fun MainActivity.isSystemApp(pkg: String): Boolean = try {
    val f = packageManager.getApplicationInfo(pkg, 0).flags
    (f and ApplicationInfo.FLAG_SYSTEM) != 0 && (f and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
} catch (e: Exception) {
    false
}

internal fun MainActivity.refreshDrawer() {
    drawerGrid.adapter = newAppAdapter(loadApps(false))
}

internal fun MainActivity.showAppOptions(app: AppEntry) {
    val original = appLabel(app.pkg) ?: app.label
    val system = isSystemApp(app.pkg)
    val options = ArrayList<String>()
    val actions = ArrayList<() -> Unit>()
    options.add("Abrir"); actions.add { launchPackage(app.pkg) }
    options.add("Colocar em um card ou atalho"); actions.add { chooseTileFor(app) }
    options.add("Renomear na gaveta"); actions.add { renameApp(app, original) }
    if (appAlias(app.pkg) != null) {
        options.add("Restaurar nome original ($original)")
        actions.add { prefs.edit().remove("app_name_" + app.pkg).apply(); refreshDrawer() }
    }
    options.add("Trocar ícone"); actions.add { showIconOptions(app.pkg, app.label) }
    options.add("Informações do app"); actions.add { openAppInfo(app.pkg) }
    options.add("Exportar textos do app (.txt)"); actions.add { exportAppText(app) }
    options.add("Exportar APK"); actions.add { exportApk(app) }
    options.add(if (system) "Desinstalar (app do sistema)" else "Desinstalar")
    actions.add {
        if (system) {
            Toast.makeText(this, "App do sistema: o Android não deixa desinstalar. Em Informações do app dá para desativar.", Toast.LENGTH_LONG).show()
        } else {
            confirmUninstall(app, original)
        }
    }
    newDialog().setTitle(app.label)
        .setItems(options.toTypedArray()) { _, i -> actions[i]() }
        .setNegativeButton("Fechar", null)
        .show()
}

/** Grava um arquivo em Download/FS-Launcher e devolve o caminho mostrado ao usuario. */
private fun MainActivity.writeDownload(name: String, mime: String, writer: (OutputStream) -> Unit): String {
    if (Build.VERSION.SDK_INT >= 29) {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/FS-Launcher")
        }
        val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("não foi possível criar o arquivo")
        val out = contentResolver.openOutputStream(uri)
            ?: throw IllegalStateException("não foi possível gravar o arquivo")
        out.use { writer(it) }
        return "Download/FS-Launcher/$name"
    }
    val dir = File(getExternalFilesDir(null), "export")
    dir.mkdirs()
    val dest = File(dir, name)
    dest.outputStream().use { writer(it) }
    return dest.absolutePath
}

private fun safeName(s: String): String = s.replace(Regex("[^A-Za-z0-9._-]"), "_")

/** Copia o APK instalado para Download/FS-Launcher, para consulta ou backup pessoal. */
internal fun MainActivity.exportApk(app: AppEntry) {
    val info = try {
        packageManager.getApplicationInfo(app.pkg, 0)
    } catch (e: Exception) {
        Toast.makeText(this, "Não achei o app: " + e.message, Toast.LENGTH_LONG).show()
        return
    }
    val src = File(info.sourceDir)
    val version = try { packageManager.getPackageInfo(app.pkg, 0).versionName ?: "" } catch (_: Exception) { "" }
    val name = safeName(app.pkg + (if (version.isNotEmpty()) "-$version" else "") + ".apk")
    Toast.makeText(this, "Exportando $name...", Toast.LENGTH_SHORT).show()
    Thread {
        try {
            val where = writeDownload(name, "application/vnd.android.package-archive") { o ->
                src.inputStream().use { it.copyTo(o) }
            }
            runOnUiThread { Toast.makeText(this, "APK salvo em $where", Toast.LENGTH_LONG).show() }
        } catch (e: Exception) {
            runOnUiThread { Toast.makeText(this, "Não foi possível exportar: " + e.message, Toast.LENGTH_LONG).show() }
        }
    }.start()
}

// ---------------------------------------------------------------- textos do app (.txt)

private val textKeywords = listOf(
    "door", "belt", "brake", "gear", "lamp", "headlight", "blinker", "turnsig", "trunk", "tpms", "radar",
    "steer", "swc", "mcu", "hcn", "action.", "action_", "aidl", "\$stub", "ibinder", "messenger",
    "content://", "systemproperties", "/dev/", "tty", "serial", "canbus", "can_", "canservice", "carinfo",
    "seat", "hood", "parking", "speed", "fuel", "odometer", "mileage", "broadcast", "sendbroadcast", "handbrake"
)

private fun u4(b: ByteArray, o: Int): Int =
    (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8) or
        ((b[o + 2].toInt() and 0xFF) shl 16) or ((b[o + 3].toInt() and 0xFF) shl 24)

/** Le a tabela de textos de um arquivo DEX (o codigo compilado do app). */
private fun dexStrings(b: ByteArray): List<String> {
    val out = ArrayList<String>()
    if (b.size < 0x70) return out
    val n = u4(b, 0x38)
    val off = u4(b, 0x3C)
    if (n <= 0 || off <= 0 || off + n.toLong() * 4 > b.size) return out
    for (i in 0 until n) {
        var p = u4(b, off + i * 4)
        if (p < 0 || p >= b.size) continue
        while (p < b.size && (b[p].toInt() and 0x80) != 0) p++
        p++
        if (p >= b.size) continue
        var e = p
        while (e < b.size && b[e].toInt() != 0) e++
        val len = e - p
        if (len in 4..220) out.add(String(b, p, len, Charsets.UTF_8))
    }
    return out
}

private class ManifestComp(val kind: String, val name: String, val exported: String?, val permission: String?, val actions: MutableList<String>)

private fun MainActivity.buildAppText(pkg: String, info: ApplicationInfo): String {
    val ns = "http://schemas.android.com/apk/res/android"
    val sb = StringBuilder()
    val pi = try { packageManager.getPackageInfo(pkg, 0) } catch (_: Exception) { null }
    sb.append("FS-Launcher - textos do app\n")
    sb.append("Pacote: ").append(pkg).append('\n')
    sb.append("Versao: ").append(pi?.versionName ?: "?").append('\n')
    sb.append("Arquivo: ").append(info.sourceDir).append('\n')
    sb.append("targetSdk: ").append(info.targetSdkVersion).append('\n')
    sb.append("Sistema: ").append((info.flags and ApplicationInfo.FLAG_SYSTEM) != 0).append('\n')

    // manifesto
    val perms = ArrayList<String>()
    val comps = ArrayList<ManifestComp>()
    try {
        val parser = packageManager.getResourcesForApplication(info).assets.openXmlResourceParser("AndroidManifest.xml")
        val kinds = setOf("receiver", "service", "provider", "activity", "activity-alias")
        var cur: ManifestComp? = null
        try {
            var ev = parser.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG) {
                    val tag = parser.name
                    if (tag in kinds) {
                        val c = ManifestComp(
                            tag, parser.getAttributeValue(ns, "name") ?: "?",
                            parser.getAttributeValue(ns, "exported"), parser.getAttributeValue(ns, "permission"), ArrayList()
                        )
                        cur = c
                        comps.add(c)
                    } else if (tag == "action") {
                        parser.getAttributeValue(ns, "name")?.let { cur?.actions?.add(it) }
                    } else if (tag == "uses-permission" || tag == "permission") {
                        parser.getAttributeValue(ns, "name")?.let { perms.add(tag + " " + it) }
                    }
                } else if (ev == XmlPullParser.END_TAG && parser.name in kinds) {
                    cur = null
                }
                ev = parser.next()
            }
        } finally {
            try { parser.close() } catch (_: Exception) {}
        }
    } catch (e: Throwable) {
        sb.append("\n(manifesto nao lido: ").append(e.javaClass.simpleName).append(")\n")
    }
    sb.append("\n== Permissoes ==\n")
    for (p in perms) sb.append(p).append('\n')
    sb.append("\n== Componentes (exported / permissao / acoes) ==\n")
    for (c in comps) {
        sb.append(c.kind).append(' ').append(c.name)
        sb.append(" [exported=").append(c.exported ?: "-").append("]")
        if (c.permission != null) sb.append(" [perm=").append(c.permission).append(']')
        if (c.actions.isNotEmpty()) sb.append(": ").append(c.actions.joinToString(", "))
        sb.append('\n')
    }

    // pacote: bibliotecas nativas e codigo
    val strings = LinkedHashSet<String>()
    val libs = ArrayList<String>()
    val assets = ArrayList<String>()
    try {
        ZipFile(info.sourceDir).use { zip ->
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val e = entries.nextElement()
                val n = e.name
                if (n.startsWith("lib/") && n.endsWith(".so")) libs.add(n + " (" + e.size + " B)")
                if (n.startsWith("assets/") && assets.size < 80) assets.add(n + " (" + e.size + " B)")
                if (n.startsWith("classes") && n.endsWith(".dex") && e.size in 1..60_000_000L) {
                    val bytes = zip.getInputStream(e).readBytes()
                    for (s in dexStrings(bytes)) {
                        val low = s.lowercase(Locale.US)
                        if (textKeywords.any { low.contains(it) }) strings.add(s)
                        if (strings.size >= 6000) break
                    }
                }
            }
        }
    } catch (e: Throwable) {
        sb.append("\n(pacote nao lido: ").append(e.javaClass.simpleName).append(' ').append(e.message ?: "").append(")\n")
    }
    sb.append("\n== Bibliotecas nativas ==\n")
    for (l in libs) sb.append(l).append('\n')
    sb.append("\n== Arquivos em assets (ate 80) ==\n")
    for (a in assets) sb.append(a).append('\n')
    sb.append("\n== Textos do codigo ligados a carro, servicos e mensagens (").append(strings.size).append(") ==\n")
    for (s in strings) {
        if (sb.length > 400_000) break
        sb.append(s).append('\n')
    }
    return sb.toString()
}

/** Gera um .txt com o manifesto e os textos relevantes do codigo do app, para analise. */
internal fun MainActivity.exportAppText(app: AppEntry) {
    val info = try {
        packageManager.getApplicationInfo(app.pkg, 0)
    } catch (e: Exception) {
        Toast.makeText(this, "Não achei o app: " + e.message, Toast.LENGTH_LONG).show()
        return
    }
    val version = try { packageManager.getPackageInfo(app.pkg, 0).versionName ?: "" } catch (_: Exception) { "" }
    val name = safeName(app.pkg + (if (version.isNotEmpty()) "-$version" else "") + "-textos.txt")
    Toast.makeText(this, "Lendo o app... pode levar alguns segundos.", Toast.LENGTH_SHORT).show()
    Thread {
        try {
            val text = buildAppText(app.pkg, info)
            val where = writeDownload(name, "text/plain") { it.write(text.toByteArray(Charsets.UTF_8)) }
            runOnUiThread { Toast.makeText(this, "Textos salvos em $where", Toast.LENGTH_LONG).show() }
        } catch (e: Throwable) {
            runOnUiThread { Toast.makeText(this, "Não foi possível exportar: " + e.message, Toast.LENGTH_LONG).show() }
        }
    }.start()
}

internal fun MainActivity.chooseTileFor(app: AppEntry) {
    // Fora desta lista: o card Apps (gaveta) e o atalho Carro, para nunca perder o acesso a eles.
    val tiles = cardTiles.filter { it.key != tApps.key } + dockTiles.filter { it.key != tCar.key }
    val names = tiles.map { t ->
        val kind = if (cardTiles.any { it.key == t.key }) "Card" else "Atalho"
        val current = tileTitle(t, assignedPackage(t))
        "$kind: ${t.label}   (agora: $current)"
    }.toTypedArray()
    newDialog().setTitle("Colocar " + app.label + " em...")
        .setItems(names) { _, i ->
            val t = tiles[i]
            saveTile(t, app.pkg)
            prefs.edit().remove("tile_name_" + t.key).apply()
            refreshTiles()
            Toast.makeText(this, app.label + " agora está em " + t.label + ".", Toast.LENGTH_LONG).show()
        }
        .setNegativeButton("Cancelar", null)
        .show()
}

internal fun MainActivity.renameApp(app: AppEntry, original: String) {
    val input = LauncherDialogs.input(this, isNight).apply {
        setSingleLine(true)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
        filters = arrayOf(android.text.InputFilter.LengthFilter(30))
        setText(appAlias(app.pkg) ?: "")
        hint = original
        selectAll()
    }
    val dialog = newDialog().setTitle("Nome na gaveta")
        .setMessage("Até 30 caracteres. Deixe vazio para voltar ao nome original. Não altera o nome do app no Android.")
        .setView(input).setPositiveButton("Salvar", null).setNegativeButton("Cancelar", null).create()
    dialog.setOnShowListener {
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val name = input.text.toString().trim()
            if (name.any { Character.isISOControl(it) }) {
                input.error = "Use um nome em uma linha"
            } else {
                val e = prefs.edit()
                if (name.isEmpty()) e.remove("app_name_" + app.pkg) else e.putString("app_name_" + app.pkg, name)
                e.apply()
                refreshDrawer()
                dialog.dismiss()
            }
        }
    }
    dialog.show()
}

internal fun MainActivity.openAppInfo(pkg: String) {
    try {
        startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    } catch (e: Exception) {
        Toast.makeText(this, "Esta central não tem a tela de informações do app.", Toast.LENGTH_LONG).show()
    }
}

internal fun MainActivity.confirmUninstall(app: AppEntry, original: String) {
    newDialog().setTitle("Desinstalar $original?")
        .setMessage("Remove o app e os dados dele. O Android ainda vai pedir a confirmação final.")
        .setPositiveButton("Desinstalar") { _, _ ->
            try {
                startActivity(
                    Intent(Intent.ACTION_DELETE, Uri.parse("package:" + app.pkg))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
                prefs.edit().remove("app_name_" + app.pkg).apply()
            } catch (e: Exception) {
                Toast.makeText(this, "Não foi possível desinstalar: " + e.message, Toast.LENGTH_LONG).show()
            }
        }
        .setNegativeButton("Cancelar", null)
        .show()
}
