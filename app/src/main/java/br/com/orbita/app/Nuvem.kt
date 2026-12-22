package br.com.orbita.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.OpenableColumns
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.text.InputType
import android.util.Base64
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.EditText
import android.widget.GridView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.io.IOException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** A senha de app fica cifrada com uma chave que não sai deste aparelho. */
private object Cofrinho {
    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey("orbita-nuvem", null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder("orbita-nuvem", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
    fun close(s: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        return Base64.encodeToString(c.iv + c.doFinal(s.toByteArray()), Base64.NO_WRAP)
    }
    fun open(s: String): String? = runCatching {
        val b = Base64.decode(s, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, b, 0, 12)) }
        String(c.doFinal(b, 12, b.size - 12))
    }.getOrNull()
}

class Nuvem : Activity() {
    private val prefs by lazy { getSharedPreferences("nuvem", MODE_PRIVATE) }
    private lateinit var title: TextView
    private lateinit var list: GridView
    private lateinit var vista: Vista
    private var dav: Dav? = null
    private var path: String? = null          // null = tela com as nuvens
    private var items: List<Dav.Item> = emptyList()
    private var busy = false
    private val trail = ArrayList<String>()

    private fun inbox() = File(Environment.getExternalStorageDirectory(), Environment.DIRECTORY_DOWNLOADS + "/Órbita")

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        title = label("Nuvem", 20f, GOLD).apply { setTypeface(typeface, android.graphics.Typeface.BOLD); maxLines = 1 }
        val bar = LinearLayout(this).apply {
            setBackgroundColor(BAR); gravity = android.view.Gravity.CENTER_VERTICAL; setPadding(dp(16), 0, dp(6), 0)
            addView(title, LinearLayout.LayoutParams(0, -2, 1f))
            addView(label("⋮", 26f).apply {
                gravity = android.view.Gravity.CENTER; isFocusable = true; isClickable = true; background = focusable(); contentDescription = "Menu"
                setOnClickListener { menu(it) }
            }, LinearLayout.LayoutParams(dp(48), dp(48)))
        }
        list = GridView(this).apply { selector = focusable(); setDrawSelectorOnTop(true); selector.alpha = 110; setOnItemClickListener { _, _, i, _ -> tap(i) } }
        vista = Vista(this, list)
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(BG)
            @Suppress("DEPRECATION")
            setOnApplyWindowInsetsListener { v, i -> v.setPadding(i.systemWindowInsetLeft, i.systemWindowInsetTop, i.systemWindowInsetRight, i.systemWindowInsetBottom); i }
            addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, dp(60)))
            addView(list, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        })
        home()
    }

    override fun onDestroy() { super.onDestroy(); vista.close() }

    private fun home() {
        path = null; trail.clear(); title.text = "Nuvem"
        vista.plain(listOf("Nextcloud", "Google Drive", "OneDrive (Microsoft)").map { Vista.Entry(it, it, "", R.drawable.t_cloud) })
        list.requestFocus()
    }

    private fun tap(i: Int) {
        val p = path
        if (p == null) {
            when (i) { 0 -> nextcloud(); 1 -> startActivity(Intent(this, DriveActivity::class.java)); else -> other("OneDrive", "com.microsoft.skydrive") }
            return
        }
        val it = items.getOrNull(i) ?: return
        if (it.folder) { trail.add(p); load(it.path) }
        else confirm("Baixar ${it.name}?", "${Core.size(it.size)}\nVai para Downloads/Órbita.", "Baixar") { download(it) }
    }

    // ---------- Google Drive e OneDrive: pelo app oficial e pela tela do Android ----------
    private fun other(name: String, app: String) {
        val open = packageManager.getLaunchIntentForPackage(app) ?: packageManager.getLeanbackLaunchIntentForPackage(app)
        AlertDialog.Builder(this).setTitle(name).setItems(arrayOf("Abrir o app $name", "Pegar arquivos do $name")) { _, w ->
            when {
                open == null -> toast("Instale o app $name neste aparelho")
                w == 0 -> startActivity(open)
                else -> {
                    toast("Toque no menu ≡ e escolha $name")
                    pick(PICK_DOWNLOAD)
                }
            }
        }.show()
    }

    private fun pick(code: Int) {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        runCatching { startActivityForResult(i, code) }.onFailure { toast("Este aparelho não tem a tela de escolher arquivos") }
    }

    @Deprecated("")
    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        if (result != RESULT_OK || data == null) return
        val uris = data.clipData?.let { c -> (0 until c.itemCount).map { c.getItemAt(it).uri } } ?: listOfNotNull(data.data)
        // Só o que outro app entrega; nunca um arquivo da área privada do Órbita.
        val safe = uris.filter { it.scheme == "content" && it.authority?.startsWith(packageName) != true }
        if (safe.isEmpty()) return
        if (code == PICK_DOWNLOAD) save(safe) else upload(safe)
    }

    private fun details(u: Uri): Pair<String, Long> {
        var name = "arquivo"; var size = -1L
        runCatching {
            contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
                if (it.moveToFirst()) { name = it.getString(0) ?: name; if (!it.isNull(1)) size = it.getLong(1) }
            }
        }
        return name.replace('/', '_').trimStart('.').ifEmpty { "arquivo" } to size
    }

    private fun work(what: String, done: String, after: () -> Unit = {}, job: () -> Unit) {
        if (busy) return toast("Espere terminar")
        busy = true
        val wait = AlertDialog.Builder(this).setTitle(what).setMessage("Aguarde…").setCancelable(false).show()
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        Thread {
            val error = runCatching(job).exceptionOrNull()
            runOnUiThread {
                busy = false; window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                if (isDestroyed) return@runOnUiThread
                wait.dismiss()
                if (error == null) { if (done.isNotEmpty()) toast(done); after() }
                else AlertDialog.Builder(this).setTitle("Não deu").setMessage(error.message ?: "Confira a internet e tente de novo").setPositiveButton("OK", null).show()
            }
        }.start()
    }

    private fun scan(f: File) = MediaScannerConnection.scanFile(applicationContext, arrayOf(f.absolutePath), null, null)

    private fun save(uris: List<Uri>) = work("Baixando", "Salvo em Downloads/Órbita") {
        val dir = inbox().apply { mkdirs() }
        for (u in uris) {
            val f = Core.free(dir, details(u).first)
            try { contentResolver.openInputStream(u)!!.use { i -> f.outputStream().use { i.copyTo(it, 1 shl 16) } } }
            catch (e: Exception) { f.delete(); throw e }
            scan(f)
        }
    }

    // ---------- Nextcloud: pastas dentro do Órbita ----------
    private fun nextcloud() {
        val server = prefs.getString("servidor", null)
        val pass = prefs.getString("senha", null)?.let { Cofrinho.open(it) }
        if (server == null || pass == null) return login()
        connect(server, prefs.getString("usuario", "")!!, pass, false)
    }

    private fun field(hint: String, type: Int, value: String = "") = EditText(this).apply { this.hint = hint; setSingleLine(); inputType = type; setText(value) }

    private fun login() {
        val s = field("Endereço (ex.: nuvem.exemplo.com)", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI, prefs.getString("servidor", "")!!)
        val u = field("Usuário", InputType.TYPE_CLASS_TEXT, prefs.getString("usuario", "")!!)
        val p = field("Senha de app", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0); addView(s); addView(u); addView(p)
            addView(label("Crie a senha de app no site do Nextcloud: Configurações, Segurança.", 13f, SOFT))
        }
        AlertDialog.Builder(this).setTitle("Entrar no Nextcloud").setView(box)
            .setPositiveButton("Entrar") { _, _ -> connect(s.text.toString(), u.text.toString().trim(), p.text.toString(), true) }
            .setNegativeButton("Cancelar", null).show()
    }

    private fun connect(server: String, user: String, pass: String, keep: Boolean) {
        var d: Dav? = null; var l: List<Dav.Item> = emptyList()
        work("Conectando", "", {
            dav = d; items = l; path = d!!.root; trail.clear()
            if (keep) prefs.edit().putString("servidor", server.trim()).putString("usuario", user).putString("senha", Cofrinho.close(pass)).apply()
            show()
        }) { val c = Dav(server, user, pass); l = c.list(); d = c }
    }

    private fun load(to: String) {
        val d = dav ?: return
        var l: List<Dav.Item> = emptyList()
        work("Abrindo", "", { items = l; path = to; show() }) { l = d.list(to) }
    }

    private fun show() {
        val p = path!!
        title.text = if (p == dav!!.root) "Nextcloud" else Uri.decode(p.trimEnd('/').substringAfterLast('/'))
        val d = dav!!
        vista.show(items.map { i ->
            val picture = !i.folder && kind(File(i.name)).let { k -> k == Kind.IMAGE || k == Kind.VIDEO }
            Vista.Entry(d.root + "|" + i.path + "|" + i.size, i.name, if (i.folder) "Pasta" else Core.size(i.size), iconFor(i.name, i.folder), if (picture) { { d.preview(i.path) } } else null)
        })
        list.requestFocus()
    }

    private fun download(item: Dav.Item) = work("Baixando", "Salvo em Downloads/Órbita") {
        val dir = inbox().apply { mkdirs() }
        val f = Core.free(dir, item.name.replace('/', '_').trimStart('.').ifEmpty { "arquivo" })
        try { f.outputStream().use { dav!!.download(item.path, it) } } catch (e: Exception) { f.delete(); throw e }
        scan(f)
    }

    private fun upload(uris: List<Uri>) {
        val d = dav ?: return toast("Abra o Nextcloud de novo")
        val to = path ?: return
        work("Enviando", "Enviado", { load(to) }) {
            val taken = items.map { it.name }.toMutableSet()
            for (u in uris) {
                var (name, size) = details(u)
                if (size < 0) size = contentResolver.openFileDescriptor(u, "r")!!.use { it.statSize }
                if (size < 0) throw IOException("Não sei o tamanho de $name")
                val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
                var free = name; var n = 2
                while (free in taken) free = name.substring(0, dot) + " (${n++})" + name.substring(dot)
                taken.add(free)
                contentResolver.openInputStream(u)!!.use { d.upload(d.child(to, free), it, size) }
            }
        }
    }

    private fun menu(at: View) {
        val p = android.widget.PopupMenu(this, at); val m = p.menu
        fun add(t: String, run: () -> Unit) = m.add(t).setOnMenuItemClickListener { run(); true }
        val here = path
        if (here != null) {
            add("Enviar arquivos para cá") { pick(PICK_UPLOAD) }
            add("Nova pasta") {
                val f = field("Nome", InputType.TYPE_CLASS_TEXT)
                AlertDialog.Builder(this).setTitle("Nova pasta").setView(f).setPositiveButton("Criar") { _, _ ->
                    val n = f.text.toString().trim()
                    if (n.isEmpty() || n.contains('/') || n == "." || n == "..") toast("Nome inválido")
                    else work("Criando", "Pasta criada", { load(here) }) { dav!!.folder(dav!!.child(here, n, true)) }
                }.setNegativeButton("Cancelar", null).show()
            }
            add("Atualizar") { load(here) }
            vista.menu(m) { show() }
        }
        if (prefs.contains("senha")) add("Sair do Nextcloud") { prefs.edit().clear().apply(); dav = null; home() }
        if (m.size() == 0) add("Entrar no Nextcloud") { login() }
        p.show()
    }

    @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
    override fun onBackPressed() {
        when {
            trail.isNotEmpty() -> load(trail.removeAt(trail.size - 1))
            path != null -> home()
            else -> super.onBackPressed()
        }
    }

    private fun confirm(t: String, m: String, ok: String, run: () -> Unit) { AlertDialog.Builder(this).setTitle(t).setMessage(m).setPositiveButton(ok) { _, _ -> run() }.setNegativeButton("Cancelar", null).show() }
    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_LONG).show()

    private companion object { const val PICK_DOWNLOAD = 1; const val PICK_UPLOAD = 2 }
}
