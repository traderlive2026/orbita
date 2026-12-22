package br.com.orbita.app

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import java.io.File
import java.io.FileNotFoundException

/** Empresta um arquivo para outro app abrir. Nada do cofre nem da área privada passa por aqui. */
class Arquivos : ContentProvider() {
    companion object {
        fun uri(f: File): Uri = Uri.Builder().scheme("content").authority("br.com.orbita.app.arquivos").path(f.absolutePath).build()
        fun type(name: String): String = name.substringAfterLast('.', "").lowercase().let {
            if (it == "apk") "application/vnd.android.package-archive" else MimeTypeMap.getSingleton().getMimeTypeFromExtension(it) ?: "application/octet-stream"
        }
        fun allowed(c: Context, f: File): Boolean = !Core.inside(f, File(c.applicationInfo.dataDir)) && !Core.inside(f, c.filesDir)
    }
    private fun file(u: Uri): File {
        val f = File(u.path ?: throw FileNotFoundException())
        if (!allowed(context!!, f) || !f.isFile) throw FileNotFoundException()
        return f
    }
    override fun onCreate() = true
    override fun getType(uri: Uri) = type(uri.path ?: "")
    override fun query(uri: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?): Cursor {
        val f = file(uri); val cols = p ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(cols).apply { addRow(cols.map<String, Any?> { when (it) { OpenableColumns.DISPLAY_NAME -> f.name; OpenableColumns.SIZE -> f.length(); else -> null } }) }
    }
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor = ParcelFileDescriptor.open(file(uri), ParcelFileDescriptor.MODE_READ_ONLY)
    override fun insert(uri: Uri, v: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0
}
