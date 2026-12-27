package br.com.orbita.app

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ExtrasTeste {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun zipIdaEVolta() {
        val src = tmp.newFolder("fotos"); File(src, "sub").mkdirs(); File(src, "a ç.txt").writeText("um"); File(src, "sub/b.txt").writeText("dois")
        val out = tmp.newFolder("out")
        val zip = Zip.compress(listOf(src), out)
        val back = Zip.extract(zip, out)
        assertEquals("um", File(back, "fotos/a ç.txt").readText()); assertEquals("dois", File(back, "fotos/sub/b.txt").readText())
    }

    @Test fun zipMaliciosoNaoEscapa() {
        val out = tmp.newFolder("o"); val bad = File(out, "mau.zip")
        ZipOutputStream(bad.outputStream()).use { it.putNextEntry(ZipEntry("../fora.txt")); it.write(1); it.closeEntry() }
        assertThrows(Exception::class.java) { Zip.extract(bad, out) }
        assertFalse(File(out, "fora.txt").exists()); assertEquals(listOf("mau.zip"), out.list()!!.toList())
    }

    @Test fun repetidosPoupamUmOriginal() {
        val a = tmp.newFile("a").apply { writeText("igual"); setLastModified(1000_000) }
        val b = tmp.newFile("b").apply { writeText("igual"); setLastModified(2000_000) }
        val c = tmp.newFile("c").apply { writeText("outro") }
        assertEquals(listOf(b), Limpeza.repeated(listOf(a, b, c, a)))
    }

    @Test fun duasPastasViramUma() {
        val origin = tmp.newFolder("dcim"); val x = File(origin, "a.jpg").apply { writeText("1") }; val y = File(tmp.newFolder("z"), "a.jpg").apply { writeText("2") }
        val one = Vault(tmp.newFolder("um"), tmp.newFile("um.idx")); val two = Vault(tmp.newFolder("dois"), tmp.newFile("dois.idx"))
        one.hide(y); two.hide(x); one.absorb(two)
        assertEquals(2, one.dir.list()!!.size); assertTrue(two.dir.list()!!.isEmpty())
        one.restore(File(one.dir, "a (2).jpg"), tmp.newFolder("r"))
        assertEquals("1", File(origin, "a (2).jpg").readText())
    }

    @org.junit.Test fun inuteisSemTocarNoQueImporta() {
        val r = java.nio.file.Files.createTempDirectory("raiz").toFile(); val old = System.currentTimeMillis() - 5 * 86_400_000L
        fun f(n: String, t: String = "a", new: Boolean = false) = java.io.File(r, n).apply { parentFile!!.mkdirs(); writeText(t); if (!new) setLastModified(old) }
        f("Download/a.crdownload"); f("Download/novo.crdownload", new = true); f("Download/vazio.txt", ""); f("Download/.nomedia", ""); f("Download/carta.txt")
        f("Android/data/x/y.tmp"); f("DCIM/.thumbnails/1.jpg"); f("DCIM/.thumbnails/.database_uuid"); f("DCIM/foto.jpg"); f("App/.guardado/z.tmp")
        java.io.File(r, "Music").apply { mkdirs(); setLastModified(old) }; java.io.File(r, "Download/oca").apply { mkdirs(); setLastModified(old) }; java.io.File(r, "Download/nova").mkdirs()
        val a = Limpeza.look(r, emptyList(), { false })
        org.junit.Assert.assertEquals(setOf("a.crdownload", "vazio.txt", "1.jpg"), a.temp.map { it.name }.toSet())
        org.junit.Assert.assertEquals(listOf("oca"), a.empty.map { it.name })
        r.deleteRecursively()
    }
    @org.junit.Test fun copiaQueMudouNaoEApagada() {
        val r = java.nio.file.Files.createTempDirectory("copias").toFile()
        val l = listOf("a", "b", "c").mapIndexed { i, n -> java.io.File(r, n).apply { writeBytes(ByteArray(400_000) { 7 }); setLastModified(1_000_000L * (i + 1)) } }
        // Mesmo tamanho, mesmo começo e mesmo fim, com o meio diferente: não é cópia.
        java.io.File(r, "d").writeBytes(ByteArray(400_000) { if (it == 200_000) 8 else 7 })
        val a = Limpeza.look(r, r.listFiles()!!.toList(), { false })
        org.junit.Assert.assertEquals(listOf("b", "c"), a.copies().map { it.name })
        org.junit.Assert.assertTrue(a.safe(l[1])); l[1].appendText("x"); org.junit.Assert.assertFalse(a.safe(l[1]))
        org.junit.Assert.assertTrue(a.safe(l[2])); l[0].delete(); org.junit.Assert.assertFalse("era o último", a.safe(l[2])); org.junit.Assert.assertTrue(a.copies().isEmpty())
        r.deleteRecursively()
    }
}
