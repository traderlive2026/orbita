package br.com.orbita.app

import android.app.Activity
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View

/** Os botões dos abridores, desenhados: nítidos em qualquer tela e iguais em todo aparelho. */
class Botao(a: Activity, forma: Forma, dica: String, private val run: () -> Unit) : View(a) {
    enum class Forma { VOLTAR, TOCAR, PAUSAR, PROXIMO, ANTERIOR, MAIS10, MENOS10, MISTURAR, REPETIR, REPETIR1, LIVRETO, PAGINA, NOITE, AJUSTAR, GIRAR, COMPARTILHAR, FECHAR, BUSCAR, ACIMA, ABAIXO, EXTRAIR }
    var forma = forma
        set(v) { if (field != v) { field = v; invalidate() } }
    var ligado = false
        set(v) { field = v; invalidate() }
    /** Cor do desenho, e a de quando está ligado. */
    var tinta = TEXT
        set(v) { field = v; invalidate() }
    var acesa = GOLD
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val path = Path()

    init { isFocusable = true; isClickable = true; background = a.focusable(0, 40); contentDescription = dica; setOnClickListener { run() } }

    override fun onDraw(c: Canvas) {
        val s = minOf(width, height) / 48f
        c.translate(width / 2f, height / 2f); c.scale(s, s)
        p.color = if (ligado) acesa else tinta; p.strokeWidth = 2.4f; path.reset()
        fun line(vararg v: Float) { p.style = Paint.Style.STROKE; path.moveTo(v[0], v[1]); for (i in 2 until v.size step 2) path.lineTo(v[i], v[i + 1]); c.drawPath(path, p); path.reset() }
        fun shape(vararg v: Float) { p.style = Paint.Style.FILL_AND_STROKE; path.moveTo(v[0], v[1]); for (i in 2 until v.size step 2) path.lineTo(v[i], v[i + 1]); path.close(); c.drawPath(path, p); path.reset() }
        fun box(l: Float, t: Float, r: Float, b: Float, k: Float = 1.5f) { p.style = Paint.Style.STROKE; c.drawRoundRect(l, t, r, b, k, k, p) }
        fun word(t: String, y: Float, size: Float) { p.style = Paint.Style.FILL; p.textSize = size; p.textAlign = Paint.Align.CENTER; p.isFakeBoldText = true; c.drawText(t, 0f, y, p) }
        when (forma) {
            Forma.VOLTAR -> line(3f, -8f, -5f, 0f, 3f, 8f)
            Forma.BUSCAR -> { p.style = Paint.Style.STROKE; c.drawCircle(-2f, -2f, 6.5f, p); line(3f, 3f, 9f, 9f) }
            Forma.ACIMA -> line(-7f, 4f, 0f, -4f, 7f, 4f)
            Forma.ABAIXO -> line(-7f, -4f, 0f, 4f, 7f, -4f)
            Forma.EXTRAIR -> { line(0f, -10f, 0f, 3f); line(-5f, -2f, 0f, 3f, 5f, -2f); line(-9f, 2f, -9f, 9f, 9f, 9f, 9f, 2f) }
            Forma.FECHAR -> { line(-6f, -6f, 6f, 6f); line(6f, -6f, -6f, 6f) }
            Forma.TOCAR -> shape(-5f, -9f, 9f, 0f, -5f, 9f)
            Forma.PAUSAR -> { shape(-7f, -8f, -4f, -8f, -4f, 8f, -7f, 8f); shape(4f, -8f, 7f, -8f, 7f, 8f, 4f, 8f) }
            Forma.PROXIMO -> { shape(-7f, -7f, 3f, 0f, -7f, 7f); line(7f, -7f, 7f, 7f) }
            Forma.ANTERIOR -> { shape(7f, -7f, -3f, 0f, 7f, 7f); line(-7f, -7f, -7f, 7f) }
            Forma.MAIS10, Forma.MENOS10 -> {
                val k = if (forma == Forma.MAIS10) 1f else -1f
                p.style = Paint.Style.STROKE; c.drawArc(-11f, -11f, 11f, 11f, if (k > 0) -60f else -120f, 300f * k, false, p)
                line(1f * k, -14f, 5.5f * k, -9.5f, 1f * k, -5.5f); word("10", 3.8f, 10f)
            }
            Forma.MISTURAR -> { line(-10f, 6f, -5f, 6f, 5f, -6f, 10f, -6f); line(-10f, -6f, -5f, -6f, 5f, 6f, 10f, 6f); line(7f, -9f, 10f, -6f, 7f, -3f); line(7f, 3f, 10f, 6f, 7f, 9f) }
            Forma.REPETIR, Forma.REPETIR1 -> {
                line(-10f, 1f, -10f, -5f, 9f, -5f); line(6f, -8.5f, 9.5f, -5f, 6f, -1.5f); line(10f, -1f, 10f, 5f, -9f, 5f); line(-6f, 8.5f, -9.5f, 5f, -6f, 1.5f)
                if (forma == Forma.REPETIR1) {
                    p.style = Paint.Style.FILL; c.drawCircle(9f, -9f, 7.5f, p)
                    p.color = BG; p.textSize = 11f; p.textAlign = Paint.Align.CENTER; p.isFakeBoldText = true; c.drawText("1", 9f, -5f, p)
                }
            }
            Forma.LIVRETO -> { line(0f, -6f, 0f, 9f); line(0f, -6f, -4f, -8f, -11f, -8f, -11f, 7f, -4f, 7f, 0f, 9f); line(0f, -6f, 4f, -8f, 11f, -8f, 11f, 7f, 4f, 7f, 0f, 9f) }
            Forma.PAGINA -> { box(-7f, -10f, 7f, 10f); line(-3f, -4f, 3f, -4f); line(-3f, 0f, 3f, 0f); line(-3f, 4f, 3f, 4f) }
            Forma.NOITE -> { p.style = Paint.Style.FILL; path.addCircle(0f, 0f, 9.5f, Path.Direction.CW); val q = Path().apply { addCircle(5f, -3.5f, 8.5f, Path.Direction.CW) }; path.op(q, Path.Op.DIFFERENCE); c.drawPath(path, p) }
            Forma.AJUSTAR -> { line(-10f, -3f, -10f, -8f, -5f, -8f); line(10f, -3f, 10f, -8f, 5f, -8f); line(-10f, 3f, -10f, 8f, -5f, 8f); line(10f, 3f, 10f, 8f, 5f, 8f) }
            Forma.GIRAR -> { c.save(); c.rotate(-45f); box(-5f, -9f, 5f, 9f); c.restore(); p.style = Paint.Style.STROKE; c.drawArc(-12.5f, -12.5f, 12.5f, 12.5f, -80f, 60f, false, p); c.drawArc(-12.5f, -12.5f, 12.5f, 12.5f, 100f, 60f, false, p) }
            Forma.COMPARTILHAR -> { line(6.5f, -7f, -6.5f, 0f, 6.5f, 7f); p.style = Paint.Style.FILL; for ((x, y) in listOf(6.5f to -7f, -6.5f to 0f, 6.5f to 7f)) c.drawCircle(x, y, 3.6f, p) }
        }
    }
}
