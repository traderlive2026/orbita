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
    private val selected = LinkedHashMap<String, Dav.Item>()
    private lateinit var actions: LinearLayout
    private lateinit var opts: android.widget.TextView
    private val trail = ArrayList<String>()

    private fun inbox() = File(Environment.getExternalStorageDirectory(), Environment.DIRECTORY_DOWNLOADS + "/Órbita")

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        title = label("Nuvem", 20f, GOLD).apply { setTypeface(typeface, android.graphics.Typeface.BOLD); maxLines = 1 }
        val bar = LinearLayout(this).apply {
            setBackgroundColor(BAR); gravity = android.view.Gravity.CENTER_VERTICAL; setPadding(dp(16), 0, dp(6), 0)
            addView(title, LinearLayout.LayoutParams(0, -2, 1f))
            opts = label("Opções", 14f, GOLD).apply {
                gravity = android.view.Gravity.CENTER; isFocusable = true; isClickable = true; background = focusable(0xFF2A2413.toInt(), 20); setPadding(dp(18), 0, dp(18), 0); visibility = View.GONE
                setOnClickListener { choices(selected.values.toList()) }
            }
            addView(opts, LinearLayout.LayoutParams(-2, dp(40)).apply { marginEnd = dp(4) })
            addView(label("⋮", 26f).apply {
                gravity = android.view.Gravity.CENTER; isFocusable = true; isClickable = true; background = focusable(); contentDescription = "Menu"
                setOnClickListener { menu(it) }
            }, LinearLayout.LayoutParams(dp(48), dp(48)))
        }
        list = GridView(this).apply { selector = focusable(); setDrawSelectorOnTop(true); selector.alpha = 110; setOnItemClickListener { _, _, i, _ -> tap(i) }
            hold { i -> val it = items.getOrNull(i); if (path != null && it != null) held(it) } }
        vista = Vista(this, list)
        actions = LinearLayout(this).apply { gravity = android.view.Gravity.CENTER; setPadding(dp(8), dp(6), dp(8), dp(8)); visibility = View.GONE }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(BG)
            @Suppress("DEPRECATION")
            setOnApplyWindowInsetsListener { v, i -> v.setPadding(i.systemWindowInsetLeft, i.systemWindowInsetTop, i.systemWindowInsetRight, i.systemWindowInsetBottom); i }
            if (isTv()) { setOnApplyWindowInsetsListener(null); margin(this) }
            addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, dp(60)))
            addView(list, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            addView(actions, LinearLayout.LayoutParams(MATCH_PARENT, -2))
        })
        home()
    }

    override fun onStart() { super.onStart(); Area.shown() }
    override fun onStop() { super.onStop(); Area.hidden(this) }
    override fun onDestroy() { super.onDestroy(); vista.close() }

    private var accounts: List<Conta> = emptyList()
    private var current: Conta? = null

    private fun home() {
        path = null; trail.clear(); selected.clear(); actions.visibility = View.GONE; opts.visibility = View.GONE; dav = null; current = null; title.text = "Nuvem"
        accounts = Contas.list(prefs)
        val rows = accounts.map { Vista.Entry(it.nome, it.nome, "", R.drawable.t_cloud) } +
            listOf("+ Google Drive", "+ Nextcloud", "+ TrueNAS / WebDAV", "OneDrive (Microsoft)").map { Vista.Entry(it, it, "", R.drawable.t_cloud) }
        vista.plain(rows)
        list.requestFocus()
    }

    override fun onResume() { super.onResume(); if (path == null) home() else bar() }

    private fun tap(i: Int) {
        val p = path
        if (p == null) {
            val c = accounts.getOrNull(i)
            if (c != null) return enter(c)
            when (i - accounts.size) {
                0 -> startActivity(Intent(this, DriveActivity::class.java))
                1 -> login("nextcloud")
                2 -> login("webdav")
                else -> other("OneDrive", "com.microsoft.skydrive")
            }
            return
        }
        val it = items.getOrNull(i) ?: return
        if (selected.isNotEmpty()) toggle(it)
        else if (it.folder) load(it.path) { trail.add(p) }
        else AlertDialog.Builder(this).setTitle(it.name).setItems((if (Core.viewable(it.name)) listOf("Abrir") else emptyList<String>()).plus(listOf("Baixar para o aparelho", "Marcar")).toTypedArray()) { d, w ->
            when ((d as AlertDialog).listView.getItemAtPosition(w)) { "Abrir" -> open(it); "Marcar" -> toggle(it); else -> download(listOf(it)) } }.show()
    }

    private fun held(i: Dav.Item) {
        if (selected.isNotEmpty() && i.path !in selected) toggle(i)
        choices(if (selected.isEmpty()) listOf(i) else selected.values.toList())
    }

    /** As mesmas opções da lista do aparelho; aqui a primeira é baixar. */
    private fun choices(pick: List<Dav.Item>) {
        val one = pick.singleOrNull(); val picking = selected.isNotEmpty(); val l = ArrayList<Opcao>()
        l += Opcao("Baixar para o aparelho", R.drawable.o_down) { download(pick) }
        l += Opcao("Apagar", R.drawable.o_delete, true) { remove(pick) }
        if (picking) l += Opcao("Selecionar tudo", R.drawable.o_check) { items.forEach { selected[it.path] = it }; show() }
        else l += Opcao("Selecionar vários", R.drawable.o_check) { one?.let { toggle(it) } }
        l += Opcao("Copiar", R.drawable.o_copy) { take(pick, false) }
        l += Opcao("Mover", R.drawable.o_move) { take(pick, true) }
        if (one != null) l += Opcao("Renomear", R.drawable.o_edit) { rename(one) }
        options(one?.name ?: "${pick.size} itens", if (one == null) "As opções valem para todos os marcados" else if (one.folder) "Pasta" else Core.size(one.size), l)
    }

    // ---------- marcar, copiar, mover, apagar ----------
    private fun toggle(i: Dav.Item) {
        if (selected.remove(i.path) == null) selected[i.path] = i
        heading(); bar(); vista.refresh()
    }

    private fun heading() {
        val d = dav ?: return; val p = path ?: return
        title.text = if (selected.isNotEmpty()) "${selected.size} selecionado" + (if (selected.size > 1) "s" else "")
            else if (p == d.root) (if (current?.tipo == "nextcloud") "Nextcloud" else "TrueNAS / WebDAV") else Uri.decode(p.trimEnd('/').substringAfterLast('/'))
    }

    private fun bar() {
        actions.removeAllViews()
        opts.visibility = if (selected.isNotEmpty()) View.VISIBLE else View.GONE
        fun add(t: String, run: () -> Unit) = actions.addView(label(t, 13f, GOLD).apply {
            gravity = android.view.Gravity.CENTER; isFocusable = true; isClickable = true; background = focusable(0xFF1B1B1B.toInt(), 24)
            setOnClickListener { run() }
        }, LinearLayout.LayoutParams(0, dp(46), 1f).apply { marginStart = dp(3); marginEnd = dp(3) })
        if (path != null && selected.isNotEmpty()) {
            // As opções ficam no botão de cima e ao segurar.
        } else if (path != null && (Area.dav.isNotEmpty() || Area.files.isNotEmpty())) {
            add(if (Area.cut) "Mover para cá" else "Colar aqui") { paste() }
            add("Cancelar") { Area.clear(); bar() }
        }
        actions.visibility = if (actions.childCount > 0) View.VISIBLE else View.GONE
    }

    private fun key() = current?.let { it.tipo + "|" + it.servidor + "|" + it.usuario } ?: ""

    private fun take(l: List<Dav.Item>, cut: Boolean) {
        Area.clear(); Area.dav = l; Area.cut = cut; Area.server = dav; Area.serverKey = key(); selected.clear(); show()
        toast("Abra o destino, na nuvem ou no aparelho, e toque em \"" + (if (cut) "Mover para cá" else "Colar aqui") + "\"")
    }

    private fun paste() {
        val d = dav ?: return
        val to = path ?: return
        val remote = Area.dav; val local = Area.files; val cut = Area.cut
        val source = Area.server; val other = remote.isNotEmpty() && Area.serverKey != key()
        Area.clear()
        work(if (cut) "Movendo" else "Copiando", "Pronto", { load(to) }) {
            for (i in remote) {
                if (!other) { d.transfer(i, to, cut); continue }
                // De um servidor para outro: passa pelo aparelho, numa pasta temporária.
                val s = source ?: throw IOException("Copie de novo")
                val temp = File(cacheDir, "entre-servidores").apply { deleteRecursively(); mkdirs() }
                try { d.send(s.fetch(i, temp), to); if (cut) s.delete(i.path) } finally { temp.deleteRecursively() }
            }
            for (f in local) {
                val old = if (f.isDirectory) f.walkTopDown().filter { it.isFile }.toList() else listOf(f)
                d.send(f, to)
                // Só apaga do aparelho depois que o servidor confirmou tudo.
                if (cut) { if (!f.deleteRecursively()) throw IOException("Foi enviado, mas o original de ${f.name} não pôde ser apagado"); old.forEach { scan(it) } }
            }
        }
    }

    /** Abre sem guardar cópia em Downloads. */
    private fun open(i: Dav.Item) {
        val d = dav ?: return; var f: File? = null
        work("Abrindo", "", { f?.let { Viewer.show(this, listOf(Peca(it)), 0, false) } }) { f = d.fetch(i, Temp.fresh(this)) }
    }

    private fun download(l: List<Dav.Item>) {
        val d = dav ?: return
        work("Baixando", "Salvo em Downloads/Órbita", { selected.clear(); show() }) {
            val dir = inbox().apply { mkdirs() }
            for (i in l) { val f = d.fetch(i, dir); if (f.isDirectory) f.walkTopDown().filter { it.isFile }.forEach { scan(it) } else scan(f) }
        }
    }

    private fun remove(l: List<Dav.Item>) {
        val d = dav ?: return; val here = path ?: return
        val warn = if (current?.tipo == "nextcloud") "Vão para a lixeira do Nextcloud, se ela estiver ligada no servidor." else "No TrueNAS / WebDAV NÃO há lixeira: não dá para desfazer."
        confirm("Apagar ${l.size} item(ns) do servidor?", warn + "\n\n" + l.take(5).joinToString("\n") { it.name } + if (l.size > 5) "\n…" else "", "Apagar") {
            work("Apagando", "Apagado", { load(here) }) { for (i in l) d.delete(i.path) }
        }
    }

    private fun rename(i: Dav.Item) {
        val d = dav ?: return; val here = path ?: return
        val f = field("Nome", InputType.TYPE_CLASS_TEXT, i.name)
        AlertDialog.Builder(this).setTitle("Renomear").setView(f).setPositiveButton("OK") { _, _ ->
            val n = f.text.toString().trim()
            if (n.isEmpty() || n.contains('/') || n == "." || n == "..") toast("Nome inválido")
            else work("Renomeando", "Pronto", { load(here) }) { d.rename(i, n) }
        }.setNegativeButton("Cancelar", null).show()
    }

    private fun enter(c: Conta) {
        if (c.tipo == "drive") return startActivity(Intent(this, DriveActivity::class.java).putExtra("conta", c.usuario))
        val pass = Cofrinho.open(c.senha) ?: return login(c.tipo, c)
        connect(c, pass, false)
    }

    private fun forget(c: Conta) = confirm("Sair desta conta?", "${c.nome}\n\nSó tira do Órbita. Os arquivos continuam no servidor.", "Sair") { Contas.remove(prefs, c); home() }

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
                if (isDestroyed) {
                    // A tela já fechou: avisa mesmo assim como terminou.
                    if (done.isNotEmpty()) Toast.makeText(applicationContext, if (error == null) done else "Não terminou: ${error.message ?: "confira a internet"}", Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }
                wait.dismiss()
                if (error == null) { if (done.isNotEmpty()) toast(done); after() }
                else AlertDialog.Builder(this).setTitle("Não deu").setMessage(error.message ?: "Confira a internet e tente de novo").setPositiveButton("OK", null).show()
            }
        }.start()
    }

    private fun scan(f: File) {
        if (Core.inside(f, filesDir)) return   // o que é oculto não passa pela galeria
        Data.changed(listOf(f)); MediaScannerConnection.scanFile(applicationContext, arrayOf(f.absolutePath), null, null)
    }

    private fun save(uris: List<Uri>) = work("Baixando", "Salvo em Downloads/Órbita") {
        val dir = inbox().apply { mkdirs() }
        for (u in uris) {
            val f = Core.staged(dir, details(u).first) { t -> contentResolver.openInputStream(u)!!.use { i -> t.outputStream().use { i.copyTo(it, 1 shl 16) } } }
            scan(f)
        }
    }

    // ---------- Nextcloud e WebDAV: pastas dentro do Órbita ----------
    private fun field(hint: String, type: Int, value: String = "") = EditText(this).apply { this.hint = hint; setSingleLine(); inputType = type; setText(value) }

    private fun login(tipo: String, old: Conta? = null) {
        val next = tipo == "nextcloud"
        val s = field(if (next) "Endereço (ex.: nuvem.exemplo.com)" else "Endereço (ex.: 192.168.0.10:30001)", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI, old?.servidor ?: "")
        val u = field("Usuário", InputType.TYPE_CLASS_TEXT, old?.usuario ?: "")
        val p = field(if (next) "Senha de app" else "Senha", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0); addView(s); addView(u); addView(p)
            addView(label(if (next) "Crie a senha de app no site do Nextcloud: Configurações, Segurança." else "No TrueNAS, instale o app WebDAV com HTTPS e login básico, e use o endereço e a porta dele.", 13f, SOFT))
        }
        AlertDialog.Builder(this).setTitle(if (next) "Entrar no Nextcloud" else "Entrar no TrueNAS / WebDAV").setView(box)
            .setPositiveButton("Entrar") { _, _ -> connect(Conta(tipo, s.text.toString().trim(), u.text.toString().trim(), pin = old?.pin ?: ""), p.text.toString(), true) }
            .setNegativeButton("Cancelar", null).show()
    }

    private fun connect(c: Conta, pass: String, keep: Boolean) {
        var d: Dav? = null; var l: List<Dav.Item> = emptyList(); var unknown: String? = null
        work("Conectando", "", {
            val print = unknown
            if (print != null) trust(c, pass, keep, print)
            else {
                dav = d; current = c; items = l; path = d!!.root; trail.clear()
                if (keep) Contas.add(prefs, Conta(c.tipo, c.servidor, c.usuario, Cofrinho.close(pass), c.pin))
                show()
            }
        }) {
            try {
                val x = if (c.tipo == "nextcloud") Dav(c.servidor, c.usuario, pass, pin = c.pin) else Dav(c.servidor, c.usuario, pass, path = "/", pin = c.pin)
                l = x.list(); d = x
            } catch (e: javax.net.ssl.SSLException) {
                // Servidor de casa costuma ter certificado próprio: a pessoa confere e decide.
                if (c.pin.isNotEmpty()) throw IOException("O certificado do servidor mudou. Se foi você que trocou, saia da conta e entre de novo.")
                unknown = Dav.certificate(c.servidor)
            }
        }
    }

    private fun trust(c: Conta, pass: String, keep: Boolean, print: String) =
        confirm("Certificado não reconhecido", "Isso é comum em servidor de casa, como o TrueNAS. Só continue se o servidor for seu e você estiver numa rede de confiança.\n\nImpressão digital (SHA-256):\n$print", "Confiar") {
            connect(Conta(c.tipo, c.servidor, c.usuario, pin = print), pass, keep)
        }

    /** O caminho de volta só muda depois que a pasta abriu mesmo. */
    private fun load(to: String, opened: () -> Unit = {}) {
        val d = dav ?: return
        var l: List<Dav.Item> = emptyList()
        work("Abrindo", "", { opened(); selected.clear(); items = l; path = to; show() }) { l = d.list(to) }
    }

    private fun show() {
        heading(); bar()
        val d = dav!!
        vista.show(items.map { i ->
            val picture = current?.tipo == "nextcloud" && !i.folder && kind(File(i.name)).let { k -> k == Kind.IMAGE || k == Kind.VIDEO }
            Vista.Entry(d.root + "|" + i.path + "|" + i.size, i.name, if (i.folder) "Pasta" else Core.size(i.size), iconFor(i.name, i.folder), if (picture) { { d.preview(i.path) } } else null)
        }) { key -> selected.values.any { key == d.root + "|" + it.path + "|" + it.size } }
        list.requestFocus()
    }

    private fun upload(uris: List<Uri>) {
        val d = dav ?: return toast("Abra a conta de novo")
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
            add("Selecionar tudo") { items.forEach { selected[it.path] = it }; show() }
            add("Atualizar") { load(here) }
            vista.menu(m) { show() }
        }
        val c = current
        if (here != null && c != null) add("Sair desta conta") { forget(c) }
        if (here == null) for (x in accounts) add("Sair: ${x.nome}") { forget(x) }
        if (m.size() == 0) add("Nenhuma conta ainda") {}
        p.show()
    }

    @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
    override fun onBackPressed() {
        when {
            busy -> {}
            selected.isNotEmpty() -> { selected.clear(); show() }
            trail.isNotEmpty() -> load(trail.last()) { trail.removeAt(trail.size - 1) }
            path != null -> home()
            else -> super.onBackPressed()
        }
    }

    private fun confirm(t: String, m: String, ok: String, run: () -> Unit) { AlertDialog.Builder(this).setTitle(t).setMessage(m).setPositiveButton(ok) { _, _ -> run() }.setNegativeButton("Cancelar", null).show() }
    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_LONG).show()

    private companion object { const val PICK_DOWNLOAD = 1; const val PICK_UPLOAD = 2 }
}
