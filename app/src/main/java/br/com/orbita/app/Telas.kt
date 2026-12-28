package br.com.orbita.app

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.Spannable
import android.text.SpannableString
import android.text.style.BackgroundColorSpan
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.io.IOException
import java.nio.channels.FileChannel
import java.util.TreeMap
import java.util.concurrent.Executors

/** Com qual leitor do Órbita um arquivo abre. */
enum class Leitor2 { VIDEO, AUDIO, PDF, FOTO, DOCUMENTO, PACOTE, TEXTO }

object Tipo {
    fun of(name: String): Leitor2? { val e = name.substringAfterLast('.', "").lowercase(); return when (kindOf(name)) { Kind.VIDEO -> Leitor2.VIDEO; Kind.AUDIO -> Leitor2.AUDIO; Kind.IMAGE -> Leitor2.FOTO; Kind.APK -> null
        else -> when { e == "pdf" -> Leitor2.PDF; e in Documento.ALL -> Leitor2.DOCUMENTO; Pacote.named(name) -> Leitor2.PACOTE; e in Core.TEXTS -> Leitor2.TEXTO; else -> null } } }
    /** Nome sem final conhecido: o começo do arquivo diz o que ele é. */
    fun guess(f: File): Leitor2? = runCatching {
        if (kindOf(f.name) == Kind.APK) return null
        val b = ByteArray(4096); val n = File(f.path).inputStream().use { i -> var p = 0; while (p < b.size) { val r = i.read(b, p, b.size - p); if (r < 0) break; p += r }; p }; if (n == 0) return Leitor2.TEXTO
        fun has(at: Int, s: String) = n >= at + s.length && s.indices.all { b[at + it].toInt() and 255 == s[it].code }
        when {
            has(0, "%PDF") -> Leitor2.PDF; has(0, "\u00FF\u00D8\u00FF") || has(0, "\u0089PNG") || has(0, "GIF8") || has(0, "8BPS") || has(0, "II*\u0000") || has(0, "MM\u0000*") || has(0, "RIFF") && has(8, "WEBP") || has(4, "ftyphei") || has(4, "ftypmif") || has(4, "ftypavi") -> Leitor2.FOTO
            has(0, "ID3") || has(0, "OggS") || has(0, "fLaC") || has(0, "RIFF") && has(8, "WAVE") -> Leitor2.AUDIO; has(4, "ftyp") || has(0, "\u001AE\u00DF\u00A3") -> Leitor2.VIDEO
            has(0, "{\\rtf") || has(0, "\u00D0\u00CF\u0011\u00E0") -> Leitor2.DOCUMENTO
            has(0, "PK") -> if (runCatching { java.util.zip.ZipFile(File(f.path)).use { z -> z.getEntry("AndroidManifest.xml") != null } }.getOrDefault(false)) null else if (runCatching { java.util.zip.ZipFile(File(f.path)).use { z -> listOf("[Content_Types].xml", "META-INF/container.xml", "content.xml").any { z.getEntry(it) != null } } }.getOrDefault(false)) Leitor2.DOCUMENTO else Leitor2.PACOTE
            Pacote.sniff(f).isNotEmpty() -> Leitor2.PACOTE
            has(0, "\u00FF\u00FE") || has(0, "\u00FE\u00FF") || (0 until n).none { b[it].toInt().let { c -> c in 0..8 || c in 14..26 || c in 28..31 } } -> Leitor2.TEXTO
            else -> null
        }
    }.getOrNull()
}

private fun Activity.big(t: String, more: String? = null, run: () -> Unit = {}) = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(dp(24), dp(24), dp(24), dp(24)); addView(label(t, 16f).apply { gravity = Gravity.CENTER })
    if (more != null) addView(label(more, 14f, GOLD).apply { background = focusable(0xFF1B1B1B.toInt(), 24); setPadding(dp(20), dp(12), dp(20), dp(12)); isFocusable = true; isClickable = true; setOnClickListener { run() } }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(16); gravity = Gravity.CENTER })
}

/** Campo de busca que desce por baixo do nome do arquivo. [find]: texto novo; [step]: próximo ou anterior. */
class Procura(a: Activity, val find: (String) -> Unit, val step: (Int) -> Unit) : LinearLayout(a) {
    val count = a.label("", 12f, SOFT)
    private val box = EditText(a).apply { hint = "Procurar no arquivo"; setTextColor(TEXT); setHintTextColor(SOFT); textSize = 15f; setSingleLine(); imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS; background = null }
    private var last = ""
    init {
        gravity = Gravity.CENTER_VERTICAL; setBackgroundColor(BAR); setPadding(dp(16), 0, dp(4), 0); visibility = View.GONE
        addView(box, LayoutParams(0, dp(48), 1f)); addView(count, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(6) })
        addView(Botao(a, Botao.Forma.ACIMA, "Anterior") { go(-1) }, LayoutParams(dp(44), dp(48))); addView(Botao(a, Botao.Forma.ABAIXO, "Próximo") { go(1) }, LayoutParams(dp(44), dp(48))); addView(Botao(a, Botao.Forma.FECHAR, "Fechar a busca") { toggle() }, LayoutParams(dp(44), dp(48)))
        box.setOnEditorActionListener { _, _, e -> if (e == null || e.action == KeyEvent.ACTION_DOWN) go(1); true }
    }
    private fun go(by: Int) { val t = box.text.toString(); if (t.isEmpty()) return; keys(false); if (t != last) { last = t; find(t) } else step(by) }
    private fun keys(on: Boolean) { val m = context.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as InputMethodManager; if (on) m.showSoftInput(box, 0) else m.hideSoftInputFromWindow(box.windowToken, 0) }
    fun toggle() { if (visibility == View.VISIBLE) { visibility = View.GONE; keys(false); last = ""; find("") } else { visibility = View.VISIBLE; box.requestFocus(); post { keys(true) } } }
}

/** As cores da página e o tamanho da letra, no botão da lua. */
private fun Activity.moon(at: View, now: Leitor.Tom, tone: (Leitor.Tom) -> Unit, size: ((Int) -> Unit)?) {
    val p = PopupMenu(this, at)
    Leitor.Tom.entries.forEachIndexed { i, t -> p.menu.add(1, i, i, t.nome).setOnMenuItemClickListener { tone(t); true } }
    p.menu.setGroupCheckable(1, true, true); p.menu.getItem(now.ordinal).isChecked = true
    if (size != null) { p.menu.add(2, 10, 10, "Letra maior").setOnMenuItemClickListener { size(1); true }; p.menu.add(2, 11, 11, "Letra menor").setOnMenuItemClickListener { size(-1); true } }
    p.show()
}

/**
 * As linhas de um arquivo de texto sem carregar o arquivo: guarda só onde cada uma começa.
 * Um texto de centenas de megabytes abre na hora e gasta quase nada de memória.
 */
class Linhas(f: File) {
    private val r = java.io.RandomAccessFile(File(f.path), "r"); val size = minOf(r.length(), Int.MAX_VALUE.toLong()).toInt()
    private val b = r.channel.map(FileChannel.MapMode.READ_ONLY, 0, size.toLong()); private val b0 = at(0); private val b1 = at(1)
    private val wide = b0 == 0xFF && b1 == 0xFE || b0 == 0xFE && b1 == 0xFF; private val little = b0 == 0xFF
    @Volatile private var at = IntArray(1024); @Volatile var count = 0; private set
    @Volatile var stop = false
    private fun at(i: Int) = if (i < size) b.get(i).toInt() and 255 else -1
    fun close() { stop = true; r.close() }
    /** Procura o começo de cada linha. Avisa de tempos em tempos, para a tela já ir mostrando. */
    fun index(tell: () -> Unit) {
        var s = if (wide) 2 else if (b0 == 0xEF && b1 == 0xBB && at(2) == 0xBF) 3 else 0; var next = 2000; val m = ByteArray(1 shl 16)
        fun add(p: Int) { if (count == at.size) at = at.copyOf(count * 2); at[count] = p; count++; if (count == next) { next = minOf(next * 2, next + 500_000); tell() } }
        if (size > s) add(s); var p = s
        if (wide) { while (p + 1 < size && !stop) { val c = if (little) at(p) or (at(p + 1) shl 8) else at(p + 1) or (at(p) shl 8); p += 2; if (c == 10 || p - s >= LONG * 2) { if (p < size) add(p); s = p } }; tell(); return }
        val d = b.duplicate(); while (p < size && !stop && count < 30_000_000) { d.position(p); val n = minOf(m.size, size - p); d.get(m, 0, n); var i = 0; var again = false
            while (i < n) { if (m[i] == 10.toByte()) { val q = p + i + 1; if (q < size) add(q); s = q } else if (p + i - s >= LONG) { var q = p + i; while (q > s + LONG - 200 && at(q - 1) != 32) q--; if (at(q - 1) != 32) { q = p + i; while (at(q) and 0xC0 == 0x80 && q > s + 1) q-- }; add(q); s = q; p = q; again = true; break }; i++ }
            if (!again) p += n }
        tell()
    }
    operator fun get(i: Int): String { val a = at[i]; val e = if (i + 1 < count) at[i + 1] else size.let { if (it - a > LONG * 3) a + LONG else it }; val l = ByteArray(maxOf(0, e - a)); val d = b.duplicate(); d.position(a); d.get(l)
        return (if (wide) String(l, if (little) Charsets.UTF_16LE else Charsets.UTF_16BE) else Core.text(l)).trimEnd('\n', '\r').replace('\u0000', ' ') }
    companion object { const val LONG = 1500 }
}

private val CODE = setOf("json", "xml", "ini", "cfg", "conf", "js", "css", "py", "java", "kt", "kts", "c", "cpp", "h", "hpp", "cs", "go", "rs", "rb", "sh", "bat", "cmd", "ps1", "yaml", "yml", "toml", "properties", "sql", "lua", "php", "gradle", "tex", "ass", "log", "nfo", "tsx", "jsx", "swift", "dart", "vtt", "m3u", "m3u8", "pls", "cue", "url")

/** Texto: abre inteiro, com busca, cor da página e tamanho da letra. */
class TelaTexto(private val a: Activity, private val f: Peca, private val hidden: Boolean, bar: (List<View>) -> View) : LinearLayout(a) {
    private val main = Handler(Looper.getMainLooper()); private var lines: Linhas? = null; private var shown = 0; private var tone = Leitor.Tom.SEPIA; private var word = ""; private var hit = -1; private val finder = Executors.newSingleThreadExecutor(); @Volatile private var turn = 0
    private val p = a.getSharedPreferences("leitura", 0); private var size = p.getInt("letra", 16); private val mono = f.name.substringAfterLast('.', "").lowercase() in CODE; private var closed = false
    private val list = ListView(a).apply { divider = null; isFastScrollEnabled = true; clipToPadding = false; setPadding(0, dp(12), 0, dp(40)); selector = android.graphics.drawable.ColorDrawable(0) }
    private lateinit var moon: Botao
    private val find = Procura(a, { word = it; hit = -1; rows.notifyDataSetChanged(); if (it.isNotEmpty()) seek(1) }, { seek(it) })
    private val rows = object : BaseAdapter() {
        override fun getCount() = shown; override fun getItem(i: Int) = i; override fun getItemId(i: Int) = i.toLong()
        override fun getView(i: Int, v: View?, g: ViewGroup): View { val t = v as? TextView ?: a.label("", 16f).apply { setPadding(dp(20), 0, dp(20), 0); setLineSpacing(0f, if (mono) 1.15f else 1.3f); if (mono) typeface = android.graphics.Typeface.MONOSPACE; if (!a.isTv()) setTextIsSelectable(true) }
            val s = runCatching { lines!![i] }.getOrDefault(""); t.textSize = if (mono) size * .82f else size.toFloat(); t.setTextColor(tone.ink); t.text = if (word.isEmpty()) s.ifEmpty { " " } else SpannableString(s.ifEmpty { " " }).apply { var k = s.indexOf(word, 0, true); while (k >= 0) { setSpan(BackgroundColorSpan(if (i == hit) 0xFFE0A030.toInt() else 0x66E0A030), k, k + word.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE); k = s.indexOf(word, k + word.length, true) } }; return t }
    }
    init {
        orientation = VERTICAL; moon = Botao(a, Botao.Forma.NOITE, "Cor da página e letra") { a.moon(moon, tone, { paint(it) }) { by -> size = (size + by * 2).coerceIn(10, 40); p.edit().putInt("letra", size).apply(); rows.notifyDataSetChanged() } }
        addView(bar(listOf(Botao(a, Botao.Forma.BUSCAR, "Procurar") { find.toggle() }, moon))); addView(find); list.adapter = rows; val stage = FrameLayout(a).apply { addView(list) }; addView(stage, LayoutParams(MATCH_PARENT, 0, 1f)); paint(tone); list.requestFocus()
        Thread { try { val l = Linhas(f.file!!); lines = l; if (closed) { l.close(); return@Thread }; val back = if (hidden) 0 else Paradas.get(a, f).toInt(); var went = back == 0
            fun tell() { val n = l.count; main.post { if (closed) return@post; shown = n; rows.notifyDataSetChanged(); if (!went && n > back) { went = true; list.setSelection(back) } } }
            l.index(::tell); if (l.count == 0) main.post { stage.addView(a.label("Este arquivo está vazio", 16f, SOFT).apply { gravity = Gravity.CENTER }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)) }
        } catch (e: Exception) { if (!closed) main.post { stage.addView(a.big("Não deu para ler este arquivo"), FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)); setBackgroundColor(BG); list.visibility = GONE } } }.start()
    }
    private fun paint(t: Leitor.Tom) { tone = t; moon.ligado = t == Leitor.Tom.ESCURO; setBackgroundColor(t.paper); rows.notifyDataSetChanged() }
    private fun seek(by: Int) { val w = word; val l = lines ?: return; val from = if (hit >= 0) hit + by else list.firstVisiblePosition; val mine = ++turn; find.count.text = "…"
        finder.execute { val n = l.count; var got = -1; for (k in 0 until n) { if (mine != turn || l.stop) return@execute; val i = Math.floorMod(from + k * by, n); if (runCatching { l[i].contains(w, true) }.getOrDefault(false)) { got = i; break } }
            main.post { if (mine != turn || closed) return@post; hit = got; find.count.text = if (got < 0) "Nada encontrado" else "Linha ${got + 1}"; rows.notifyDataSetChanged(); if (got >= 0) list.setSelectionFromTop(got, list.height / 3) } } }
    /** No controle remoto o texto já anda no primeiro toque. */
    fun key(code: Int): Boolean { if (!a.isTv() || !list.hasFocus()) return false; val by = when (code) { KeyEvent.KEYCODE_DPAD_DOWN -> list.height / 4; KeyEvent.KEYCODE_DPAD_UP -> -list.height / 4; else -> return false }; if (!list.canScrollList(if (by > 0) 1 else -1)) return by > 0; list.scrollListBy(by); return true }
    fun close() { closed = true; turn++; if (!hidden && shown > 0) Paradas.put(a, f, list.firstVisiblePosition.toLong()); finder.shutdownNow(); lines?.close() }
}

/** Word, PowerPoint, Excel, LibreOffice, EPUB e páginas salvas. Nada sai para a internet: tudo vem de dentro do arquivo. */
@SuppressLint("ViewConstructor")
class TelaDocumento(private val a: Activity, private val f: Peca, private val hidden: Boolean, outside: (() -> Unit)?, bar: (List<View>) -> View) : LinearLayout(a) {
    private val main = Handler(Looper.getMainLooper()); private var web: WebView? = null; @Volatile private var page: Pagina? = null; private var closed = false; private val stage = FrameLayout(a); private var tone = Leitor.Tom.CLARO; private lateinit var moon: Botao; private var slide = false; private var keep = 0; @Volatile private var wide = 0
    /** Altura de um slide, na medida da página. */
    private val tall by lazy { Regex("contain-intrinsic-size:[\\d.]+px ([\\d.]+)px|height:([\\d.]+)px").find(page!!.html)?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }?.toFloatOrNull() ?: 540f }
    /** Em tela deitada o slide cabe inteiro, com sobra dos lados. */
    private fun fit() { wide = if (stage.height > 0) maxOf(page!!.width, (tall * stage.width / stage.height).toInt()) else page!!.width }
    private val find = Procura(a, { t -> web?.let { if (t.isEmpty()) it.clearMatches() else it.findAllAsync(t) } }, { web?.findNext(it > 0) })
    init {
        orientation = VERTICAL; setBackgroundColor(BG); val e = f.name.substringAfterLast('.', "").lowercase(); val plain = e in Documento.SHEET || e in setOf("html", "htm", "xhtml", "svg")
        moon = Botao(a, Botao.Forma.NOITE, "Cor da página e letra") { a.moon(moon, tone, { paint(it) }, if (slide) null else { by -> web?.settings?.let { it.textZoom = (it.textZoom + by * 15).coerceIn(55, 300) } }) }
        addView(bar(listOf(Botao(a, Botao.Forma.BUSCAR, "Procurar") { find.toggle() }, moon))); addView(find); addView(stage, LayoutParams(MATCH_PARENT, 0, 1f))
        val wait = a.label("Abrindo…", 15f, SOFT).apply { gravity = Gravity.CENTER; isFocusable = true }; stage.addView(wait, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)); wait.requestFocus()
        fun fail(t: String) { stage.removeAllViews(); stage.addView(a.big(t, if (outside == null) null else "Abrir em outro app") { outside?.invoke() }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)) }
        // Pilha maior: um documento com tabelas dentro de tabelas pode ser bem fundo.
        Thread(null, {
            val r = runCatching { Documento.open(f.file!!) }; val x = r.exceptionOrNull()
            main.post { if (closed) return@post; if (x != null) return@post fail(if (x is IOException && x !is java.util.zip.ZipException && x !is java.io.EOFException) x.message ?: "Não deu para abrir" else if (x is OutOfMemoryError) "Este documento é grande demais para este aparelho" else "Este documento está com defeito")
                page = r.getOrThrow(); slide = page!!.width > 0; val w = runCatching { view() }.getOrElse { return@post fail("Falta neste aparelho o componente do Android que mostra documentos") }; web = w; if (slide) { fit(); stage.addOnLayoutChangeListener { _, l, _, r, _, ol, _, or, _ -> if (r - l != or - ol && page != null) { fit(); web?.let { v -> v.post { @Suppress("DEPRECATION") if (web === v) { keep = Math.round(v.scrollY / ((tall + 14) * v.scale)); v.loadUrl(HOME + "p?" + wide) } } } } } }; stage.addView(w, 0, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)); paint(if (!plain && !slide) Leitor.Tom.SEPIA else Leitor.Tom.CLARO); w.loadUrl(HOME + "p"); w.requestFocus() }
        }, "documento", 16L shl 20).start()
    }
    private fun view() = WebView(a).apply {
        settings.apply { javaScriptEnabled = false; allowFileAccess = false; allowContentAccess = false; setGeolocationEnabled(false); cacheMode = android.webkit.WebSettings.LOAD_NO_CACHE; builtInZoomControls = true; displayZoomControls = false; useWideViewPort = true; loadWithOverviewMode = true; defaultTextEncodingName = "utf-8"; textZoom = 100 }
        setBackgroundColor(if (slide) 0xFF2A2A2A.toInt() else -1); isVerticalScrollBarEnabled = true
        setFindListener { at, n, done -> if (done) find.count.text = if (n == 0) "Nada encontrado" else "${at + 1} de $n" }
        webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(v: WebView, q: WebResourceRequest): WebResourceResponse {
                val none = WebResourceResponse("text/plain", "utf-8", 404, "Nada", emptyMap(), java.io.ByteArrayInputStream(ByteArray(0))); val u = q.url.toString(); val p = page; if (p == null || !u.startsWith(HOME)) return none
                if (q.isForMainFrame && u.substring(HOME.length).substringBefore('#').substringBefore('?') == "p") return WebResourceResponse("text/html", "utf-8", (if (tone == Leitor.Tom.ESCURO && !slide) p.html.replaceFirst("</head>", "<style>img,svg image{filter:invert(1) hue-rotate(180deg)}</style></head>") else if (slide && wide > p.width) p.html.replaceFirst("content=\"width=${p.width},", "content=\"width=$wide,") else p.html).byteInputStream())
                val b = runCatching { synchronized(p) { p.figure(Uri.decode(u.substring(HOME.length).substringBefore('#').substringBefore('?'))) } }.getOrNull() ?: return none
                return WebResourceResponse(mime(b), null, java.io.ByteArrayInputStream(b))
            }
            override fun shouldOverrideUrlLoading(v: WebView, q: WebResourceRequest): Boolean { val u = q.url; if (u.scheme !in setOf("http", "https", "mailto", "tel") || u.toString().startsWith(HOME)) return !Regex(Regex.escape(HOME) + "p(\\?\\d+)?#.*").matches(u.toString())
                if (hidden) Toast.makeText(a, "Endereços não abrem a partir do Reservado", Toast.LENGTH_SHORT).show() else AlertDialog.Builder(a).setTitle("Abrir este endereço?").setMessage(u.toString().take(300)).setPositiveButton("Abrir") { _, _ -> runCatching { a.startActivity(Intent(Intent.ACTION_VIEW, u)) } }.setNegativeButton("Cancelar", null).show(); return true }
            override fun onPageFinished(v: WebView, u: String) { if (stage.childCount > 1) stage.removeViewAt(1); val y = keep; keep = 0; if (y > 0) v.postVisualStateCallback(1, object : WebView.VisualStateCallback() { @Suppress("DEPRECATION") override fun onComplete(id: Long) { v.scrollTo(0, if (slide) (y * (tall + 14) * v.scale).toInt() else y) } }) }
            override fun onRenderProcessGone(v: WebView, d: android.webkit.RenderProcessGoneDetail): Boolean { web = null; stage.removeAllViews(); v.destroy(); stage.addView(a.big("Este documento é grande demais para este aparelho"), FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)); return true }
        }
    }
    /** No escuro as cores continuam as mesmas (vermelho segue vermelho) e as fotos não viram negativo: a página volta a ser lida com as fotos já compensadas, no mesmo ponto. */
    private fun paint(t: Leitor.Tom) { val dark = t == Leitor.Tom.ESCURO; if (web != null && !slide && dark != (tone == Leitor.Tom.ESCURO)) { tone = t; keep = web!!.scrollY; web!!.reload() }; tone = t; moon.ligado = dark; val c = if (dark) DARK else t.filter(); web?.setLayerType(if (c == null) View.LAYER_TYPE_NONE else View.LAYER_TYPE_HARDWARE, if (c == null) null else Paint().apply { colorFilter = c }) }
    /** No controle remoto, para cima e para baixo passam de slide em slide. */
    fun key(code: Int): Boolean { val w = web ?: return false; if (!slide || !w.hasFocus()) return false; val by = when (code) { KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_PAGE_DOWN -> 1; KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_PAGE_UP -> -1; else -> return false }
        if (by < 0 && w.scrollY == 0) return false; @Suppress("DEPRECATION") val s = (tall + 14) * w.scale; w.scrollTo(w.scrollX, maxOf(0, (Math.round(w.scrollY / s + by) * s).toInt()).coerceAtMost(maxOf(0, (w.contentHeight * w.scale - w.height).toInt()))); return true }
    fun close() { closed = true; web?.apply { stopLoading(); clearCache(true); (parent as? ViewGroup)?.removeView(this); destroy() }; web = null; page?.close?.invoke(); page = null }
    companion object { private const val HOME = "https://documento.invalid/"
        private val DARK = ColorMatrixColorFilter(ColorMatrix(FloatArray(20).also { m -> val h = floatArrayOf(-.574f, 1.43f, .144f, .426f, .43f, .144f, .426f, 1.43f, -.856f); val t = Leitor.Tom.ESCURO
            for ((i, s) in listOf(16, 8, 0).withIndex()) { val p = t.paper shr s and 255; val k = (t.ink shr s and 255) - p; for (j in 0..2) m[i * 5 + j] = -h[i * 3 + j] * k / 255f; m[i * 5 + 4] = (p + k).toFloat() }; m[18] = 1f }))
        fun mime(b: ByteArray): String { fun u(i: Int) = b.getOrElse(i) { 0 }.toInt() and 255
            return when { u(0) == 0x89 -> "image/png"; u(0) == 0xFF -> "image/jpeg"; u(0) == 0x47 -> "image/gif"; u(0) == 0x52 -> "image/webp"; u(0) == 0x42 -> "image/bmp"; String(b, 0, minOf(b.size, 600), Charsets.ISO_8859_1).contains("<svg") -> "image/svg+xml"; u(0) == '<'.code || u(0) == 0xEF -> if (String(b, 0, minOf(b.size, 4000), Charsets.ISO_8859_1).contains("<svg")) "image/svg+xml" else "text/plain"; u(0) == 0 && u(4) == 'O'.code || u(0) == 0 && u(1) == 1 || String(b, 0, minOf(4, b.size), Charsets.ISO_8859_1) in setOf("OTTO", "wOFF", "wOF2") -> "font/ttf"; else -> "text/css" } } }
}
fun Leitor.Tom.filter(): ColorMatrixColorFilter? = if (this == Leitor.Tom.CLARO) null else ColorMatrixColorFilter(ColorMatrix(FloatArray(20).also { m -> for ((i, s) in listOf(16, 8, 0).withIndex()) { val p = paper shr s and 255; val t = ink shr s and 255; m[i * 6] = (p - t) / 255f; m[i * 5 + 4] = t.toFloat() }; m[18] = 1f }))

/** ZIP, RAR, 7z e outros por dentro: pastas, tamanhos e cada arquivo abrindo sem extrair o resto. [done]: a pasta que acabou de ser extraída. */
class TelaPacote(private val a: Activity, private val f: Peca, private val hidden: Boolean, private val back: () -> Unit, private val done: ((File) -> Unit)?, bar: (List<View>) -> View) : LinearLayout(a) {
    private class Ponto(val name: String, val path: String, val item: Pacote.Item?) { val folder get() = item == null || item.folder; var n = 0; var size = 0L }
    private val main = Handler(Looper.getMainLooper()); private val disk = Executors.newSingleThreadExecutor(); private var pack: Pacote? = null; private val tree = HashMap<String, TreeMap<String, Ponto>>(); private var dir = ""; private var pass: String? = null; private var closed = false; private var busy = false; private val temps = ArrayList<File>(); private var spot = HashMap<String, Int>()
    private val stage = FrameLayout(a); private val info = a.label("", 12f, SOFT).apply { setPadding(dp(20), dp(8), dp(20), dp(8)); maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.START }; private var now: List<Ponto> = emptyList()
    private val order = Comparator<String> { x, y -> natural(x, y) }
    private val list = ListView(a).apply { divider = null; clipToPadding = false; setPadding(0, 0, 0, dp(24)); isFastScrollEnabled = true; selector = a.focusable() }
    private val rows = object : BaseAdapter() {
        override fun getCount() = now.size; override fun getItem(i: Int) = now[i]; override fun getItemId(i: Int) = i.toLong()
        override fun getView(i: Int, v: View?, g: ViewGroup): View { val l = v as? LinearLayout ?: LinearLayout(a).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), dp(7), dp(16), dp(7)); addView(ImageView(a), LayoutParams(dp(42), dp(42))); addView(LinearLayout(a).apply { orientation = VERTICAL; addView(a.label("", 15f).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE }); addView(a.label("", 12f, SOFT)) }, LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(14) }) }
            val p = now[i]; (l.getChildAt(0) as ImageView).setImageBitmap(Arte.icon(a, p.name, p.folder, dp(42))); val t = l.getChildAt(1) as LinearLayout; (t.getChildAt(0) as TextView).text = p.name; (t.getChildAt(1) as TextView).text = if (p.folder) (if (p.n == 1) "1 item" else "${p.n} itens") + if (p.size > 0) "  ·  ${Core.size(p.size)}" else "" else (if (p.size >= 0) Core.size(p.size) else "") + if (p.item!!.locked) "  ·  com senha" else ""; return l }
    }
    init {
        orientation = VERTICAL; setBackgroundColor(BG); addView(bar(if (hidden) emptyList() else listOf(Botao(a, Botao.Forma.EXTRAIR, "Extrair tudo") { all(null) }))); addView(info); addView(stage, LayoutParams(MATCH_PARENT, 0, 1f)); list.adapter = rows
        val wait = a.label("Abrindo…", 15f, SOFT).apply { gravity = Gravity.CENTER; isFocusable = true }; stage.addView(wait, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        list.setOnItemClickListener { _, _, i, _ -> now.getOrNull(i)?.let { if (it.folder) go(it.path) else open(it) } }
        list.setOnItemLongClickListener { _, _, i, _ -> val p = now.getOrNull(i); if (p == null) false else { val l = if (hidden) listOf("Abrir") else listOf("Abrir", if (p.folder) "Extrair esta pasta" else "Extrair este arquivo", "Extrair tudo"); AlertDialog.Builder(a).setTitle(p.name).setItems(l.toTypedArray()) { _, w -> when (w) { 0 -> if (p.folder) go(p.path) else open(p); 1 -> all(p); else -> all(null) } }.show(); true } }
        disk.execute { val r = runCatching { Pacote.open(f.file!!).also { build(it) } }
            main.post { if (closed) { r.getOrNull()?.close(); return@post }; stage.removeAllViews(); val x = r.exceptionOrNull(); if (x != null) { info.visibility = GONE; stage.addView(a.big(says(x)), FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)); return@post }; pack = r.getOrThrow(); stage.addView(list); go(""); list.requestFocus() } }
    }
    private fun says(x: Throwable) = if (x is OutOfMemoryError) "Este arquivo precisa de mais memória do que o aparelho tem" else if (x is java.io.EOFException) "O arquivo está incompleto ou com defeito" else if (x is IOException) x.message ?: "Este arquivo está com defeito" else "Este arquivo está com defeito"
    private fun build(p: Pacote) { tree[""] = TreeMap(order)
        for (i in p.items) { val n = Pacote.safe(i.name) ?: continue; if (n.isEmpty() || n.startsWith("__MACOSX") || n.substringAfterLast('/').let { it.startsWith("._") || it == ".DS_Store" }) continue; val parts = n.split('/'); var up = ""
            for ((k, x) in parts.withIndex()) { val path = if (up.isEmpty()) x else "$up/$x"; val leaf = k == parts.size - 1 && !i.folder; val m = tree.getOrPut(up) { TreeMap(order) }; if (leaf) m[x] = Ponto(x, path, i).also { it.size = i.size } else { m.getOrPut(x) { Ponto(x, path, null) }.also { if (!i.folder) it.size += maxOf(0, i.size) }; tree.getOrPut(path) { TreeMap(order) } }; up = path } }
        for ((k, m) in tree) for (x in m.values) if (x.folder) x.n = tree[x.path]?.size ?: 0 }
    private fun go(to: String) { spot[dir] = list.firstVisiblePosition; dir = to; now = tree[to]?.values?.sortedBy { !it.folder }.orEmpty(); rows.notifyDataSetChanged(); list.setSelection(spot[to] ?: 0)
        val t = tree[""]!!.values.sumOf { maxOf(0, it.size) }; info.text = if (to.isEmpty()) "${pack!!.tipo.uppercase()}  ·  ${pack!!.items.count { !it.folder }.let { if (it == 1) "1 arquivo" else "$it arquivos" }}  ·  ${Core.size(t)} depois de extrair" else to.replace("/", "  ›  "); if (now.isEmpty()) info.text = "Vazio" }
    /** Volta uma pasta. Falso: já está no começo, então fecha. */
    fun up(): Boolean { if (dir.isEmpty()) return false; go(dir.substringBeforeLast('/', "")); return true }

    private fun run(what: String, job: (moved: (Long) -> Unit) -> Unit, after: () -> Unit, again: () -> Unit) {
        if (busy) return; busy = true; var stop = false; var sum = 0L; var last = 0L
        val wait = AlertDialog.Builder(a).setTitle(what).setMessage("Aguarde…").setNegativeButton("Cancelar") { _, _ -> stop = true }.setCancelable(false).create(); val show = Runnable { if (!closed) runCatching { wait.show() } }; main.postDelayed(show, 350)
        disk.execute { val x = runCatching { job { n -> if (stop || closed) throw Parou(); sum += n; if (sum - last > 3_000_000) { last = sum; val t = Core.size(sum); main.post { if (wait.isShowing) wait.setMessage(t) } } } }.exceptionOrNull()
            main.post { busy = false; main.removeCallbacks(show); runCatching { wait.dismiss() }; if (closed || a.isFinishing) return@post
                if (x == null) after() else if (x is PedeSenha) ask(x.errada, again) else if (x !is Parou && x.cause !is Parou) AlertDialog.Builder(a).setTitle("Não deu").setMessage(says(x)).setPositiveButton("OK", null).show() } }
    }
    private class Parou : IOException("Cancelado")
    private fun ask(wrong: Boolean, ok: () -> Unit) { pass = null; val e = EditText(a).apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS; hint = "Senha" }
        AlertDialog.Builder(a).setTitle(if (wrong) "Senha errada. Tente de novo" else "Este arquivo tem senha").setView(FrameLayout(a).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(e) }).setPositiveButton("Abrir") { _, _ -> if (e.text.isNotEmpty()) { pass = e.text.toString(); ok() } }.setNegativeButton("Cancelar", null).show(); e.requestFocus() }

    private fun open(p: Ponto) { val pk = pack ?: return; val i = p.item!!; var what = Tipo.of(p.name)
        // Fotos da mesma pasta vêm juntas, para passar de uma à outra.
        val pics = if (what == Leitor2.FOTO) now.filter { !it.folder && Tipo.of(it.name) == Leitor2.FOTO }.takeIf { l -> l.sumOf { it.size } < 150L shl 20 && l.size <= 400 } ?: listOf(p) else listOf(p); var got: List<File> = emptyList()
        run("Abrindo", { moved -> val base = Temp.fresh(a); temps += base; val d = Pacote.extract(pk, base, "x", pass, pics.map { it.item!!.name }.toSet(), moved); got = pics.map { File(d, Pacote.safe(it.item!!.name)!!) }.filter { it.isFile }; if (what == null) what = got.firstOrNull()?.let { Tipo.guess(it) } }, {
            val at = got.indexOfFirst { it.name == p.name && it.path.endsWith(Pacote.safe(i.name)!!) }
            if (at < 0) Toast.makeText(a, "Não deu para abrir", Toast.LENGTH_LONG).show() else if (what == null) { if (hidden) Toast.makeText(a, "Este tipo de arquivo não abre no Órbita", Toast.LENGTH_LONG).show() else AlertDialog.Builder(a).setTitle(p.name).setMessage("Este tipo de arquivo não abre no Órbita. Você pode extrair e usar em outro app.").setPositiveButton("Extrair") { _, _ -> all(p) }.setNegativeButton("Fechar", null).show() }
            else Viewer.show(a, got.map { Peca(it) }, at, hidden, over = true) }, { open(p) }) }
    private fun all(p: Ponto?) { val pk = pack ?: return; val from = File(f.file!!.path); val into = if (Core.inside(from, a.cacheDir)) Data.downloads().apply { mkdirs() } else from.parentFile!!; val name = (if (p != null) p.name.let { if (p.folder) it else it.substringBeforeLast('.').ifEmpty { it } } else from.name.replace(Regex("""(\.part\d+)?\.(tar\.)?[^.]+$"""), "")).trimStart('.').trim().ifEmpty { "arquivos" }
        val want = p?.let { q -> pk.items.filter { val n = Pacote.safe(it.name) ?: ""; n == q.path || n.startsWith(q.path + "/") }.map { it.name }.toSet() }; var out: File? = null
        run("Extraindo", { moved -> out = Pacote.extract(pk, into, name, pass, want, moved) }, { val o = out!!; android.media.MediaScannerConnection.scanFile(a.applicationContext, o.walkTopDown().filter { it.isFile }.map { it.path }.toList().toTypedArray(), null, null); Toast.makeText(a, "Extraído em ${into.name}/${o.name}", Toast.LENGTH_LONG).show(); done?.let { back(); it(o) } }, { all(p) }) }
    fun close() { closed = true; if (Som.now?.file?.let { m -> temps.any { m.path.startsWith(it.path) } } == true) Som.stop(); disk.execute { pack?.close(); temps.forEach { it.deleteRecursively() } }; disk.shutdown() }
    companion object {
        /** "Foto 2" vem antes de "Foto 10". */
        fun natural(x: String, y: String): Int { var i = 0; var j = 0; while (i < x.length && j < y.length) { if (x[i].isDigit() && y[j].isDigit()) { var p = i; var q = j; while (p < x.length && x[p].isDigit()) p++; while (q < y.length && y[q].isDigit()) q++; val m = x.substring(i, p).trimStart('0'); val n = y.substring(j, q).trimStart('0'); val c = if (m.length != n.length) m.length - n.length else m.compareTo(n); if (c != 0) return c; i = p; j = q } else { val c = x[i].lowercaseChar().compareTo(y[j].lowercaseChar()); if (c != 0) return c; i++; j++ } }; val c = (x.length - i) - (y.length - j); return if (c != 0) c else x.compareTo(y) }
    }
}
