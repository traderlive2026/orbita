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
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.io.IOException

class DriveActivity : Activity() {
    private class Place(val id: String, val name: String)

    private val trail = arrayListOf(Place("root", "Meu Drive"))
    private val here get() = trail.last()
    private lateinit var title: TextView
    private lateinit var list: ListView
    private lateinit var empty: TextView
    private lateinit var actions: LinearLayout
    private var items: List<Gdrive.Item> = emptyList()
    private val selected = LinkedHashMap<String, Gdrive.Item>()
    private var drive: Gdrive? = null
    private var busy = false

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        title = label("Google Drive", 20f, GOLD).apply { setTypeface(typeface, android.graphics.Typeface.BOLD); maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE }
        val bar = LinearLayout(this).apply {
            setBackgroundColor(BAR); gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), 0, dp(6), 0)
            addView(title, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(label("⋮", 26f).apply {
                gravity = Gravity.CENTER; isFocusable = true; isClickable = true; background = focusable(); contentDescription = "Menu"
                setOnClickListener { menu(it) }
            }, LinearLayout.LayoutParams(dp(48), dp(48)))
        }
        list = ListView(this).apply {
            selector = focusable(); setDrawSelectorOnTop(true); selector.alpha = 110
            setOnItemClickListener { _, _, i, _ -> val it = items[i]
                if (selected.isNotEmpty()) toggle(it) else if (it.folder) { trail.add(Place(it.id, it.name)); load() } else choose(it) }
            setOnItemLongClickListener { _, _, i, _ -> toggle(items[i]); true }
        }
        empty = label("", 15f, SOFT).apply { gravity = Gravity.CENTER; setPadding(dp(32), dp(32), dp(32), dp(32)) }
        actions = LinearLayout(this).apply { gravity = Gravity.CENTER; setPadding(dp(8), dp(6), dp(8), dp(8)) }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(BG)
            @Suppress("DEPRECATION")
            setOnApplyWindowInsetsListener { v, i -> v.setPadding(i.systemWindowInsetLeft, i.systemWindowInsetTop, i.systemWindowInsetRight, i.systemWindowInsetBottom); i }
            addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, dp(60)))
            addView(empty, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(list, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            addView(actions, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        })
        bar()
        val name = getPreferences(MODE_PRIVATE).getString("conta", null)
        if (name != null) signIn(Account(name, "com.google")) else chooseAccount()
    }

    override fun onResume() { super.onResume(); bar() }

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
            drive = d; Area.session = d; getPreferences(MODE_PRIVATE).edit().putString("conta", a.name).apply()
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
        work("Abrindo", "", { items = l; show() }) { _ -> l = d.list(id) }
    }

    private fun heading() {
        title.text = if (selected.isEmpty()) here.name else "${selected.size} selecionado" + if (selected.size > 1) "s" else ""
    }

    private fun show() {
        heading(); bar()
        empty.visibility = View.GONE
        if (items.isEmpty() && !busy) note("Pasta vazia.")
        list.adapter = object : BaseAdapter() {
            override fun getCount() = items.size
            override fun getItem(i: Int) = items[i]
            override fun getItemId(i: Int) = i.toLong()
            override fun getView(i: Int, old: View?, p: ViewGroup): View {
                val it = items[i]
                return LinearLayout(this@DriveActivity).apply {
                    gravity = Gravity.CENTER_VERTICAL; setPadding(dp(12), dp(6), dp(12), dp(6))
                    background = focusable(if (it.id in selected) 0xFF3A3115.toInt() else 0, 12)
                    val ext = File(it.name)
                    val icon = if (it.folder) R.drawable.t_folder else if (it.google) R.drawable.t_doc else when (kind(ext)) {
                        Kind.IMAGE -> R.drawable.t_img; Kind.VIDEO -> R.drawable.t_vid; Kind.AUDIO -> R.drawable.t_aud
                        Kind.DOC -> R.drawable.t_doc; Kind.APK -> R.drawable.t_app; else -> R.drawable.t_file }
                    addView(ImageView(this@DriveActivity).apply { setImageResource(icon) }, LinearLayout.LayoutParams(dp(48), dp(48)))
                    addView(LinearLayout(this@DriveActivity).apply {
                        orientation = LinearLayout.VERTICAL
                        addView(label(it.name, 15f).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE })
                        addView(label(if (it.folder) "Pasta" else if (it.google) "Documento do Google" else Core.size(it.size), 12f, SOFT))
                    }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(12) })
                }
            }
        }
    }

    private fun toggle(it: Gdrive.Item) {
        if (selected.remove(it.id) == null) selected[it.id] = it
        heading(); bar()
        (list.adapter as? BaseAdapter)?.notifyDataSetChanged()
    }

    private fun choose(it: Gdrive.Item) {
        AlertDialog.Builder(this).setTitle(it.name).setItems(arrayOf("Abrir", "Baixar para o aparelho", "Marcar")) { _, w ->
            when (w) { 0 -> open(it); 1 -> download(listOf(it)); else -> toggle(it) }
        }.show()
    }

    // ---------- ações ----------
    private fun bar() {
        actions.removeAllViews()
        fun add(t: String, run: () -> Unit) = actions.addView(label(t, 13f, GOLD).apply {
            gravity = Gravity.CENTER; isFocusable = true; isClickable = true; background = focusable(0xFF1B1B1B.toInt(), 24)
            setOnClickListener { run() }
        }, LinearLayout.LayoutParams(0, dp(46), 1f).apply { marginStart = dp(3); marginEnd = dp(3) })
        if (selected.isNotEmpty()) {
            val pick = selected.values.toList()
            add("Copiar") { take(pick, false) }
            add("Mover") { take(pick, true) }
            add("Baixar") { download(pick) }
            add("Apagar") { trash(pick) }
            if (pick.size == 1) add("Renomear") { rename(pick[0]) }
        } else if (Area.drive.isNotEmpty() || Area.files.isNotEmpty()) {
            add(if (Area.cut) "Mover para cá" else "Colar aqui") { paste() }
            add("Cancelar") { Area.clear(); bar() }
        }
        actions.visibility = if (actions.childCount > 0) View.VISIBLE else View.GONE
    }

    private fun take(l: List<Gdrive.Item>, cut: Boolean) {
        Area.clear(); Area.drive = l; Area.cut = cut; selected.clear(); show()
        toast("Abra o destino, no Drive ou no aparelho, e toque em \"" + (if (cut) "Mover para cá" else "Colar aqui") + "\"")
    }

    private fun paste() {
        val d = drive ?: return
        val to = here.id
        val from = Area.drive; val local = Area.files; val cut = Area.cut
        Area.clear()
        work(if (cut) "Movendo" else "Copiando", "Pronto", { load() }) { progress ->
            for (i in from) if (cut) d.move(i, to) else d.copy(i, to)
            for (f in local) {
                val old = if (f.isDirectory) f.walkTopDown().filter { it.isFile }.toList() else listOf(f)
                d.upload(f, to, progress)
                // Só apaga do aparelho depois que o Drive confirmou tudo.
                if (cut) { if (!f.deleteRecursively()) throw IOException("Foi enviado, mas o original de ${f.name} não pôde ser apagado"); scan(old) }
            }
        }
    }

    private fun scan(l: List<File>) { if (l.isNotEmpty()) MediaScannerConnection.scanFile(applicationContext, l.map { it.absolutePath }.toTypedArray(), null, null) }
    private fun inbox() = File(Environment.getExternalStorageDirectory(), Environment.DIRECTORY_DOWNLOADS + "/Órbita").apply { mkdirs() }

    private fun download(l: List<Gdrive.Item>) {
        val d = drive ?: return
        work("Baixando", "Salvo em Downloads/Órbita", { selected.clear(); show() }) { progress ->
            for (i in l) { val f = d.download(i, inbox(), progress); scan(if (f.isDirectory) f.walkTopDown().filter { it.isFile }.toList() else listOf(f)) }
        }
    }

    private fun open(item: Gdrive.Item) {
        val d = drive ?: return
        var f: File? = null
        work("Abrindo", "", {
            val file = f!!
            val i = Intent(Intent.ACTION_VIEW).setDataAndType(Arquivos.uri(file), Arquivos.type(file.name)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            runCatching { startActivity(i) }.onFailure { toast("Nenhum app abre este arquivo. Ele ficou em Downloads/Órbita.") }
        }) { progress -> f = d.download(item, inbox(), progress).also { scan(listOf(it)) } }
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
                if (isDestroyed) return@runOnUiThread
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
