package br.com.orbita.app

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class Testes {
    @get:Rule val tmp = TemporaryFolder()
    private fun file(d: File, n: String, t: String = n) = File(d, n).apply { parentFile!!.mkdirs(); writeText(t) }

    @Test fun copiarMoverESemSobrescrever() {
        val a = tmp.newFolder("a"); val b = tmp.newFolder("b")
        val f = file(a, "x.txt", "um"); file(b, "x.txt", "dois")
        val c = Core.copy(f, b)
        assertEquals("x (2).txt", c.name); assertEquals("um", c.readText()); assertEquals("dois", File(b, "x.txt").readText()); assertTrue(f.exists())
        val d = Core.move(f, b); assertFalse(f.exists()); assertEquals("x (3).txt", d.name)
        assertEquals(d, Core.move(d, b))
        file(a, "p/q/r.txt")
        val p = File(a, "p")
        assertThrows(Exception::class.java) { Core.copy(p, File(p, "q")) }
        assertThrows(Exception::class.java) { Core.move(p, p) }
        assertTrue(File(p, "q/r.txt").exists())
        assertEquals("p/q/r.txt", File(Core.copy(p, b), "q/r.txt").readText())
    }

    @Test fun cofreEsconideEDevolve() {
        val dcim = tmp.newFolder("DCIM"); val v = Vault(tmp.newFolder("cofre"), File(tmp.root, "i"))
        val f = file(dcim, "foto.jpg", "abc"); val h = v.hide(f)
        assertFalse(f.exists()); assertEquals("abc", h.readText())
        val back = v.restore(h, tmp.newFolder("res")); assertEquals(f.canonicalPath, back.canonicalPath); assertEquals(0, v.dir.list()!!.size)
        val s = Core.salt(); assertEquals(Core.hash("1234", s), Core.hash("1234", s)); assertNotEquals(Core.hash("1234", s), Core.hash("1235", s))
    }

    @Test fun ordemPorTipoEPorData() {
        val d = tmp.newFolder("tipos"); File(d, "Pasta").mkdir()
        listOf("velho.mp4", "carta.txt", "foto.jpg", "a.pdf", "novo.mkv", "som.mp3", "z.pdf", "outra.PNG").forEachIndexed { i, n -> file(d, n, "x"); File(d, n).setLastModified(1_600_000_000_000 + i * 1_000_000L) }
        val raw = Core.entries(d)!!; fun by(o: String) = Core.order(raw, o, false).map { it.name }
        assertEquals(listOf("Pasta", "outra.PNG", "foto.jpg", "novo.mkv", "velho.mp4", "som.mp3", "z.pdf", "a.pdf", "carta.txt"), by("tipo"))
        assertEquals(listOf("Pasta", "outra.PNG", "z.pdf", "som.mp3", "novo.mkv", "a.pdf", "foto.jpg", "carta.txt", "velho.mp4"), by("data"))
        assertEquals(listOf("Pasta") + by("data").drop(1).reversed(), by("antigos"))
    }

    private fun oldList(d: File, by: String): List<File> {   // como era até a 0.9.1
        val l = d.listFiles()?.filter { !it.name.startsWith(".") } ?: emptyList()
        val c: Comparator<File> = when (by) { "data" -> compareByDescending { it.lastModified() }; "tamanho" -> compareByDescending { it.length() }
            else -> compareBy(String.CASE_INSENSITIVE_ORDER) { it.name } }
        return l.sortedWith(compareBy<File> { !it.isDirectory }.then(c))
    }

    @Test fun listaLidaDeUmaVezIgualAAntiga() {
        val d = tmp.newFolder("lista")
        file(d, "b.txt", "12345"); file(d, "A.jpg", "1"); file(d, ".oculto", "x"); file(d, "Zeta/dentro.txt"); file(d, "alfa/x/y.txt"); file(d, "c.MP4", "123")
        File(d, "b.txt").setLastModified(1_600_000_000_000); File(d, "A.jpg").setLastModified(1_700_000_000_000); File(d, "c.MP4").setLastModified(1_650_000_000_000)
        val raw = Core.entries(d)!!
        assertEquals(6, raw.size)
        for (by in listOf("nome", "data", "tamanho")) {
            val novo = Core.order(raw, by, false); val velho = oldList(d, by)
            // Com datas ou tamanhos iguais a ordem entre pastas pode variar: compara só os arquivos, que têm valores distintos.
            assertEquals(by, velho.filter { it.isFile }.map { it.name }, novo.filter { it.isFile }.map { it.name })
            assertEquals(velho.count { it.isDirectory }, novo.takeWhile { it.isDirectory }.size)
        }
        assertEquals(listOf("alfa", "Zeta", "A.jpg", "b.txt", "c.MP4"), Core.order(raw, "nome", false).map { it.name })
        assertEquals(6, Core.order(raw, "nome", true).size)
        val b = raw.first { it.name == "b.txt" }
        assertEquals(5L, b.length()); assertEquals(1_600_000_000_000, b.lastModified()); assertTrue(b.isFile); assertFalse(b.isDirectory)
        assertEquals(Kind.DOC, kind(b)); assertEquals(Kind.IMAGE, kind(raw.first { it.name == "A.jpg" })); assertEquals(Kind.VIDEO, kind(raw.first { it.name == "c.MP4" }))
        assertEquals(Kind.FOLDER, kind(raw.first { it.name == "Zeta" })); assertEquals(Kind.FOLDER, kind(File(d, "Zeta")))
        assertEquals(File(d, "b.txt"), b); assertTrue(b in setOf(File(d, "b.txt")))
        // A lista é uma foto do momento; quem opera usa o arquivo de verdade.
        File(d, "b.txt").writeText("1234567890")
        assertEquals(5L, b.length()); assertEquals(10L, b.plain().length())
        assertTrue(Core.equal(Core.order(raw, "nome", false), Core.order(raw, "nome", false)))
        assertFalse(Core.equal(Core.order(raw, "nome", false), Core.order(Core.entries(d)!!, "nome", false)))
        assertFalse(Core.equal(null, emptyList()))
        assertNull(Core.entries(File(d, "nao-existe")))
        assertEquals("1 item", Core.items(1)); assertEquals("0 itens", Core.items(0))
    }

    @Test fun pastaGrandeEmParaleloEMaisRapida() {
        val d = tmp.newFolder("grande")
        for (i in 0 until 4000) File(d, "foto %04d.jpg".format((i * 7919) % 4000)).writeText("x".repeat(i % 50))
        for (i in 0 until 60) File(d, "pasta $i").mkdir()
        val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
        try {
            val a = Core.order(Core.entries(d)!!, "nome", false); val b = Core.order(Core.entries(d, pool)!!, "nome", false)
            assertEquals(4060, a.size); assertTrue(Core.equal(a, b)); assertEquals(oldList(d, "nome").map { it.name }, b.map { it.name })
            fun ms(run: () -> Unit): Long { var best = Long.MAX_VALUE; repeat(5) { val t = System.nanoTime(); run(); best = minOf(best, System.nanoTime() - t) }; return best / 1_000_000 }
            // Abrir a pasta como antes: listar, ordenar e desenhar 12 linhas (cada uma consultava o disco de novo).
            val velho = ms { val l = oldList(d, "nome"); l.count { kind(it) == Kind.IMAGE }; l.take(12).forEach { it.isDirectory; it.length(); it.lastModified(); if (it.isDirectory) it.list() } }
            val novo = ms { val l = Core.order(Core.entries(d, pool)!!, "nome", false); l.count { kind(it) == Kind.IMAGE }; l.take(12).forEach { it.isDirectory; it.length(); it.lastModified() } }
            println("ABRIR PASTA COM 4060 ITENS: antes $velho ms, agora $novo ms")
            assertTrue("antes $velho ms, agora $novo ms", novo <= velho)
        } finally { pool.shutdown() }
    }

    @Test fun miniaturaDeArquivoOcultadoSai() {
        val cache = tmp.newFolder("minis"); val a = file(tmp.root, "f/a.jpg"); val b = file(tmp.root, "f/b.jpg")
        for (px in listOf(56, 120)) { File(cache, Minis.name(a, px)).writeText("a"); File(cache, Minis.name(b, px)).writeText("b") }
        Minis.forget(cache, a)
        assertEquals(listOf(Minis.name(b, 120), Minis.name(b, 56)).sorted(), cache.list()!!.sorted())
        for (i in 0 until 10) File(cache, "m$i").apply { writeBytes(ByteArray(1000)); setLastModified(1_700_000_000_000 + i * 1000) }
        Minis.trim(cache, 8000)
        assertTrue(cache.listFiles()!!.sumOf { it.length() } <= 6000); assertTrue(File(cache, "m9").exists()); assertFalse(File(cache, "m0").exists())
    }
}
