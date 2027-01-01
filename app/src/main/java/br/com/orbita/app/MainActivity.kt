package br.com.orbita.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.hardware.biometrics.BiometricPrompt
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.provider.Settings
import android.text.InputType
import android.text.TextUtils
import android.util.LruCache
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.util.concurrent.Executors

/** Nome da pasta oculta. No disco ela continua em "cofre", para nada se perder. */
const val SECOND = "Reservado"

class MainActivity : Activity() {
    /** Uma tela: nome, como carregar e se faz parte do cofre. */
    class Screen(val title: String, val secret: Boolean = false, val dir: File? = null, val kindOf: String = "files", val wipe: ((List<File>) -> Unit)? = null, val load: () -> List<File> = { emptyList() }) {
        var position = 0
        var focus = -1                    // o item que foi aberto: na TV, o Voltar para nele
        var items: List<File>? = null     // o que já foi carregado: voltar para esta tela é imediato
    }

    private val main = Handler(Looper.getMainLooper())
    private val disk = Executors.newSingleThreadExecutor()
    private val small = Executors.newFixedThreadPool(2)
    // Cada trabalho na sua fila: a lista da pasta nunca espera atrás de miniaturas.
    private val io = Executors.newFixedThreadPool(3)
    private val stat = Executors.newFixedThreadPool(4)
    private val calm = java.util.concurrent.ThreadFactory { r -> Thread(r).apply { priority = Thread.MIN_PRIORITY } }
    private val ahead = Executors.newSingleThreadExecutor(calm)
    /** As miniaturas pedidas por último (as que estão na tela) saem primeiro. */
    private val pictures = java.util.concurrent.ThreadPoolExecutor(3, 3, 0, java.util.concurrent.TimeUnit.SECONDS,
        object : java.util.concurrent.LinkedBlockingDeque<Runnable>() { override fun offer(e: Runnable) = offerFirst(e) }, calm)
    /** Pastas já lidas, para abrir na hora; a leitura de verdade roda logo atrás e corrige a tela se algo mudou. */
    private val dirs = object : LruCache<String, List<Entry>>(60_000) { override fun sizeOf(k: String, v: List<Entry>) = v.size + 1 }
    private val counts = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private val asked = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val minis by lazy { File(cacheDir, "minis") }
    private val thumbs = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 8).toInt()) { override fun sizeOf(k: String, v: Bitmap) = v.byteCount }

    private val stack = ArrayList<Screen>()
    val screen get() = stack.last()
    private lateinit var title: TextView
    private lateinit var body: FrameLayout
    private lateinit var actions: LinearLayout
    /** Só aparece com itens marcados: Apagar, Copiar e Compartilhar tomam o lugar dos três pontinhos. */
    private lateinit var opts: LinearLayout
    private lateinit var dots: TextView
    private val selected = LinkedHashSet<File>()
    /** A barrinha da música que continua tocando. */
    private lateinit var song: LinearLayout
    private lateinit var songName: TextView
    private lateinit var songKey: Botao
    private val songWatch: () -> Unit = {
        val p = Som.player
        song.visibility = if (p != null && !Som.secret) View.VISIBLE else View.GONE
        songName.text = Som.error ?: (Som.title + if (Som.artist.isEmpty()) "" else "  ·  " + Som.artist)
        songKey.forma = if (p?.playWhenReady == true) Botao.Forma.PAUSAR else Botao.Forma.TOCAR
    }
    private var files: List<File> = emptyList()
    private var unlocked = false
    private var busy = false
    private var seq = 0
    /** Perguntas e menus abertos: ao trancar a pasta oculta, nenhum pode sobrar na tela. */
    private val asking = ArrayList<() -> Unit>()
    private fun <T : android.app.Dialog> T.mine(): T { asking.add { dismiss() }; if (screen.secret) window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE); return this }
    private var width = 0

    val vault by lazy { Vault(File(filesDir, "cofre"), File(filesDir, "cofre.idx")) }
    private val prefs by lazy { getSharedPreferences("orbita", MODE_PRIVATE) }

    private val pinch by lazy {
        ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            private var total = 1f
            private var done = false
            override fun onScaleBegin(d: ScaleGestureDetector): Boolean { total = 1f; done = false; return true }
            override fun onScale(d: ScaleGestureDetector): Boolean {
                total *= d.scaleFactor
                // Afastar os dois dedos pede a senha da pasta oculta; juntar abre os apps duplicados.
                if (!done && (total < .72f || total > 1.4f)) { done = true; if (total > 1f || BuildConfig.TV) openSecret() else openCopies() }
                return true
            }
        })
    }
    private var pinching = false

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        title = label("", 20f, GOLD).apply { setTypeface(typeface, android.graphics.Typeface.BOLD); maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE }
        val bar = LinearLayout(this).apply {
            setBackgroundColor(BAR); gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8), 0, dp(6), 0)
            addView(title, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            opts = LinearLayout(this@MainActivity).apply { gravity = Gravity.CENTER_VERTICAL; visibility = View.GONE }
            addView(opts, LinearLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT))
            dots = label("⋮", 26f); addView(dots.apply {
                gravity = Gravity.CENTER; isFocusable = true; isClickable = true; background = focusable(); contentDescription = "Menu"
                setOnClickListener { press(it) }
            }, LinearLayout.LayoutParams(dp(48), dp(48)))
        }
        // Controle remoto não faz pinça: na TV, segurar OK no nome de cima abre o cofre.
        title.isFocusable = true; title.background = focusable(); title.setPadding(dp(8), dp(8), dp(8), dp(8)); title.setOnLongClickListener { openSecret(); true }
        body = FrameLayout(this)
        actions = LinearLayout(this).apply { gravity = Gravity.CENTER; setPadding(dp(8), dp(6), dp(8), dp(8)); visibility = View.GONE }
        song = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; setBackgroundColor(BAR); setPadding(dp(8), 0, dp(6), 0); visibility = View.GONE
            songName = label("", 14f).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END; gravity = Gravity.CENTER_VERTICAL; background = focusable(); isFocusable = true; isClickable = true; setPadding(dp(12), 0, dp(8), 0); setOnClickListener { Viewer.music(this@MainActivity) } }
            songKey = Botao(this@MainActivity, Botao.Forma.PAUSAR, "Tocar ou pausar") { Som.toggle() }
            addView(songName, LinearLayout.LayoutParams(0, dp(48), 1f)); addView(songKey, LinearLayout.LayoutParams(dp(48), dp(48)))
            addView(Botao(this@MainActivity, Botao.Forma.FECHAR, "Parar a música") { Som.stop() }, LinearLayout.LayoutParams(dp(48), dp(48)))
        }
        Som.watchers += songWatch; songWatch()
        setContentView(LinearLayout(this).apply {
            // Android 15 em diante desenha por baixo das barras do sistema: abre espaço para elas.
            @Suppress("DEPRECATION")
            setOnApplyWindowInsetsListener { v, i -> v.setPadding(i.systemWindowInsetLeft, i.systemWindowInsetTop, i.systemWindowInsetRight, i.systemWindowInsetBottom); i }
            orientation = LinearLayout.VERTICAL; setBackgroundColor(BG)
            addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, dp(60)))
            addView(body, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            addView(song, LinearLayout.LayoutParams(MATCH_PARENT, dp(56)))
            addView(actions, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            if (isTv()) { setOnApplyWindowInsetsListener(null); margin(this) }
        })
        pinch.isQuickScaleEnabled = false
        Updater.clean(this); Updater.onTv = isTv()
        stack.add(Screen("Órbita", kindOf = "home"))
        render()
        // Quem tinha desligado "abrir ao conectar" continua com tudo desligado.
        if (!autoOpen()) runCatching { setAutoOpen(false) }
        if (!access()) askAccess() else openVolume(intent)
        ahead.execute { Minis.trim(minis); if (access()) Lixeira.purge(volumes()) }
    }

    /** Girou a tela ou abriu o aparelho dobrável: refaz as colunas para a largura nova. */
    override fun onConfigurationChanged(c: android.content.res.Configuration) {
        super.onConfigurationChanged(c)
        if (c.screenWidthDp == width || stack.isEmpty()) return
        grid?.let { screen.position = it.firstVisiblePosition }
        grid = null; render()
    }

    override fun onDestroy() {
        super.onDestroy()
        Som.watchers -= songWatch
        seq++   // o que ainda estiver lendo não tenta mais mexer nesta tela
        main.removeCallbacksAndMessages(null)
        for (e in listOf(io, stat, ahead, pictures, small, sweep)) e.shutdownNow()
    }

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        pinch.onTouchEvent(e)
        if (e.actionMasked == MotionEvent.ACTION_DOWN) pinching = false
        if (e.pointerCount > 1 && !pinching) {
            // Dois dedos não é toque: cancela o que o primeiro dedo tinha começado.
            pinching = true
            val c = MotionEvent.obtain(e); c.action = MotionEvent.ACTION_CANCEL; super.dispatchTouchEvent(c); c.recycle()
        }
        return if (pinching) true else super.dispatchTouchEvent(e)
    }

    override fun onNewIntent(i: Intent) { super.onNewIntent(i); openVolume(i) }

    /** O app foi chamado por causa de um pendrive ou cartão: vai direto para ele. */
    private fun openVolume(i: Intent) {
        val usb = i.action == USB_ATTACHED
        val path = i.getStringExtra("volume")
        i.removeExtra("volume")
        if (usb) { setIntent(Intent(this, MainActivity::class.java)); if (access()) waitUsb(removable().map { it.second.path }.toSet(), 0) }
        else if (path != null) openPath(path)
    }

    /** Só abre um caminho que seja mesmo de um pendrive ou cartão conectado. Diz se ele está aberto. */
    private fun openPath(path: String): Boolean {
        val (name, dir) = removable().firstOrNull { it.second.path == path } ?: return false
        if (stack.any { it.dir?.path == path }) return true
        if (busy || screen.secret || selected.isNotEmpty() || isFinishing) return false
        while (stack.size > 1) stack.removeAt(stack.size - 1)
        grid = null; folder(dir, name)
        android.util.Log.i("Orbita", "aberto ao conectar: $path")
        return true
    }

    /**
     * O aviso de "USB conectado" chega alguns segundos antes de o Android terminar de preparar o pendrive.
     * Espera por ele (até 25 s) e abre assim que aparecer.
     */
    private fun waitUsb(before: Set<String>, tries: Int) {
        if (isDestroyed) return
        val now = removable().map { it.second.path }
        // O que apareceu depois do aviso; ou, passado um instante, o único que há (já estava pronto quando o app abriu).
        val pick = now.firstOrNull { it !in before } ?: now.singleOrNull()?.takeIf { tries >= 4 }
        if (pick != null) { openPath(pick); return }
        if (tries == 2 && stack.size == 1) toast("Preparando o pendrive…")
        if (tries < 50) main.postDelayed({ waitUsb(before, tries + 1) }, 500)
    }

    private val connected by lazy { android.content.ComponentName(this, Conectado::class.java) }
    private val plugged by lazy { android.content.ComponentName(packageName, "br.com.orbita.app.Pendrive") }
    private fun autoOpen() = packageManager.getComponentEnabledSetting(connected) != PackageManager.COMPONENT_ENABLED_STATE_DISABLED
    private fun setAutoOpen(on: Boolean) {
        val state = if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        packageManager.setComponentEnabledSetting(connected, state, PackageManager.DONT_KILL_APP)
        packageManager.setComponentEnabledSetting(plugged, state, PackageManager.DONT_KILL_APP)
    }

    private fun toggleAutoOpen() {
        if (autoOpen()) { setAutoOpen(false); return toast("Não vai mais abrir sozinho") }
        setAutoOpen(true)
        toast("Pronto. Ao conectar o pendrive, se o Android perguntar, escolha o Órbita e marque \"sempre\".")
        if (!isTv() && Build.VERSION.SDK_INT >= 29 && !Settings.canDrawOverlays(this)) askOverlay()
    }

    private fun askOverlay() {
        val xiaomi = listOf("xiaomi", "redmi", "poco").any { it == Build.MANUFACTURER.lowercase() || it == Build.BRAND.lowercase() }
        confirm("Uma permissão", "Para o Órbita abrir sozinho também com cartão de memória, ligue \"Sobrepor a outros apps\" para ele." +
            if (xiaomi) "\n\nNo HyperOS, ligue também \"Início automático\" e \"Exibir janelas pop-up em segundo plano\", nos detalhes do app." else "", "Abrir ajustes") {
            runCatching { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))) }
                .onFailure { toast("Este aparelho não tem essa permissão nos ajustes") }
        }
    }

    private fun screenMargin() {
        val values = intArrayOf(0, 3, 5, 7, 10)
        AlertDialog.Builder(this).setTitle("Margem da tela")
            .setItems(arrayOf("Sem margem", "Pequena", "Normal", "Grande", "Muito grande")) { _, i ->
                getSharedPreferences("tela", 0).edit().putInt("margem", values[i]).apply(); recreate()
            }.show()
    }

    // ---------- permissão ----------
    private fun access(): Boolean = if (Build.VERSION.SDK_INT >= 30 && !BuildConfig.TV) Environment.isExternalStorageManager()
        else checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    private fun askAccess() {
        // O pacote comum instalado numa TV troca para o de TV, onde a permissão fica gravada.
        if (!BuildConfig.TV && Build.VERSION.SDK_INT >= 30 && isTv()) {
            confirm("Versão para TV", "Nesta TV a permissão só fica gravada na versão do Órbita para TV. Instalar agora?", "Instalar") {
                toast("Baixando a versão para TV…")
                Updater.tv { r -> if (r == null) toast("Não consegui baixar. Verifique a internet.") else Updater.install(this, r) { m -> if (m.isNotEmpty()) toast(m) } }
            }
            return
        }
        AlertDialog.Builder(this).setTitle("Acesso aos arquivos").setMessage("Para mostrar e organizar seus arquivos, o Órbita precisa da sua permissão.")
            .setPositiveButton("Permitir") { _, _ ->
                if (Build.VERSION.SDK_INT >= 30 && !BuildConfig.TV) {
                    runCatching { startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName"))) }
                        .recoverCatching { startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
                        .onFailure { toast("Abra Ajustes, Apps, Órbita, Permissões") }
                } else requestPermissions(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE), 1)
            }.setNegativeButton("Agora não", null).show()
    }
    override fun onRequestPermissionsResult(r: Int, p: Array<out String>, g: IntArray) { render() }

    override fun onResume() {
        super.onResume()
        // O Android pode ter fechado esta tela enquanto criava o espaço das cópias: volta para onde a pessoa estava.
        if (prefs.contains("criando_em")) { // Vale por pouco tempo: um lembrete esquecido não pode abrir a tela sem a senha.
            if (System.currentTimeMillis() - prefs.getLong("criando_em", 0) in 0..180_000 && Copias.state(this) == Copias.Estado.PRONTO) { unlocked = true; showCopies() }
            // Ele costuma refazer a tela mais de uma vez: o lembrete só some quando tudo sossega.
            main.postDelayed({ prefs.edit().remove("criando_em").remove("criando").apply() }, 8000) }
        if (stack.isNotEmpty()) render()
        // Abrir ao conectar já vem ligado; a permissão que falta é pedida uma única vez.
        if (!isTv() && access() && Build.VERSION.SDK_INT >= 29 && !Settings.canDrawOverlays(this) && !prefs.getBoolean("pediu_abrir", false) &&
            packageManager.getComponentEnabledSetting(connected) != PackageManager.COMPONENT_ENABLED_STATE_DISABLED) {
            prefs.edit().putBoolean("pediu_abrir", true).apply()
            askOverlay()
        }
    }

    /** Saiu do app: o cofre fecha na hora. */
    override fun onStop() {
        super.onStop()
        unregisterReceiver(volumes)
        if (!isChangingConfigurations) { leftAt = android.os.SystemClock.elapsedRealtime(); lock()
            // Saiu do Órbita sem ir para uma cópia: os ícones delas somem do celular.
            if (!away && !Guarda.opening() && Copias.hides(this)) Copias.pause(this, true) }
        Area.hidden(this)
    }
    private fun lock() {
        if (away) return   // foi o próprio Órbita que chamou o instalador do Android: volta já
        unlocked = false
        if (Viewer.secret) Viewer.close()
        if (stack.any { it.secret }) {
            asking.toList().forEach { runCatching(it) }; asking.clear()
            while (stack.size > 1 && stack.any { it.secret }) stack.removeAt(stack.size - 1)
            thumbs.evictAll(); selected.clear(); render()
        }
    }

    // ---------- cofre ----------
    fun openSecret() = behind { go(secretHome()) }
    private var goal: () -> Unit = {}
    /** O que fica atrás da senha: a pasta oculta e os apps duplicados. */
    private fun behind(then: () -> Unit) {
        if (isFinishing || screen.secret || busy) return
        goal = then
        if (unlocked) return then()
        val hash = prefs.getString("senha", null)
        if (hash == null) return newPassword { unlocked = true; then() }
        val finger = prefs.getBoolean("digital", true) && Build.VERSION.SDK_INT >= 28 && packageManager.hasSystemFeature(PackageManager.FEATURE_FINGERPRINT)
        if (finger) askFinger() else askPassword()
    }

    private fun askFinger() {
        BiometricPrompt.Builder(this).setTitle("Órbita").setDescription("Toque no leitor de digital")
            .setNegativeButton("Usar senha", mainExecutor) { _, _ -> askPassword() }.build()
            .authenticate(CancellationSignal(), mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(r: BiometricPrompt.AuthenticationResult) { unlocked = true; goal() }
                override fun onAuthenticationError(code: Int, m: CharSequence) {
                    if (code != BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED && code != BiometricPrompt.BIOMETRIC_ERROR_CANCELED) askPassword()
                }
            })
    }

    private fun field(hint: String) = EditText(this).apply {
        this.hint = hint; setSingleLine(); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
    }
    private fun column(vararg v: View) = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0); v.forEach { addView(it) } }

    private fun askPassword() {
        val f = field("Senha")
        dialog("Digite a senha", column(f), "Abrir") {
            if (Core.same(Core.hash(f.text.toString(), prefs.getString("sal", "")!!), prefs.getString("senha", "")!!)) { unlocked = true; goal() }
            else toast("Senha errada")
        }
    }

    private fun newPassword(then: () -> Unit) {
        val a = field("Senha (4 ou mais)"); val b = field("Repita a senha")
        dialog("Crie a senha das pastas ocultas", column(a, b, label("Guarde bem: não há como recuperar.", 13f, SOFT)), "Salvar") {
            val s = a.text.toString()
            when {
                s.length < 4 -> { toast("Use 4 ou mais"); newPassword(then) }
                s != b.text.toString() -> { toast("As senhas não são iguais"); newPassword(then) }
                else -> { val salt = Core.salt(); prefs.edit().putString("sal", salt).putString("senha", Core.hash(s, salt)).apply(); then() }
            }
        }
    }

    private fun secretHome(): Screen {
        // Havia duas pastas ocultas; o que estava na outra vem para a única.
        runCatching { vault.absorb(Vault(File(filesDir, "whats"), File(filesDir, "whats.idx"))) }
        return vaultScreen(vault, SECOND)
    }
    private fun vaultScreen(v: Vault, name: String) = Screen(name, true, v.dir, "vault") { list(v.dir) }

    private fun picker(name: String, load: () -> List<File>) {
        go(Screen(name, true, kindOf = "pick", load = load)); toast("Toque nos que quer ocultar")
    }

    /** Uma lista só, com tudo do aparelho: o cofre separa por tipo sozinho. */
    private fun addToVault() = picker("Escolha os arquivos") { Data.all(this, null) }

    /** O cofre abre já organizado por tipo; só aparece o que tem alguma coisa. */
    private fun vaultTiles(s: Screen, my: Int) {
        val dir = s.dir!!
        body.removeAllViews()
        io.execute {
            val found = list(dir).groupBy { kind(it) }
            main.post {
                if (my != seq) return@post
                if (found.isEmpty()) return@post show(emptyList())
                files = emptyList(); grid = null
                val groups = listOf(Triple(Kind.IMAGE, "Fotos", R.drawable.t_img), Triple(Kind.VIDEO, "Vídeos", R.drawable.t_vid),
                    Triple(Kind.DOC, "Documentos", R.drawable.t_doc), Triple(Kind.AUDIO, "Áudios", R.drawable.t_aud),
                    Triple(Kind.FOLDER, "Pastas", R.drawable.t_folder), Triple(Kind.APK, "Aplicativos", R.drawable.t_app), Triple(Kind.OTHER, "Outros", R.drawable.t_file))
                val l = groups.filter { it.first in found }.map { (k, name, icon) ->
                    Tile(name, "${found[k]!!.size} " + if (found[k]!!.size == 1) "item" else "itens", icon) {
                        go(Screen(name, true, kindOf = "vaultType") { list(dir).filter { kind(it) == k } })
                    }
                }
                val g = tiles(l); body.removeAllViews(); body.addView(g); g.requestFocus(); back(g, s)
            }
        }
    }

    // ---------- navegação ----------
    fun go(s: Screen) { screen.position = grid?.firstVisiblePosition ?: 0; grid = null; selected.clear(); asking.clear(); stack.add(s); render() }

    @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
    override fun onBackPressed() {
        when {
            selected.isNotEmpty() -> { selected.clear(); render() }
            stack.size > 1 -> { grid = null; val gone = stack.removeAt(stack.size - 1); if (gone.secret && !screen.secret) { unlocked = false; thumbs.evictAll() }; render() }
            else -> super.onBackPressed()
        }
    }

    private fun inApp(d: File) = d.path.startsWith(filesDir.path) || d.path.startsWith(applicationInfo.dataDir)
    private fun dotted() = prefs.getBoolean("ocultos", false)

    /** Lê a pasta do disco (fora da tela) e guarda o resultado para a próxima visita. */
    private fun list(d: File): List<File> {
        val secret = inApp(d)
        var raw = Core.entries(d, stat)
        // Pendrive recém-conectado pode levar um instante para responder.
        if (raw == null && d.path in roots) for (i in 1..8) { Thread.sleep(350); raw = Core.entries(d, stat); if (raw != null) break }
        if (raw == null) dirs.remove(d.path)
        else if (!secret) { dirs.put(d.path, raw); counts[d.path] = raw.count { dotted() || !Core.veiled(it.name) } }
        return Core.order(raw ?: emptyList(), prefs.getString("ordem", "nome"), dotted() || secret)
    }

    /** A mesma pasta, como estava na última leitura. Sai na hora. */
    private fun remembered(d: File): List<File>? = dirs.get(d.path)?.let { Core.order(it, prefs.getString("ordem", "nome"), dotted()) }

    /** Enquanto a pessoa olha a lista, adianta a leitura das primeiras subpastas: ao tocar, já estão prontas. */
    private fun readAhead(l: List<File>, my: Int) {
        val subs = l.asSequence().filter { it.isDirectory && dirs.get(it.path) == null }.take(24).toList()
        if (subs.isEmpty()) return
        ahead.execute {
            for (d in subs) {
                if (my != seq) return@execute
                val raw = Core.entries(d) ?: continue
                dirs.put(d.path, raw); counts[d.path] = raw.count { dotted() || !Core.veiled(it.name) }
            }
            main.post { if (my == seq) (grid?.adapter as? BaseAdapter)?.notifyDataSetChanged() }
        }
    }

    /** Depois de copiar, mover ou apagar, nada do que estava guardado vale mais. */
    private fun forgetAll() { dirs.evictAll(); counts.clear(); asked.clear(); summary = null; stack.forEach { it.items = null } }

    fun folder(d: File, name: String = d.name, secret: Boolean = false) = go(Screen(name, secret, d) { list(d) })

    fun render() {
        if (isDestroyed) return
        val s = screen; val my = ++seq
        width = resources.configuration.screenWidthDp
        if (s.secret) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        headline(); bar(s)
        if (s.kindOf in listOf("home", "vault", "apps", "copies", "copy", "analysis", "clean")) grid = null
        when (s.kindOf) {
            "home" -> home()
            "vault" -> vaultTiles(s, my)
            "apps" -> apps(my)
            "copies", "copy" -> copies(my, s.kindOf == "copy")
            "analysis" -> analysis(my)
            "clean" -> clean()
            else -> {
                // Primeiro o que já se sabe (na hora); a leitura do disco roda atrás e só mexe na tela se algo mudou.
                val known = s.items ?: s.dir?.takeIf { !s.secret }?.let { remembered(it) }?.also { s.items = it }
                if (known != null) show(known)
                else {
                    grid?.let { s.position = it.firstVisiblePosition }; grid = null
                    body.removeAllViews()
                    // Só avisa que está carregando se demorar de verdade: nas pastas comuns a lista chega antes.
                    main.postDelayed({ if (my == seq && s.items == null && body.childCount == 0) body.addView(note("Carregando…")) }, 250)
                }
                io.execute {
                    val t = android.os.SystemClock.elapsedRealtime()
                    val l = runCatching { s.load() }.getOrDefault(emptyList())
                    android.util.Log.i("Orbita", "lista \"${s.title}\": ${l.size} itens lidos em ${android.os.SystemClock.elapsedRealtime() - t} ms" + if (known != null) " (a tela ja mostrava)" else "")
                    main.post {
                        if (my != seq) return@post
                        if (!Core.equal(s.items, l)) { s.items = l; show(l); if (s.wipe != null) bar(s) }
                        if (s.dir != null && !s.secret) readAhead(l, my)
                    }
                }
            }
        }
    }

    private fun note(t: String) = label(t, 15f, SOFT).apply { gravity = Gravity.CENTER; setPadding(dp(32), dp(32), dp(32), dp(32)) }

    // ---------- início ----------
    private class Tile(val name: String, var info: String, val icon: Int, val open: () -> Unit)

    private fun columns(min: Int) = maxOf(3, resources.configuration.screenWidthDp / min)

    private fun tiles(list: List<Tile>, pie: Float = 0f): GridView {
        val g = GridView(this).apply {
            numColumns = columns(150); setPadding(dp(4), dp(12), dp(4), dp(12)); clipToPadding = false; verticalSpacing = dp(8); selector = focusable()
            setDrawSelectorOnTop(false)
        }
        g.adapter = object : BaseAdapter() {
            override fun getCount() = list.size
            override fun getItem(i: Int) = list[i]
            override fun getItemId(i: Int) = i.toLong()
            override fun getView(i: Int, old: View?, p: ViewGroup): View {
                val t = list[i]; val room = (p.width - p.paddingLeft - p.paddingRight) / columns(150) - dp(9)
                return LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(2), dp(8), dp(2), dp(8))
                    val art: View = if (t.icon == 0) Pie(this@MainActivity, pie) else ImageView(this@MainActivity).apply { setImageResource(t.icon) }
                    addView(art, LinearLayout.LayoutParams(dp(92), dp(92)))
                    addView(label(t.name, 14f).apply { gravity = Gravity.CENTER; maxLines = 1; ellipsize = TextUtils.TruncateAt.END; fit(room) })
                    addView(label(t.info, 12f, SOFT).apply { gravity = Gravity.CENTER; maxLines = 1; tag = "info$i"; fit(room) })
                }
            }
        }
        g.setOnItemClickListener { _, _, i, _ -> screen.focus = i; list[i].open() }
        return g
    }

    /** Com o controle remoto, voltar para uma tela para no item que tinha sido aberto. */
    private fun back(g: GridView, s: Screen) { if (!g.isInTouchMode && s.focus in 0 until g.adapter.count) g.setSelection(s.focus) }

    private fun home() {
        val st = runCatching { StatFs(Data.root().path) }.getOrNull()
        val all = st?.totalBytes ?: 0; val free = st?.availableBytes ?: 0; val used = if (all > 0) 1f - free.toFloat() / all else 0f
        fun category(n: String, k: Kind) = { go(Screen(n) { Data.all(this, k) }) }
        val list = listOf(
            Tile("Armazenamento", "${Core.size(all - free)} / ${Core.size(all)}", R.drawable.t_disk) { folder(Data.root(), "Armazenamento") },
            Tile("Downloads", " ", R.drawable.t_down) { folder(Data.downloads(), "Downloads") },
            Tile("Análise", "${(used * 100).toInt()}% em uso", 0) { go(Screen("Análise", kindOf = "analysis")) },
            Tile("Imagens", " ", R.drawable.t_img, category("Imagens", Kind.IMAGE)),
            Tile("Áudio", " ", R.drawable.t_aud, category("Áudio", Kind.AUDIO)),
            Tile("Vídeos", " ", R.drawable.t_vid, category("Vídeos", Kind.VIDEO)),
            Tile("Documentos", " ", R.drawable.t_doc, category("Documentos", Kind.DOC)),
            Tile("Aplicativos", " ", R.drawable.t_app) { go(Screen("Aplicativos", kindOf = "apps")) },
            Tile("Novos arquivos", " ", R.drawable.t_new) { go(Screen("Novos arquivos") { Data.all(this, null, 200) }) },
            Tile("Nuvem", "Drive, OneDrive…", R.drawable.t_cloud) { startActivity(Intent(this, Nuvem::class.java)) },
            Tile("Cometa", "Enviar e receber", R.drawable.t_cometa) { cometa() },
            Tile("Limpar o celular", "Repetidos e inúteis", R.drawable.t_clean) { goClean() },
            Tile("Lixeira", " ", R.drawable.t_trash) { goTrash() }) +
            removable().map { (name, dir) ->
                Tile(name, "${Core.size(dir.usableSpace)} livres", R.drawable.t_usb) { folder(dir, name) }
            }
        // Os números da última vez aparecem na hora; a conta nova só é refeita se já tiver passado um tempo.
        summary?.forEach { (i, t) -> list[i].info = t }
        val g = tiles(list, used); body.removeAllViews(); body.addView(g); g.requestFocus(); back(g, screen)
        val my = seq
        if (summary != null && android.os.SystemClock.elapsedRealtime() - summaryAt < 20_000) return
        small.execute {
            val byKind = Data.all(this, null).groupBy { kind(it) }
            fun info(l: List<File>?) = if (l == null) "0" else "${Core.size(l.sumOf { it.length() })} (${l.size})"
            val d = Data.downloads().list()?.count { dotted() || !Core.veiled(it) }
            val infos = mapOf(1 to (d?.let { Core.items(it) } ?: " "), 3 to info(byKind[Kind.IMAGE]), 4 to info(byKind[Kind.AUDIO]),
                5 to info(byKind[Kind.VIDEO]), 6 to info(byKind[Kind.DOC]), 7 to "${launchable().size} apps",
                12 to Lixeira.count(volumes()).let { if (it == 0) "Vazia" else Core.items(it) })
            main.post {
                summary = infos; summaryAt = android.os.SystemClock.elapsedRealtime()
                if (my != seq) return@post
                infos.forEach { (i, t) -> list[i].info = t }
                (g.adapter as BaseAdapter).notifyDataSetChanged()
            }
        }
    }
    private var summary: Map<Int, String>? = null
    private var summaryAt = 0L

    /** Pendrives e cartões SD que estão conectados agora. */
    private fun removable(): List<Pair<String, File>> {
        val manager = getSystemService(android.os.storage.StorageManager::class.java)
        val old by lazy { getExternalFilesDirs(null).filterNotNull() }
        return manager.storageVolumes.filter { it.isRemovable && it.state.startsWith(Environment.MEDIA_MOUNTED) }.mapNotNull { v ->
            val dir = if (Build.VERSION.SDK_INT >= 30) v.directory
                else old.firstOrNull { manager.getStorageVolume(it)?.uuid == v.uuid }?.path?.substringBefore("/Android/")?.let { File(it) }
            dir?.let { v.getDescription(this) to it }
        }.also { l -> roots = l.map { it.second.path }.toSet(); everRoots.addAll(roots) }
    }
    @Volatile private var roots: Set<String> = emptySet()
    private val everRoots = HashSet<String>()

    /** Tiraram o pendrive: sai das telas dele, em vez de deixar uma lista que não existe mais. */
    private fun leaveGone(ejected: String? = null) {
        val now = removable().map { it.second.path }.filter { it != ejected }
        val lost = everRoots.filter { it !in now }
        if (lost.isEmpty()) return
        fun gone(f: File?) = f != null && lost.any { f.path == it || f.path.startsWith("$it/") }
        for (r in lost) { dirs.snapshot().keys.filter { it == r || it.startsWith("$r/") }.forEach { dirs.remove(it) } }
        if (Area.files.any { gone(it) }) Area.files = emptyList()
        val at = stack.indexOfFirst { gone(it.dir) }
        if (at > 0) {
            Viewer.close(); if (Som.now?.file?.let { gone(it) } == true) Som.stop(); selected.clear(); grid = null
            while (stack.size > at) stack.removeAt(stack.size - 1)
            toast("O pendrive foi retirado"); render()
            android.util.Log.i("Orbita", "retirado: saiu das telas do pendrive")
        }
    }

    /** Colocaram ou tiraram um pendrive com o app na tela. */
    private val volumes = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: android.content.Context, i: Intent) {
            if (stack.isEmpty()) return
            val path = i.data?.path
            if (i.action == Intent.ACTION_MEDIA_MOUNTED) {
                // Conectou: vai direto para ele (se a opção estiver ligada); senão, só atualiza a tela inicial.
                if (!(path != null && autoOpen() && access() && openPath(path)) && screen.kindOf == "home") render()
            } else {
                leaveGone(path)
                if (screen.kindOf == "home") render()
            }
        }
    }
    override fun onStart() {
        super.onStart(); Area.shown()
        // Largou o instalador aberto e só voltou depois: pede a senha de novo.
        if (away && android.os.SystemClock.elapsedRealtime() - leftAt > 120_000) { away = false; lock() }
        val f = android.content.IntentFilter().apply {
            addAction(Intent.ACTION_MEDIA_MOUNTED); addAction(Intent.ACTION_MEDIA_UNMOUNTED); addAction(Intent.ACTION_MEDIA_EJECT)
            addAction(Intent.ACTION_MEDIA_REMOVED); addAction(Intent.ACTION_MEDIA_BAD_REMOVAL); addDataScheme("file") }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(volumes, f, RECEIVER_NOT_EXPORTED) else registerReceiver(volumes, f)
        // Enquanto o app esteve fora da tela, outro app pode ter mexido nos arquivos, e o pendrive pode ter saído.
        counts.clear(); asked.clear()
        if (stack.isNotEmpty()) leaveGone()
    }

    private fun cometa() {
        val i = packageManager.getLaunchIntentForPackage(COMETA) ?: packageManager.getLeanbackLaunchIntentForPackage(COMETA)
        if (i != null) startActivity(i)
        else confirm("Você ainda não tem o Cometa", "Deseja instalar a versão mais nova?", "Instalar") {
            toast("Procurando o Cometa…")
            // Na TV vai o pacote próprio de TV do Cometa.
            Updater.latest("traderlive2026/cometa", if (isTv() && Build.VERSION.SDK_INT >= 30) "Cometa-TV" else "Cometa", COMETA) { r ->
                if (r == null) toast("Não consegui baixar. Verifique a internet.")
                else { toast("Baixando o Cometa ${r.version}…"); Updater.install(this, r) { m -> if (m.isNotEmpty()) toast(m) } }
            }
        }
    }

    // ---------- lista de arquivos ----------
    private var grid: GridView? = null

    private var gridOf: Screen? = null
    /** Como a lista aparece: 0 em linhas, 1 fotos, 2 filmes, 3 estante de livretos, 4 ícones. */
    private var gridLook = 0

    /** O "Modo de exibir" escolhido: 0 lista, 1 ícones, 2 miniaturas; -1 enquanto não escolheu. */
    private fun mode() = prefs.getInt("exibir", -1)

    /** Colunas da lista: uma só enquanto tudo cabe na tela; com muitos arquivos, a tela larga usa mais. */
    private fun rows(n: Int): Int {
        val c = resources.configuration
        return if (n * 68 * maxOf(1f, c.fontScale) <= c.screenHeightDp - 110) 1 else maxOf(1, c.screenWidthDp / 420)
    }

    private fun show(l: List<File>) {
        if (selected.isNotEmpty()) selected.retainAll(l.toSet())
        val s = screen
        val looks = l.groupingBy { if (it.isDirectory) Forma.PASTA else caraDe(it.name).forma }.eachCount()
        val photo = looks[Forma.FOTO] ?: 0; val film = looks[Forma.FILME] ?: 0; val book = looks[Forma.LIVRO] ?: 0
        val art = if ((photo + film) * 2 <= l.size) 3 else if (film > photo) 2 else 1
        // O que a pessoa escolheu em "Modo de exibir" vale sempre. Sem escolha, o app decide: havendo PDF ou livro na pasta, vira estante.
        val look = when (mode()) { 0 -> 0; 1 -> 4; 2 -> art; else -> if (l.isEmpty() || (art == 3 && book == 0)) 0 else if (book * 2 > l.size) 3 else art }
        // A mesma tela, do mesmo jeito: troca só o conteúdo, sem remontar a lista nem perder o lugar.
        val now = grid
        if (now != null && gridOf === s && gridLook == look && l.isNotEmpty() && now.isAttachedToWindow) {
            files = l; if (look == 0) now.numColumns = rows(l.size); (now.adapter as BaseAdapter).notifyDataSetChanged(); return
        }
        files = l; body.removeAllViews()
        if (l.isEmpty()) {
            val t = when {
                s.kindOf == "trash" -> "A lixeira está vazia."
                s.kindOf == "vault" -> "Vazio.\n\nToque em \"+ Adicionar\" para escolher o que ocultar."
                !access() && !s.secret -> "Sem permissão para ver os arquivos.\nToque em ⋮ e em \"Permitir acesso\"."
                else -> "Nada aqui."
            }
            body.addView(note(t)); grid = null; return
        }
        val g = GridView(this).apply {
            numColumns = if (look == 1) columns(120) else if (look == 2) maxOf(2, resources.configuration.screenWidthDp / 190) else if (look == 3) columns(128) else if (look == 4) columns(96) else rows(l.size)
            setPadding(dp(6), dp(6), dp(6), dp(6)); clipToPadding = false; verticalSpacing = dp(4); horizontalSpacing = dp(4); selector = focusable()
            setDrawSelectorOnTop(true); selector.alpha = 110
        }
        g.adapter = object : BaseAdapter() {
            override fun getCount() = files.size
            override fun getItem(i: Int) = files[i]
            override fun getItemId(i: Int) = i.toLong()
            override fun getView(i: Int, old: View?, p: ViewGroup) = row(files[i], look, old)
        }
        g.setOnItemClickListener { _, _, i, _ -> files.getOrNull(i)?.let { if (selected.isNotEmpty() || s.kindOf == "pick") toggle(it) else { s.focus = i; open(it) } } }
        g.hold { i -> files.getOrNull(i)?.let { held(it) } }
        grid = g; gridOf = s; gridLook = look; body.addView(g); g.setSelection(s.position); g.requestFocus(); back(g, s)
    }

    private class Row(val img: ImageView, val name: TextView, val info: TextView) { var marked: Boolean? = null; var path = "" }

    /** Quantos itens a pasta tem. Se ainda não se sabe, conta fora da tela e preenche quando chegar. */
    private fun count(f: File, r: Row): String {
        val p = f.path
        counts[p]?.let { return Core.items(it) }
        val all = dotted() || screen.secret
        if (asked.add(p)) ahead.execute {
            try {
                if (r.path != p) return@execute
                val n = counts[p] ?: (runCatching { File(p).list() }.getOrNull()?.count { all || !Core.veiled(it) } ?: 0).also { counts[p] = it }
                main.post { if (r.path == p) r.info.text = Core.items(n) }
            } finally { asked.remove(p) }
        }
        return " "
    }

    private fun row(f: File, look: Int, old: View?): View {
        val v = (old as? LinearLayout) ?: LinearLayout(this).apply {
            val img = ImageView(this@MainActivity)
            val name = label("", if (look > 0) 12f else 15f).apply { if (look >= 3) { setLines(2); gravity = Gravity.CENTER_HORIZONTAL } else maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE }
            val info = label("", 12f, SOFT)
            if (look > 0) {
                orientation = LinearLayout.VERTICAL; setPadding(dp(3), dp(3), dp(3), dp(3))
                addView(img, LinearLayout.LayoutParams(MATCH_PARENT, dp(when (look) { 1 -> 108; 2 -> 118; 4 -> 64; else -> 158 }))); addView(name)
                if (look == 2 || look == 3) addView(info.apply { maxLines = 1; if (look == 3) gravity = Gravity.CENTER_HORIZONTAL })
            } else {
                gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8), dp(6), dp(8), dp(6))
                addView(img, LinearLayout.LayoutParams(dp(52), dp(52)))
                addView(LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL; addView(name); addView(info) },
                    LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(12) })
            }
            layoutParams = AbsListView.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
            tag = Row(img, name, info)
        }
        val r = v.tag as Row
        // Nada aqui consulta o disco: tudo vem do que foi lido junto com a lista.
        val marked = selected.isNotEmpty() && f in selected
        if (r.marked != marked) { r.marked = marked; v.background = focusable(if (marked) 0xFF3A3115.toInt() else 0, 12); r.img.foregroundGravity = Gravity.TOP or Gravity.END; r.img.foreground = if (marked) getDrawable(R.drawable.o_marked) else null }
        r.name.text = f.name
        r.path = f.path
        val k = kind(f); val face = if (f.isDirectory) Forma.PASTA else caraDe(f.name).forma
        val w = dp(when (look) { 0 -> 52; 1 -> 120; 2 -> 176; 4 -> 64; else -> 120 }); val h = dp(when (look) { 0 -> 52; 1 -> 108; 2 -> 118; 4 -> 64; else -> 158 })
        val key = f.path + ":" + f.lastModified() + ":" + f.length() + ":" + look
        val more = lengths.get(key)
        val trash = screen.kindOf == "trash"
        r.info.text = if (trash) (if (f.isDirectory) "Pasta" else Core.size(f.length())) + "  ·  " + Lixeira.daysLeft(f).let { if (it <= 0) "some hoje" else if (it == 1) "some em 1 dia" else "some em $it dias" }
            else if (f.isDirectory) count(f, r) else Core.size(f.length()) + if (more.isNullOrEmpty()) "" else "  ·  $more"
        r.img.tag = key
        val cached = thumbs.get(key)
        // Foto ocupa o quadro todo; o resto mostra o desenho inteiro.
        fun put(b: Bitmap, real: Boolean) { r.img.scaleType = if (real && face == Forma.FOTO) ImageView.ScaleType.CENTER_CROP else ImageView.ScaleType.FIT_CENTER; r.img.setImageBitmap(b) }
        if (cached != null) put(cached, true) else put(Arte.icon(this, f.name, f.isDirectory, w, h), false)
        // O que é oculto só tem miniatura na memória; o resto fica guardado para a próxima vez.
        val keep = if (screen.secret || inApp(f)) null else minis
        // Em "Ícones" aparece só o desenho do formato, sem ler o arquivo (menos o app, que tem ícone próprio).
        val art = cached == null && (look != 4 || face == Forma.APP) && face in listOf(Forma.FOTO, Forma.FILME, Forma.LIVRO, Forma.DISCO, Forma.APP) && plain.get(key) == null
        val time = !trash && look != 4 && more == null && (k == Kind.AUDIO || k == Kind.VIDEO)
        if (art || time) pictures.execute {
            if (r.img.tag != key) return@execute
            if (art) {
                val raw = if (face == Forma.APP) appIcon(f) else Minis.load(keep, f, maxOf(w, h))
                if (raw == null) plain.put(key, true) else {
                    val b = if (face == Forma.FOTO) raw else Arte.cover(this, f.name, raw, w, h)
                    thumbs.put(key, b); main.post { if (r.img.tag == key) put(b, true) }
                }
            }
            if (time) { val t = Data.length(f); lengths.put(key, t); if (t.isNotEmpty()) main.post { if (r.img.tag == key) r.info.text = Core.size(f.length()) + "  ·  $t" } }
        }
        return v
    }

    /** Quem não tem capa (uma música sem imagem, por exemplo) não é procurado de novo a cada rolagem. */
    private val plain = LruCache<String, Boolean>(4000)
    private val lengths = LruCache<String, String>(4000)
    @Suppress("DEPRECATION")
    private fun appIcon(f: File): Bitmap? = runCatching {
        val i = packageManager.getPackageArchiveInfo(f.path, 0)!!.applicationInfo!!.apply { sourceDir = f.path; publicSourceDir = f.path }
        val d = i.loadIcon(packageManager); Bitmap.createBitmap(dp(96), dp(96), Bitmap.Config.ARGB_8888).also { b -> d.setBounds(0, 0, b.width, b.height); d.draw(android.graphics.Canvas(b)) }
    }.getOrNull()

    private fun headline() {
        title.text = if (selected.isEmpty()) screen.title else "${selected.size} marcado" + if (selected.size > 1) "s" else ""
        title.textSize = if (selected.isEmpty()) 20f else if (selected.size > 9 && resources.configuration.screenWidthDp < 480) 12f else 16f
    }

    private fun toggle(f: File) {
        if (!selected.remove(f)) selected.add(f)
        headline()
        (grid?.adapter as? BaseAdapter)?.notifyDataSetChanged()
        bar(screen)
    }

    /** O botão do topo: marca a lista inteira ou desmarca, sem sair do lugar em que a lista estava. */
    private fun markAll(on: Boolean) {
        if (on) selected.addAll(files) else selected.clear()
        headline(); (grid?.adapter as? BaseAdapter)?.notifyDataSetChanged(); bar(screen)
        (if (on) opts.getChildAt(0) else dots)?.requestFocus()
    }

    private fun open(f: File) {
        if (screen.kindOf == "trash") return trashed(listOf(f), true)
        look(f)
    }

    private fun look(f: File) {
        if (f.isDirectory) return folder(File(f.path), f.name, screen.secret)
        val k = kind(f); val hide = screen.secret
        if (Core.viewable(f.name) || Tipo.guess(f) != null) { val same = files.filter { kind(it) == k && Core.viewable(it.name) }.takeIf { f in it } ?: listOf(f)
            Viewer.show(this, same.map { Peca(it) }, same.indexOf(f), hide, if (hide) null else { p -> p.file?.let { external(it) } },
                share = if (hide) null else { p -> p.file?.let { send(listOf(it), true) } }, unpacked = if (hide) null else { d -> Data.changed(leaves(d)); forgetAll(); folder(d, d.name, false) }); return }
        if (hide) return toast("Este tipo abre em outro app. Use \"Mostrar\" para tirar do cofre.")
        external(f)
    }

    private fun external(f: File) {
        val i = Intent(Intent.ACTION_VIEW).setDataAndType(Arquivos.uri(f), Arquivos.type(f.name)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        // "Outro app" é outro mesmo: o próprio Órbita fica fora da lista.
        val c = Intent.createChooser(i, "Abrir com").putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(android.content.ComponentName(this, Abrir::class.java)))
        val any = packageManager.queryIntentActivities(i, 0).any { it.activityInfo.packageName != packageName }
        if (!any) return toast("Nenhum outro app abre este arquivo")
        runCatching { startActivity(c) }.onFailure { toast("Nenhum app abre este arquivo") }
    }

    // ---------- ações ----------
    private fun bar(s: Screen) {
        actions.removeAllViews()
        val picking = selected.isNotEmpty() && s.kindOf != "pick"
        opts.removeAllViews(); opts.visibility = if (picking) View.VISIBLE else View.GONE
        val narrow = resources.configuration.screenWidthDp < 480
        fun key(t: String, icon: Int, color: Int = TEXT, says: String = t, run: (List<File>) -> Unit) = opts.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; isFocusable = true; isClickable = true; background = focusable(0, 12); contentDescription = says
            addView(ImageView(this@MainActivity).apply { setImageResource(icon); setColorFilter(color) }, LinearLayout.LayoutParams(dp(24), dp(24)))
            addView(label(t, 10f, color).apply { maxLines = 1; gravity = Gravity.CENTER })
            // Quem copia, move ou apaga recebe arquivos comuns, que consultam o disco na hora.
            setOnClickListener { run(selected.map { File(it.path) }) }
        }, LinearLayout.LayoutParams(dp((if (t.length > 12) 84 else if (t.length > 8) 74 else 54) - if (narrow) 8 else 0), dp(54)))
        if (picking) {
            val all = selected.size >= files.size; val says = if (all) "Desmarcar tudo" else "Selecionar tudo"
            key(if (!narrow) says else if (all) "Nenhum" else "Tudo", R.drawable.o_check, GOLD, says) { markAll(!all) }
            key("Apagar", R.drawable.o_delete, 0xFFE57373.toInt()) { delete(it) }
            if (s.kindOf == "trash") key("Restaurar", R.drawable.o_back) { untrash(it) }
            else { key("Copiar", R.drawable.o_copy) { take(it, false) }; if (s.secret) key("Mostrar", R.drawable.o_open) { restore(it) } else key("Compartilhar", R.drawable.o_share) { send(it) } }
        }
        // Dourado: há algo copiado, e o menu começa por "Colar aqui".
        val paste = pasting(s)
        dots.setTextColor(if (paste) GOLD else TEXT); dots.contentDescription = if (picking) "Mais opções" else if (paste) "Menu, com Colar" else "Menu"
        fun add(t: String, run: () -> Unit) = actions.addView(label(t, 13f, GOLD).apply {
            gravity = Gravity.CENTER; isFocusable = true; isClickable = true; background = focusable(0xFF1B1B1B.toInt(), 24)
            setOnClickListener { run() }
        }, LinearLayout.LayoutParams(0, dp(46), 1f).apply { marginStart = dp(3); marginEnd = dp(3) })
        // Quem copia, move ou apaga recebe arquivos comuns, que consultam o disco na hora (não a foto tirada pela lista).
        if (selected.isNotEmpty() && s.kindOf == "pick") {
            val pick = selected.map { File(it.path) }
            add("Ocultar ${pick.size}") { hide(pick) }
        } else if (selected.isNotEmpty()) {
            // Com itens marcados, as ações ficam em cima, no lugar dos três pontinhos.
        } else if (s.kindOf == "vault" || s.kindOf == "vaultType") {
            add("+ Adicionar") { addToVault() }
        } else if (s.wipe != null && !s.items.isNullOrEmpty()) {
            val l = s.items!!; val sum = l.sumOf { it.length() }
            add("Apagar tudo: ${Core.items(l.size)}" + if (sum > 0) " (${Core.size(sum)})" else "") { s.wipe.invoke(l) }
        }
        actions.visibility = if (actions.childCount > 0) View.VISIBLE else View.GONE
    }

    private fun pasting(s: Screen) = selected.isEmpty() && Area.any && s.dir != null && s.kindOf == "files"

    /** Os três pontinhos: com itens marcados, o resto das opções deles; sem nada marcado, o menu da tela. */
    private fun press(at: View) { if (selected.isNotEmpty() && screen.kindOf != "pick") choices(selected.toList()) else menu(at) }

    private fun take(l: List<File>, cut: Boolean) {
        Area.clear(); Area.files = l; Area.cut = cut; selected.clear(); render()
        toast("Abra a pasta de destino e toque nos três pontinhos: \"" + (if (cut) "Mover para cá" else "Colar aqui") + "\" é o primeiro")
    }

    /** Roda uma operação fora da tela, mostrando o andamento, e avisa a galeria do que mudou. */
    private fun work(what: String, done: String, after: () -> Unit = {}, job: (MutableList<File>, (Long) -> Unit) -> Unit) {
        if (busy) return toast("Espere terminar a operação anterior")
        busy = true
        val wait = AlertDialog.Builder(this).setTitle(what).setMessage("Aguarde…").setCancelable(false).show()
        var sum = 0L; var last = 0L
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        disk.execute {
            val changed = ArrayList<File>()
            val error = runCatching {
                job(changed) { n -> sum += n; if (sum - last > 4_000_000) { last = sum; val t = Core.size(sum); main.post { wait.setMessage(t) } } }
            }.exceptionOrNull()
            scan(changed)
            main.post {
                busy = false; window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                runCatching { wait.dismiss() }
                // O Android refez a tela durante a operação: esta já não existe, então só avisa como terminou.
                if (isDestroyed) {
                    val t = if (error == null) done else "Não terminou: ${error.message ?: "falha"}"
                    if (t.isNotEmpty()) Toast.makeText(applicationContext, t, Toast.LENGTH_LONG).show()
                    return@post
                }
                selected.clear(); forgetAll(); render()
                if (error == null) { if (done.isNotEmpty()) toast(done); after() } else alert("Não terminou", error.message ?: "Falha")
            }
        }
    }

    private fun scan(l: List<File>) {
        val seen = l.filter { !Core.inside(it, filesDir) }
        Data.changed(seen)
        val out = seen.map { it.absolutePath }
        if (out.isEmpty()) return
        val left = java.util.concurrent.atomic.AtomicInteger(out.size)
        MediaScannerConnection.scanFile(applicationContext, out.toTypedArray(), null) { _, _ ->
            // O índice do Android terminou de se atualizar: as telas que vêm dele (Imagens, Vídeos…) mostram o que é novo.
            if (left.decrementAndGet() == 0) main.post { if (!isDestroyed && !busy && screen.dir == null && screen.kindOf == "files") render() }
        }
    }

    /** Todos os arquivos de uma pasta, para a galeria esquecer ou aprender cada um. */
    private fun leaves(f: File): List<File> = if (f.isDirectory) f.walkTopDown().filter { it.isFile }.toList() else listOf(f)

    private fun paste(dir: File) {
        val l = Area.files; val remote = Area.drive; val cut = Area.cut; val session = Area.session
        val cloud = Area.dav; val server = Area.server
        val skipped = ArrayList<String>()
        Area.clear()
        work(if (cut) "Movendo" else "Copiando", "Pronto", { if (skipped.isNotEmpty()) alert("Alguns itens ficaram de fora", Gdrive.skippedText(skipped)) }) { changed, moved ->
            for (i in remote) {
                val d = session ?: throw java.io.IOException("Abra o Drive de novo")
                val before = skipped.size
                changed += leaves(d.download(i, dir, moved) { skipped += it })
                // Só vai para a lixeira do Drive depois de baixado e conferido.
                if (cut && skipped.size == before && !d.hasGoogle(i)) d.trash(i)
            }
            for (i in cloud) {
                val d = server ?: throw java.io.IOException("Abra a nuvem de novo")
                changed += leaves(d.fetch(i, dir, moved))
                if (cut) d.delete(i.path)
            }
            for (f in l) {
                val old = leaves(f)
                val d = if (cut) Core.move(f, dir, moved) else Core.copy(f, dir, moved)
                if (cut) { changed += old; left(f) }
                changed += leaves(d)
            }
        }
    }

    /** Um item saiu do cofre: a pasta de origem dele não vale para o próximo com o mesmo nome. */
    private fun left(f: File) { if (f.parentFile == vault.dir && !f.exists()) vault.forget(f.name) }

    private fun hide(l: List<File>) {
        val start = {
            val into = vault
            val picking = screen.kindOf == "pick"
            work("Ocultando", "Guardado em $SECOND", { if (picking && screen.kindOf == "pick") onBackPressed() }) { changed, moved ->
                for (f in l) { val old = leaves(f); old.forEach { Minis.forget(minis, it) }; try { into.hide(f, moved) } finally { changed += old; Data.erase(applicationContext, old) } }
                // Nem no que estava copiado para colar, nem na barra da música.
                main.post { Area.files = Area.files.filter { File(it.path).exists() }; if (Som.list.any { p -> p.file != null && !File(p.file.path).exists() }) Som.stop() }
            }
        }
        val ask = {
            confirm("Ocultar ${l.size} item(ns)?", "Saem da galeria e dos outros apps e ficam só dentro do Órbita. Se o Órbita for apagado sem manter os dados, eles se perdem. " +
                "Cópias já enviadas para a nuvem continuam lá.", "Ocultar", start)
        }
        if (prefs.getString("senha", null) == null) newPassword(ask) else ask()
    }

    private fun restore(l: List<File>) {
        val v = vault
        val fallback = File(Data.downloads(), "Órbita")
        var away = 0
        work("Devolvendo", "", {
            toast(if (away == 0) "Voltou para a pasta de origem" else if (away == l.size) "Salvo em Downloads/Órbita" else "$away de ${l.size} em Downloads/Órbita; o resto voltou para a origem")
        }) { changed, moved ->
            for (f in l) {
                val d = if (f.parentFile == v.dir) v.restore(f, fallback, moved) else Core.move(f, fallback.apply { mkdirs() }, moved)
                if (d.parentFile == fallback) away++
                changed += leaves(d)
            }
        }
    }

    /** Apagar manda para a lixeira. Só some de vez o que já está nela e o que é do Reservado, que não pode aparecer em outro lugar. */
    private fun delete(l: List<File>) {
        val names = l.take(5).joinToString("\n") { it.name } + if (l.size > 5) "\n… e mais ${l.size - 5}" else ""
        val trash = l.all { Lixeira.holds(it) }; val secret = l.any { inApp(it) }
        if (trash || secret) return confirm("Apagar ${Core.items(l.size)} para sempre?", (if (secret) "O que está no $SECOND não passa pela lixeira. " else "") + "Não dá para desfazer.\n\n$names", "Apagar") {
            work("Apagando", "Apagado para sempre") { changed, _ ->
                for (f in l) if (trash) Lixeira.erase(f) else { val old = leaves(f); val ok = f.deleteRecursively(); changed += old; left(f); if (!ok) throw java.io.IOException("Não deu para apagar ${f.name}") }
            }
        }
        confirm("Apagar ${Core.items(l.size)}?", (if (l.size == 1) "Vai" else "Vão") + " para a lixeira e ${if (l.size == 1) "some" else "somem"} de vez depois de ${Lixeira.DAYS} dias.\n\n$names", "Apagar") {
            work("Apagando", "Foi para a lixeira") { changed, _ ->
                for (f in l) { val old = leaves(f); Lixeira.put(f, volume(f)); changed += old }
                main.post { if (Som.now?.file?.let { !File(it.path).exists() } == true) Som.stop(); Area.files = Area.files.filter { File(it.path).exists() } }
            }
        }
    }

    // ---------- lixeira ----------
    private fun volumes(): List<File> = listOf(Data.root()) + roots.map { File(it) }
    /** O armazenamento em que o arquivo está: a lixeira é sempre a do mesmo lugar. */
    private fun volume(f: File): File = volumes().firstOrNull { f.path.startsWith(it.path + "/") } ?: File(Regex("^/storage/[^/]+").find(f.path)?.value ?: throw java.io.IOException("Não encontrei a lixeira deste armazenamento"))

    private fun goTrash() = go(Screen("Lixeira", kindOf = "trash") { val v = volumes(); Lixeira.purge(v); Lixeira.items(v) })

    private fun trashed(marked: List<File>, open: Boolean = false) {
        val pick = marked.map { File(it.path) }; val one = marked.singleOrNull(); val l = ArrayList<Opcao>()
        l += Opcao("Restaurar", R.drawable.o_back) { untrash(pick) }
        if (open && one != null && !one.isDirectory) l += Opcao("Abrir", R.drawable.o_open) { look(one) }
        l += Opcao("Apagar para sempre", R.drawable.o_delete, true) { delete(pick) }
        if (selected.isEmpty()) l += Opcao("Selecionar vários", R.drawable.o_check) { one?.let { toggle(it) } } else more(l)
        val from = one?.let { Lixeira.from(it)?.parentFile?.name }
        options(one?.name ?: "${marked.size} itens", if (from != null) "Estava em $from" else "Na lixeira", l).mine()
    }

    private fun untrash(l: List<File>) {
        val fallback = File(Data.downloads(), "Órbita"); var away = 0
        work("Restaurando", "", { toast(if (away == 0) "Voltou para a pasta de origem" else "$away de ${l.size} em Downloads/Órbita, porque a pasta de origem não existe mais") }) { changed, moved ->
            for (f in l) { val d = Lixeira.restore(f, fallback, moved); if (d.parentFile == fallback) away++; changed += leaves(d) }
        }
    }

    private fun emptyTrash() {
        val v = volumes()
        small.execute {
            val l = Lixeira.items(v); val sum = l.sumOf { Core.total(File(it.path)) }
            main.post {
                if (isDestroyed) return@post
                if (l.isEmpty()) return@post toast("A lixeira já está vazia")
                confirm("Esvaziar a lixeira?", "${Core.items(l.size)}, ${Core.size(sum)}. Somem para sempre e não dá para desfazer.", "Esvaziar") {
                    work("Esvaziando", "Lixeira vazia. Liberado: ${Core.size(sum)}") { _, _ -> for (f in l) Lixeira.erase(f) }
                }
            }
        }
    }

    /** [open]: veio de dentro do abridor, onde o mesmo quadro também oferece abrir em outro app. */
    private fun send(l: List<File>, open: Boolean = false) {
        val fs = l.flatMap { leaves(it) }.filter { Arquivos.allowed(this, it) }
        if (fs.isEmpty()) return toast("Nada para enviar")
        if (fs.size > 200) return toast("Escolha até 200 arquivos por vez")
        val uris = ArrayList(fs.map { Arquivos.uri(it) })
        // Um arquivo só vai como "um": há apps que não aceitam o envio de vários e sumiriam da lista.
        val i = (if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0]) else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris))
            .setType(fs.map { Arquivos.type(it.name) }.distinct().singleOrNull() ?: "*/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        i.clipData = android.content.ClipData.newRawUri("", uris[0]).apply { uris.drop(1).forEach { addItem(android.content.ClipData.Item(it)) } }
        // Compartilhar é com os outros apps: o próprio Órbita ("Guardar em Reservado") fica fora da lista.
        val chooser = Intent.createChooser(i, "Compartilhar").putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(android.content.ComponentName(this, Receber::class.java)))
        fun start(x: Intent) { runCatching { startActivity(x) }.onFailure { toast("Não deu para abrir esse app") } }
        // A lista do Android muda de ordem sozinha e cada marca faz de um jeito: aqui o WhatsApp é sempre o primeiro.
        val rows = ArrayList<Opcao>()
        for ((name, pack) in listOf("WhatsApp" to "com.whatsapp", "WhatsApp Business" to "com.whatsapp.w4b", "Cometa" to COMETA)) {
            val hits = packageManager.queryIntentActivities(Intent(i).setPackage(pack), 0).map { it.activityInfo }
            // O WhatsApp tem duas entradas, a das conversas e a do Status: vai a das conversas.
            val to = hits.firstOrNull { "ContactPicker" in it.name } ?: hits.firstOrNull() ?: continue
            rows += Opcao(name, R.drawable.o_share, art = runCatching { packageManager.getApplicationIcon(pack) }.getOrNull()) { start(Intent(i).setClassName(to.packageName, to.name)) }
        }
        if (packageManager.queryIntentActivities(i, 0).any { it.activityInfo.packageName != packageName }) rows += Opcao("Outros apps", R.drawable.o_share) { start(chooser) }
        if (open) rows += Opcao("Abrir em outro app", R.drawable.o_open) { external(fs[0]) }
        if (rows.isEmpty()) return toast("Nenhum outro app para compartilhar")
        if (rows.size == 1) rows[0].run() else options("Compartilhar", fs.singleOrNull()?.name ?: "${fs.size} arquivos", rows)
        selected.clear(); render()
    }

    private fun held(f: File) {
        if (screen.kindOf == "pick") return toggle(f)
        // Segurar marca o item; daí em diante, tocar nos outros marca também. As ações aparecem em cima.
        if (f !in selected) toggle(f)
    }

    private fun more(l: ArrayList<Opcao>) {
        l += Opcao("Selecionar tudo", R.drawable.o_check) { selected.addAll(files); render() }
        l += Opcao("Desmarcar tudo", R.drawable.o_check) { selected.clear(); render() }
    }

    /** Apagar, Copiar e Compartilhar, nesta ordem; depois o resto. */
    private fun choices(marked: List<File>) {
        // Quem copia, move ou apaga recebe arquivos comuns, que consultam o disco na hora (não a foto tirada pela lista).
        val pick = marked.map { File(it.path) }; val one = marked.singleOrNull(); val file = pick.singleOrNull()
        if (screen.kindOf == "trash") return trashed(marked)
        val hidden = screen.secret
        val l = ArrayList<Opcao>()
        l += Opcao("Apagar", R.drawable.o_delete, true) { delete(pick) }
        l += Opcao("Copiar", R.drawable.o_copy) { take(pick, false) }
        if (hidden) l += Opcao("Mostrar (tirar do Reservado)", R.drawable.o_open) { restore(pick) } else l += Opcao("Compartilhar", R.drawable.o_share) { send(pick) }
        l += Opcao("Mover", R.drawable.o_move) { take(pick, true) }
        more(l)
        if (!hidden) l += Opcao("Ocultar", R.drawable.o_lock) { hide(pick) }
        if (file != null) l += Opcao("Renomear", R.drawable.o_edit) { rename(file) }
        if (!hidden) l += Opcao("Compactar em ZIP", R.drawable.o_zip) {
            val into = screen.dir ?: File(Data.downloads(), "Órbita")
            work("Compactando", "ZIP criado em ${into.name}") { changed, moved -> into.mkdirs(); changed += Zip.compress(pick, into, moved) }
        }
        if (one != null && !one.isDirectory && !hidden) l += Opcao("Abrir em outro app", R.drawable.o_open) { external(file!!) }
        if (file != null) l += Opcao("Detalhes", R.drawable.o_info) { small.execute { val n = Core.total(file); val from = screen; main.post { if (screen !== from) return@post; alert(file.name, "${Core.size(n)}\n\n" + if (screen.secret) "Pasta oculta" else file.parent) } } }
        options(one?.name ?: "${marked.size} itens", if (one == null) "As opções valem para todos os marcados" else if (one.isDirectory) "Pasta" else Core.size(one.length()), l).mine()
    }

    private fun ask(t: String, value: String, ok: (String) -> Unit) {
        val f = EditText(this).apply { setText(value); setSingleLine(); setSelection(0, value.lastIndexOf('.').takeIf { it > 0 } ?: value.length) }
        dialog(t, column(f), "OK") {
            val n = f.text.toString().trim()
            if (n.isEmpty() || n.contains('/') || n.contains('\t') || n == "." || n == "..") toast("Nome inválido") else ok(n)
        }
    }

    private fun rename(f: File) = ask("Renomear", f.name) { n ->
        val old = leaves(f)
        val to = Core.rename(f, n)
        if (to == null) toast("Não deu para renomear") else {
            if (f.parentFile == vault.dir) vault.renamed(f.name, n)
            scan(old + leaves(to))
        }
        selected.clear(); forgetAll(); render()
    }

    // ---------- menu ----------
    private fun menu(at: View) {
        val s = screen; val p = PopupMenu(this, at); val m = p.menu
        fun add(t: String, run: () -> Unit) = m.add(t).setOnMenuItemClickListener { run(); true }
        if (!access()) add("Permitir acesso") { askAccess() }
        if (s.kindOf == "trash") { add("Esvaziar lixeira") { emptyTrash() }; if (this.files.isNotEmpty()) add("Restaurar tudo") { untrash(this.files.map { File(it.path) }) } }
        if (pasting(s)) {
            val n = Core.items(Area.files.size + Area.drive.size + Area.dav.size)
            add((if (Area.cut) "Mover para cá" else "Colar aqui") + " ($n)") { paste(s.dir!!) }
            add((if (Area.cut) "Mover" else "Colar") + " em uma pasta nova") { ask("Nova pasta", "Nova pasta") { n -> val d = File(s.dir!!, n); if (d.mkdir()) paste(d) else toast("Não deu para criar. Já existe uma pasta com esse nome?") } }
            add(if (Area.cut) "Desistir de mover" else "Desistir de copiar") { Area.clear(); bar(screen) }
        }
        fun choice(t: String, names: List<String>, now: Int, pick: (Int) -> Unit) {
            val sub = m.addSubMenu(t)
            names.forEachIndexed { i, n -> sub.add(1, i, i, n).setOnMenuItemClickListener { pick(i); true } }
            sub.setGroupCheckable(1, true, true); if (now in names.indices) sub.getItem(now).isChecked = true
        }
        // Primeiro como a pasta aparece, depois o que fazer nela, e por último o app.
        val files = grid != null || (s.dir != null && s.kindOf == "files")
        if (files) choice("Modo de exibir", listOf("Lista", "Ícones", "Miniaturas"), if (mode() >= 0) mode() else if (grid == null) -1 else if (gridLook == 0) 0 else 2) { i ->
            prefs.edit().putInt("exibir", i).apply(); grid?.let { s.position = it.firstVisiblePosition }; render() }
        if (s.dir != null && s.kindOf == "files") {
            val by = listOf("nome", "tipo", "data", "antigos", "tamanho")
            choice("Ordenar por", listOf("Nome", "Tipo de arquivo", "Data: mais recentes", "Data: mais antigos", "Tamanho"), by.indexOf(prefs.getString("ordem", "nome"))) { i ->
                prefs.edit().putString("ordem", by[i]).apply(); stack.forEach { it.items = null }; s.position = 0; render() }
        }
        if (!s.secret) m.add("Mostrar arquivos ocultos").apply {
            isCheckable = true; isChecked = dotted()
            setOnMenuItemClickListener {
                val on = !dotted(); prefs.edit().putBoolean("ocultos", on).apply(); forgetAll(); render()
                toast(if (on) "Mostrando os arquivos ocultos" else "Arquivos ocultos escondidos"); true
            }
        }
        if (s.kindOf == "copies" && Copias.state(this) == Copias.Estado.PRONTO) add("Apagar todas as cópias") { send("zerar") }
        if (s.dir != null && s.kindOf == "files") add("Nova pasta") { ask("Nova pasta", "Nova pasta") { n -> if (!File(s.dir, n).mkdir()) toast("Não deu para criar"); forgetAll(); render() } }
        if (files && s.kindOf != "analysis") add("Selecionar tudo") { selected.addAll(this.files); render() }
        if (s.kindOf == "vault") add("Buscar no WhatsApp") { picker("Escolha no WhatsApp") { Data.whatsapp() } }
        if (s.kindOf == "clean") add("Procurar de novo") { again() } else add("Atualizar tela") { forgetAll(); render() }
        if (s.secret) {
            add("Trocar senha") { newPassword { toast("Senha trocada") } }
            add(if (prefs.getBoolean("digital", true)) "Não usar digital" else "Usar digital") { prefs.edit().putBoolean("digital", !prefs.getBoolean("digital", true)).apply() }
            add(if (s.kindOf == "copies" || s.kindOf == "copy") "Fechar e trancar" else "Fechar pasta oculta") { Area.dropSecret(this); lock() }
        } else {
            if (s.kindOf != "clean" && s.kindOf != "trash") add("Limpar o celular") { goClean() }
            if (s.kindOf != "trash") add("Lixeira") { goTrash() }
            val more = m.addSubMenu("Configurações")
            fun set(t: String, run: () -> Unit) = more.add(t).setOnMenuItemClickListener { run(); true }
            set("Abrir ao conectar pendrive") { toggleAutoOpen() }.apply { isCheckable = true; isChecked = autoOpen() }
            set("Procurar capas na internet") { prefs.edit().putBoolean("capas", !Capas.allowed(this)).apply() }.apply { isCheckable = true; isChecked = Capas.allowed(this@MainActivity) }
            if (isTv()) set("Ajustar tela") { screenMargin() }
            set("Procurar atualização") { update() }
            set("Sobre") { alert("Órbita ${BuildConfig.VERSION_NAME}", "Gerenciador de arquivos. Nada roda quando o app está fechado.") }
        }
        asking.add { p.dismiss() }; p.show()
    }

    private fun update() {
        toast("Procurando…")
        Updater.check { r, reached ->
            if (r == null) toast(if (reached) "Você já tem a versão mais nova" else "Nenhuma atualização encontrada")
            else confirm("Versão ${r.version}", "Há uma versão nova.", "Atualizar") { Updater.install(this, r) { m -> if (m.isNotEmpty()) toast(m) } }
        }
    }

    // ---------- aplicativos ----------
    private fun launchable() = listOf(Intent.CATEGORY_LAUNCHER, Intent.CATEGORY_LEANBACK_LAUNCHER)
        .flatMap { packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(it), 0) }.distinctBy { it.activityInfo.packageName }

    private fun apps(my: Int) {
        body.removeAllViews(); body.addView(note("Carregando…"))
        small.execute {
            val l = launchable().map { Triple(it.loadLabel(packageManager).toString(), it.loadIcon(packageManager), it.activityInfo.packageName) }.sortedBy { it.first.lowercase() }
            main.post {
                if (my != seq) return@post
                val g = GridView(this).apply { numColumns = columns(110); setPadding(dp(8), dp(8), dp(8), dp(8)); verticalSpacing = dp(10); selector = focusable() }
                g.adapter = object : BaseAdapter() {
                    override fun getCount() = l.size
                    override fun getItem(i: Int) = l[i]
                    override fun getItemId(i: Int) = i.toLong()
                    override fun getView(i: Int, old: View?, p: ViewGroup) = LinearLayout(this@MainActivity).apply {
                        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(4), dp(8), dp(4), dp(8))
                        addView(ImageView(this@MainActivity).apply { setImageDrawable(l[i].second) }, LinearLayout.LayoutParams(dp(54), dp(54)))
                        addView(label(l[i].first, 12f).apply { gravity = Gravity.CENTER; maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
                    }
                }
                g.setOnItemClickListener { _, _, i, _ ->
                    (packageManager.getLaunchIntentForPackage(l[i].third) ?: packageManager.getLeanbackLaunchIntentForPackage(l[i].third))?.let { startActivity(it) }
                }
                g.setOnItemLongClickListener { _, _, i, _ ->
                    AlertDialog.Builder(this).setTitle(l[i].first).setItems(arrayOf("Detalhes", "Desinstalar")) { _, w ->
                        val u = Uri.parse("package:${l[i].third}")
                        runCatching { startActivity(Intent(if (w == 0) Settings.ACTION_APPLICATION_DETAILS_SETTINGS else Intent.ACTION_DELETE, u)) }
                    }.show(); true
                }
                body.removeAllViews(); body.addView(g); g.requestFocus()
            }
        }
    }

    // ---------- apps duplicados ----------
    fun openCopies() {
        if (isFinishing || screen.secret || busy || selected.isNotEmpty()) return
        // Celular que não aceita não tem o que esconder: explica direto.
        if (Copias.state(this) == Copias.Estado.NAO_DA) return showCopies()
        behind { showCopies() }
    }
    private fun showCopies() { if (screen.kindOf == "copies") return; wanted = ""; toTop = true; go(Screen("Apps duplicados", true, kindOf = "copies")) }
    private var away = false; private var leftAt = 0L
    private fun send(what: String, app: android.content.pm.ApplicationInfo? = null, pkg: String? = app?.packageName, notify: Boolean = false) {
        away = what != "abrir"; Guarda.watch(this, !away)
        if (!Copias.order(this, what, COPIES, app, pkg, notify)) { away = false; toast("O espaço das cópias não respondeu") }
    }

    private fun copies(my: Int, pick: Boolean) {
        body.removeAllViews()
        fun page(t: String, button: String? = null, run: () -> Unit = {}) = body.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(dp(8), 0, dp(8), dp(24)); addView(note(t))
            if (button != null) addView(label(button, 15f, BG).apply { gravity = Gravity.CENTER; isFocusable = true; isClickable = true; background = focusable(GOLD, 24); setPadding(dp(28), 0, dp(28), 0); setOnFocusChangeListener { _, on -> setTextColor(if (on) GOLD else BG) }; setOnClickListener { run() } }, LinearLayout.LayoutParams(WRAP_CONTENT, dp(50)))
        })
        when (Copias.state(this)) {
            Copias.Estado.NAO_DA -> page("Este celular não deixa duplicar apps.\n\nIsso acontece quando já existe um perfil de trabalho (o da empresa, por exemplo) ou quando o fabricante desligou esse recurso.")
            Copias.Estado.PAUSADO -> if (Copias.mayHide(this)) { if (wakes == 0) wake(); page(if (wakes < 0) "As cópias continuam escondidas." else "Abrindo as cópias…", if (wakes < 0) "Abrir as cópias" else null) { wakes = 0; render() } }
            else page("As cópias estão pausadas.\n\nNa lista de apps do celular, abra a aba \"Trabalho\" e ligue os apps de trabalho.", "Já liguei") { render() }
            Copias.Estado.CRIAR -> { Copias.forget(this); appsKnown = null; page("Use o mesmo app com duas contas.\n\nO Android vai criar um espaço separado para as cópias e chamar de \"perfil de trabalho\". É só confirmar nas telas dele. Nada do que você já tem muda.\n\nSe ele falar em \"administrador\", é o próprio Órbita: ninguém de fora vê nada.", "Criar o espaço") { away = true
                prefs.edit().putLong("criando_em", System.currentTimeMillis()).apply(); if (!Copias.create(this, CREATE)) { away = false; toast("Este celular não deixou criar o espaço") } } }
            Copias.Estado.PRONTO -> {
                wakes = 0
                if (Copias.profile(this) == null || !Copias.known(this)) { if (!askedWho) { askedWho = true; send("quem") }; return page("Procurando as cópias…", "Tentar de novo") { askedWho = false; render() } }
                val v = TelaCopias(this, columns(110), if (pick) wanted else "", appIcons, small, if (pick) null else { { wanted = ""; toTop = true; go(Screen("Escolha o app", true, kindOf = "copy")) } }, if (pick) null else hider()) { wanted = it }
                fun part(l: List<Item>) = l.filter { (it.group != TelaCopias.MINE) == pick }
                // O que já se sabe aparece na hora; a leitura nova roda atrás e só mexe se algo mudou.
                appsKnown?.let { v.show(part(it)); if (pick && !toTop) v.list.setSelectionFromTop(copiesAt, copiesTop) }; if (pick) toTop = false
                v.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener { override fun onViewAttachedToWindow(x: View) {}
                    override fun onViewDetachedFromWindow(x: View) { if (pick) copiesAt = v.list.firstVisiblePosition; copiesTop = v.list.getChildAt(0)?.top ?: 0 } })
                body.addView(v)
                small.execute {
                    val have = Copias.list(this); val taken = have.map { it.pkg }.toSet() + packageName
                    val mine = have.map { a -> Item(a.name, a.pkg, TelaCopias.MINE, { Copias.icon(this, a.pkg) }, { send("abrir", pkg = a.pkg) }, a.notify) { copyMenu(a) } }
                    val rest = launchable().filter { it.activityInfo.packageName !in taken }.map { q -> val app = q.activityInfo.applicationInfo; val n = q.loadLabel(packageManager).toString()
                        Item(n, app.packageName, TelaCopias.group(app), { q.loadIcon(packageManager) }) { send("instalar", app) } }.sortedBy { it.plain }
                    main.post { appsKnown = mine + rest; if (my == seq) v.show(part(mine + rest)) }
                }
            }
        }
    }
    /** 0: nada pedido; maior: esperando as cópias ligarem; negativo: não ligaram, a pessoa tenta de novo. */
    private var wakes = 0
    private fun wake() {
        wakes = 1
        fun look() {
            if (wakes <= 0 || isDestroyed) return
            if (Copias.state(this) == Copias.Estado.PRONTO) { wakes = 0; away = false; return render() }
            if (screen.kindOf != "copies") { wakes = 0; return }
            if (wakes++ > 120) { wakes = -1; away = false; return render() }
            main.postDelayed({ look() }, 250)
        }
        // Falso: o Android abriu a tela da senha do celular, e a pessoa volta já.
        Copias.pause(this, false) { ok -> if (!ok && screen.kindOf == "copies") away = true; look() }
    }
    /** A chave de esconder os ícones. */
    private fun hider() = android.widget.Switch(this).apply {
        text = "Esconder os ícones do celular"; textSize = 15f; setTextColor(TEXT); minHeight = dp(48); isChecked = Copias.hides(this@MainActivity)
        setOnCheckedChangeListener { b, on ->
            if (!Copias.mayHide(this@MainActivity)) { if (on) { b.isChecked = false
                AlertDialog.Builder(this@MainActivity).setTitle("Falta uma autorização").setMessage("O Android só deixa esconder os ícones depois de uma autorização dada pelo computador, uma vez só.\n\nLigue o celular no computador pelo cabo e abra lá o \"Autorizar Órbita\".\n\nSem ela, dá para fazer à mão: na lista de apps do celular, aba \"Trabalho\", toque em pausar.").setPositiveButton("Entendi", null).show().mine() } }
            else { prefs.edit().putBoolean("esconder", on).apply()
                toast(if (on) "Ao sair, os ícones somem. Escondidas, as cópias não recebem mensagens" else "Os ícones vão continuar aparecendo na aba Trabalho") }
        }
    }

    /** As opções de uma cópia. Nasce sem avisar; quem liga o aviso fica sabendo do preço. */
    private fun copyMenu(a: Copias.Uma) {
        val how = label("", 13f, SOFT).apply { setPadding(0, dp(4), 0, dp(4)) }
        fun tell(on: Boolean) { how.text = if (on) "Avisa quando chega algo." else "Não avisa nada, mesmo quando chega mensagem."; if (Copias.hides(this)) how.append("\nEscondida, só recebe mensagens quando você abre.") }
        val sw = android.widget.Switch(this).apply { text = "Notificar"; textSize = 17f; setTextColor(TEXT); isChecked = a.notify; minHeight = dp(52); setOnCheckedChangeListener { _, on -> tell(on); send("avisar", pkg = a.pkg, notify = on) } }
        tell(a.notify)
        AlertDialog.Builder(this).setTitle(a.name).setView(column(sw, how)).setPositiveButton("Abrir") { _, _ -> send("abrir", pkg = a.pkg) }.setNegativeButton("Fechar", null)
            .setNeutralButton("Apagar cópia") { _, _ -> confirm("Apagar a cópia de ${a.name}?", "A conta e tudo o que está dentro da cópia serão apagados e não voltam. O app original continua como está.", "Apagar") { send("apagar", pkg = a.pkg) } }.show().mine()
    }

    /** Acabou de duplicar: o passo seguinte quase sempre é abrir. */
    private fun offerCopy(pkg: String) {
        val a = Copias.list(this).firstOrNull { it.pkg == pkg } ?: return toast("Cópia pronta")
        AlertDialog.Builder(this).setTitle("Cópia de ${a.name} pronta").setMessage("Ela não avisa nada. Para ligar os avisos, toque nela na lista. Quer abrir agora?").setPositiveButton("Abrir") { _, _ -> send("abrir", pkg = pkg) }.setNegativeButton("Depois", null).show().mine()
    }
    private var wanted = ""; private var copiesAt = 0; private var copiesTop = 0; private var toTop = false
    private var appsKnown: List<Item>? = null
    private val appIcons = java.util.concurrent.ConcurrentHashMap<String, android.graphics.drawable.Drawable>()
    private var askedWho = false

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onActivityResult(r: Int, code: Int, i: Intent?) {
        super.onActivityResult(r, code, i)
        if (r != CREATE && r != COPIES) return
        away = false; var made: String? = null
        runCatching { i?.setExtrasClassLoader(classLoader); i?.getParcelableExtra<android.os.UserHandle>("quem")?.let { Copias.remember(this, it) }
            i?.let { Copias.learn(this, it) }
            if (code == RESULT_OK && i?.getStringExtra("o que") == "instalar") { made = i.getStringExtra("pacote"); wanted = ""; toTop = true } }
        if (r == CREATE && code != RESULT_OK && Copias.state(this) != Copias.Estado.PRONTO) toast("O espaço não foi criado")
        if (made != null && screen.kindOf == "copy") stack.removeAt(stack.size - 1)   // volta para a tela das cópias
        render(); if (screen.kindOf == "copies") made?.let { offerCopy(it) }
    }

    // ---------- análise ----------
    private fun analysis(my: Int) {
        body.removeAllViews(); body.addView(note("Analisando…"))
        small.execute {
            val all = Data.all(this, null)
            val names = listOf(Kind.IMAGE to "Imagens", Kind.VIDEO to "Vídeos", Kind.AUDIO to "Áudio", Kind.DOC to "Documentos", Kind.APK to "Instaladores", Kind.OTHER to "Outros")
            val sums = names.map { (k, n) -> n to all.filter { kind(it) == k }.sumOf { it.length() } }
            val big = all.sortedByDescending { it.length() }.take(30)
            main.post {
                if (my != seq) return@post
                show(big)
                val head = label(sums.joinToString("\n") { "${it.first}:  ${Core.size(it.second)}" } + "\n\nMaiores arquivos:", 14f, TEXT).apply { setPadding(dp(20), dp(12), dp(20), dp(8)) }
                fun chip(name: String, main: Boolean, open: () -> Unit) = label(name, if (main) 15f else 13f, if (main) BG else GOLD).apply {
                    gravity = Gravity.CENTER; isFocusable = true; isClickable = true; background = focusable(if (main) GOLD else 0xFF1B1B1B.toInt(), 24)
                    // Com o controle remoto em cima, o fundo escurece: a letra acompanha.
                    if (main) setOnFocusChangeListener { _, on -> setTextColor(if (on) GOLD else BG) }
                    setOnClickListener { open() }
                }
                val chips = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL; setPadding(dp(14), 0, dp(14), dp(8))
                    addView(chip("Limpar o celular", true) { goClean() }, LinearLayout.LayoutParams(MATCH_PARENT, dp(50)))
                    addView(chip("Arquivos grandes", false) { go(Screen("Arquivos grandes") { Data.all(this@MainActivity, null).filter { it.length() >= 50L shl 20 }.sortedByDescending { it.length() } }) },
                        LinearLayout.LayoutParams(MATCH_PARENT, dp(44)).apply { topMargin = dp(6) })
                }
                val list = body.getChildAt(0); body.removeAllViews()
                body.addView(LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; addView(head); addView(chips); addView(list, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f)) })
            }
        }
    }

    // ---------- limpar o celular ----------
    private var found: Limpeza.Achados? = null
    @Volatile private var looking = false
    private val sweep = Executors.newSingleThreadExecutor()
    private var step: TextView? = null

    private fun goClean() { if (!looking) found = null; go(Screen("Limpar o celular", kindOf = "clean")) }
    private fun again() { if (!looking) { found = null; render() } }

    private fun clean() {
        body.removeAllViews()
        if (!access()) { body.addView(note("Sem permissão para ver os arquivos.\nToque em ⋮ e em \"Permitir acesso\".")); return }
        found?.let { return cleanCards(it) }
        val t = note("Procurando arquivos repetidos e inúteis…"); step = t; body.addView(t)
        if (looking) return
        looking = true
        sweep.execute {
            val r = runCatching {
                Limpeza.look(Data.root(), Data.all(this, null), { installed(it) }) { done, all -> main.post { step?.text = "Comparando os arquivos: $done de $all" } }
            }.onFailure { android.util.Log.w("Orbita", "limpeza", it) }.getOrNull()
            main.post {
                looking = false; step = null
                if (isDestroyed) return@post
                found = r
                if (screen.kindOf != "clean") return@post
                if (r == null) { body.removeAllViews(); body.addView(note("Não deu para terminar a busca.\nToque em ⋮ e em \"Procurar de novo\".")) } else render()
            }
        }
    }

    private fun cleanCards(r: Limpeza.Achados) {
        val copies = r.copies(); val temp = r.temp.still(); val apks = r.apks.still(); val empty = r.empty.still()
        val useless = temp + apks + empty; val sum = (copies + temp + apks).distinctBy { it.path }.sumOf { it.length() }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(14), dp(14), dp(24)) }
        col.addView(label(Core.size(sum), 34f, GOLD).apply { gravity = Gravity.CENTER; setTypeface(typeface, android.graphics.Typeface.BOLD) })
        col.addView(label(if (copies.isEmpty() && useless.isEmpty()) "Nada para limpar. O celular está em ordem." else "é o que dá para liberar. Nada é apagado sem você confirmar.", 14f, SOFT).apply { gravity = Gravity.CENTER; setPadding(0, dp(2), 0, dp(14)) })
        fun card(t: String, info: String, rows: List<Pair<String, List<File>>>, button: String, wipe: (List<File>) -> Unit, all: List<File>) {
            if (all.isEmpty()) return
            col.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; setPadding(dp(8), dp(14), dp(8), dp(12))
                background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(18).toFloat(); setColor(BAR) }
                addView(label(t, 17f).apply { setPadding(dp(10), 0, dp(10), 0); setTypeface(typeface, android.graphics.Typeface.BOLD) })
                addView(label(info, 13f, SOFT).apply { setPadding(dp(10), dp(2), dp(10), dp(6)) })
                for ((name, l) in rows) if (l.isNotEmpty()) addView(LinearLayout(this@MainActivity).apply {
                    gravity = Gravity.CENTER_VERTICAL; isFocusable = true; isClickable = true; background = focusable(0, 12); setPadding(dp(10), 0, dp(10), 0); contentDescription = name
                    val bytes = l.sumOf { it.length() }
                    addView(label(name, 15f), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                    addView(label("${l.size}" + (if (bytes > 0) "  ·  ${Core.size(bytes)}" else "") + "   ›", 14f, SOFT))
                    val paths = l.map { it.path }.toSet()
                    setOnClickListener { go(Screen(name, wipe = wipe) { l.still().filter { it.path in paths } }) }
                }, LinearLayout.LayoutParams(MATCH_PARENT, dp(48)))
                addView(label(button, 15f, 0xFFE57373.toInt()).apply {
                    gravity = Gravity.CENTER; isFocusable = true; isClickable = true; background = focusable(0xFF2C1A1A.toInt(), 24); setOnClickListener { wipe(all) }
                }, LinearLayout.LayoutParams(MATCH_PARENT, dp(48)).apply { topMargin = dp(8); marginStart = dp(6); marginEnd = dp(6) })
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(14) })
        }
        val by = copies.groupBy { kind(it) }
        card("Arquivos repetidos", "Só as cópias a mais. De cada arquivo, um sempre fica.",
            listOf("Vídeos repetidos" to Kind.VIDEO, "Fotos repetidas" to Kind.IMAGE, "Músicas e áudios repetidos" to Kind.AUDIO, "Documentos repetidos" to Kind.DOC, "Instaladores repetidos" to Kind.APK, "Outros repetidos" to Kind.OTHER).map { (n, k) -> n to by[k].orEmpty() },
            "Apagar todas as cópias (${copies.size})", { wipeCopies(it) }, copies)
        card("Arquivos inúteis", "Restos que os apps deixaram para trás.",
            listOf("Temporários e downloads pela metade" to temp, "Instaladores de apps já instalados" to apks, "Pastas vazias" to empty),
            "Apagar tudo em definitivo (${useless.size})", { wipeUseless(it) }, useless)
        val trash = Lixeira.items(volumes())
        card("Lixeira", "O que você apagou nos últimos ${Lixeira.DAYS} dias ainda ocupa espaço.", emptyList(), "Esvaziar a lixeira (${trash.size})", { emptyTrash() }, trash)
        body.addView(android.widget.ScrollView(this).apply { addView(col) })
    }
    private fun List<File>.still() = filter { File(it.path).exists() }

    private fun wipeText(l: List<File>, end: String) = "Libera ${Core.size(l.sumOf { it.length() })}. Não dá para desfazer.\n\n" + l.take(5).joinToString("\n") { it.name } + (if (l.size > 5) "\n… e mais ${l.size - 5}" else "") + end

    private fun wipeCopies(l: List<File>) {
        val r = found ?: return
        val whats = if (l.any { "whatsapp" in it.path.lowercase() }) "\n\nAlgumas estão nas pastas do WhatsApp: a foto ou o vídeo pode deixar de abrir na conversa." else ""
        confirm("Apagar ${l.size} " + (if (l.size == 1) "cópia?" else "cópias?"), wipeText(l, "\n\nUm exemplar de cada continua no celular.$whats"), "Apagar") { wipe(l) { r.safe(it) } }
    }
    private fun wipeUseless(l: List<File>) = confirm("Apagar ${Core.items(l.size)}?", wipeText(l, ""), "Apagar tudo") { wipe(l) { true } }

    /** Apaga um a um. O que mudou desde a busca, ou não deixa apagar, fica onde está e é avisado no fim. */
    private fun wipe(l: List<File>, ok: (File) -> Boolean) {
        var kept = 0; var freed = 0L
        work("Limpando", "", { toast("Liberado: ${Core.size(freed)}" + if (kept > 0) ". $kept ficaram, porque mudaram ou não puderam ser apagados." else "") }) { changed, _ ->
            // delete() de pasta só funciona se ela estiver mesmo vazia.
            for (e in l) { val f = File(e.path); val n = if (f.isDirectory) 0 else f.length(); if (ok(e) && f.delete()) { freed += n; changed += f } else if (f.exists()) kept++ }
        }
    }

    /** O instalador já cumpriu o papel: o mesmo app, nesta versão ou mais nova, está instalado. */
    @Suppress("DEPRECATION")
    private fun installed(f: File): Boolean = runCatching {
        val apk = packageManager.getPackageArchiveInfo(f.path, 0)!!
        val now = packageManager.getPackageInfo(apk.packageName, 0)
        (if (Build.VERSION.SDK_INT >= 28) now.longVersionCode >= apk.longVersionCode else now.versionCode >= apk.versionCode)
    }.getOrDefault(false)

    override fun onKeyUp(code: Int, e: KeyEvent): Boolean {
        if (code == KeyEvent.KEYCODE_MENU) { press(title); return true }
        return super.onKeyUp(code, e)
    }

    private fun dialog(t: String, v: View, ok: String, run: () -> Unit) { if (!isDestroyed) AlertDialog.Builder(this).setTitle(t).setView(v).setPositiveButton(ok) { _, _ -> run() }.setNegativeButton("Cancelar", null).show().mine() }
    private fun confirm(t: String, m: String, ok: String, run: () -> Unit) { if (!isDestroyed) AlertDialog.Builder(this).setTitle(t).setMessage(m).setPositiveButton(ok) { _, _ -> run() }.setNegativeButton("Cancelar", null).show().mine() }
    private fun alert(t: String, m: String?) { if (!isDestroyed) AlertDialog.Builder(this).setTitle(t).setMessage(m).setPositiveButton("OK", null).show().mine() }
    fun toast(m: String) { Toast.makeText(this, m, Toast.LENGTH_LONG).show() }

    companion object {
        private const val CREATE = 31; private const val COPIES = 32
        const val COMETA = "br.com.cometa.app"
        const val USB_ATTACHED = "android.hardware.usb.action.USB_DEVICE_ATTACHED"
    }
}
