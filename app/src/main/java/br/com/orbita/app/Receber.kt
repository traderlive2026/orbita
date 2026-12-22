package br.com.orbita.app

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.widget.Toast
import java.io.File

/** "Compartilhar → Órbita": guarda direto nas pastas ocultas. Para ver, só com digital ou senha. */
class Receber : Activity() {
    @Suppress("DEPRECATION")
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val uris: List<Uri> = if (intent.action == Intent.ACTION_SEND_MULTIPLE) intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM) ?: emptyList()
            else listOfNotNull(intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
        if (uris.isEmpty() || b != null) { finish(); return }
        val names = arrayOf("Pasta WhatsApp", "Pasta Cofre")
        android.app.AlertDialog.Builder(this).setTitle("Guardar ${uris.size} arquivo(s) em")
            .setItems(names) { _, i -> save(uris, File(filesDir, if (i == 0) "whats" else "cofre")) }
            .setOnCancelListener { finish() }.show()
    }

    private fun save(uris: List<Uri>, dir: File) {
        Toast.makeText(this, "Guardando…", Toast.LENGTH_SHORT).show()
        val app = applicationContext
        Thread {
            dir.mkdirs(); var ok = 0
            for (u in uris) {
                var d: File? = null
                try {
                    // Só aceita o que outro app entrega; nunca um arquivo da própria área do Órbita.
                    if (u.scheme != "content") continue
                    val name = (runCatching { contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } }.getOrNull()
                        ?: "arquivo").replace('/', '_').replace('\t', ' ').trimStart('.').ifEmpty { "arquivo" }
                    d = Core.free(dir, name)
                    contentResolver.openInputStream(u)!!.use { i -> d.outputStream().use { i.copyTo(it, 1 shl 18) } }
                    ok++
                } catch (e: Exception) { d?.delete() }
            }
            runOnUiThread {
                Toast.makeText(app, if (ok == uris.size) "Guardado no Órbita" else "Guardados $ok de ${uris.size}", Toast.LENGTH_LONG).show()
                finish()
            }
        }.start()
    }
}
