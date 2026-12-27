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
    private var open: Dialog? = null
    var secret = false; private set
    fun close() { open?.dismiss() }

    /** [outside]: como abrir em outro app; nulo quando não pode. [gone]: o que fazer ao fechar. */
    fun show(a: Activity, same: List<Peca>, start: Int, hidden: Boolean, outside: ((Peca) -> Unit)? = null, gone: () -> Unit = {}, share: ((Peca) -> Unit)? = null) {
        if (a.isFinishing || same.isEmpty()) return
        close()
        val d = Dialog(a, android.R.style.Theme_Black_NoTitleBar_Fullscreen); val w = d.window!!
        if (hidden) w.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (android.os.Build.VERSION.SDK_INT >= 28) w.attributes = w.attributes.apply { layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES }
        @Suppress("DEPRECATION")
        w.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        val at = start.coerceIn(same.indices); val f = same[at]; val ext = f.name.substringAfterLast('.', "").lowercase()
        var video: TelaVideo? = null; var end: () -> Unit = {}; var step: ((Int) -> Unit)? = null
        val back = { d.dismiss() }
        val body: View = when {
            kindOf(f.name) == Kind.VIDEO -> TelaVideo(a, same, at, hidden, back, share).also { video = it; end = { it.close() } }
            kindOf(f.name) == Kind.AUDIO -> { if (hidden || Som.secret || f.file == null || Som.now?.file?.path != f.file.path || Som.error != null) Som.play(a, same, at, hidden) else if (Som.player?.isPlaying == false) Som.toggle(); if (hidden || f.file == null) end = { Som.stop() }; TelaMusica(a, back) }
            ext == "pdf" -> pdf(a, f, hidden, back, outside, share) { end = it }
            ext in Core.TEXTS -> text(a, f, back)
            else -> photos(a, same, at, back) { step = it }
        }
        // Na TV as beiradas podem ficar cortadas; no celular, foge do recorte da câmera.
        if (video == null && ext != "pdf" && a.isTv()) a.margin(body)
        val root = FrameLayout(a).apply { setBackgroundColor(-0x1000000); addView(body, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)) }
        if (android.os.Build.VERSION.SDK_INT >= 28 && video == null) root.setOnApplyWindowInsetsListener { v, i -> i.displayCutout.let { c -> v.setPadding(c?.safeInsetLeft ?: 0, c?.safeInsetTop ?: 0, c?.safeInsetRight ?: 0, c?.safeInsetBottom ?: 0) }; i }
        d.setContentView(root)
        d.setOnKeyListener { _, code, e ->
            if (e.action != KeyEvent.ACTION_DOWN || code == KeyEvent.KEYCODE_BACK) false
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
        d.setOnDismissListener { a.application.unregisterActivityLifecycleCallbacks(life); if (open === d) open = null; end(); gone() }
        open = d; secret = hidden; d.show()
        if (android.os.Build.VERSION.SDK_INT >= 30) w.insetsController?.apply { systemBarsBehavior = android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE; hide(android.view.WindowInsets.Type.systemBars()) }
    }

    /** Volta para a música que já está tocando, sem começar de novo. */
    fun music(a: Activity) {
        if (Som.player == null || a.isFinishing) return
        close()
        val d = Dialog(a, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val v = TelaMusica(a) { d.dismiss() }; if (a.isTv()) a.margin(v)
        d.setContentView(v); d.setOnDismissListener { if (open === d) open = null }
        open = d; secret = false; d.show()
    }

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

    private fun text(a: Activity, f: Peca, back: () -> Unit): View {
        val t = runCatching { f.file!!.inputStream().use { i -> val b = ByteArray(200_000); var n = 0
            while (n < b.size) { val r = i.read(b, n, b.size - n); if (r < 0) break; n += r }
            Core.text(b, n) + if (i.read() >= 0) "\n\n… O texto continua. Aqui aparece só o começo." else "" } }.getOrDefault("Não deu para ler")
        return LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(BG); addView(bar(a, f.name, back))
            val s = ScrollView(a).apply { addView(a.label(t, 16f).apply { setPadding(a.dp(20), a.dp(16), a.dp(20), a.dp(32)); setLineSpacing(0f, 1.25f) }) }
            addView(s, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f)); s.requestFocus()
        }
    }

    private fun photos(a: Activity, same: List<Peca>, start: Int, back: () -> Unit, step: ((Int) -> Unit) -> Unit): View {
        val root = FrameLayout(a).apply { keepScreenOn = true }; var at = start
        val main = android.os.Handler(android.os.Looper.getMainLooper()); val m = a.resources.displayMetrics
        fun draw() {
            val f = same[at]; val mine = at
            // Lê fora da tela; a foto anterior fica até a nova chegar.
            Thread {
                val b = runCatching { Data.decode(f.file!!, maxOf(m.widthPixels, m.heightPixels)) }.getOrNull()
                main.post {
                    if (mine != at) return@post
                    root.removeAllViews()
                    if (b == null) root.addView(a.label("Não deu para abrir", 15f, SOFT).apply { gravity = Gravity.CENTER; isFocusable = true; requestFocus() }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
                    else root.addView(Zoom(a, b) { by -> if (at + by in same.indices) { at += by; draw() } }.apply { requestFocus() }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
                    root.addView(bar(a, f.name, back).apply { setBackgroundColor(0x80000000.toInt()) }, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.TOP))
                }
            }.start()
        }
        step { by -> if (at + by in same.indices) { at += by; draw() } }
        draw(); return root
    }

    /** Foto com pinça para aproximar, arrastar para ver e deslizar para passar. */
    private class Zoom(c: Activity, val bmp: android.graphics.Bitmap, val swipe: (Int) -> Unit) : ImageView(c) {
        private var scale = 1f; private var dx = 0f; private var dy = 0f
        private var x0 = 0f; private var y0 = 0f; private var lx = 0f; private var ly = 0f; private var many = false; private var tapAt = 0L
        private val pinch = ScaleGestureDetector(c, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean { scale = (scale * d.scaleFactor).coerceIn(1f, 6f); place(); return true }
        })
        init { scaleType = ScaleType.MATRIX; setImageBitmap(bmp); isFocusable = true }
        private fun place() {
            if (width == 0) return
            val fit = minOf(width.toFloat() / bmp.width, height.toFloat() / bmp.height) * scale
            val w = bmp.width * fit; val h = bmp.height * fit
            val mx = maxOf(0f, (w - width) / 2); val my = maxOf(0f, (h - height) / 2)
            dx = dx.coerceIn(-mx, mx); dy = dy.coerceIn(-my, my)
            imageMatrix = Matrix().apply { postScale(fit, fit); postTranslate((width - w) / 2 + dx, (height - h) / 2 + dy) }
        }
        override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) = place()
        override fun onTouchEvent(e: MotionEvent): Boolean {
            pinch.onTouchEvent(e)
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { x0 = e.x; y0 = e.y; lx = e.x; ly = e.y; many = false }
                MotionEvent.ACTION_POINTER_DOWN -> many = true
                MotionEvent.ACTION_MOVE -> if (!many && scale > 1f) { dx += e.x - lx; dy += e.y - ly; lx = e.x; ly = e.y; place() }
                MotionEvent.ACTION_UP -> if (!many && e.eventTime - e.downTime < 220 && kotlin.math.abs(e.x - x0) + kotlin.math.abs(e.y - y0) < 30) {
                    // Dois toques rápidos aproximam; mais dois voltam.
                    if (e.eventTime - tapAt < 320) { scale = if (scale > 1f) 1f else 2.5f; place(); tapAt = 0 } else tapAt = e.eventTime
                } else if (!many && scale == 1f) {
                    val x = e.x - x0
                    if (kotlin.math.abs(x) > width / 6 && kotlin.math.abs(x) > kotlin.math.abs(e.y - y0)) swipe(if (x < 0) 1 else -1)
                }
            }
            return true
        }
    }
}
