package br.com.orbita.app

import android.app.Activity
import android.app.AlertDialog
import android.app.Application
import android.app.Dialog
import android.graphics.Matrix
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView

/** Abre fotos, vídeos, músicas, PDF e texto sem sair do app, a partir de qualquer tela (o que está oculto nunca vai para outro app). */
object Viewer {
    // Um arquivo aberto de dentro de um ZIP fica por cima do ZIP: por isso uma pilha.
    private val pile = ArrayList<Dialog>()
    var secret = false; private set
    fun close() { for (d in pile.toList().asReversed()) d.dismiss() }

    /** [outside]: como abrir em outro app; nulo quando não pode. [gone]: o que fazer ao fechar. */
    fun show(a: Activity, same: List<Peca>, start: Int, hidden: Boolean, outside: ((Peca) -> Unit)? = null, gone: () -> Unit = {}, share: ((Peca) -> Unit)? = null, over: Boolean = false, unpacked: ((java.io.File) -> Unit)? = null) {
        if (a.isFinishing || same.isEmpty()) return
        if (!over) close()
        val d = Dialog(a, android.R.style.Theme_Black_NoTitleBar_Fullscreen); val w = d.window!!
        if (hidden) w.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (android.os.Build.VERSION.SDK_INT >= 28) w.attributes = w.attributes.apply { layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES }
        @Suppress("DEPRECATION")
        w.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        val at = start.coerceIn(same.indices); val f = same[at]
        var video: TelaVideo? = null; var end: () -> Unit = {}; var step: ((Int) -> Unit)? = null; var up: () -> Boolean = { false }; var keys: (Int) -> Boolean = { false }
        val what = Tipo.of(f.name) ?: f.file?.let { Tipo.guess(it) } ?: Leitor2.TEXTO
        val back = { d.dismiss() }
        val body: View = when {
            what == Leitor2.VIDEO -> TelaVideo(a, same, at, hidden, back, share).also { video = it; end = { it.close() } }
            what == Leitor2.AUDIO -> { if (hidden || Som.secret || f.file == null || Som.now?.file?.path != f.file.path || Som.error != null) Som.play(a, same, at, hidden) else if (Som.player?.isPlaying == false) Som.toggle(); if (hidden || f.file == null) end = { Som.stop() }; TelaMusica(a, back) }
            what == Leitor2.PDF -> pdf(a, f, hidden, back, outside, share) { end = it }
            what == Leitor2.TEXTO -> TelaTexto(a, f, hidden) { k -> bar(a, f.name, back, *k.toTypedArray(), *sharing(a, f, share)) }.also { t -> end = { t.close() }; keys = { t.key(it) } }
            what == Leitor2.DOCUMENTO -> TelaDocumento(a, f, hidden, outside?.let { { it(f) } }) { k -> bar(a, f.name, back, *k.toTypedArray(), *sharing(a, f, share)) }.also { t -> end = { t.close() }; keys = { t.key(it) } }
            what == Leitor2.PACOTE -> { lateinit var t: TelaPacote; t = TelaPacote(a, f, hidden, back, unpacked) { k -> bar(a, f.name, { if (!t.up()) back() }, *k.toTypedArray(), *sharing(a, f, share)) }; end = { t.close() }; up = { t.up() }; t }
            else -> photos(a, same.filter { Tipo.of(it.name) == Leitor2.FOTO || it === f }, f, back, share) { step = it }
        }
        // Na TV as beiradas podem ficar cortadas; no celular, foge do recorte da câmera.
        if (video == null && what != Leitor2.PDF && a.isTv()) a.margin(body)
        val root = FrameLayout(a).apply { setBackgroundColor(-0x1000000); addView(body, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)) }
        if (android.os.Build.VERSION.SDK_INT >= 28 && video == null) root.setOnApplyWindowInsetsListener { v, i -> i.displayCutout.let { c -> v.setPadding(c?.safeInsetLeft ?: 0, c?.safeInsetTop ?: 0, c?.safeInsetRight ?: 0, c?.safeInsetBottom ?: 0) }; i }
        d.setContentView(root)
        d.setOnKeyListener { _, code, e ->
            if (code == KeyEvent.KEYCODE_BACK) e.action == KeyEvent.ACTION_UP && !e.isCanceled && up()
            else if (e.action != KeyEvent.ACTION_DOWN) false
            else if (keys(code)) true
            else if (video != null) video!!.key(code)
            else if (step != null && (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT)) { step!!(if (code == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1); true }
            else false
        }
        // Saiu do app: o vídeo pausa. Com algo oculto aberto, fecha.
        val life = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStopped(x: Activity) { if (x === a) { if (hidden) d.dismiss() else video?.pause() } }
            override fun onActivityDestroyed(x: Activity) { if (x === a) d.dismiss() }
            override fun onActivityCreated(x: Activity, b: Bundle?) {}
            override fun onActivityStarted(x: Activity) {}
            override fun onActivityResumed(x: Activity) {}
            override fun onActivityPaused(x: Activity) {}
            override fun onActivitySaveInstanceState(x: Activity, b: Bundle) {}
        }
        a.application.registerActivityLifecycleCallbacks(life)
        d.setOnDismissListener { a.application.unregisterActivityLifecycleCallbacks(life); pile.remove(d); end(); gone() }
        pile += d; secret = hidden; d.show()
        if (android.os.Build.VERSION.SDK_INT >= 30) w.insetsController?.apply { systemBarsBehavior = android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE; hide(android.view.WindowInsets.Type.systemBars()) }
    }

    /** Volta para a música que já está tocando, sem começar de novo. */
    fun music(a: Activity) {
        if (Som.player == null || a.isFinishing) return
        close()
        val d = Dialog(a, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val v = TelaMusica(a) { d.dismiss() }; if (a.isTv()) a.margin(v)
        d.setContentView(v); d.setOnDismissListener { pile.remove(d) }
        pile += d; secret = false; d.show()
    }

    private fun sharing(a: Activity, f: Peca, share: ((Peca) -> Unit)?): Array<View> = if (share == null) emptyArray() else arrayOf(Botao(a, Botao.Forma.COMPARTILHAR, "Compartilhar") { share(f) })
    private fun bar(a: Activity, name: String, back: () -> Unit, vararg keys: View) = LinearLayout(a).apply {
        gravity = Gravity.CENTER_VERTICAL; setBackgroundColor(0xE61E1E1E.toInt()); setPadding(a.dp(4), 0, a.dp(4), 0)
        fun put(v: View) = addView(v, LinearLayout.LayoutParams(a.dp(48), a.dp(48)))
        put(Botao(a, Botao.Forma.VOLTAR, "Voltar", back))
        addView(a.label(name, 15f).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        keys.forEach { put(it) }
    }

    private fun pdf(a: Activity, f: Peca, hidden: Boolean, back: () -> Unit, outside: ((Peca) -> Unit)?, share: ((Peca) -> Unit)?, end: (() -> Unit) -> Unit): View {
        val root = FrameLayout(a)
        lateinit var read: Leitor; lateinit var top: View
        val count = a.label("", 13f).apply { background = a.focusable(0xD91E1E1E.toInt(), 20); setPadding(a.dp(14), a.dp(7), a.dp(14), a.dp(7)); isFocusable = true; isClickable = true; visibility = View.GONE }
        var pages = 0
        // O número aparece ao mudar de página e sai da frente do texto.
        val away = Runnable { if (!count.isFocused) count.visibility = View.GONE }
        val wide = a.resources.configuration.let { it.screenWidthDp > it.screenHeightDp }
        read = Leitor(a, f.file!!, if (hidden) 0 else Paradas.get(a, f).toInt(), wide, { p, n -> pages = n; count.text = "${p + 1} / $n"; count.visibility = View.VISIBLE; count.removeCallbacks(away); count.postDelayed(away, 2500) },
            { val v = if (top.visibility == View.VISIBLE) View.GONE else View.VISIBLE; top.visibility = v; count.visibility = v; count.removeCallbacks(away); if (v == View.VISIBLE) count.postDelayed(away, 4000) },
            { why -> root.addView(LinearLayout(a).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; addView(a.label(why, 16f).apply { gravity = Gravity.CENTER })
                if (outside != null) addView(a.label("Abrir em outro app", 14f, GOLD).apply { background = a.focusable(0xFF1B1B1B.toInt(), 24); setPadding(a.dp(20), a.dp(12), a.dp(20), a.dp(12)); isFocusable = true; isClickable = true; setOnClickListener { outside(f) } }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = a.dp(16); gravity = Gravity.CENTER })
            }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)) })
        lateinit var way: Botao; lateinit var moon: Botao
        way = Botao(a, if (wide) Botao.Forma.PAGINA else Botao.Forma.LIVRETO, "Livreto ou página") { read.auto = false; read.booklet = !read.booklet; read.requestFocus() }
        read.changed = { way.forma = if (read.booklet) Botao.Forma.PAGINA else Botao.Forma.LIVRETO }
        // Todo PDF abre em sépia; a lua troca para claro ou escuro enquanto ele estiver aberto.
        moon = Botao(a, Botao.Forma.NOITE, "Cor da página") {
            val p = android.widget.PopupMenu(a, moon)
            Leitor.Tom.entries.forEachIndexed { i, t -> p.menu.add(1, i, i, t.nome).setOnMenuItemClickListener { read.tom = t; moon.ligado = t == Leitor.Tom.ESCURO; read.requestFocus(); true } }
            p.menu.setGroupCheckable(1, true, true); p.menu.getItem(read.tom.ordinal).isChecked = true; p.show()
        }
        top = if (share == null) bar(a, f.name, back, way, moon) else bar(a, f.name, back, way, moon, Botao(a, Botao.Forma.COMPARTILHAR, "Compartilhar") { share(f) })
        count.setOnClickListener {
            val e = EditText(a).apply { inputType = android.text.InputType.TYPE_CLASS_NUMBER; hint = "1 a $pages" }
            AlertDialog.Builder(a).setTitle("Ir para a página").setView(FrameLayout(a).apply { setPadding(a.dp(20), a.dp(8), a.dp(20), 0); addView(e) })
                .setPositiveButton("Ir") { _, _ -> e.text.toString().toIntOrNull()?.let { read.go(it - 1) } }.setNegativeButton("Cancelar", null).show()
            e.requestFocus()
        }
        root.addView(LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; addView(top, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)); addView(read, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f)) }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        root.addView(count, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = a.dp(16) })
        read.requestFocus()
        end { if (!hidden && pages > 0) Paradas.put(a, f, read.current().toLong()); read.close() }
        return root
    }

    private fun photos(a: Activity, same: List<Peca>, first: Peca, back: () -> Unit, share: ((Peca) -> Unit)?, step: ((Int) -> Unit) -> Unit): View {
        val root = FrameLayout(a).apply { keepScreenOn = true }; var at = same.indexOf(first); var page = 0; var pages = 1
        val main = android.os.Handler(android.os.Looper.getMainLooper()); val m = a.resources.displayMetrics; var turn = 0; var bars = true
        fun draw() {
            val f = same[at]; val mine = ++turn; val p = page
            // Lê fora da tela; a foto anterior fica até a nova chegar.
            Thread {
                val r = runCatching { val file = f.file!!; pages = if (file.extension.lowercase() in setOf("tif", "tiff")) Imagem.pages(file) else 1; if (p > 0) Zoom.Foto(android.graphics.drawable.BitmapDrawable(a.resources, Data.drawn(file, 5000, p)!!)) else Zoom.load(a, file, maxOf(m.widthPixels, m.heightPixels)) }; val b = r.getOrNull()
                main.post {
                    if (mine != turn) { b?.close(); return@post }
                    for (i in 0 until root.childCount) (root.getChildAt(i) as? Zoom)?.close(); root.removeAllViews(); lateinit var top: View
                    if (b == null) root.addView(a.label(r.exceptionOrNull()?.takeIf { it is java.io.IOException && it.message?.startsWith("Este tipo") == true }?.message ?: "Não deu para abrir esta imagem", 15f, SOFT).apply { gravity = Gravity.CENTER; isFocusable = true; requestFocus() }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
                    else root.addView(Zoom(a, b, { bars = !bars; top.visibility = if (bars) View.VISIBLE else View.GONE }) { by -> if (page + by in 0 until pages) { page += by; draw() } else if (at + by in same.indices) { at += by; page = 0; draw() } }.apply { requestFocus() }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
                    top = bar(a, f.name + if (pages > 1) "  (${p + 1} de $pages)" else "", back, *sharing(a, f, share)).apply { setBackgroundColor(0x80000000.toInt()); visibility = if (bars || b == null) View.VISIBLE else View.GONE }
                    root.addView(top, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.TOP))
                }
            }.start()
        }
        step { by -> if (page + by in 0 until pages) { page += by; draw() } else if (at + by in same.indices) { at += by; page = 0; draw() } }
        draw(); return root
    }
}
