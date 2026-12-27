package br.com.orbita.app

import org.junit.Assert.*
import org.junit.Test

class AbridoresTeste {
    @Test fun livretoPoeACapaSozinhaEOResto2a2() {
        val p = Paginas(8, 420 to 595); p.arrange(1920, 1000, true, 8f)
        assertEquals(listOf(0..0, 1..2, 3..4, 5..6, 7..7), p.rows)
        // A folha inteira cabe na tela, no meio, com as duas páginas encostadas.
        val a = p.boxes[1]; val b = p.boxes[2]
        assertEquals(a[0] + a[2], b[0], .01f); assertTrue(a[3] <= 1000); assertEquals(1920f, a[0] + b[0] + b[2], .1f)
        assertEquals(2, p.rowOf(4))
    }
    @Test fun paginaOcupaALargura() {
        val p = Paginas(3000, 420 to 595); p.arrange(1080, 2200, false, 8f)
        assertEquals(1064f, p.boxes[0][2], .01f)
        for (i in listOf(0, 1, 1500, 2999)) { val b = p.boxes[i]; assertEquals(i..i, p.between(b[1] + 10, b[1] + 20)) }
        assertTrue(p.between(p.height + 50, p.height + 90).isEmpty())
    }
    @Test fun umaPaginaSo() { val p = Paginas(1, 100 to 100); p.arrange(500, 500, true, 8f); assertEquals(listOf(0..0), p.rows.filter { !it.isEmpty() }) }
    @Test fun cadaFormatoComASuaCara() {
        val certo = mapOf("a.pdf" to Forma.LIVRO, "a.epub" to Forma.LIVRO, "a.MP3" to Forma.DISCO, "a.flac" to Forma.DISCO, "a.mkv" to Forma.FILME, "a.avi" to Forma.FILME, "a.docx" to Forma.FOLHA, "a.zip" to Forma.PACOTE, "a.apk" to Forma.APP, "a.jpg" to Forma.FOTO, "a" to Forma.FOLHA)
        for ((n, f) in certo) assertEquals(n, f, caraDe(n).forma)
        assertEquals("DOCX", caraDe("x.docx").marca); assertEquals("", caraDe("x").marca)
    }
    @Test fun capaDoEpub() {
        assertEquals("i/Cover.jpg", Core.cover(listOf("a.xhtml" to 9L, "i/1.png" to 900L, "i/Cover.jpg" to 5L)))
        assertEquals("i/2.png", Core.cover(listOf("i/1.png" to 9L, "i/2.png" to 90L))); assertNull(Core.cover(listOf("a.xhtml" to 9L)))
    }
    @Test fun relogio() { assertEquals("0:05", clock(5_400)); assertEquals("1:02:03", clock(3_723_000)); assertEquals("0:00", clock(-9)) }
}
