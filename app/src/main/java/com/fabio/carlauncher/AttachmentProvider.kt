package com.fabio.carlauncher

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException

/** Entrega os anexos da manutenção à câmera e aos leitores de PDF/imagem sem expor o armazenamento do app. */
class AttachmentProvider : ContentProvider() {
    companion object {
        const val AUTHORITY = "com.fabio.carlauncher.attachments"
        private val NAME_RE = Regex("[A-Za-z0-9-]{1,64}\\.(jpg|png|pdf)")
        fun uriFor(fileName: String): Uri = Uri.Builder().scheme("content").authority(AUTHORITY).appendPath(fileName).build()
    }

    override fun onCreate(): Boolean = true

    private fun resolve(uri: Uri): File {
        val ctx = context ?: throw FileNotFoundException()
        val name = uri.lastPathSegment ?: throw FileNotFoundException()
        if (uri.pathSegments.size != 1 || !NAME_RE.matches(name)) throw FileNotFoundException()
        val dir = MaintenanceStore.attachmentsDir(ctx)
        val f = File(dir, name)
        if (f.canonicalFile.parentFile != dir.canonicalFile) throw FileNotFoundException()
        return f
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        val f = resolve(uri)
        if (!f.isFile) throw FileNotFoundException()
        if (mode.contains('w') && f.length() > 0L) throw FileNotFoundException("somente leitura")
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.parseMode(mode))
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? {
        val f = try { resolve(uri) } catch (e: Exception) { return null }
        val cols: Array<String> = projection?.let { arrayOf(*it) } ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val row = cols.map { c ->
            when (c) {
                OpenableColumns.DISPLAY_NAME -> f.name
                OpenableColumns.SIZE -> f.length()
                else -> null
            }
        }
        return MatrixCursor(cols).apply { addRow(row) }
    }

    override fun getType(uri: Uri): String? = when (uri.lastPathSegment?.substringAfterLast('.')) {
        "pdf" -> "application/pdf"
        "png" -> "image/png"
        "jpg" -> "image/jpeg"
        else -> null
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
