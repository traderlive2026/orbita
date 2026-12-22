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
}
