package br.com.orbita.app

import android.app.Dialog
import android.graphics.Matrix
import android.media.MediaPlayer
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.MediaController
import android.widget.ScrollView
import android.widget.VideoView
import java.io.File

/** Abre fotos, vídeos, músicas, PDF e texto sem sair do app (o que está oculto nunca vai para outro). */
object Viewer {
    fun show(a: MainActivity, start: File, same: List<File>, secret: Boolean) {
        val d = Dialog(a, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        if (secret) d.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val root = FrameLayout(a).apply { setBackgroundColor(-0x1000000); keepScreenOn = true }
        var at = maxOf(0, same.indexOf(start)); var page = 0; var pages = 1
        var audio: MediaPlayer? = null
        fun stop() { audio?.release(); audio = null }
        lateinit var draw: () -> Unit
        fun step(by: Int) {
            val f = same.getOrElse(at) { start }
            if (f.extension.lowercase() == "pdf" && page + by in 0 until pages) { page += by; draw() }
            else if (at + by in same.indices) { at += by; page = 0; draw() }
        }
        draw = {
            stop(); root.removeAllViews()
            val f = same.getOrElse(at) { start }
            val m = a.resources.displayMetrics
            val caption = a.label(f.name, 13f, SOFT).apply { setPadding(a.dp(16), a.dp(10), a.dp(16), a.dp(10)) }
            when {
                kind(f) == Kind.VIDEO -> {
                    val v = VideoView(a)
                    root.addView(v, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.CENTER))
                    v.setMediaController(MediaController(a).apply { setAnchorView(v); if (same.size > 1) setPrevNextListeners({ step(1) }, { step(-1) }) })
                    v.setVideoPath(f.path); v.start(); v.requestFocus()
                }
                kind(f) == Kind.AUDIO -> {
                    val t = a.label("♫\n\n${f.name}\n\nToque para pausar", 20f, GOLD).apply { gravity = Gravity.CENTER; isFocusable = true; isClickable = true }
                    root.addView(t, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
                    audio = runCatching { MediaPlayer().apply { setDataSource(f.path); prepare(); start() } }.getOrNull()
                    t.setOnClickListener { audio?.let { p -> if (p.isPlaying) p.pause() else p.start() } }
                    t.requestFocus()
                }
                f.extension.lowercase() == "txt" -> {
                    val text = runCatching { f.inputStream().use { i -> val b = ByteArray(200_000); var n = 0
                        while (n < b.size) { val r = i.read(b, n, b.size - n); if (r < 0) break; n += r }; String(b, 0, n) } }.getOrDefault("Não deu para ler")
                    root.addView(ScrollView(a).apply { addView(a.label(text, 15f).apply { setPadding(a.dp(20), a.dp(48), a.dp(20), a.dp(20)) }) })
                }
                else -> {
                    val pdf = f.extension.lowercase() == "pdf"
                    val bmp = if (pdf) Data.pdfPage(f, page, m.widthPixels)?.also { pages = it.second }?.first else Data.decode(f, maxOf(m.widthPixels, m.heightPixels))
                    if (bmp == null) root.addView(a.label("Não deu para abrir", 15f, SOFT).apply { gravity = Gravity.CENTER }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
                    else root.addView(Zoom(a, bmp) { step(it) }.apply { requestFocus() }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
                    if (pdf) caption.text = "${f.name}  ·  ${page + 1}/$pages"
                }
            }
            root.addView(caption, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP))
        }
        d.setContentView(root)
        d.setOnKeyListener { _, code, e ->
            val f = same.getOrElse(at) { start }
            if (e.action == KeyEvent.ACTION_DOWN && kind(f) != Kind.VIDEO && (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT)) {
                step(if (code == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1); true
            } else false
        }
        // Saiu do app com algo oculto aberto: fecha junto com o cofre.
        d.setOnDismissListener { stop(); a.viewer = null }
        a.viewer = if (secret) d else null
        draw(); d.show()
    }

    /** Foto com pinça para aproximar, arrastar para ver e deslizar para passar. */
    private class Zoom(c: MainActivity, val bmp: android.graphics.Bitmap, val swipe: (Int) -> Unit) : ImageView(c) {
        private var scale = 1f; private var dx = 0f; private var dy = 0f
        private var x0 = 0f; private var y0 = 0f; private var lx = 0f; private var ly = 0f; private var many = false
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
                MotionEvent.ACTION_UP -> if (!many && scale == 1f) {
                    val x = e.x - x0
                    if (kotlin.math.abs(x) > width / 6 && kotlin.math.abs(x) > kotlin.math.abs(e.y - y0)) swipe(if (x < 0) 1 else -1)
                }
            }
            return true
        }
    }
}
