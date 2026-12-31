package br.com.orbita.app

import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** A procura da capa: só aceita a certa. */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [34])
class CapasTeste {
    @get:Rule val t = TemporaryFolder()
    private fun a(artist: String, track: String, album: String = "") = Capas.Achado(artist, track, album, "https://x/$artist/$track/$album")

    @Test fun nomeLimpo() {
        assertEquals("Enya - Orinoco Flow", Capas.clean("03 - Enya_-_Orinoco Flow (Official Video) 320kbps"))
        assertEquals("Calma HAUSER - Le vent, le cri", Capas.clean("Calma HAUSER  -  Le vent, le cri")); assertEquals("99 Luftballons", Capas.clean("99 Luftballons"))
    }
    @Test fun soACapaCerta() {
        val n = "Calma HAUSER - Le vent, le cri"
        assertEquals("Le vent, le cri", Capas.choose(n, null, listOf(a("Olivia Rodrigo", "favorite crime"), a("HAUSER", "Caruso"), a("HAUSER & London Symphony Orchestra", "Le vent, le cri")))!!.track)
        assertNull(Capas.choose(n, null, listOf(a("Olivia Rodrigo", "favorite crime"), a("Element of Crime", "Le vent, le cri"), a("HAUSER", "Caruso"))))
        // Mesmo título, outro artista: não serve.
        assertNull(Capas.choose("Adele - Hello", null, listOf(a("Lionel Richie", "Hello")))); assertNull(Capas.choose("Hello", null, listOf(a("Adele", "Hello"))))
        assertNotNull(Capas.choose("Beyoncé - Halo", null, listOf(a("Beyonce", "Halo (Live)"))))
    }
    @Test fun preferaODiscoCerto() = assertEquals("Cinema", Capas.choose("HAUSER - Le vent, le cri", "Cinema", listOf(a("HAUSER", "Le vent, le cri", "Outro"), a("HAUSER", "Le vent, le cri", "Cinema")))!!.album)
    @Test fun imagemDaPasta() {
        val m = File(t.root, "Música 1.mp3").apply { writeText("x") }; File(t.root, "ferias.jpg").writeText("x"); assertNull(Capas.beside(m))
        val c = File(t.root, "Cover.JPG").apply { writeText("x") }; assertEquals(c, Capas.beside(m)); val o = File(t.root, "música 1.png").apply { writeText("x") }; assertEquals(o.name, Capas.beside(m)!!.name)
    }
    /** Do Reservado, ou com a opção desligada, nem começa a procurar: nada sai do aparelho e nada fica anotado. */
    @Test fun reservadoNaoPergunta() {
        val c = org.robolectric.RuntimeEnvironment.getApplication()
        val f = Peca("Enya - Orinoco Flow.mp3", android.net.Uri.EMPTY, File(t.root, "Enya - Orinoco Flow.mp3").apply { writeText("x") }); val i = Data.About("Orinoco Flow", "Enya", null, null)
        assertNull(Capas.find(c, f, i, true, 100)); assertFalse(File(c.cacheDir, "capas").exists())
        c.getSharedPreferences("orbita", 0).edit().putBoolean("capas", false).commit()
        assertNull(Capas.find(c, f, i, false, 100)); assertFalse(File(c.cacheDir, "capas").exists())
    }
    @Test fun buscaDeAppsSemAcentoEPeloComeco() {
        fun i(n: String, g: Int = TelaCopias.OTHER) = Item(n, n, g, { null }) {}
        val l = listOf(i("Amazon Shopping"), i("Bússola"), i("Meu Banco"), i("Shopee"), i("WhatsApp", TelaCopias.COMMON))
        assertEquals(listOf("Bússola"), TelaCopias.search(l, " BUSS").map { it.name }); assertEquals(listOf("Shopee", "Amazon Shopping"), TelaCopias.search(l, "shop").map { it.name })
        assertEquals(l, TelaCopias.search(l, "  ")); assertTrue(TelaCopias.search(l, "xyz").isEmpty())
        assertEquals(TelaCopias.COMMON, TelaCopias.group(android.content.pm.ApplicationInfo().apply { packageName = "com.whatsapp"; flags = 1 })); assertEquals(TelaCopias.PHONE, TelaCopias.group(android.content.pm.ApplicationInfo().apply { packageName = "x"; flags = 1 }))
    }
}
