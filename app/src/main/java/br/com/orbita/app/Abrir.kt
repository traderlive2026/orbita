package br.com.orbita.app

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.widget.Toast
import java.io.File

/** "Abrir com → Órbita": documento, foto, música, vídeo ou compactado que veio do WhatsApp, do e-mail ou de outro app. */
class Abrir : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val u = intent.data
        // Só o que outro app entrega. Um caminho direto ou o próprio Órbita poderia mostrar a pasta oculta sem senha.
        if (u == null || u.scheme != "content" || u.authority?.startsWith(packageName) == true) { Toast.makeText(applicationContext, "Não deu para abrir este arquivo", Toast.LENGTH_LONG).show(); finish(); return }
        val kind = (intent.type ?: contentResolver.getType(u)).orEmpty()
        var name = runCatching { contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } }.getOrNull() ?: u.lastPathSegment?.substringAfterLast('/') ?: "arquivo"
        name = name.replace('/', '_')
        val want = when { kind == "application/pdf" -> "pdf"; kind.startsWith("audio/") -> "mp3"; kind.startsWith("video/") -> "mp4"; kind.startsWith("text/") -> android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(kind) ?: "txt"; else -> android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(kind).orEmpty() }
        // Alguns apps mandam o nome sem o final; o tipo diz o que é.
        val fits = when (want) { "mp3" -> kindOf(name) == Kind.AUDIO; "mp4" -> kindOf(name) == Kind.VIDEO; "pdf" -> name.endsWith(".pdf", true); "" -> true; else -> Core.viewable(name) }
        if (!fits) name += ".$want"
        if (kindOf(name) == Kind.AUDIO || kindOf(name) == Kind.VIDEO) return view(Peca(name, u))
        Thread {
            val f = runCatching { val d = Temp.fresh(this); File(d, name.trimStart('.').ifEmpty { "arquivo.pdf" }).also { t -> contentResolver.openInputStream(u)!!.use { i -> t.outputStream().use { i.copyTo(it, 1 shl 18) } } } }.getOrNull()
            runOnUiThread { if (f == null) { Toast.makeText(applicationContext, "Não deu para abrir este arquivo", Toast.LENGTH_LONG).show(); finish() } else view(Peca(f)) }
        }.start()
    }
    private fun view(p: Peca) = Viewer.show(this, listOf(p), 0, false) { finish() }
    private fun Viewer.show(a: Activity, l: List<Peca>, at: Int, hidden: Boolean, end: () -> Unit) = show(a, l, at, hidden, null, end)
}

/** Lugar de passagem para abrir o que está na nuvem ou veio de outro app. Só guarda o último. */
object Temp {
    @Synchronized fun fresh(c: android.content.Context): File {
        val base = File(c.cacheDir, "abertos"); base.listFiles()?.forEach { if (System.currentTimeMillis() - it.lastModified() > 3_600_000) it.deleteRecursively() }
        return File(base, System.nanoTime().toString()).apply { mkdirs() }
    }
}
