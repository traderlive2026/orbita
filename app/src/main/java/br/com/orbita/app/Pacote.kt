package br.com.orbita.app

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.charset.Charset
import java.util.zip.CRC32
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

/** A senha faltou ou está errada: a tela pergunta de novo. */
class PedeSenha(val errada: Boolean) : IOException(if (errada) "Senha errada" else "Este arquivo tem senha")

/**
 * Um arquivo compactado, aberto para olhar por dentro. ZIP, RAR, 7z, TAR (gz, bz2, xz), ISO e os arquivos
 * soltos .gz, .bz2 e .xz. O formato é reconhecido pelo conteúdo: um ZIP com nome de .rar abre do mesmo jeito.
 */
abstract class Pacote(protected val f: File, val tipo: String) : Closeable {
    class Item(val name: String, val folder: Boolean, val size: Long, val time: Long, val locked: Boolean = false, internal val x: Any? = null)
    protected val r = RandomAccessFile(f, "r")
    val items = ArrayList<Item>()
    val locked get() = items.any { it.locked }
    override fun close() = r.close()
    /** Entrega os itens escolhidos, na ordem em que estão gravados. [to] nulo pula o item. */
    abstract fun read(pass: String?, to: (Item) -> OutputStream?)

    protected fun bytes(at: Long, n: Int): ByteArray { if (n < 0 || at < 0 || at + n > r.length()) throw EOFException("O arquivo está incompleto"); return ByteArray(n).also { r.seek(at); r.readFully(it) } }
    protected inner class Parte(private var at: Long, private var left: Long) : InputStream() {
        override fun read(): Int { val b = ByteArray(1); return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 255 }
        override fun read(b: ByteArray, o: Int, n: Int): Int { if (left <= 0) return -1; r.seek(at); val k = r.read(b, o, minOf(n.toLong(), left).toInt()); if (k > 0) { at += k; left -= k }; return k }
    }

    companion object {
        val NAMES = setOf("zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "tbz", "tbz2", "xz", "txz", "lzma", "iso", "jar", "cbz", "cbr", "cb7", "001")
        fun named(n: String) = n.substringAfterLast('.', "").lowercase() in NAMES || Regex("""\.r\d\d$""", RegexOption.IGNORE_CASE).containsMatchIn(n)
        fun u2(b: ByteArray, i: Int) = (b[i].toInt() and 255) or ((b[i + 1].toInt() and 255) shl 8)
        fun u4(b: ByteArray, i: Int) = u2(b, i).toLong() or (u2(b, i + 2).toLong() shl 16)
        fun u8(b: ByteArray, i: Int) = u4(b, i) or (u4(b, i + 4) shl 32)
        /** O que o conteúdo diz que é; vazio quando não é um compactado. */
        fun sniff(f: File): String = runCatching {
            RandomAccessFile(f, "r").use { r ->
                val b = ByteArray(minOf(r.length(), 512).toInt()); r.readFully(b)
                fun has(vararg v: Int) = b.size >= v.size && v.indices.all { b[it].toInt() and 255 == v[it] }
                when {
                    has(0x50, 0x4B, 3, 4) || has(0x50, 0x4B, 5, 6) || has(0x50, 0x4B, 7, 8) -> "zip"
                    has(0x52, 0x61, 0x72, 0x21, 0x1A, 7) -> "rar"
                    has(0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C) -> "7z"
                    has(0x1F, 0x8B) -> "gz"; has(0x42, 0x5A, 0x68) -> "bz2"; has(0xFD, 0x37, 0x7A, 0x58, 0x5A) -> "xz"
                    b.size == 512 && Tar.good(b) -> "tar"
                    r.length() > 0x8006 && ByteArray(5).let { r.seek(0x8001); r.readFully(it); String(it, Charsets.ISO_8859_1) == "CD001" } -> "iso"
                    f.name.endsWith(".lzma", true) -> "lzma"
                    else -> ""
                }
            }
        }.getOrDefault("")
        fun open(f: File): Pacote = when (val t = sniff(f)) {
            "zip" -> Zipado(f); "rar" -> Rarzado(f); "7z" -> Sete(f); "iso" -> Iso(f); "tar" -> Tar(f, "")
            "gz", "bz2", "xz", "lzma" -> { val n = f.name.lowercase()
                if (Regex("""\.(tar\.\w+|tgz|tbz2?|txz)$""").containsMatchIn(n) || tarred(f, t)) Tar(f, t) else Solto(f, t) }
            else -> throw IOException("Este arquivo não é um compactado que o Órbita conheça, ou está com defeito")
        }
        private fun tarred(f: File, t: String) = runCatching { val o = Curto(512); try { f.inputStream().use { unpack(t, it, o) } } catch (e: Curto.Basta) {}; o.b.size() == 512 && Tar.good(o.b.toByteArray()) }.getOrDefault(false)
        fun unpack(t: String, i: InputStream, o: OutputStream) { when (t) {
            "gz" -> java.util.zip.GZIPInputStream(i, 1 shl 16).copyTo(o, 1 shl 16); "bz2" -> Bz2.run(i, o); "xz" -> Desc.xz(i, o)
            "lzma" -> { val b = Bytes(i); val p = b.full(5); Desc.lzma(b, p, b.u8(), o) }
            else -> i.copyTo(o, 1 shl 16)
        } }

        /** O nome sem nada que possa escrever fora da pasta. Nulo: caminho perigoso. */
        fun safe(n: String): String? {
            val p = n.replace('\\', '/').split('/').filter { it.isNotEmpty() && it != "." }
            return if (p.any { it == ".." || '\u0000' in it }) null else p.joinToString("/")
        }

        /** Extrai para uma pasta nova em [dir]. [want] nulo: tudo. Se algo falhar, nada pela metade fica para trás. */
        fun extract(p: Pacote, dir: File, name: String, pass: String?, want: Set<String>? = null, moved: (Long) -> Unit = {}): File {
            val pick = p.items.filter { want == null || it.name in want }
            if (pick.sumOf { maxOf(0L, it.size) } > dir.usableSpace) throw IOException("Falta espaço")
            if (pick.any { safe(it.name) == null }) throw IOException("Este arquivo tem um caminho perigoso e não foi extraído")
            return Core.staged(dir, name) { to ->
                if (!to.mkdirs()) throw IOException("Não deu para criar a pasta")
                val times = ArrayList<Pair<File, Long>>(); val set = pick.toHashSet()
                for (i in pick) if (i.folder) File(to, safe(i.name)!!).mkdirs()
                p.read(pass) { i ->
                    if (i !in set || i.folder) null else {
                        val t = File(to, safe(i.name)!!); if (!Core.inside(t, to)) throw IOException("Este arquivo tem um caminho perigoso e não foi extraído")
                        t.parentFile!!.mkdirs(); val at = Core.free(t.parentFile!!, t.name.ifEmpty { "arquivo" }); if (i.time > 0) times += at to i.time
                        Gravado(at, dir, moved)
                    }
                }
                for ((f, t) in times) f.setLastModified(t)
            }
        }
    }
    private class Gravado(f: File, val dir: File, val moved: (Long) -> Unit) : OutputStream() {
        val o = f.outputStream().buffered(1 shl 17); var n = 0L
        fun count(k: Int) { n += k; if (n >= 1 shl 20) { moved(n); n = 0; if (dir.usableSpace < 50L shl 20) throw IOException("Falta espaço") } }
        override fun write(b: Int) { o.write(b); count(1) }
        override fun write(b: ByteArray, a: Int, k: Int) { o.write(b, a, k); count(k) }
        override fun close() { o.close(); moved(n) }
    }
}

/** Guarda só o começo do que recebe. */
class Curto(val max: Int) : OutputStream() {
    class Basta : IOException()
    val b = ByteArrayOutputStream()
    override fun write(v: Int) { b.write(v); if (b.size() >= max) throw Basta() }
    override fun write(v: ByteArray, o: Int, n: Int) { b.write(v, o, minOf(n, max - b.size())); if (b.size() >= max) throw Basta() }
}

/** Confere tamanho e soma do que passou. */
class Conferido(private val o: OutputStream) : OutputStream() {
    val crc = CRC32(); var n = 0L
    override fun write(b: Int) { crc.update(b); n++; o.write(b) }
    override fun write(b: ByteArray, a: Int, k: Int) { crc.update(b, a, k); n += k; o.write(b, a, k) }
    fun check(size: Long, want: Long?) { if ((size >= 0 && n != size) || (want != null && crc.value != want)) throw IOException("O arquivo está com defeito") }
}

/** Datas do DOS, que o ZIP e o RAR antigo usam: hora local. */
private fun dos(v: Long): Long = java.util.Calendar.getInstance().apply { clear(); set(((v shr 25) and 127).toInt() + 1980, ((v shr 21) and 15).toInt() - 1, ((v shr 16) and 31).toInt(), ((v shr 11) and 31).toInt(), ((v shr 5) and 63).toInt(), ((v and 31) * 2).toInt()) }.timeInMillis

class Zipado(f: File) : Pacote(f, "ZIP") {
    private class Dado(val at: Long, val pack: Long, val method: Int, val crc: Long, val flags: Int, val time: Int, val aes: Int)
    init {
        val n = minOf(r.length(), 65_557L).toInt(); val base = r.length() - n; val t = bytes(base, n)
        val e = (n - 22 downTo 0).firstOrNull { u4(t, it) == 0x06054b50L } ?: throw IOException("Este ZIP está com defeito")
        var size = u4(t, e + 12); var at = u4(t, e + 16); var end = base + e
        if (e >= 20 && u4(t, e - 20) == 0x07064b50L) { val z = u8(t, e - 12); val h = bytes(z, 56); if (u4(h, 0) == 0x06064b50L) { size = u8(h, 40); at = u8(h, 48); end = z } }
        // Alguns ZIPs têm outra coisa colada na frente: o índice diz onde termina de verdade.
        val shift = maxOf(0L, end - size - at)
        if (size > 256L shl 20) throw IOException("Este ZIP tem arquivos demais")
        val x = bytes(at + shift, size.toInt()); var i = 0
        while (i + 46 <= x.size && u4(x, i) == 0x02014b50L) {
            val flags = u2(x, i + 8); var method = u2(x, i + 10); val nl = u2(x, i + 28); val el = u2(x, i + 30); val cl = u2(x, i + 32)
            if (i + 46 + nl + el > x.size) throw IOException("Este ZIP está com defeito")
            var pack = u4(x, i + 20); var full = u4(x, i + 24); var off = u4(x, i + 42); var aes = 0; var time = dos(u4(x, i + 12)); var crc = u4(x, i + 16); var other: String? = null
            val raw = x.copyOfRange(i + 46, i + 46 + nl); var k = i + 46 + nl; val ke = k + el
            while (k + 4 <= ke) {
                val id = u2(x, k); val l = u2(x, k + 2); var p = k + 4; if (p + l > ke) break
                if (id == 1) { if (full == 0xFFFFFFFFL && p + 8 <= k + 4 + l) { full = u8(x, p); p += 8 }; if (pack == 0xFFFFFFFFL && p + 8 <= k + 4 + l) { pack = u8(x, p); p += 8 }; if (off == 0xFFFFFFFFL && p + 8 <= k + 4 + l) off = u8(x, p) }
                if (id == 0x9901 && l >= 7) { if (u2(x, p) == 2) crc = -1; aes = x[p + 4].toInt(); method = u2(x, p + 5) }
                if (id == 0x5455 && l >= 5 && x[p].toInt() and 1 == 1) time = u4(x, p + 1).toInt() * 1000L
                if (id == 0x7075 && l > 5) other = String(x, p + 5, l - 5, Charsets.UTF_8)
                k += 4 + l
            }
            val name = other ?: name(raw, flags and 0x800 != 0)
            val dir = name.endsWith('/') || name.endsWith('\\')
            items += Item(name.trimEnd('/', '\\'), dir, full, time, flags and 1 == 1, Dado(off + shift, pack, method, crc, flags, u2(x, i + 12), aes))
            i += 46 + nl + el + cl
        }
    }
    private fun name(b: ByteArray, utf: Boolean): String {
        if (utf || b.all { it >= 0 }) return String(b, Charsets.UTF_8)
        // Sem aviso de acento: primeiro o jeito novo; se não encaixar, o do Windows em português.
        return runCatching { Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(b)).toString() }.getOrElse { String(b, runCatching { Charset.forName("IBM850") }.getOrElse { Charsets.ISO_8859_1 }) }
    }
    override fun read(pass: String?, to: (Item) -> OutputStream?) {
        for (it in items) {
            val o = to(it) ?: continue
            o.use { out -> val d = it.x as Dado; if (!it.folder) one(it, d, pass, out) }
        }
    }
    private fun one(it: Item, d: Dado, pass: String?, out: OutputStream) {
        val h = bytes(d.at, 30); if (u4(h, 0) != 0x04034b50L) throw IOException("Este ZIP está com defeito")
        var at = d.at + 30 + u2(h, 26) + u2(h, 28); var len = d.pack; val c = Conferido(out)
        var i: InputStream
        if (it.locked) {
            if (pass == null) throw PedeSenha(false)
            if (d.aes != 0) {
                val ks = 8 + d.aes * 8; val ss = ks / 2; val salt = bytes(at, ss); val v = bytes(at + ss, 2)
                val k = pbkdf(pass.toByteArray(), salt, ks * 2 + 2)
                if (k[ks * 2] != v[0] || k[ks * 2 + 1] != v[1]) throw PedeSenha(true)
                at += ss + 2; len -= ss + 12
                i = Aes(Parte(at, len), k.copyOf(ks), k.copyOfRange(ks, ks * 2), bytes(at + len, 10))
            } else {
                val z = Velho(Parte(at, len), pass.toByteArray()); var last = 0; repeat(12) { last = z.read() }
                if (last != (if (d.flags and 8 != 0) d.time ushr 8 else (d.crc ushr 24).toInt()) and 255) throw PedeSenha(true)
                i = z
            }
        } else i = Parte(at, len)
        try {
            when (d.method) {
                0 -> i.copyTo(c, 1 shl 16)
                8 -> { val inf = Inflater(true); try { InflaterInputStream(java.io.SequenceInputStream(i, byteArrayOf(0).inputStream()), inf, 1 shl 16).copyTo(c, 1 shl 16) } finally { inf.end() } }
                12 -> Bz2.run(i, c); 95 -> Desc.xz(i, c)
                14 -> { val b = Bytes(i); b.full(2); val n = b.need() or (b.need() shl 8); Desc.lzma(b, b.full(n), if (d.flags and 2 != 0) -1 else it.size, c) }
                else -> throw IOException("Este ZIP usa uma compactação que o Órbita não conhece")
            }
            i.copyTo(object : OutputStream() { override fun write(b: Int) {}; override fun write(b: ByteArray, o: Int, n: Int) {} })
        } catch (e: java.util.zip.ZipException) { throw if (it.locked) PedeSenha(true) else IOException("Este ZIP está com defeito") }
        try { c.check(it.size, d.crc.takeIf { x -> x >= 0 }) } catch (e: IOException) { throw if (it.locked && d.aes == 0) PedeSenha(true) else e }
    }
    private fun pbkdf(p: ByteArray, salt: ByteArray, n: Int): ByteArray {
        val m = javax.crypto.Mac.getInstance("HmacSHA1"); m.init(javax.crypto.spec.SecretKeySpec(if (p.isEmpty()) ByteArray(1) else p, "HmacSHA1")); val o = ByteArrayOutputStream(); var k = 1
        while (o.size() < n) { m.update(salt); m.update(byteArrayOf(0, 0, 0, k++.toByte())); var u = m.doFinal(); val t = u.copyOf(); repeat(999) { u = m.doFinal(u); for (j in t.indices) t[j] = (t[j].toInt() xor u[j].toInt()).toByte() }; o.write(t) }
        return o.toByteArray().copyOf(n)
    }
    /** AES do WinZip: conta a partir de 1, com o número ao contrário do costume. */
    private class Aes(val i: InputStream, key: ByteArray, mac: ByteArray, val want: ByteArray) : InputStream() {
        val c = javax.crypto.Cipher.getInstance("AES/ECB/NoPadding").apply { init(1, javax.crypto.spec.SecretKeySpec(key, "AES")) }
        val m = javax.crypto.Mac.getInstance("HmacSHA1").apply { init(javax.crypto.spec.SecretKeySpec(mac, "HmacSHA1")) }
        val n = ByteArray(16); var pad = ByteArray(0); var at = 0; var end = false; val ctr = ByteArray(1 shl 14)
        override fun read(): Int { val b = ByteArray(1); return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 255 }
        override fun read(b: ByteArray, o: Int, l: Int): Int {
            val k = i.read(b, o, l)
            if (k < 0) { if (!end) { end = true; if (!m.doFinal().copyOf(10).contentEquals(want)) throw IOException("O arquivo está com defeito") }; return -1 }
            m.update(b, o, k)
            for (j in o until o + k) {
                if (at == pad.size) { for (q in ctr.indices step 16) { var x = 0; while (++n[x] == 0.toByte()) x++; System.arraycopy(n, 0, ctr, q, 16) }; pad = c.update(ctr); at = 0 }
                b[j] = (b[j].toInt() xor pad[at++].toInt()).toByte()
            }
            return k
        }
    }
    /** A senha antiga do ZIP. */
    private class Velho(val i: InputStream, p: ByteArray) : InputStream() {
        var a = 0x12345678; var b = 0x23456789; var c = 0x34567890
        companion object { val t = IntArray(256) { var r = it; repeat(8) { r = if (r and 1 != 0) (r ushr 1) xor 0xEDB88320.toInt() else r ushr 1 }; r } }
        fun key(v: Int) { a = t[(a xor v) and 255] xor (a ushr 8); b = (b + (a and 255)) * 134775813 + 1; c = t[(c xor (b ushr 24)) and 255] xor (c ushr 8) }
        init { for (x in p) key(x.toInt() and 255) }
        override fun read(): Int { val v = i.read(); if (v < 0) return -1; return one(v) }
        fun one(v: Int): Int { val k = (c and 0xFFFF) or 2; val r = (v xor ((k * (k xor 1)) ushr 8)) and 255; key(r); return r }
        override fun read(o: ByteArray, at: Int, n: Int): Int { val k = i.read(o, at, n); for (j in at until at + k) o[j] = one(o[j].toInt() and 255).toByte(); return k }
    }
}

class Tar(f: File, private val how: String) : Pacote(f, if (how.isEmpty()) "TAR" else "TAR." + how.uppercase()) {
    companion object {
        private fun num(b: ByteArray, o: Int, n: Int): Long {
            if (b[o] < 0) { var v = b[o].toLong() and 0x7F; for (i in 1 until n) v = (v shl 8) or (b[o + i].toLong() and 255); return v }
            var v = 0L; for (i in o until o + n) { val c = b[i].toInt(); if (c in 48..55) v = v * 8 + (c - 48) else if (v != 0L || c == 0) { if (c == 0 || c == 32) { if (v != 0L || c == 0) break } } }; return v
        }
        fun good(b: ByteArray): Boolean { if (b[0].toInt() == 0) return false; var s = 0L; for (i in 0 until 512) s += if (i in 148..155) 32 else b[i].toInt() and 255; return s == num(b, 148, 8) }
        private fun text(b: ByteArray, o: Int, n: Int): String { var e = o; while (e < o + n && b[e].toInt() != 0) e++; return Core.text(b.copyOfRange(o, e)) }
    }
    init { scan(object : Any() {}.let { { i: Item -> items += i; null } }) }
    override fun read(pass: String?, to: (Item) -> OutputStream?) { var k = 0; scan { to(items[k++]) } }
    /** Passa pelo arquivo do começo ao fim, uma vez só. */
    private fun scan(to: (Item) -> OutputStream?) = Leitura(to).let { l -> try { f.inputStream().use { if (how.isEmpty()) direct(l) else unpack(how, it, l) }; l.end() } catch (e: Leitura.Fim) {} finally { l.close() } }
    // Sem compactação: pula direto para o próximo item.
    private fun direct(l: Leitura) { var at = 0L; val b = ByteArray(1 shl 16)
        while (at < r.length()) { val skip = l.skippable(); if (skip > 0) { at += skip; l.skipped(skip); continue }; r.seek(at); val n = r.read(b, 0, minOf(b.size.toLong(), l.wants()).toInt()); if (n < 0) return; l.write(b, 0, n); at += n } }
    private class Leitura(val to: (Item) -> OutputStream?) : OutputStream() {
        class Fim : IOException()
        val h = ByteArray(512); var hn = 0; var left = 0L; var pad = 0L; var out: OutputStream? = null; var extra: ByteArrayOutputStream? = null; var kind = '0'
        var long: String? = null; val pax = HashMap<String, String>()
        fun wants() = if (left > 0) left else if (pad > 0) pad else (512 - hn).toLong()
        fun skippable() = if (out == null && extra == null) left + pad else 0
        fun skipped(n: Long) { left = 0; pad = 0 }
        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
        override fun write(b: ByteArray, o: Int, n: Int) {
            var p = o; var k = n
            while (k > 0) {
                if (left > 0) { val c = minOf(left, k.toLong()).toInt(); (extra ?: out)?.write(b, p, c); left -= c; p += c; k -= c; if (left == 0L) done() }
                else if (pad > 0) { val c = minOf(pad, k.toLong()).toInt(); pad -= c; p += c; k -= c }
                else { val c = minOf(512 - hn, k); System.arraycopy(b, p, h, hn, c); hn += c; p += c; k -= c; if (hn == 512) { hn = 0; head() } }
            }
        }
        fun done() { extra?.let { x -> val t = x.toByteArray(); if (kind == 'L') long = text(t, 0, t.size) else if (kind == 'x') { var i = 0; while (i < t.size) { var s = i; while (s < t.size && t[s] != 32.toByte()) s++; val l = String(t, i, s - i).toIntOrNull() ?: break; if (l <= 0 || i + l > t.size) break; val kv = String(t, s + 1, i + l - s - 2, Charsets.UTF_8); pax[kv.substringBefore('=')] = kv.substringAfter('='); i += l } } }; extra = null; out?.close(); out = null }
        fun head() {
            if (h.all { it.toInt() == 0 }) throw Fim()
            if (!good(h)) throw IOException("Este TAR está com defeito")
            kind = h[156].toInt().toChar(); var size = num(h, 124, 12)
            if (kind == 'L' || kind == 'x' || kind == 'g' || kind == 'K') { if (size > 8 shl 20) throw IOException("Este TAR está com defeito"); left = size; pad = (512 - size % 512) % 512; extra = ByteArrayOutputStream(); if (left == 0L) done(); return }
            pax["size"]?.toLongOrNull()?.let { size = it }
            val pre = if (String(h, 257, 5) == "ustar" && h[263].toInt() == '0'.code) text(h, 345, 155) else ""
            val name = pax["path"] ?: long ?: (if (pre.isEmpty()) "" else "$pre/") + text(h, 0, 100)
            val dir = kind == '5' || name.endsWith('/'); val real = kind == '0' || kind.code == 0 || kind == '7'
            val time = (pax["mtime"]?.toDoubleOrNull()?.toLong() ?: num(h, 136, 12)) * 1000; pax.clear(); long = null
            if (kind == '1' || kind == '2') size = 0
            left = size; pad = (512 - size % 512) % 512
            // Atalhos e aparelhos ficam de fora.
            if (dir || real) { val i = Item(name.trimEnd('/').removePrefix("./").ifEmpty { "." }, dir, if (dir) 0 else size, time); out = to(i); if (dir) { out?.close(); out = null } }
            if (left == 0L) { out?.close(); out = null }
        }
        fun end() { if (left > 0) throw EOFException("O arquivo está incompleto") }
        override fun close() { out?.close(); out = null }
    }
}

/** Um arquivo só, compactado sozinho. */
class Solto(f: File, private val how: String) : Pacote(f, how.uppercase()) {
    init { items += Item(f.name.substringBeforeLast('.').ifEmpty { "arquivo" }, false, -1, f.lastModified()) }
    override fun read(pass: String?, to: (Item) -> OutputStream?) { val o = to(items[0]) ?: return; o.use { f.inputStream().use { i -> try { unpack(how, i, it) } catch (e: java.util.zip.ZipException) { throw IOException("O arquivo está com defeito") } } } }
}

/** Imagem de CD ou DVD. */
class Iso(f: File) : Pacote(f, "ISO") {
    init {
        var root: ByteArray? = null; var joliet = false; var s = 16L
        while (s < 64) { val b = bytes(s++ * 2048, 2048); val t = b[0].toInt() and 255; if (t == 255) break
            if (t == 1 && root == null) root = b.copyOfRange(156, 190)
            if (t == 2 && b[88].toInt() == 0x25 && b[89].toInt() == 0x2F) { root = b.copyOfRange(156, 190); joliet = true } }
        val seen = HashSet<Long>()
        fun walk(at: Long, len: Long, path: String) {
            if (!seen.add(at) || len > 64 shl 20) return
            val b = bytes(at * 2048, len.toInt()); var i = 0
            while (i < b.size) {
                val l = b[i].toInt() and 255; if (l == 0) { i = (i / 2048 + 1) * 2048; continue }
                if (i + l > b.size || l < 34) break
                val nl = b[i + 32].toInt() and 255; val dir = b[i + 25].toInt() and 2 != 0
                if (!(nl == 1 && b[i + 33] in 0..1)) {
                    var n = if (joliet) String(b, i + 33, nl, Charsets.UTF_16BE) else String(b, i + 33, nl, Charsets.ISO_8859_1)
                    var k = i + 33 + nl + (if (nl % 2 == 0) 1 else 0); var rr = ""
                    while (!joliet && k + 5 <= i + l) { val x = b[k + 2].toInt() and 255; if (x < 4 || k + x > i + l) break; if (b[k] == 'N'.code.toByte() && b[k + 1] == 'M'.code.toByte()) rr += String(b, k + 5, x - 5, Charsets.UTF_8); k += x }
                    n = rr.ifEmpty { n.substringBefore(';').trimEnd('.') }
                    val a = u4(b, i + 2); val z = u4(b, i + 10)
                    val t = java.util.Calendar.getInstance().apply { clear(); set((b[i + 18].toInt() and 255) + 1900, b[i + 19] - 1, b[i + 20].toInt(), b[i + 21].toInt(), b[i + 22].toInt(), b[i + 23].toInt()) }.timeInMillis
                    items += Item(path + n, dir, if (dir) 0 else z, t, x = a)
                    if (dir) walk(a, z, "$path$n/")
                }
                i += l
            }
        }
        root?.let { walk(u4(it, 2), u4(it, 10), "") } ?: throw IOException("Este ISO está com defeito")
    }
    override fun read(pass: String?, to: (Item) -> OutputStream?) { for (i in items) { val o = to(i) ?: continue; o.use { if (!i.folder) Conferido(it).also { c -> Parte((i.x as Long) * 2048, i.size).copyTo(c, 1 shl 16) }.check(i.size, null) } } }
}

class Rarzado(f: File) : Pacote(f, "RAR") {
    private class Dado(val parts: ArrayList<Triple<File, Long, Long>>, val method: Int, val dict: Long, val solid: Boolean, val crc: Long?, val five: Boolean, val v7: Boolean, var whole: Boolean = true, val old: Boolean = false)
    private var hidden = false
    init {
        var v: File? = f; var last: Item? = null; var more = true
        while (v != null && more) {
            val at = items.size; more = false
            RandomAccessFile(v, "r").use { s -> if (s.length() < 8) throw EOFException("O arquivo está incompleto"); val b = ByteArray(8); s.readFully(b); if (b[6].toInt() == 1) five(s, v!!, last) { more = it } else four(s, v!!, last) { more = it } }
            if (items.size > at) last = items.last()
            if (more) v = next(v)?.takeIf { it.isFile }
        }
        // Falta a parte seguinte: o que ficou cortado não pode ser extraído, o resto pode.
        if (more) last?.let { (it.x as? Dado)?.whole = false }
        if (hidden && items.isEmpty()) items += Item("Conteúdo protegido por senha", false, 0, 0, true)
    }
    private fun next(v: File): File? {
        val n = v.name
        Regex("""^(.*\.part)(\d+)(\.rar)$""", RegexOption.IGNORE_CASE).find(n)?.let { m -> val k = m.groupValues[2]; return File(v.parentFile, m.groupValues[1] + (k.toInt() + 1).toString().padStart(k.length, '0') + m.groupValues[3]) }
        Regex("""^(.*\.)([rs])(\d\d)$""", RegexOption.IGNORE_CASE).find(n)?.let { m -> return File(v.parentFile, m.groupValues[1] + m.groupValues[2] + (m.groupValues[3].toInt() + 1).toString().padStart(2, '0')) }
        return if (n.endsWith(".rar", true)) File(v.parentFile, n.dropLast(2) + "00") else null
    }
    private fun five(s: RandomAccessFile, v: File, before: Item?, more: (Boolean) -> Unit) {
        var at = 8L; var solidAll = false
        while (at + 7 < s.length()) {
            s.seek(at); val h0 = ByteArray(minOf(16L, s.length() - at).toInt()); s.readFully(h0); var p = 4
            fun vint(b: ByteArray): Long { var r = 0L; var k = 0; while (true) { if (p >= b.size) throw IOException("Este RAR está com defeito"); val x = b[p++].toInt(); r = r or ((x and 127).toLong() shl k); if (x >= 0) return r; k += 7; if (k > 63) throw IOException("Este RAR está com defeito") } }
            val hs = vint(h0); if (hs > 2 shl 20 || at + p + hs > s.length()) throw EOFException("O arquivo está incompleto")
            val h = ByteArray(p + hs.toInt()); s.seek(at); s.readFully(h)
            if (CRC32().apply { update(h, 4, h.size - 4) }.value != u4(h, 0)) throw IOException("Este RAR está com defeito")
            val type = vint(h).toInt(); val fl = vint(h).toInt(); val ex = if (fl and 1 != 0) vint(h) else 0L; val ds = if (fl and 2 != 0) vint(h) else 0L; val data = at + h.size
            when (type) {
                1 -> { solidAll = vint(h).toInt() and 4 != 0 }
                2 -> {
                    val ff = vint(h).toInt(); var size = vint(h); vint(h); var time = 0L; if (ff and 2 != 0) { time = u4(h, p) * 1000; p += 4 }
                    val crc = if (ff and 4 != 0) u4(h, p).also { p += 4 } else null
                    val c = vint(h); vint(h); val nl = vint(h).toInt(); if (p + nl > h.size) throw IOException("Este RAR está com defeito"); val name = String(h, p, nl, Charsets.UTF_8)
                    var lock = false; var link = false; p = h.size - ex.toInt()
                    while (p < h.size) { val z = vint(h).toInt(); val e = p + z; if (z <= 0 || e > h.size) break; when (vint(h).toInt()) { 1 -> lock = true; 3 -> { val tf = vint(h).toInt(); if (tf and 2 != 0) time = if (tf and 1 != 0) u4(h, p) * 1000 else u8(h, p) / 10_000 - 11_644_473_600_000L }; 5 -> link = true }; p = e }
                    val dir = ff and 1 != 0; if (ff and 8 != 0) size = -1
                    if (fl and 8 != 0) { val d = before?.x as? Dado; if (d != null) { d.parts += Triple(v, data, ds); if (fl and 16 == 0 && crc != null) items[items.indexOf(before)] = Item(before.name, false, before.size, before.time, before.locked, Dado(d.parts, d.method, d.dict, d.solid, crc, true, d.v7)) } }
                    else { val dict = if (((c shr 0) and 63) == 0L) 0x20000L shl ((c shr 10) and 15).toInt() else (0x20000L shl ((c shr 10) and 31).toInt()).let { it + it / 32 * ((c shr 15) and 31) }
                        items += Item(name, dir, if (link) 0 else size, time, lock, Dado(arrayListOf(Triple(v, data, ds)), ((c shr 7) and 7).toInt(), dict, c and 64 != 0L, crc.takeIf { fl and 16 == 0 && !link }, true, (c and 63) == 1L)) }
                }
                4 -> { hidden = true; return }
                5 -> { more(vint(h).toInt() and 1 != 0); return }
            }
            at = data + ds
        }
        if (solidAll && items.isEmpty()) throw IOException("Este RAR está com defeito")
    }
    private fun four(s: RandomAccessFile, v: File, before: Item?, more: (Boolean) -> Unit) {
        var at = 7L
        while (at + 7 <= s.length()) {
            s.seek(at); val b = ByteArray(7); s.readFully(b); val type = b[2].toInt() and 255; val fl = u2(b, 3); val hs = u2(b, 5); if (hs < 7) throw IOException("Este RAR está com defeito")
            if (at + hs > s.length()) throw EOFException("O arquivo está incompleto")
            val h = ByteArray(hs); s.seek(at); s.readFully(h); var add = if (fl and 0x8000 != 0) u4(h, 7) else 0L
            if (type == 0x73 && fl and 0x80 != 0) { hidden = true; return }
            if (type == 0x7B) { more(fl and 1 != 0); return }
            if (type == 0x74) {
                var size = u4(h, 11); var p = 32; if (fl and 0x100 != 0) { add += u4(h, 32) shl 32; size += u4(h, 36) shl 32; p = 40 }
                val nl = u2(h, 26); if (p + nl > hs) throw IOException("Este RAR está com defeito"); val name = name4(h.copyOfRange(p, p + nl), fl and 0x200 != 0); val crc = u4(h, 16); val ver = h[24].toInt(); val dir = fl and 0xE0 == 0xE0
                if (fl and 1 != 0) { val d = before?.x as? Dado; if (d != null) { d.parts += Triple(v, at + hs, add); if (fl and 2 == 0) items[items.indexOf(before)] = Item(before.name, false, before.size, before.time, before.locked, Dado(d.parts, d.method, d.dict, d.solid, crc, false, false, old = d.old)) } }
                else items += Item(name, dir, if (dir) 0 else size, dos(u4(h, 20)), fl and 4 != 0, Dado(arrayListOf(Triple(v, at + hs, add)), h[25] - 0x30, 0x10000L shl ((fl shr 5) and 7), fl and 0x10 != 0, crc.takeIf { fl and 2 == 0 }, false, false, old = ver < 29))
            }
            at += hs + add
        }
    }
    private fun name4(b: ByteArray, wide: Boolean): String {
        val z = b.indexOf(0); if (!wide || z < 0) return Core.text(b.copyOf(if (z < 0) b.size else z))
        val n = z; var p = z + 1; val o = StringBuilder(); fun g() = if (p < b.size) b[p++].toInt() and 255 else 0
        val high = g(); var f = 0; var fb = 0
        while (p < b.size) {
            if (fb == 0) { f = g(); fb = 8 }
            when ((f shr 6) and 3) { 0 -> o.append(g().toChar()); 1 -> o.append((g() or (high shl 8)).toChar()); 2 -> { val l = g(); o.append((l or (g() shl 8)).toChar()) }
                else -> { val l = g(); val c = if (l and 0x80 != 0) g() else -1; repeat((l and 127) + 2) { if (o.length < n) { val x = b[o.length].toInt() and 255; o.append(if (c < 0) x.toChar() else (((x + c) and 255) or (high shl 8)).toChar()) } } } }
            f = f shl 2; fb -= 2
        }
        return o.toString()
    }
    override fun read(pass: String?, to: (Item) -> OutputStream?) {
        val nope = object : OutputStream() { override fun write(b: Int) {}; override fun write(b: ByteArray, o: Int, n: Int) {} }
        var u5: Rar5? = null; var u4: Rar4? = null; var stop = false
        // Num RAR "sólido" cada arquivo aproveita o anterior: só dá para pular quando o seguinte não depende dele.
        val need = BooleanArray(items.size); val outs = arrayOfNulls<OutputStream>(items.size)
        val dicts = LongArray(items.size); run { var top = 0; for (i in items.indices) { if ((items[i].x as? Dado)?.solid != true) top = i; dicts[top] = maxOf(dicts[top], (items[i].x as? Dado)?.dict ?: 0) } }
        val asked = BooleanArray(items.size)
        fun chain(i: Int): Boolean { var k = i + 1; while (k < items.size && (items[k].x as? Dado)?.solid == true) { if (want(items[k], to, outs, asked, k)) return true; k++ }; return false }
        try {
            for ((i, it) in items.withIndex()) {
                val d = it.x as? Dado; val mine = want(it, to, outs, asked, i)
                need[i] = mine || (d != null && !it.folder && d.method != 0 && chain(i))
                if (!need[i]) continue
                val o = outs[i]
                if (it.locked) throw IOException("RAR com senha ainda não abre no Órbita")
                if (d == null || it.folder) { o?.close(); outs[i] = null; continue }
                if (!d.whole) throw IOException("Falta uma parte deste RAR. Deixe todas as partes na mesma pasta.")
                if (d.old && d.method != 0) throw IOException("Este RAR é de uma versão muito antiga")
                if (stop) throw IOException("O arquivo está com defeito")
                if (it.size < 0) throw IOException("O arquivo está com defeito")
                val c = Conferido(o ?: nope)
                Partes(d.parts).use { s ->
                    if (d.method == 0) s.copyTo(c, 1 shl 16)
                    else if (d.five) { if (!d.solid || u5 == null) { u5 = null; u5 = Rar5(if (dicts[i] > 0 && !chainAny(i)) minOf(d.dict, maxOf(it.size, 1)) else maxOf(d.dict, dicts[i])) }; u5!!.run(s, c, it.size, d.solid, d.v7) }
                    else { if (u4 == null) u4 = Rar4(maxOf(d.dict, 1L shl 22).toInt()); u4!!.run(s, c, it.size, d.solid) }
                }
                c.check(it.size, d.crc); o?.close(); outs[i] = null
            }
        } finally { outs.forEach { runCatching { it?.close() } } }
    }
    private fun chainAny(i: Int) = i + 1 < items.size && (items[i + 1].x as? Dado)?.solid == true
    private fun want(it: Item, to: (Item) -> OutputStream?, outs: Array<OutputStream?>, asked: BooleanArray, i: Int): Boolean { if (!asked[i]) { asked[i] = true; outs[i] = to(it) }; return outs[i] != null }
    private class Partes(val l: List<Triple<File, Long, Long>>) : InputStream() {
        var k = -1; var r: RandomAccessFile? = null; var left = 0L
        override fun read(): Int { val b = ByteArray(1); return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 255 }
        override fun read(b: ByteArray, o: Int, n: Int): Int {
            while (left == 0L) { if (++k >= l.size) return -1; r?.close(); r = RandomAccessFile(l[k].first, "r").apply { seek(l[k].second) }; left = l[k].third }
            val c = r!!.read(b, o, minOf(n.toLong(), left).toInt()); if (c < 0) throw EOFException("O arquivo está incompleto"); left -= c; return c
        }
        override fun close() { r?.close() }
    }
}

/** 7z: os arquivos ficam em blocos, e cada bloco é uma corrente de compactadores. */
class Sete(f: File) : Pacote(f, "7Z") {
    private class Coder(val id: Long, val ins: Int, val outs: Int, val props: ByteArray)
    private class Bloco(val coders: List<Coder>, val binds: List<Pair<Int, Int>>, val packed: List<Int>) { var sizes = LongArray(0); var crc: Long? = null; var first = 0; var subs = 1; lateinit var parts: List<Pair<Long, Long>> ; var subSizes = listOf<Long>(); var subCrc = listOf<Long?>()
        val main: Int get() = sizes.indices.first { o -> binds.none { it.second == o } } }
    private var blocks = listOf<Bloco>(); private val of = ArrayList<Int>()
    private class Le(val b: ByteArray) { var p = 0
        fun u1() = if (p < b.size) b[p++].toInt() and 255 else throw IOException("Este 7z está com defeito")
        fun num(): Long { val f = u1(); var m = 0x80; var v = 0L; for (i in 0..7) { if (f and m == 0) return v or ((f and (m - 1)).toLong() shl (8 * i)); v = v or (u1().toLong() shl (8 * i)); m = m shr 1 }; return v }
        fun int(): Int = num().let { if (it !in 0..0x7FFFFFF) throw IOException("Este 7z está com defeito"); it.toInt() }
        fun u4(): Long { val v = u4(b, p); p += 4; return v }
        fun bits(n: Int): BooleanArray { var c = 0; var m = 0; return BooleanArray(n) { if (m == 0) { c = u1(); m = 0x80 }; val r = c and m != 0; m = m shr 1; r } }
        fun all(n: Int) = if (u1() != 0) BooleanArray(n) { true } else bits(n)
        fun need(v: Int) { if (u1() != v) throw IOException("Este 7z está com defeito") }
    }
    init {
        val h = bytes(0, 32); val at = 32 + u8(h, 12); val n = u8(h, 20)
        if (n > 256 shl 20) throw IOException("Este 7z tem arquivos demais")
        if (n > 0) {
            var b = bytes(at, n.toInt()); if (CRC32().apply { update(b) }.value != u4(h, 28)) throw IOException("Este 7z está com defeito")
            while (b[0].toInt() == 0x17) { val s = streams(Le(b).also { it.p = 1 }); val o = ByteArrayOutputStream(); val k = s.single(); if (k.sizes[k.main] > 256 shl 20) throw IOException("Este 7z tem arquivos demais"); unblock(k, o); b = o.toByteArray() }
            head(Le(b))
        }
    }
    private fun streams(l: Le): List<Bloco> {
        var pack = 0L; var sizes = LongArray(0); var bl = listOf<Bloco>(); var t = l.u1()
        if (t == 6) { pack = 32 + l.num(); sizes = LongArray(l.int()); while (true) { t = l.u1(); if (t == 0) break; if (t == 9) for (i in sizes.indices) sizes[i] = l.num() else if (t == 10) l.all(sizes.size).forEach { if (it) l.u4() } else throw IOException("Este 7z está com defeito") }; t = l.u1() }
        if (t == 7) {
            l.need(11); val n = l.int(); l.need(0)
            bl = List(n) {
                var ti = 0; var to = 0
                val cs = List(l.int().also { if (it !in 1..32) throw IOException("Este 7z está com defeito") }) { val x = l.u1(); var id = 0L; repeat(x and 15) { id = (id shl 8) or l.u1().toLong() }; val i = if (x and 16 != 0) l.int() else 1; val o = if (x and 16 != 0) l.int() else 1; ti += i; to += o; Coder(id, i, o, if (x and 32 != 0) ByteArray(l.int()) { l.u1().toByte() } else ByteArray(0)) }
                val bi = List(to - 1) { l.int() to l.int() }; val np = ti - bi.size
                Bloco(cs, bi, if (np == 1) listOf((0 until ti).first { i -> bi.none { it.first == i } }) else List(np) { l.int() }).also { it.sizes = LongArray(to) }
            }
            l.need(12); for (b in bl) for (i in b.sizes.indices) b.sizes[i] = l.num()
            t = l.u1(); if (t == 10) { l.all(n).forEachIndexed { i, y -> if (y) bl[i].crc = l.u4() }; t = l.u1() }
            if (t != 0) throw IOException("Este 7z está com defeito"); t = l.u1()
            var k = 0; var at = pack; for (b in bl) b.parts = b.packed.map { val s = sizes[k++]; (at to s).also { at += s } }
        }
        for (b in bl) { b.subSizes = listOf(b.sizes[b.main]); b.subCrc = listOf(b.crc) }
        if (t == 8) {
            t = l.u1(); if (t == 13) { for (b in bl) b.subs = l.int(); t = l.u1() }
            for (b in bl) { var left = b.sizes[b.main]; b.subSizes = if (b.subs == 0) listOf() else List(b.subs) { i -> if (i < b.subs - 1) (if (t == 9) l.num() else 0L).also { left -= it } else left } }
            if (t == 9) t = l.u1()
            val unknown = bl.filter { !(it.subs == 1 && it.crc != null) }
            for (b in bl) b.subCrc = if (b.subs == 1 && b.crc != null) listOf(b.crc) else List(b.subs) { null }
            while (t != 0) { if (t == 10) { val d = l.all(unknown.sumOf { it.subs }); var i = 0; for (b in unknown) b.subCrc = List(b.subs) { if (d[i++]) l.u4() else null } } else { l.p += l.int() }; t = l.u1() }
            t = l.u1()
        }
        if (t != 0) throw IOException("Este 7z está com defeito")
        return bl
    }
    private fun head(l: Le) {
        l.need(1); var t = l.u1()
        if (t == 2) { while (l.u1() != 0) l.p += l.int(); t = l.u1() }
        if (t == 3) { streams(l); t = l.u1() }
        if (t == 4) { blocks = streams(l); t = l.u1() }
        if (t != 5) return
        val n = l.int(); var names = arrayOfNulls<String>(n); var empty = BooleanArray(n); var file = BooleanArray(0); val time = LongArray(n); var anti = BooleanArray(0)
        while (true) {
            t = l.u1(); if (t == 0) break
            val z = l.int(); val end = l.p + z
            when (t) {
                14 -> empty = l.bits(n)
                15 -> file = l.bits(empty.count { it }); 16 -> anti = l.bits(empty.count { it })
                17 -> { l.need(0); for (i in 0 until n) { val s = StringBuilder(); while (true) { val c = l.u1() or (l.u1() shl 8); if (c == 0) break; s.append(c.toChar()) }; names[i] = s.toString() } }
                20 -> { val d = l.all(n); l.need(0); for (i in 0 until n) if (d[i]) { val v = u8(l.b, l.p); l.p += 8; time[i] = v / 10_000 - 11_644_473_600_000L } }
            }
            l.p = end
        }
        var e = 0; var b = 0; var k = 0
        for (i in 0 until n) {
            val name = (names[i] ?: "arquivo").replace('\\', '/')
            if (empty[i]) { val x = e++; if (!anti.getOrElse(x) { false }) { items += Item(name, !file.getOrElse(x) { false }, 0, time[i]); of += -1 }; continue }
            while (b < blocks.size && k >= blocks[b].subs) { b++; k = 0 }
            if (b >= blocks.size) throw IOException("Este 7z está com defeito")
            items += Item(name, false, blocks[b].subSizes[k++], time[i], blocks[b].coders.any { it.id == 0x06F10701L }); of += b
        }
    }
    override fun read(pass: String?, to: (Item) -> OutputStream?) {
        for (i in items.indices) if (of[i] < 0) to(items[i])?.close()
        for ((b, k) in blocks.withIndex()) {
            val mine = items.indices.filter { of[it] == b }; val outs = arrayOfNulls<OutputStream>(mine.size)
            try {
                for (j in mine.indices) outs[j] = to(items[mine[j]])
                val last = outs.indexOfLast { it != null }; if (last < 0) continue
                if (items[mine[0]].locked) throw IOException("7z com senha ainda não abre no Órbita")
                unblock(k, Divide(k, outs, last))
            } catch (e: Divide.Chega) { } finally { outs.forEach { runCatching { it?.close() } } }
        }
    }
    /** Separa o bloco de volta nos arquivos, e para quando o último pedido terminou. */
    private class Divide(val b: Bloco, val outs: Array<OutputStream?>, val last: Int) : OutputStream() {
        class Chega : IOException()
        var i = -1; var left = 0L; val crc = CRC32()
        init { next() }
        fun next() {
            while (true) {
                if (i >= 0) { b.subCrc[i]?.let { if (outs[i] != null && it != crc.value) throw IOException("O arquivo está com defeito") }; outs[i]?.close(); outs[i] = null }
                if (i >= last) throw Chega()
                i++; crc.reset(); left = b.subSizes[i]; if (left > 0) return
            }
        }
        override fun write(v: Int) = write(byteArrayOf(v.toByte()), 0, 1)
        override fun write(v: ByteArray, o: Int, n: Int) { var p = o; var k = n; while (k > 0) { val c = minOf(left, k.toLong()).toInt(); outs[i]?.let { crc.update(v, p, c); it.write(v, p, c) }; left -= c; p += c; k -= c; if (left == 0L) next() } }
    }
    private fun unblock(b: Bloco, out: OutputStream) {
        fun ins(c: Int) = b.coders.take(c).sumOf { it.ins }
        fun outs(c: Int) = b.coders.take(c).sumOf { it.outs }
        fun coder(outAt: Int) = b.coders.indices.first { outAt in outs(it) until outs(it) + b.coders[it].outs }
        // Do fim para o começo: cada compactador escreve no seguinte.
        fun run(c: Int, to: OutputStream) {
            val k = b.coders[c]; val i0 = ins(c); val size = b.sizes[outs(c)]
            fun source(i: Int): Pair<Long, Long>? = b.packed.indexOf(i).takeIf { it >= 0 }?.let { b.parts[it] }
            fun feed(i: Int, o: OutputStream) { val s = source(i); if (s != null) Parte(s.first, s.second).copyTo(o, 1 shl 16) else run(coder(b.binds.first { it.first == i }.second), o) }
            fun small(i: Int): Bytes { val o = ByteArrayOutputStream(); feed(i, o); return Bytes(o.toByteArray().inputStream()) }
            fun raw(): InputStream { val s = source(i0) ?: return small(i0); return Parte(s.first, s.second) }
            val lim = Limite(to, size)
            fun via(x: Filtro) { feed(i0, x); x.end() }
            when (k.id) {
                0L -> feed(i0, lim)
                0x21L -> Desc.lzma2(Bytes(raw()), minOf(Desc.dict2(k.props[0].toInt()).toLong(), maxOf(size, 4096)).toInt(), lim)
                0x030101L -> Desc.lzma(Bytes(raw()), k.props, size, lim)
                0x040202L -> Bz2.run(raw(), lim)
                0x040108L -> { val inf = Inflater(true); try { InflaterInputStream(java.io.SequenceInputStream(raw(), byteArrayOf(0).inputStream()), inf, 1 shl 16).copyTo(lim, 1 shl 16) } finally { inf.end() } }
                3L -> via(Delta((k.props[0].toInt() and 255) + 1, lim)); 4L, 0x03030103L -> via(X86(lim)); 7L, 0x03030501L -> via(Arm(lim)); 8L, 0x03030701L -> via(ArmThumb(lim)); 10L -> via(Arm64(lim))
                0x0303011BL -> { val call = small(i0 + 1); val jump = small(i0 + 2); feed(i0, Bcj2(call, jump, small(i0 + 3), lim)) }
                0x06F10701L -> throw IOException("7z com senha ainda não abre no Órbita")
                0x030401L -> throw IOException("Este 7z usa a compactação PPMd, que o Órbita não conhece")
                else -> throw IOException("Este 7z usa uma compactação que o Órbita não conhece")
            }
        }
        run(coder(b.main), out)
    }
    private class Limite(val o: OutputStream, var left: Long) : OutputStream() {
        override fun write(b: Int) { if (left > 0) { o.write(b); left-- } }
        override fun write(b: ByteArray, a: Int, n: Int) { val k = minOf(left, n.toLong()).toInt(); if (k > 0) { o.write(b, a, k); left -= k } }
    }
}
