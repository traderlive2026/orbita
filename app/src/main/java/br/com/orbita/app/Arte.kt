package br.com.orbita.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.util.LruCache

/** Que cara cada arquivo tem: livreto, disco, filme, folha... Sem Android, para testar no computador. */
enum class Forma { PASTA, FOTO, LIVRO, DISCO, FILME, FOLHA, PACOTE, APP }
class Cara(val forma: Forma, val cor: Int, val risco: String = "", val marca: String = "")

fun caraDe(name: String, folder: Boolean = false): Cara {
    if (folder) return Cara(Forma.PASTA, 0)
    val e = name.substringAfterLast('.', "").lowercase(); val m = e.uppercase().take(4)
    return when (e) {
        "pdf" -> Cara(Forma.LIVRO, 0xFFB3322B.toInt(), marca = "PDF")
        "epub", "mobi", "azw3" -> Cara(Forma.LIVRO, 0xFF2F7D6B.toInt(), marca = m)
        "doc", "docx", "docm", "dot", "dotx", "odt", "ott", "rtf" -> Cara(Forma.FOLHA, 0xFF2F66B8.toInt(), "texto", m)
        "xls", "xlsx", "xlsm", "xltx", "ods", "csv", "tsv" -> Cara(Forma.FOLHA, 0xFF2B8A4B.toInt(), "tabela", m)
        "ppt", "pptx", "pptm", "pps", "ppsx", "potx", "odp" -> Cara(Forma.FOLHA, 0xFFD0632B.toInt(), "slide", m)
        "txt", "text", "md", "log", "srt", "vtt", "nfo" -> Cara(Forma.FOLHA, 0xFF6E7682.toInt(), "texto", m)
        "html", "htm", "xhtml", "svg", in Core.TEXTS -> Cara(Forma.FOLHA, 0xFF7A5BB5.toInt(), "codigo", m)
        in Pacote.NAMES -> Cara(Forma.PACOTE, 0xFFC9973A.toInt(), marca = m)
        else -> when (kindOf(name)) {
            Kind.IMAGE -> Cara(Forma.FOTO, 0)
            Kind.VIDEO -> Cara(Forma.FILME, 0xFFA6444C.toInt(), marca = m)
            Kind.AUDIO -> Cara(Forma.DISCO, 0xFF2D8C8A.toInt(), marca = m)
            Kind.APK -> Cara(Forma.APP, 0xFF7FA842.toInt(), marca = m)
            else -> Cara(Forma.FOLHA, 0xFF7B7F87.toInt(), "", if (e.length in 1..4) m else "")
        }
    }
}

/** Desenha capas e ícones. Tudo sai num quadro transparente do tamanho pedido, pronto para a lista. */
object Arte {
    private val ready = object : LruCache<String, Bitmap>(8 shl 20) { override fun sizeOf(k: String, v: Bitmap) = v.byteCount }
    private fun paint() = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private fun mix(c: Int, k: Float): Int {
        val r = (c shr 16) and 255; val g = (c shr 8) and 255; val b = c and 255
        return android.graphics.Color.rgb(minOf(255, (r * k).toInt()), minOf(255, (g * k).toInt()), minOf(255, (b * k).toInt()))
    }

    /** O ícone do tipo, enquanto a capa de verdade não chega ou quando ela não existe. */
    fun icon(c: Context, name: String, folder: Boolean, w: Int, h: Int = w): Bitmap {
        val k = caraDe(name, folder); val key = "${k.forma}${k.marca}${k.risco}_${w}x$h"
        return ready.get(key) ?: draw(c, k, null, w, h).also { ready.put(key, it) }
    }
    fun cover(c: Context, name: String, raw: Bitmap, w: Int, h: Int = w) = draw(c, caraDe(name), raw, w, h)

    private fun draw(c: Context, k: Cara, raw: Bitmap?, w: Int, h: Int): Bitmap {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); val g = Canvas(b)
        val box = RectF(0f, 0f, w.toFloat(), h.toFloat())
        when (k.forma) {
            Forma.PASTA -> resource(c, g, R.drawable.t_folder, box)
            Forma.FOTO -> resource(c, g, R.drawable.t_img, box)
            Forma.LIVRO -> book(g, k, raw, box)
            Forma.DISCO -> record(g, k, raw, box)
            Forma.FILME -> film(g, k, raw, box)
            Forma.FOLHA -> sheet(g, k, box)
            Forma.PACOTE -> pack(g, k, box)
            Forma.APP -> if (raw != null) { val s = minOf(w, h) * .84f; g.drawBitmap(raw, null, center(box, s, s), paint()) } else resource(c, g, R.drawable.t_app, box)
        }
        return b
    }

    private fun center(o: RectF, w: Float, h: Float) = RectF(o.centerX() - w / 2, o.centerY() - h / 2, o.centerX() + w / 2, o.centerY() + h / 2)
    private fun resource(c: Context, g: Canvas, id: Int, o: RectF) { val s = minOf(o.width(), o.height()).toInt(); val r = center(o, s.toFloat(), s.toFloat()); c.getDrawable(id)!!.apply { setBounds(r.left.toInt(), r.top.toInt(), r.right.toInt(), r.bottom.toInt()); draw(g) } }

    /** Etiqueta colorida com o formato, embaixo. */
    private fun tag(g: Canvas, k: Cara, o: RectF, u: Float) {
        if (k.marca.isEmpty()) return
        val p = paint().apply { textSize = 15 * u; typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD); textAlign = Paint.Align.CENTER }
        val w = p.measureText(k.marca) + 9 * u; val r = RectF(o.right - w, o.bottom - 20 * u, o.right, o.bottom)
        p.color = k.cor; g.drawRoundRect(r, 4 * u, 4 * u, p); p.color = -1; g.drawText(k.marca, r.centerX(), r.bottom - 4.8f * u, p)
    }

    private fun shadow(g: Canvas, r: RectF, u: Float, k: Float) { val p = paint(); for (i in 3 downTo 1) { p.color = 0x22000000; g.drawRoundRect(RectF(r.left, r.top + i * u, r.right + i * u * .6f, r.bottom + i * u), k, k, p) } }

    /** Preenche a caixa com a imagem, cortando o que sobra, com cantos redondos. */
    private fun fill(g: Canvas, raw: Bitmap, r: RectF, radius: Float) {
        val s = maxOf(r.width() / raw.width, r.height() / raw.height); val w = r.width() / s; val h = r.height() / s
        val from = Rect(((raw.width - w) / 2).toInt(), ((raw.height - h) / 2).toInt(), ((raw.width + w) / 2).toInt(), ((raw.height + h) / 2).toInt())
        val n = g.save(); g.clipPath(Path().apply { addRoundRect(r, radius, radius, Path.Direction.CW) }); g.drawBitmap(raw, from, r, paint()); g.restoreToCount(n)
    }

    /** PDF e livro: um livreto com a primeira página na capa, a dobra à esquerda e as folhas aparecendo à direita. */
    private fun book(g: Canvas, k: Cara, raw: Bitmap?, o: RectF) {
        val u = minOf(o.width(), o.height()) / 100f; val room = RectF(o.left + 3 * u, o.top + 3 * u, o.right - 8 * u, o.bottom - 8 * u)
        val ratio = (if (raw != null) raw.width.toFloat() / raw.height else .7f).coerceIn(.45f, 1.6f)
        var h = room.height(); var w = h * ratio; if (w > room.width()) { w = room.width(); h = w / ratio }
        val r = center(room, w, h); val p = paint()
        shadow(g, RectF(r.left, r.top, r.right + 4 * u, r.bottom + 3 * u), u, 3 * u)
        for (i in 3 downTo 1) { p.color = if (i % 2 == 0) 0xFFCFC9BA.toInt() else 0xFFF3EFE4.toInt(); g.drawRoundRect(RectF(r.left + 2 * u, r.top + i * 1.1f * u, r.right + i * 1.5f * u, r.bottom + i * 1.1f * u), 2 * u, 2 * u, p) }
        if (raw != null) { p.color = -1; g.drawRoundRect(r, 2 * u, 2 * u, p); fill(g, raw, r, 2 * u) }
        else {
            p.shader = LinearGradient(r.left, r.top, r.right, r.bottom, mix(k.cor, 1.12f), mix(k.cor, .62f), Shader.TileMode.CLAMP); g.drawRoundRect(r, 2 * u, 2 * u, p); p.shader = null
            p.style = Paint.Style.STROKE; p.strokeWidth = 1.2f * u; p.color = 0xCCE6D3A0.toInt(); g.drawRoundRect(RectF(r.left + 11 * u, r.top + 7 * u, r.right - 6 * u, r.bottom - 7 * u), 1.5f * u, 1.5f * u, p)
            p.style = Paint.Style.FILL; p.textAlign = Paint.Align.CENTER; p.typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD); p.textSize = (if (k.marca.length > 3) 17 else 21) * u; p.color = 0xFFF1E3BC.toInt()
            g.drawText(k.marca, r.centerX() + 2.5f * u, r.centerY() + 6 * u, p)
        }
        p.shader = LinearGradient(r.left, 0f, r.left + 9 * u, 0f, intArrayOf(0x66000000, 0x22FFFFFF, 0x55000000, 0), floatArrayOf(0f, .45f, .72f, 1f), Shader.TileMode.CLAMP); g.drawRect(r.left, r.top, r.left + 9 * u, r.bottom, p)
        if (raw != null) tag(g, k, RectF(r.left, r.top, r.right + 5 * u, r.bottom + 3 * u), u)
    }

    /** Música: a capa do álbum com o disco saindo de dentro. */
    private fun record(g: Canvas, k: Cara, raw: Bitmap?, o: RectF) {
        val u = minOf(o.width(), o.height()) / 100f; val a = center(o, 94 * u, 74 * u); val s = RectF(a.left, a.top, a.left + 74 * u, a.bottom)
        vinyl(g, a.right - 35 * u, a.centerY(), 34 * u, k.cor, u); shadow(g, s, u, 5 * u)
        if (raw != null) fill(g, raw, s, 5 * u) else { sleeve(g, s, k.cor, 5 * u); note(g, s.centerX(), s.centerY() - 3 * u, u) }
        tag(g, k, RectF(s.left, s.top, s.right - 4 * u, s.bottom - 4 * u), u)
    }
    private fun sleeve(g: Canvas, s: RectF, cor: Int, radius: Float) = g.drawRoundRect(s, radius, radius, paint().apply { shader = LinearGradient(s.left, s.top, s.right, s.bottom, mix(cor, 1.1f), mix(cor, .45f), Shader.TileMode.CLAMP) })
    private fun vinyl(g: Canvas, x: Float, y: Float, r: Float, cor: Int, u: Float, furo: Boolean = true) {
        val p = paint(); p.shader = RadialGradient(x, y, r, intArrayOf(0xFF2B2B2B.toInt(), 0xFF0B0B0B.toInt(), 0xFF333333.toInt()), floatArrayOf(.3f, .8f, 1f), Shader.TileMode.CLAMP); g.drawCircle(x, y, r, p); p.shader = null
        p.style = Paint.Style.STROKE; p.strokeWidth = .6f * u; p.color = 0x33FFFFFF; for (i in 5..9) g.drawCircle(x, y, r * i / 10, p)
        p.style = Paint.Style.FILL; p.color = mix(cor, 1.1f); g.drawCircle(x, y, r * .34f, p); if (furo) { p.color = 0xFF121212.toInt(); g.drawCircle(x, y, r * .06f, p) }
    }
    private fun note(g: Canvas, x: Float, y: Float, u: Float) {
        val p = paint().apply { color = 0xFFF3EAD0.toInt() }
        g.drawPath(Path().apply { moveTo(x - 9 * u, y - 14 * u); lineTo(x + 14 * u, y - 19 * u); lineTo(x + 14 * u, y - 12 * u); lineTo(x - 9 * u, y - 7 * u); close() }, p)
        g.drawRect(x - 9 * u, y - 14 * u, x - 6 * u, y + 13 * u, p); g.drawRect(x + 11 * u, y - 18 * u, x + 14 * u, y + 8 * u, p)
        g.drawOval(x - 18 * u, y + 8 * u, x - 6 * u, y + 18 * u, p); g.drawOval(x + 2 * u, y + 3 * u, x + 14 * u, y + 13 * u, p)
    }

    /** Vídeo: o quadro dentro de um pedaço de filme, com o triângulo de tocar. */
    private fun film(g: Canvas, k: Cara, raw: Bitmap?, o: RectF) {
        var w = o.width() * .96f; var h = w * .68f; if (h > o.height() * .96f) { h = o.height() * .96f; w = h / .68f }
        val u = w / 96f; val r = center(o, w, h); val p = paint(); shadow(g, r, u, 5 * u)
        p.color = 0xFF0C0C0C.toInt(); g.drawRoundRect(r, 5 * u, 5 * u, p)
        val inner = RectF(r.left + 11 * u, r.top + 3 * u, r.right - 11 * u, r.bottom - 3 * u)
        if (raw != null) fill(g, raw, inner, 2 * u) else sleeve(g, inner, k.cor, 2 * u)
        p.color = 0xFFD9D4C7.toInt(); val step = h / 6
        for (i in 0 until 6) { val y = r.top + step * (i + .5f); for (x in listOf(r.left + 5.5f * u, r.right - 5.5f * u)) g.drawRoundRect(RectF(x - 2.6f * u, y - 2.4f * u, x + 2.6f * u, y + 2.4f * u), u, u, p) }
        val x = inner.centerX(); val y = inner.centerY(); p.color = 0x99000000.toInt(); g.drawCircle(x, y, 13 * u, p)
        p.color = -1; g.drawPath(Path().apply { moveTo(x - 4.5f * u, y - 7 * u); lineTo(x + 7.5f * u, y); lineTo(x - 4.5f * u, y + 7 * u); close() }, p)
        tag(g, k, RectF(inner.left, inner.top, inner.right - 2 * u, inner.bottom - 2 * u), u)
    }

    /** Word, planilha, apresentação, texto: uma folha com o canto dobrado e o desenho do que há dentro. */
    private fun sheet(g: Canvas, k: Cara, o: RectF) {
        val u = minOf(o.width(), o.height()) / 100f; val r = center(o, 68 * u, 90 * u); val p = paint(); val d = 18 * u
        shadow(g, RectF(r.left, r.top + d, r.right, r.bottom), u, 4 * u)
        p.color = 0xFFF1EEE6.toInt()
        g.drawPath(Path().apply { moveTo(r.left + 4 * u, r.top); lineTo(r.right - d, r.top); lineTo(r.right, r.top + d); lineTo(r.right, r.bottom - 4 * u); quadTo(r.right, r.bottom, r.right - 4 * u, r.bottom); lineTo(r.left + 4 * u, r.bottom); quadTo(r.left, r.bottom, r.left, r.bottom - 4 * u); lineTo(r.left, r.top + 4 * u); quadTo(r.left, r.top, r.left + 4 * u, r.top); close() }, p)
        p.color = 0xFFC9C3B4.toInt(); g.drawPath(Path().apply { moveTo(r.right - d, r.top); lineTo(r.right, r.top + d); lineTo(r.right - d, r.top + d); close() }, p)
        p.color = mix(k.cor, 1f); val x = r.left + 10 * u; val y = r.top + 25 * u
        when (k.risco) {
            "texto" -> for (i in 0..3) g.drawRoundRect(RectF(x, y + i * 9 * u, x + (if (i == 3) 28 else 48) * u, y + (i * 9 + 4) * u), 2 * u, 2 * u, p)
            "tabela" -> { g.drawRect(x, y, x + 48 * u, y + 9 * u, p); p.style = Paint.Style.STROKE; p.strokeWidth = 2 * u; g.drawRect(x + u, y + u, x + 47 * u, y + 35 * u, p); for (i in 1..2) { g.drawLine(x + i * 16 * u, y, x + i * 16 * u, y + 35 * u, p); g.drawLine(x, y + (9 + i * 8.7f) * u, x + 48 * u, y + (9 + i * 8.7f) * u, p) }; p.style = Paint.Style.FILL }
            "slide" -> { p.style = Paint.Style.STROKE; p.strokeWidth = 2.5f * u; g.drawRoundRect(RectF(x, y, x + 48 * u, y + 33 * u), 2 * u, 2 * u, p); p.style = Paint.Style.FILL; for ((i, t) in listOf(10, 17, 24).withIndex()) g.drawRect(x + (9 + i * 11) * u, y + (29 - t) * u, x + (17 + i * 11) * u, y + 29 * u, p) }
            "codigo" -> { p.style = Paint.Style.STROKE; p.strokeWidth = 4 * u; p.strokeCap = Paint.Cap.ROUND; p.strokeJoin = Paint.Join.ROUND
                g.drawPath(Path().apply { moveTo(x + 14 * u, y + 5 * u); lineTo(x + 3 * u, y + 16 * u); lineTo(x + 14 * u, y + 27 * u); moveTo(x + 34 * u, y + 5 * u); lineTo(x + 45 * u, y + 16 * u); lineTo(x + 34 * u, y + 27 * u); moveTo(x + 28 * u, y + u); lineTo(x + 20 * u, y + 31 * u) }, p); p.style = Paint.Style.FILL }
        }
        if (k.marca.isNotEmpty()) {
            val t = RectF(r.left - 5 * u, r.bottom - 27 * u, r.right - 9 * u, r.bottom - 7 * u); p.color = k.cor; g.drawRoundRect(t, 3 * u, 3 * u, p)
            p.color = -1; p.textAlign = Paint.Align.CENTER; p.typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD); p.textSize = 16 * u; g.drawText(k.marca, t.centerX(), t.bottom - 4.4f * u, p)
        }
    }

    /** ZIP e outros pacotes: uma caixa com zíper. */
    private fun pack(g: Canvas, k: Cara, o: RectF) {
        val u = minOf(o.width(), o.height()) / 100f; val r = center(o, 74 * u, 86 * u); val p = paint(); shadow(g, r, u, 7 * u); sleeve(g, r, k.cor, 7 * u)
        val x = r.centerX(); p.color = 0x44000000; g.drawRect(x - 7 * u, r.top, x + 7 * u, r.top + 46 * u, p)
        p.color = 0xFFF5EBD0.toInt(); for (i in 0 until 7) { val y = r.top + (3 + i * 6) * u; val s = if (i % 2 == 0) -1 else 1; g.drawRect(minOf(x, x + s * 6 * u), y, maxOf(x, x + s * 6 * u), y + 4 * u, p) }
        g.drawRoundRect(RectF(x - 6 * u, r.top + 44 * u, x + 6 * u, r.top + 60 * u), 3 * u, 3 * u, p); p.color = mix(k.cor, .5f); g.drawRoundRect(RectF(x - 2.5f * u, r.top + 51 * u, x + 2.5f * u, r.top + 57 * u), u, u, p)
        tag(g, k = Cara(k.forma, mix(k.cor, .5f), marca = k.marca), o = RectF(r.left, r.top, r.right - 5 * u, r.bottom - 5 * u), u = u)
    }

    /** A capa grande da tela de música. */
    fun album(c: Context, name: String, raw: Bitmap?, s: Int): Bitmap {
        val k = caraDe(name).let { if (it.forma == Forma.DISCO) it else Cara(Forma.DISCO, 0xFF2D8C8A.toInt()) }
        val b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888); val g = Canvas(b); val o = RectF(0f, 0f, s.toFloat(), s.toFloat())
        if (raw != null) { fill(g, raw, RectF(s * .04f, s * .04f, s * .96f, s * .96f), s * .04f); return b }
        vinyl(g, s / 2f, s / 2f, s * .46f, k.cor, s / 100f, false); note(g, s / 2f, s / 2f, s / 330f); return b
    }
}
