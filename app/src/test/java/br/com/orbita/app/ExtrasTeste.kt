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
}
