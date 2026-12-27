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
    private var saving = false

    @Suppress("DEPRECATION")
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val uris: List<Uri> = if (intent.action == Intent.ACTION_SEND_MULTIPLE) intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM) ?: emptyList()
            else listOfNotNull(intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
        // Tela refeita antes da resposta: pergunta de novo. Se já estava guardando, não guarda duas vezes.
        if (uris.isEmpty()) Toast.makeText(applicationContext, "O Órbita guarda arquivos, não textos nem links", Toast.LENGTH_LONG).show()
        if (uris.isEmpty() || b?.getBoolean("guardando") == true) { finish(); return }
        android.app.AlertDialog.Builder(this).setTitle("Guardar ${uris.size} arquivo(s) em $SECOND?")
            .setPositiveButton("Guardar") { _, _ -> save(uris) }
            .setNegativeButton("Cancelar") { _, _ -> finish() }
            .setOnCancelListener { finish() }.show()
    }

    override fun onSaveInstanceState(b: Bundle) { super.onSaveInstanceState(b); b.putBoolean("guardando", saving) }

    private fun save(uris: List<Uri>) {
        saving = true
        // Sem poder voltar: ao fechar esta tela, o Android corta o acesso aos arquivos que faltam.
        val wait = android.app.AlertDialog.Builder(this).setMessage("Guardando…").setCancelable(false).show()
        val vault = Vault(File(filesDir, "cofre"), File(filesDir, "cofre.idx"))
        val app = applicationContext
        Thread {
            var ok = 0
            for (u in uris) {
                try {
                    // Só aceita o que outro app entrega; nunca um arquivo da própria área do Órbita.
                    if (u.scheme != "content") continue
                    val name = (runCatching { contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } }.getOrNull()
                        ?: "arquivo").replace('/', '_').replace('\t', ' ').trimStart('.').ifEmpty { "arquivo" }
                    val d = Core.staged(vault.dir, name) { t -> contentResolver.openInputStream(u)!!.use { i -> t.outputStream().use { i.copyTo(it, 1 shl 18) } } }
                    vault.forget(d.name)
                    ok++
                } catch (e: Exception) { android.util.Log.w("Orbita", "não guardou um arquivo", e) }
            }
            runOnUiThread {
                runCatching { wait.dismiss() }
                Toast.makeText(app, if (ok == uris.size) "Guardado no Órbita" else "Guardados $ok de ${uris.size}", Toast.LENGTH_LONG).show()
                finish()
            }
        }.start()
    }
}
