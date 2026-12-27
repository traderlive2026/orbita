package br.com.orbita.app

import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** O que foi corrigido na 0.9.3. */
class CorrecoesTeste {
    @get:Rule val tmp = TemporaryFolder()
    private fun vault() = Vault(tmp.newFolder("cofre"), File(tmp.root, "cofre.idx"))

    @Test fun renomearNoCofreMantemAOrigem() {
        val from = tmp.newFolder("DCIM"); val v = vault()
        val h = v.hide(File(from, "foto.jpg").apply { writeText("a") })
        val n = File(v.dir, "novo.jpg"); assertTrue(h.renameTo(n)); v.renamed("foto.jpg", "novo.jpg")
        assertEquals(from.canonicalPath, v.restore(n, tmp.newFolder("reserva")).parentFile!!.canonicalPath)
    }

    @Test fun nomeIgualNaoHerdaAOrigemDoApagado() {
        val from = tmp.newFolder("DCIM"); val v = vault(); val spare = tmp.newFolder("reserva")
        v.hide(File(from, "foto.jpg").apply { writeText("a") }).delete(); v.forget("foto.jpg")
        val other = File(v.dir, "foto.jpg").apply { writeText("b") }
        assertEquals(spare.canonicalPath, v.restore(other, spare).parentFile!!.canonicalPath)
    }

    @Test fun gravacaoSoGanhaONomeNoFim() {
        val dir = tmp.newFolder("destino")
        // Sobra de uma gravação interrompida: não aparece na lista e sai na próxima.
        val old = File(dir, Core.PART + "velho").apply { writeText("metade") }
        assertEquals(0, Core.entries(dir)!!.size)
        val f = Core.staged(dir, "a.txt") { t ->
            t.writeText("inteiro"); assertFalse(File(dir, "a.txt").exists())
            // Outra gravação ao mesmo tempo não apaga esta.
            Core.staged(dir, "b.txt") { it.writeText("b") }; assertTrue(t.exists())
        }
        assertFalse(old.exists()); assertEquals("a.txt", f.name); assertEquals("inteiro", f.readText())
        assertThrows(IOException::class.java) { Core.staged(dir, "c.txt") { it.writeText("x"); throw IOException("caiu") } }
        assertEquals(listOf("a.txt", "b.txt"), dir.list()!!.sorted())
    }

    @Test fun copiaDePastaInterrompidaNaoDeixaResto() {
        val src = tmp.newFolder("origem"); File(src, "1").writeText("um"); File(src, "2").writeText("dois")
        val dir = tmp.newFolder("destino")
        assertThrows(IOException::class.java) { Core.copy(src, dir) { assertFalse(File(dir, "origem").exists()); throw IOException("caiu") } }
        assertEquals(0, dir.list()!!.size); assertEquals(2, src.list()!!.size)
        assertEquals(listOf("1", "2"), Core.copy(src, dir).list()!!.sorted())
    }

    @Test fun zipComSenhaAvisa() {
        assumeTrue(File("/usr/bin/zip").exists())
        val f = File(tmp.root, "a.txt").apply { writeText("segredo segredo segredo") }; val z = File(tmp.root, "s.zip")
        assertEquals(0, ProcessBuilder("/usr/bin/zip", "-j", "-P", "abc", z.path, f.path).start().waitFor())
        val dir = tmp.newFolder("saida")
        val e = assertThrows(IOException::class.java) { Zip.extract(z, dir) }
        assertTrue(e.message!!.contains("senha")); assertEquals(0, dir.list()!!.size)
        val bad = File(tmp.root, "ruim.zip").apply { writeText("isto não é um zip") }
        assertTrue(assertThrows(IOException::class.java) { Zip.extract(bad, dir) }.message!!.contains("defeito"))
    }

    private fun drive(exportCode: Int) = Gdrive(object : Gdrive.Web {
        override fun send(method: String, url: String, json: String?, from: InputStream?, length: Long, into: OutputStream?): Gdrive.Answer = when {
            "/export" in url -> Gdrive.Answer(exportCode, "{}", null)
            "alt=media" in url -> { into!!.write("abc".toByteArray()); Gdrive.Answer(200, "", null) }
            else -> Gdrive.Answer(200, """{"files":[{"id":"1","name":"Form","mimeType":"application/vnd.google-apps.form"},{"id":"2","name":"b.txt","mimeType":"text/plain","size":"3"}]}""", null)
        }
    })
    private val folder = Gdrive.Item("p", "Pasta", Gdrive.FOLDER, 0, "root")

    @Test fun formularioNaoImpedeORestoDaPasta() {
        val dir = tmp.newFolder("d"); val skipped = ArrayList<String>()
        val got = drive(403).download(folder, dir, {}) { skipped += it }
        assertEquals(listOf("b.txt"), got.list()!!.toList()); assertEquals(listOf("Form"), skipped)
        assertTrue(drive(403).hasGoogle(folder))   // por isso mover nunca apaga a pasta do Drive
    }

    @Test fun falhaDeVerdadeInterrompeSemDeixarResto() {
        val dir = tmp.newFolder("d")
        assertThrows(IOException::class.java) { drive(500).download(folder, dir) }
        assertEquals(0, dir.list()!!.size)
    }

    @Test fun renomearNuncaEscrevePorCima() {
        val d = tmp.newFolder("nomes"); val f = File(d, "foto.jpg").apply { writeText("a") }; File(d, "outra.jpg").writeText("b")
        assertNull(Core.rename(f, "outra.jpg")); assertEquals("b", File(d, "outra.jpg").readText())
        assertEquals("foto.jpg", Core.rename(f, "foto.jpg")!!.name)
        val g = Core.rename(f, "Foto.jpg")!!
        assertEquals("a", g.readText()); assertEquals(listOf("Foto.jpg", "outra.jpg"), d.list()!!.sorted())
    }

    @Test fun textoComAcento() {
        assertEquals("ação", Core.text("ação".toByteArray()))
        assertEquals("ação", Core.text("ação".toByteArray(charset("windows-1252"))))
        assertEquals("ação", Core.text("\uFEFFação".toByteArray()))
        assertEquals("ação", Core.text("\uFEFFação".toByteArray(Charsets.UTF_16LE)))
        assertEquals("", Core.text(ByteArray(0)))
        val cut = "abcç".toByteArray(); assertEquals("abc", Core.text(cut, cut.size - 1))
    }

    @Test fun fotoGrandeCabeNaTela() {
        for ((w, h) in listOf(12000 to 9000, 6399 to 6399, 4080 to 3060, 1080 to 40000)) {
            val s = Core.sample(w, h, 3200); assertTrue("$w x $h", (w / s).toLong() * (h / s) * 4 < 100_000_000)
        }
        assertEquals(1, Core.sample(4080, 3060, 2400)); assertEquals(2, Core.sample(8160, 6120, 2400))
    }

    @Test fun pdfNaoPassaParaWord() {
        assertEquals(listOf("a.pdf", "c.TXT"), listOf("a.pdf", "b.docx", "c.TXT", "d.xlsx").filter { Core.viewable(it) })
        assertTrue(Core.viewable("x.jpg")); assertFalse(Core.viewable("x.zip"))
    }
}
