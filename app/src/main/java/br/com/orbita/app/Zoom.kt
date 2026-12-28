package br.com.orbita.app

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.widget.ImageView
import java.io.File
import java.util.concurrent.Executors

/** Foto com pinça para aproximar, arrastar para ver e deslizar para passar. De perto, o pedaço da tela é lido de novo do arquivo, na qualidade original. */
class Zoom(c: Activity, private val foto: Foto, private val tap: () -> Unit, private val swipe: (Int) -> Unit) : ImageView(c) {
    /** [full]: leitor de pedaços do arquivo original, quando ele tem mais detalhes do que cabe na tela. */
    class Foto(val image: Drawable, val full: BitmapRegionDecoder? = null, val turn: Int = 0) { fun close() { full?.recycle() } }
    companion object {
        @Suppress("DEPRECATION")
        fun load(a: Activity, f: File, size: Int): Foto? {
            val e = f.name.substringAfterLast('.', "").lowercase()
            if (Imagem.own(f.name) && e != "dng") return Data.drawn(f, 5000)?.let { Foto(BitmapDrawable(a.resources, it)) }
            // GIF e WebP com movimento.
            if (android.os.Build.VERSION.SDK_INT >= 28 && (e == "gif" || e == "webp" || e == "avif" || e == "heif" || e == "heic")) runCatching { android.graphics.ImageDecoder.decodeDrawable(android.graphics.ImageDecoder.createSource(File(f.path))) { d, i, _ -> val s = Core.sample(i.size.width, i.size.height, size); if (s > 1) d.setTargetSampleSize(s) } }.getOrNull()?.let { if (it is android.graphics.drawable.AnimatedImageDrawable) return Foto(it) }
            val b = Data.decode(f, size) ?: return null; val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }; BitmapFactory.decodeFile(f.path, o)
            val full = if (o.outWidth.toLong() * o.outHeight > b.width.toLong() * b.height * 5 / 4) runCatching { BitmapRegionDecoder.newInstance(f.path, false) }.getOrNull() else null
            return Foto(BitmapDrawable(a.resources, b), full, Data.turn(f).toInt())
        }
    }
    private val iw = maxOf(1, (foto.image as? BitmapDrawable)?.bitmap?.width ?: foto.image.intrinsicWidth); private val ih = maxOf(1, (foto.image as? BitmapDrawable)?.bitmap?.height ?: foto.image.intrinsicHeight)
    private val fw = foto.full?.let { if (foto.turn % 180 == 0) it.width else it.height } ?: iw; private val fh = foto.full?.let { if (foto.turn % 180 == 0) it.height else it.width } ?: ih
    private var scale = 1f; private var most = 6f; private var dx = 0f; private var dy = 0f
    private var x0 = 0f; private var y0 = 0f; private var lx = 0f; private var ly = 0f; private var many = false; private var tapAt = 0L
    private var piece: Bitmap? = null; private val place = Matrix(); private var ask = 0; private val worker = if (foto.full != null) Executors.newSingleThreadExecutor() else null
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG); private val single = Runnable { tap() }; private val sharp = Runnable { detail() }
    private val pinch = ScaleGestureDetector(c, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean { zoom(scale * d.scaleFactor, d.focusX, d.focusY); return true }
    })
    init { scaleType = ScaleType.MATRIX; setImageDrawable(foto.image); isFocusable = true; if (android.os.Build.VERSION.SDK_INT >= 26) defaultFocusHighlightEnabled = false; if (android.os.Build.VERSION.SDK_INT >= 28) (foto.image as? android.graphics.drawable.AnimatedImageDrawable)?.start() }
    fun close() { removeCallbacks(single); removeCallbacks(sharp); ask++; worker?.execute { foto.close() }; worker?.shutdown(); if (android.os.Build.VERSION.SDK_INT >= 28) (foto.image as? android.graphics.drawable.AnimatedImageDrawable)?.stop() }
    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); if (worker?.isShutdown != true) close() }

    /** Aproxima mantendo parado o ponto que está entre os dedos. */
    private fun zoom(to: Float, x: Float, y: Float) { val k = to.coerceIn(1f, most) / scale; dx = (dx - (x - width / 2)) * k + (x - width / 2); dy = (dy - (y - height / 2)) * k + (y - height / 2); scale *= k; arrange() }
    private fun fit() = minOf(width.toFloat() / iw, height.toFloat() / ih)
    private fun arrange() {
        if (width == 0) return
        // Imagem pequena não é esticada até ficar borrada: aumenta no máximo quatro vezes ao abrir.
        val k = minOf(fit(), resources.displayMetrics.density * 2) * scale; val w = iw * k; val h = ih * k
        most = maxOf(6f, fw / (iw * fit()) * 3)
        val mx = maxOf(0f, (w - width) / 2); val my = maxOf(0f, (h - height) / 2); dx = dx.coerceIn(-mx, mx); dy = dy.coerceIn(-my, my)
        imageMatrix = Matrix().apply { postScale(k, k); postTranslate((width - w) / 2 + dx, (height - h) / 2 + dy) }
        if (foto.full != null) { removeCallbacks(sharp); if (scale > 1.05f || fit() * iw < fw) postDelayed(sharp, 120) }
    }
    /** Lê do arquivo só o pedaço que está na tela. */
    private fun detail() {
        val d = foto.full ?: return; if (width == 0) return; val inv = Matrix(); if (!imageMatrix.invert(inv)) return
        val v = floatArrayOf(0f, 0f, width.toFloat(), height.toFloat()); inv.mapPoints(v); val kx = fw.toFloat() / iw; val ky = fh.toFloat() / ih
        val l = (v[0] * kx).toInt().coerceIn(0, fw - 1); val t = (v[1] * ky).toInt().coerceIn(0, fh - 1); val r = (v[2] * kx).toInt().coerceIn(l + 1, fw); val b = (v[3] * ky).toInt().coerceIn(t + 1, fh)
        val z = FloatArray(9).also { imageMatrix.getValues(it) }[Matrix.MSCALE_X] / kx; if (z * kx <= 1.01f) { piece = null; invalidate(); return }
        var s = 1; while (s * 2 * z <= 1f) s *= 2; while ((r - l).toLong() / s * ((b - t) / s) > 12_000_000) s *= 2
        val raw = when (foto.turn) { 90 -> Rect(t, d.height - r, b, d.height - l); 180 -> Rect(d.width - r, d.height - b, d.width - l, d.height - t); 270 -> Rect(d.width - b, l, d.width - t, r); else -> Rect(l, t, r, b) }
        val mine = ++ask; worker?.takeIf { !it.isShutdown }?.execute { if (mine != ask) return@execute; val p = runCatching { d.decodeRegion(raw, BitmapFactory.Options().apply { inSampleSize = s }) }.getOrNull() ?: return@execute
            post { if (mine != ask) return@post; val c = floatArrayOf(l / kx, t / ky, r / kx, t / ky, r / kx, b / ky, l / kx, b / ky); val w = p.width.toFloat(); val h = p.height.toFloat()
                val from = when (foto.turn) { 90 -> floatArrayOf(0f, h, 0f, 0f, w, 0f, w, h); 180 -> floatArrayOf(w, h, 0f, h, 0f, 0f, w, 0f); 270 -> floatArrayOf(w, 0f, w, h, 0f, h, 0f, 0f); else -> floatArrayOf(0f, 0f, w, 0f, w, h, 0f, h) }
                place.setPolyToPoly(from, 0, c, 0, 4); piece = p; invalidate() } }
    }
    override fun onDraw(c: Canvas) { super.onDraw(c); val p = piece ?: return; c.save(); c.concat(imageMatrix); c.drawBitmap(p, place, paint); c.restore() }
    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { piece = null; arrange() }
    override fun onKeyDown(code: Int, e: KeyEvent): Boolean {
        if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) { zoom(if (scale > 1f) 1f else 2.5f, width / 2f, height / 2f); return true }
        if (scale > 1f && (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN)) { dy += height / 4f * if (code == KeyEvent.KEYCODE_DPAD_UP) 1 else -1; arrange(); return true }
        return super.onKeyDown(code, e)
    }
    override fun onTouchEvent(e: MotionEvent): Boolean {
        pinch.onTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { x0 = e.x; y0 = e.y; lx = e.x; ly = e.y; many = false }
            MotionEvent.ACTION_POINTER_DOWN -> many = true
            MotionEvent.ACTION_MOVE -> if (!many && scale > 1f) { dx += e.x - lx; dy += e.y - ly; lx = e.x; ly = e.y; arrange() }
            MotionEvent.ACTION_UP -> if (!many && e.eventTime - e.downTime < 220 && kotlin.math.abs(e.x - x0) + kotlin.math.abs(e.y - y0) < 30) {
                // Dois toques rápidos aproximam; mais dois voltam. Um toque só esconde ou mostra o nome.
                if (e.eventTime - tapAt < 320) { removeCallbacks(single); zoom(if (scale > 1f) 1f else maxOf(2.5f, fw / (iw * fit())).coerceAtMost(5f), e.x, e.y); tapAt = 0 } else { tapAt = e.eventTime; postDelayed(single, 330) }
            } else if (!many && scale == 1f) {
                val x = e.x - x0
                if (kotlin.math.abs(x) > width / 6 && kotlin.math.abs(x) > kotlin.math.abs(e.y - y0)) swipe(if (x < 0) 1 else -1)
            }
        }
        return true
    }
}
