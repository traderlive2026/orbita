package br.com.orbita.app

import android.accounts.Account
import android.accounts.AccountManager
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.media.MediaScannerConnection
import android.os.Bundle
import android.os.Environment
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.EditText
import android.widget.GridView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.io.IOException

class DriveActivity : Activity() {
    private class Place(val id: String, val name: String)

    private val trail = arrayListOf(Place("root", "Meu Drive"))
    private val here get() = trail.last()
    private lateinit var title: TextView
    private lateinit var list: GridView
    private lateinit var vista: Vista
    private lateinit var empty: TextView
    private lateinit var actions: LinearLayout
    private lateinit var opts: android.widget.TextView
    private var items: List<Gdrive.Item> = emptyList()
    private val selected = LinkedHashMap<String, Gdrive.Item>()
    private var drive: Gdrive? = null
    private var account = ""
    private var busy = false

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        title = label("Google Drive", 20f, GOLD).apply { setTypeface(typeface, android.graphics.Typeface.BOLD); maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE }
        val bar = LinearLayout(this).apply {
            setBackgroundColor(BAR); gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), 0, dp(6), 0)
            addView(title, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            opts = label("Opções", 14f, GOLD).apply {
                gravity = Gravity.CENTER; isFocusable = true; isClickable = true; background = focusable(0xFF2A2413.toInt(), 20); setPadding(dp(18), 0, dp(18), 0); visibility = View.GONE
                setOnClickListener { choices(selected.values.toList()) }
            }
            addView(opts, LinearLayout.LayoutParams(WRAP_CONTENT, dp(40)).apply { marginEnd = dp(4) })
            addView(label("⋮", 26f).apply {
                gravity = Gravity.CENTER; isFocusable = true; isClickable = true; background = focusable(); contentDescription = "Menu"
                setOnClickListener { menu(it) }
            }, LinearLayout.LayoutParams(dp(48), dp(48)))
        }
        list = GridView(this).apply {
            selector = focusable(); setDrawSelectorOnTop(true); selector.alpha = 110
            setOnItemClickListener { _, _, i, _ -> val it = items[i]
                if (selected.isNotEmpty()) toggle(it) else if (it.folder) { trail.add(Place(it.id, it.name)); load() } else choose(it) }
            hold { i -> items.getOrNull(i)?.let { held(it) } }
        }
        vista = Vista(this, list)
        empty = label("", 15f, SOFT).apply { gravity = Gravity.CENTER; setPadding(dp(32), dp(32), dp(32), dp(32)) }
        actions = LinearLayout(this).apply { gravity = Gravity.CENTER; setPadding(dp(8), dp(6), dp(8), dp(8)) }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(BG)
            @Suppress("DEPRECATION")
            setOnApplyWindowInsetsListener { v, i -> v.setPadding(i.systemWindowInsetLeft, i.systemWindowInsetTop, i.systemWindowInsetRight, i.systemWindowInsetBottom); i }
            if (isTv()) { setOnApplyWindowInsetsListener(null); margin(this) }
            addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, dp(60)))
            addView(empty, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(list, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            addView(actions, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        })
        bar()
        val name = intent.getStringExtra("conta")
        if (name != null) signIn(Account(name, "com.google")) else chooseAccount()
    }

    override fun onResume() { super.onResume(); bar() }

    override fun onStart() { super.onStart(); Area.shown() }
    override fun onStop() { super.onStop(); Area.hidden(this) }
    override fun onDestroy() { super.onDestroy(); vista.close() }

    // ---------- conta ----------
    @Suppress("DEPRECATION")
    private fun chooseAccount() {
        val i = AccountManager.newChooseAccountIntent(null, null, arrayOf("com.google"), null, null, null, null)
        runCatching { startActivityForResult(i, 1) }.onFailure { note("Este aparelho não tem conta Google (a Fire TV, por exemplo).") }
    }

    @Deprecated("")
    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        val name = data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME)
        if (result == RESULT_OK && name != null) signIn(Account(name, "com.google"))
        else if (drive == null) note("Nenhuma conta escolhida.\nToque em ⋮ e em \"Escolher conta\".")
    }

    private fun signIn(a: Account) {
        val manager = AccountManager.get(this)
        val scope = "oauth2:https://www.googleapis.com/auth/drive"
        // Chamado fora da tela principal: o Android mostra o pedido de permissão quando precisa.
        val token = { old: String? ->
            if (old != null) manager.invalidateAuthToken("com.google", old)
            val r = try { manager.getAuthToken(a, scope, null, this, null, null).result }
                catch (e: Exception) { throw IOException("O Google não liberou o acesso. Confira o cadastro do app (pacote e SHA-1) e se a sua conta está como usuário de teste.") }
            r.getString(AccountManager.KEY_AUTHTOKEN) ?: throw IOException("O Google não liberou o acesso")
        }
        val d = Gdrive(GoogleWeb(token))
        var l: List<Gdrive.Item> = emptyList()
        work("Entrando no Drive", "", {
            drive = d; account = a.name
            Contas.add(getSharedPreferences("nuvem", MODE_PRIVATE), Conta("drive", "", a.name))
            trail.subList(1, trail.size).clear(); items = l; show()
        }) { _ -> l = d.list() }
    }

    // ---------- lista ----------
    private fun note(t: String) { empty.text = t; empty.visibility = View.VISIBLE }

    private fun load() {
        val d = drive ?: return
        val id = here.id
        var l: List<Gdrive.Item> = emptyList()
        selected.clear(); items = emptyList(); show()
        empty.visibility = View.GONE   // ainda não se sabe se está vazia
        work("Abrindo", "", { items = l; show() }) { _ -> l = d.list(id) }
    }

    private fun heading() {
        title.text = if (selected.isEmpty()) here.name else "${selected.size} selecionado" + if (selected.size > 1) "s" else ""
    }

    private fun show() {
        heading(); bar()
        empty.visibility = View.GONE
        if (items.isEmpty() && !busy) note("Pasta vazia.")
        vista.show(items.map { i ->
            val d = drive
            Vista.Entry(i.id, i.name, if (i.folder) "Pasta" else if (i.google) "Documento do Google" else Core.size(i.size),
                if (i.google) R.drawable.t_doc else iconFor(i.name, i.folder), if (i.thumb.isEmpty() || d == null) null else { { d.thumbnail(i) } })
        }) { it in selected }
    }

    private fun toggle(it: Gdrive.Item) {
        if (selected.remove(it.id) == null) selected[it.id] = it
        heading(); bar()
        vista.refresh()
    }

    private fun choose(it: Gdrive.Item) {
        AlertDialog.Builder(this).setTitle(it.name).setItems(arrayOf("Abrir", "Baixar para o aparelho", "Marcar")) { _, w ->
            when (w) { 0 -> open(it); 1 -> download(listOf(it)); else -> toggle(it) }
        }.show()
    }

    private fun held(i: Gdrive.Item) {
        if (selected.isNotEmpty() && i.id !in selected) toggle(i)
        choices(if (selected.isEmpty()) listOf(i) else selected.values.toList())
    }

    /** As mesmas opções da lista do aparelho; aqui a primeira é baixar. */
    private fun choices(pick: List<Gdrive.Item>) {
        val one = pick.singleOrNull(); val picking = selected.isNotEmpty(); val l = ArrayList<Opcao>()
        l += Opcao("Baixar para o aparelho", R.drawable.o_down) { download(pick) }
        l += Opcao("Apagar", R.drawable.o_delete, true) { trash(pick) }
        if (picking) l += Opcao("Selecionar tudo", R.drawable.o_check) { items.forEach { selected[it.id] = it }; show() }
        else l += Opcao("Selecionar vários", R.drawable.o_check) { one?.let { toggle(it) } }
        l += Opcao("Copiar", R.drawable.o_copy) { take(pick, false) }
        l += Opcao("Mover", R.drawable.o_move) { take(pick, true) }
        if (one != null) l += Opcao("Renomear", R.drawable.o_edit) { rename(one) }
        options(one?.name ?: "${pick.size} itens", if (one == null) "As opções valem para todos os marcados" else if (one.folder) "Pasta" else Core.size(one.size), l)
    }

    // ---------- ações ----------
    private fun bar() {
        actions.removeAllViews()
        opts.visibility = if (selected.isNotEmpty()) View.VISIBLE else View.GONE
        fun add(t: String, run: () -> Unit) = actions.addView(label(t, 13f, GOLD).apply {
            gravity = Gravity.CENTER; isFocusable = true; isClickable = true; background = focusable(0xFF1B1B1B.toInt(), 24)
            setOnClickListener { run() }
        }, LinearLayout.LayoutParams(0, dp(46), 1f).apply { marginStart = dp(3); marginEnd = dp(3) })
        if (selected.isNotEmpty()) {
            // As opções ficam no botão de cima e ao segurar.
        } else if (Area.drive.isNotEmpty() || Area.files.isNotEmpty()) {
            add(if (Area.cut) "Mover para cá" else "Colar aqui") { paste() }
            add("Cancelar") { Area.clear(); bar() }
        }
        actions.visibility = if (actions.childCount > 0) View.VISIBLE else View.GONE
    }

    private fun take(l: List<Gdrive.Item>, cut: Boolean) {
        Area.clear(); Area.drive = l; Area.cut = cut; Area.session = drive; Area.account = account; selected.clear(); show()
        toast("Abra o destino, no Drive ou no aparelho, e toque em \"" + (if (cut) "Mover para cá" else "Colar aqui") + "\"")
    }

    private fun paste() {
        val d = drive ?: return
        val to = here.id
        val from = Area.drive; val local = Area.files; val cut = Area.cut
        val source = Area.session; val other = from.isNotEmpty() && Area.account != account
        val temp = File(cacheDir, "entre-contas")
        val skipped = ArrayList<String>()
        Area.clear()
        work(if (cut) "Movendo" else "Copiando", "Pronto", { load(); warn(skipped) }) { progress ->
            for (i in from) {
                if (!other) { if (cut) d.move(i, to) else d.copy(i, to); continue }
                // De uma conta para outra: passa pelo aparelho, numa pasta temporária.
                val s = source ?: throw IOException("Copie de novo")
                temp.deleteRecursively(); temp.mkdirs()
                try {
                    val before = skipped.size
                    d.upload(s.download(i, temp, {}) { skipped += it }, to, progress)
                    if (cut && skipped.size == before && !s.hasGoogle(i)) s.trash(i)
                } finally { temp.deleteRecursively() }
            }
            for (f in local) {
                val old = if (f.isDirectory) f.walkTopDown().filter { it.isFile }.toList() else listOf(f)
                d.upload(f, to, progress)
                // Só apaga do aparelho depois que o Drive confirmou tudo.
                if (cut) { if (!f.deleteRecursively()) throw IOException("Foi enviado, mas o original de ${f.name} não pôde ser apagado"); scan(old) }
            }
        }
    }

    private fun scan(all: List<File>) {
        val l = all.filter { !Core.inside(it, filesDir) }   // o que é oculto não passa pela galeria
        Data.changed(l)
        if (l.isNotEmpty()) MediaScannerConnection.scanFile(applicationContext, l.map { it.absolutePath }.toTypedArray(), null, null)
    }
    private fun inbox() = File(Environment.getExternalStorageDirectory(), Environment.DIRECTORY_DOWNLOADS + "/Órbita").apply { mkdirs() }

    private fun warn(skipped: List<String>) {
        if (skipped.isNotEmpty()) AlertDialog.Builder(this).setTitle("Alguns itens ficaram de fora").setMessage(Gdrive.skippedText(skipped)).setPositiveButton("OK", null).show()
    }

    private fun download(l: List<Gdrive.Item>) {
        val d = drive ?: return
        val skipped = ArrayList<String>()
        work("Baixando", "Salvo em Downloads/Órbita", { selected.clear(); show(); warn(skipped) }) { progress ->
            for (i in l) { val f = d.download(i, inbox(), progress) { skipped += it }; scan(if (f.isDirectory) f.walkTopDown().filter { it.isFile }.toList() else listOf(f)) }
        }
    }

    private fun open(item: Gdrive.Item) {
        val d = drive ?: return
        var f: File? = null
        // Documentos do Google chegam como PDF.
        val inside = item.google || Core.viewable(item.name)
        work("Abrindo", "", {
            val file = f!!
            if (inside) return@work Viewer.show(this, listOf(Peca(file)), 0, false)
            val i = Intent(Intent.ACTION_VIEW).setDataAndType(Arquivos.uri(file), Arquivos.type(file.name)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            runCatching { startActivity(i) }.onFailure { toast("Nenhum app abre este arquivo. Ele ficou em Downloads/Órbita.") }
        }) { progress -> f = if (inside) d.download(item, Temp.fresh(this), progress) else d.download(item, inbox(), progress).also { scan(listOf(it)) } }
    }

    private fun trash(l: List<Gdrive.Item>) {
        val d = drive ?: return
        AlertDialog.Builder(this).setTitle("Apagar ${l.size} item(ns) do Drive?")
            .setMessage("Vão para a lixeira do Drive.\n\n" + l.take(5).joinToString("\n") { it.name } + if (l.size > 5) "\n…" else "")
            .setPositiveButton("Apagar") { _, _ -> work("Apagando", "Foi para a lixeira do Drive", { load() }) { _ -> for (i in l) d.trash(i) } }
            .setNegativeButton("Cancelar", null).show()
    }

    private fun ask(t: String, value: String, ok: (String) -> Unit) {
        val f = EditText(this).apply { setText(value); setSingleLine() }
        AlertDialog.Builder(this).setTitle(t).setView(f).setPositiveButton("OK") { _, _ ->
            val n = f.text.toString().trim()
            if (n.isEmpty()) toast("Nome inválido") else ok(n)
        }.setNegativeButton("Cancelar", null).show()
    }

    private fun rename(i: Gdrive.Item) = ask("Renomear", i.name) { n ->
        val d = drive ?: return@ask
        work("Renomeando", "Pronto", { load() }) { _ -> d.rename(i, n) }
    }

    private fun menu(at: View) {
        val p = android.widget.PopupMenu(this, at); val m = p.menu
        fun add(t: String, run: () -> Unit) = m.add(t).setOnMenuItemClickListener { run(); true }
        if (drive != null) {
            add("Nova pasta") { ask("Nova pasta", "Nova pasta") { n -> val to = here.id; work("Criando", "Pasta criada", { load() }) { _ -> drive!!.newFolder(n, to) } } }
            add("Selecionar tudo") { items.forEach { selected[it.id] = it }; show() }
            add("Atualizar") { load() }
        }
        vista.menu(m) { show() }
        add("Escolher conta") { chooseAccount() }
        p.show()
    }

    /** Roda fora da tela. Se der erro no meio, recarrega para mostrar como ficou. */
    private fun work(what: String, done: String, after: () -> Unit, job: ((Long) -> Unit) -> Unit) {
        if (busy) return toast("Espere terminar")
        busy = true
        val wait = AlertDialog.Builder(this).setTitle(what).setMessage("Aguarde…").setCancelable(false).show()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        var sum = 0L
        Thread {
            val error = runCatching { job { n -> sum += n; val t = Core.size(sum); runOnUiThread { wait.setMessage(t) } } }.exceptionOrNull()
            runOnUiThread {
                busy = false; window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                if (isDestroyed) {
                    // A tela já fechou: avisa mesmo assim como terminou.
                    if (done.isNotEmpty()) Toast.makeText(applicationContext, if (error == null) done else "Não terminou: ${error.message ?: "confira a internet"}", Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }
                wait.dismiss()
                if (error == null) { if (done.isNotEmpty()) toast(done); after() }
                else {
                    AlertDialog.Builder(this).setTitle("Não deu").setMessage(error.message ?: "Confira a internet e tente de novo").setPositiveButton("OK", null).show()
                    if (items.isEmpty()) note("Não foi possível abrir.\nToque em ⋮ para tentar de novo.") else load()
                }
            }
        }.start()
    }

    @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
    override fun onBackPressed() {
        when {
            selected.isNotEmpty() -> { selected.clear(); show() }
            trail.size > 1 -> { if (busy) return; trail.removeAt(trail.size - 1); load() }
            else -> super.onBackPressed()
        }
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_LONG).show()
}
