package br.com.orbita.app

import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.KeyStore
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory

/** Contra um servidor WebDAV de verdade na própria máquina; fora dela o teste é pulado. */
class DavTeste {
    @Test fun nomesCodificados() {
        assertEquals("a%20b%23%3F%25.txt", Dav.encode("a b#?%.txt"))
        assertThrows(Exception::class.java) { Dav("http://x.com", "a", "b") }
        assertEquals("/nuvem/remote.php/webdav/", Dav("https://x.com/nuvem/", "a", "b").root)
        val n = Dav("https://x.com/nuvem/", "a", "b")
        assertEquals("/nuvem/index.php/core/preview.png?file=/a%26b.jpg&x=256&y=256&a=1", n.previewPath(n.child(n.root, "a&b.jpg")))
    }

    @Test fun servidorDeTeste() {
        val store = File("/tmp/dav/k.p12"); assumeTrue(store.exists())
        val ks = KeyStore.getInstance("PKCS12").apply { store.inputStream().use { load(it, "teste123".toCharArray()) } }
        val tm = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(ks) }
        val tls = SSLContext.getInstance("TLS").apply { init(null, tm.trustManagers, null) }.socketFactory
        val d = Dav("localhost:8443", "ana", "s3nha teste", tls)
        val pasta = d.child(d.root, "Férias ${System.nanoTime()} #1", true)
        d.folder(pasta)
        val dados = ByteArray(3_000_000) { (it * 7).toByte() }
        val nome = "foto da praia 100% + ç.jpg"
        d.upload(d.child(pasta, nome), dados.inputStream(), dados.size.toLong())
        val l = d.list(pasta)
        assertEquals(listOf(nome), l.map { it.name }); assertEquals(3_000_000L, l[0].size)
        val o = ByteArrayOutputStream(); d.download(l[0].path, o); assertArrayEquals(dados, o.toByteArray())
        assertThrows(Exception::class.java) { d.upload(d.child(pasta, nome), "x".byteInputStream(), 1) }
        assertTrue(d.list().any { it.folder && it.name.startsWith("Férias") })
        assertTrue(assertThrows(Exception::class.java) { Dav("localhost:8443", "ana", "errada", tls).list() }.message!!.contains("senha"))
        // Certificado de outro nome é recusado.
        assertThrows(Exception::class.java) { Dav("127.0.0.1:8443", "ana", "s3nha teste", tls).list() }
    }

    @Test fun certificadoProprio() {
        assumeTrue(File("/tmp/dav/k.p12").exists())
        val print = Dav.certificate("127.0.0.1:8443")
        Dav("127.0.0.1:8443", "ana", "s3nha teste", path = "/", pin = print).list()
        assertThrows(Exception::class.java) { Dav("127.0.0.1:8443", "ana", "s3nha teste", path = "/", pin = "00:" + print.drop(3).replaceFirst(print[3], '0')).list() }
        assertThrows(javax.net.ssl.SSLException::class.java) { Dav("127.0.0.1:8443", "ana", "s3nha teste", path = "/").list() }
    }

    @Test fun copiarMoverRenomearApagar() {
        assumeTrue(File("/tmp/dav/k.p12").exists())
        val print = Dav.certificate("127.0.0.1:8443")
        val d = Dav("127.0.0.1:8443", "ana", "s3nha teste", path = "/", pin = print)
        val base = d.child(d.root, "ops ${System.nanoTime()}", true); d.folder(base)
        val local = File.createTempFile("orb", "").apply { delete(); mkdirs() }
        File(local, "origem/sub").mkdirs(); File(local, "origem/a b & c.txt").writeText("um"); File(local, "origem/sub/ç.txt").writeText("dois")
        d.send(File(local, "origem"), base)
        val o = d.list(base).single()
        d.transfer(o, base, false)
        assertEquals(listOf("origem", "origem (2)"), d.list(base).map { it.name }.sorted())
        assertThrows(Exception::class.java) { d.transfer(o, o.path, false) }
        val copy = d.list(base).first { it.name == "origem (2)" }
        d.transfer(copy, o.path, true)
        assertTrue(d.list(o.path).any { it.name == "origem (2)" })
        d.rename(o, "novo nome")
        val n = d.list(base).single(); assertEquals("novo nome", n.name)
        val down = d.fetch(n, File(local, "volta").apply { mkdirs() })
        assertEquals("um", File(down, "a b & c.txt").readText()); assertEquals("dois", File(down, "sub/ç.txt").readText())
        assertThrows(Exception::class.java) { d.delete(d.root) }
        d.delete(n.path); assertTrue(d.list(base).isEmpty())
        d.delete(base); local.deleteRecursively()
    }
}
