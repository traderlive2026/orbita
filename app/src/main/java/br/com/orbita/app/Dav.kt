package br.com.orbita.app

import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager
import javax.net.SocketFactory
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

/**
 * WebDAV do Nextcloud, sem bibliotecas. O Android não deixa o HttpURLConnection mandar PROPFIND e MKCOL,
 * por isso o pedido é escrito aqui, sempre por conexão segura com o nome do servidor conferido.
 */
class Dav(server: String, private val user: String, private val password: String,
          tls: SocketFactory = SSLSocketFactory.getDefault(), path: String = "/remote.php/webdav/",
          private val pin: String = "") {
    class Item(val name: String, val path: String, val folder: Boolean, val size: Long)

    private val host: String
    private val port: Int
    val root: String

    // Com o certificado fixado pela pessoa, só aquele certificado exato é aceito.
    private val tls: SocketFactory = if (pin.isEmpty()) tls else trusting { mark(it) == pin }

    init {
        var s = server.trim().trimEnd('/')
        if (s.startsWith("http://")) throw IOException("Use um endereço seguro (https://)")
        if (!s.startsWith("https://")) s = "https://$s"
        val u = URI(s)
        host = u.host ?: throw IOException("Endereço inválido")
        port = if (u.port > 0) u.port else 443
        root = (u.rawPath ?: "").trimEnd('/') + path
    }

    companion object {
        fun encode(name: String): String = name.toByteArray().joinToString("") {
            val c = it.toInt() and 255
            if (c in 'a'.code..'z'.code || c in 'A'.code..'Z'.code || c in '0'.code..'9'.code || c == '-'.code || c == '.'.code || c == '_'.code || c == '~'.code) c.toChar().toString()
            else "%%%02X".format(c)
        }
        /** A impressão digital (SHA-256) de um certificado. */
        fun mark(c: X509Certificate): String = MessageDigest.getInstance("SHA-256").digest(c.encoded).joinToString(":") { "%02X".format(it.toInt() and 255) }

        private fun trusting(ok: (X509Certificate) -> Boolean): SocketFactory {
            val tm = object : X509TrustManager {
                override fun checkClientTrusted(c: Array<out X509Certificate>, a: String) = throw CertificateException()
                override fun checkServerTrusted(c: Array<out X509Certificate>, a: String) { if (c.isEmpty() || !ok(c[0])) throw CertificateException("O certificado do servidor mudou") }
                override fun getAcceptedIssuers() = arrayOf<X509Certificate>()
            }
            return SSLContext.getInstance("TLS").apply { init(null, arrayOf<javax.net.ssl.TrustManager>(tm), null) }.socketFactory
        }

        /** Lê o certificado que o servidor apresenta, para a pessoa conferir. Nenhum dado de login é enviado. */
        fun certificate(server: String): String {
            val s = server.trim().let { if (it.startsWith("https://")) it else "https://$it" }
            val u = URI(s)
            var found = ""
            val plain = Socket()
            plain.connect(InetSocketAddress(u.host, if (u.port > 0) u.port else 443), 10_000)
            plain.soTimeout = 20_000
            (trusting { found = mark(it); true } as SSLSocketFactory).createSocket(plain, u.host, plain.port, true).use { (it as SSLSocket).startHandshake() }
            return found
        }

        private fun decode(s: String) = URLDecoder.decode(s.replace("+", "%2B"), "UTF-8")
        private fun base64(b: ByteArray): String {
            val a = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
            val o = StringBuilder()
            var i = 0
            while (i < b.size) {
                val n = minOf(3, b.size - i)
                var v = 0
                for (k in 0 until 3) v = (v shl 8) or (if (k < n) b[i + k].toInt() and 255 else 0)
                for (k in 0 until 4) o.append(if (k <= n) a[(v shr (18 - 6 * k)) and 63] else '=')
                i += 3
            }
            return o.toString()
        }
    }

    private fun line(i: InputStream): String {
        val o = ByteArrayOutputStream()
        while (true) { val c = i.read(); if (c < 0) throw IOException("A conexão caiu"); if (c == '\n'.code) break; if (c != '\r'.code) o.write(c); if (o.size() > 16000) throw IOException("Resposta inválida") }
        return o.toString("UTF-8")
    }

    private fun pipe(i: InputStream, o: OutputStream, count: Long) {
        val b = ByteArray(1 shl 16); var left = count
        while (left > 0) { val n = i.read(b, 0, minOf(left, b.size.toLong()).toInt()); if (n < 0) throw IOException("Veio pela metade"); o.write(b, 0, n); left -= n }
    }

    private fun request(method: String, path: String, headers: List<String> = emptyList(), body: InputStream? = null, length: Long = 0, into: OutputStream): Int {
        val plain = Socket()
        plain.connect(InetSocketAddress(host, port), 10_000)
        plain.soTimeout = 60_000
        val s = (tls as? SSLSocketFactory)?.createSocket(plain, host, port, true) ?: plain
        s.use {
            if (s is SSLSocket) { if (pin.isEmpty()) s.sslParameters = s.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }; s.startHandshake() }
            val out = s.getOutputStream().buffered(1 shl 16)
            val head = StringBuilder("$method $path HTTP/1.1\r\nHost: $host${if (port != 443) ":$port" else ""}\r\nAuthorization: Basic ${base64("$user:$password".toByteArray())}\r\n" +
                "User-Agent: Orbita\r\nConnection: close\r\nContent-Length: $length\r\n")
            headers.forEach { head.append(it).append("\r\n") }
            out.write(head.append("\r\n").toString().toByteArray())
            if (body != null) pipe(body, out, length)
            out.flush()
            val i = BufferedInputStream(s.getInputStream(), 1 shl 16)
            var code: Int
            var h: Map<String, String>
            do {
                code = line(i).split(' ').getOrNull(1)?.toIntOrNull() ?: throw IOException("Resposta inválida")
                val m = HashMap<String, String>()
                while (true) { val l = line(i); if (l.isEmpty()) break; m[l.substringBefore(':').trim().lowercase()] = l.substringAfter(':').trim() }
                h = m
            } while (code == 100)
            if (code == 401) throw IOException("Usuário ou senha de app incorretos")
            if (code == 404) throw IOException("Não encontrado no servidor. Confira o endereço.")
            if (code !in 200..299) throw IOException("O servidor respondeu $code")
            val size = h["content-length"]?.toLongOrNull()
            when {
                code == 204 || method == "HEAD" -> {}
                h["transfer-encoding"]?.contains("chunked", true) == true -> while (true) {
                    val n = line(i).substringBefore(';').trim().toLong(16)
                    if (n == 0L) break
                    pipe(i, into, n); line(i)
                }
                size != null -> pipe(i, into, size)
                else -> i.copyTo(into)
            }
            return code
        }
    }

    /** Caminho já codificado de um item dentro de uma pasta. */
    fun child(folder: String, name: String, isFolder: Boolean = false) = folder.trimEnd('/') + "/" + encode(name) + if (isFolder) "/" else ""

    fun list(folder: String = root): List<Item> {
        val ask = """<?xml version="1.0"?><d:propfind xmlns:d="DAV:"><d:prop><d:resourcetype/><d:getcontentlength/></d:prop></d:propfind>""".toByteArray()
        val o = object : ByteArrayOutputStream() {
            override fun write(b: ByteArray, off: Int, len: Int) { if (size() + len > 20_000_000) throw IOException("Pasta grande demais"); super.write(b, off, len) }
        }
        request("PROPFIND", folder, listOf("Depth: 1", "Content-Type: application/xml"), ByteArrayInputStream(ask), ask.size.toLong(), o)
        val xml = o.toByteArray()
        if (String(xml, 0, minOf(xml.size, 2000)).contains("<!DOCTYPE", true)) throw IOException("Resposta inválida")
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(ByteArrayInputStream(xml))
        val all = doc.getElementsByTagNameNS("DAV:", "response")
        val self = decode(folder).trimEnd('/')
        val out = ArrayList<Item>()
        for (n in 0 until all.length) {
            val r = all.item(n) as Element
            var href = r.getElementsByTagNameNS("DAV:", "href").item(0)?.textContent?.trim() ?: continue
            if (href.startsWith("http")) href = URI(href).rawPath
            val plain = decode(href).trimEnd('/')
            if (plain == self) continue
            val dir = r.getElementsByTagNameNS("DAV:", "collection").length > 0
            val size = r.getElementsByTagNameNS("DAV:", "getcontentlength").item(0)?.textContent?.toLongOrNull() ?: 0
            val name = plain.substringAfterLast('/')
            if (name.isEmpty() || name == "." || name == "..") continue
            out.add(Item(name, child(folder, name, dir), dir, size))
        }
        return out.sortedWith(compareBy<Item> { !it.folder }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name })
    }

    /** Endereço da miniatura que o Nextcloud gera para um arquivo desta lista. */
    fun previewPath(path: String) = root.removeSuffix("remote.php/webdav/") + "index.php/core/preview.png?file=/" + path.removePrefix(root) + "&x=256&y=256&a=1"
    fun preview(path: String): ByteArray {
        val o = object : ByteArrayOutputStream() {
            override fun write(b: ByteArray, off: Int, len: Int) { if (size() + len > 4_000_000) throw IOException("Miniatura grande demais"); super.write(b, off, len) }
        }
        request("GET", previewPath(path), into = o)
        return o.toByteArray()
    }

    fun download(path: String, into: OutputStream) { request("GET", path, into = into) }
    fun upload(path: String, from: InputStream, length: Long) {
        // "If-None-Match" impede de escrever por cima de um arquivo que já existe.
        request("PUT", path, listOf("If-None-Match: *", "Content-Type: application/octet-stream"), from, length, ByteArrayOutputStream())
    }
    fun folder(path: String) { request("MKCOL", path, into = ByteArrayOutputStream()) }
}
