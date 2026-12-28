package br.com.orbita.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.view.View
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sin

const val ROSA = 0xFFDDB9B4.toInt()

/** O meio da tela da música: a capa ou, sem capa, as fitas que balançam com o som. */
class Palco(c: Context) : View(c) {
    var art: Bitmap? = null
        set(v) { if (field !== v) { field = v; shader(); invalidate() } }
    /** Volume do som agora, de 0 a 1. */
    var level: () -> Float = { 0f }
    var moving = false
        set(v) { if (field != v) { field = v; removeCallbacks(beat); if (v) post(beat) } }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG); private val glow = Paint(); private val path = Path(); private var cover: BitmapShader? = null
    private var time = 0f; private var strong = .55f; private var last = 0L
    // Parada ou com capa não redesenha nada: não gasta bateria.
    private val beat = object : Runnable { override fun run() { if (!moving || !isAttachedToWindow) return
        if (art == null) { val n = android.os.SystemClock.uptimeMillis(); val d = if (last == 0L) .033f else minOf(.1f, (n - last) / 1000f); last = n; val to = .4f + .6f * level().coerceIn(0f, 1f); strong += (to - strong) * minOf(1f, d * if (to > strong) 7f else 2.5f); time += d * (.45f + .5f * strong); invalidate() }
        postDelayed(this, 33) } }
    init { contentDescription = "Capa da música" }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); if (moving) post(beat) }
    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); removeCallbacks(beat) }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        if (w == 0 || h == 0) return
        p.shader = null; shader()
        glow.shader = RadialGradient(w / 2f, h / 2f, minOf(w, h) * .5f, 0x2ACB9F9B, 0x00CB9F9B, Shader.TileMode.CLAMP)
        lines = LinearGradient(0f, 0f, w.toFloat(), 0f, intArrayOf(0x1A7A5A63, 0xFFF2DFDA.toInt(), 0xFFCB9F9B.toInt(), 0x5994799A), floatArrayOf(0f, .3f, .62f, 1f), Shader.TileMode.CLAMP)
    }
    private var lines: Shader? = null; private var side = 0f
    private fun shader() { val b = art; cover = null; if (b == null || width == 0) return
        side = minOf(width - dp(24), height - dp(16)).toFloat(); val k = side / minOf(b.width, b.height)
        // Capa que não é quadrada perde só as beiradas.
        cover = BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { setLocalMatrix(Matrix().apply { postScale(k, k); postTranslate((width - b.width * k) / 2, (height - b.height * k) / 2) }) } }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat(); val s = cover
        if (s != null) { p.style = Paint.Style.FILL; p.alpha = 255; p.shader = s; val r = dp(20).toFloat(); c.drawRoundRect((w - side) / 2, (h - side) / 2, (w + side) / 2, (h + side) / 2, r, r, p); return }
        c.drawRect(0f, 0f, w, h, glow); p.style = Paint.Style.STROKE; p.shader = lines; val high = minOf(h / 3.6f, w * .3f); val step = 64
        for (k in 0..25) { val t = k / 25f; path.rewind()
            for (i in 0..step) { val u = i / step.toFloat(); val env = sin(PI.toFloat() * u).coerceAtLeast(0f).pow(1.1f)
                val y = h / 2 + env * high * strong * (1.35f * sin(u * 6.6f + t * 1.5f + time) * (1 - t * 1.35f) + .38f * sin(u * 13f + t * 3.2f - time * 1.3f))
                if (i == 0) path.moveTo(0f, y) else path.lineTo(u * w, y) }
            p.strokeWidth = resources.displayMetrics.density * if (k == 0 || k == 25) 1.6f else .95f; p.alpha = (255 * (.95f - .62f * abs(t - .12f))).toInt(); c.drawPath(path, p) }
    }
}
