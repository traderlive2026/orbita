package br.com.orbita.app

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** Lê um byte por vez de um fluxo, sem o custo de trava do BufferedInputStream. */
class Bytes(private val i: InputStream, size: Int = 1 shl 16) : InputStream() {
    private val b = ByteArray(size); private var at = 0; private var end = 0; private var seen = 0L
    /** Quantos bytes já saíram daqui. */
    val pos get() = seen - end + at
    override fun read(): Int { if (at == end && !fill()) return -1; return b[at++].toInt() and 255 }
    private fun fill(): Boolean { val n = i.read(b); at = 0; end = maxOf(n, 0); seen += end; return n > 0 }
    fun need(): Int { val r = read(); if (r < 0) throw EOFException("O arquivo está incompleto"); return r }
    override fun read(o: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        if (at == end) { if (len >= b.size) return i.read(o, off, len).also { if (it > 0) seen += it }; if (!fill()) return -1 }
        val n = minOf(len, end - at); System.arraycopy(b, at, o, off, n); at += n; return n
    }
    fun full(n: Int) = ByteArray(n).also { var p = 0; while (p < n) { val r = read(it, p, n - p); if (r < 0) throw EOFException("O arquivo está incompleto"); p += r } }
    fun u4(): Long { var v = 0L; for (k in 0..3) v = v or (need().toLong() shl (8 * k)); return v }
    fun u8(): Long = u4() or (u4() shl 32)
}

/** A janela do que já foi descompactado: as repetições são copiadas daqui. */
class Janela(size: Int, private val out: OutputStream) {
    val b = memory(size); private val n = size; var at = 0; private var from = 0; var total = 0L
    companion object {
        fun memory(n: Int): ByteArray = try { ByteArray(n) } catch (e: OutOfMemoryError) { throw IOException("Este arquivo pede mais memória do que o aparelho tem") }
    }
    fun put(v: Int) { b[at++] = v.toByte(); total++; if (at == n) flush() }
    fun back(d: Int): Int { var p = at - d - 1; if (p < 0) p += n; return b[p].toInt() and 255 }
    fun copy(d: Int, len: Int) {
        if (d >= total || d >= n || d < 0) throw IOException("O arquivo está com defeito")
        var p = at - d - 1; if (p < 0) p += n; var k = len; total += len
        while (k-- > 0) { b[at++] = b[p++]; if (p == n) p = 0; if (at == n) flush() }
    }
    fun flush() { if (at > from) out.write(b, from, at - from); if (at == n) at = 0; from = at }
}

/** LZMA, a compactação do 7z e do xz. */
class Lzma(private val w: Janela) {
    private var lc = 0; private var lp = 0; private var pb = 0
    private var lit = ShortArray(0)
    private val match = ShortArray(192); private val rep = ShortArray(12); private val rep0 = ShortArray(12); private val rep1 = ShortArray(12); private val rep2 = ShortArray(12); private val long0 = ShortArray(192)
    private val slot = ShortArray(256); private val spec = ShortArray(128); private val align = ShortArray(16)
    private val lenA = ShortArray(2 + 16 * 8 * 2 + 256); private val lenB = ShortArray(2 + 16 * 8 * 2 + 256)
    private var state = 0; private var r0 = 0; private var r1 = 0; private var r2 = 0; private var r3 = 0
    private var range = 0; private var code = 0; private lateinit var i: Bytes

    fun props(d: Int) { if (d >= 225) throw IOException("O arquivo está com defeito"); lc = d % 9; lp = d / 9 % 5; pb = d / 45; reset() }
    fun reset() {
        val half: Short = 1024
        lit = ShortArray(0x300 shl (lc + lp)); lit.fill(half)
        for (a in arrayOf(match, rep, rep0, rep1, rep2, long0, slot, spec, align, lenA, lenB)) a.fill(half)
        state = 0; r0 = 0; r1 = 0; r2 = 0; r3 = 0
    }
    fun start(s: Bytes) { i = s; range = -1; code = 0; if (s.need() != 0) throw IOException("O arquivo está com defeito"); for (k in 0..3) code = (code shl 8) or s.need() }

    private fun bit(p: ShortArray, k: Int): Int {
        val v = p[k].toInt(); val bound = (range ushr 11) * v
        val r = if (code + Int.MIN_VALUE < bound + Int.MIN_VALUE) { range = bound; p[k] = (v + ((2048 - v) shr 5)).toShort(); 0 } else { range -= bound; code -= bound; p[k] = (v - (v shr 5)).toShort(); 1 }
        if (range ushr 24 == 0) { range = range shl 8; code = (code shl 8) or i.need() }
        return r
    }
    private fun direct(n: Int): Int { var r = 0; for (k in 0 until n) { range = range ushr 1; val t = (code - range) ushr 31; code -= range and (t - 1); r = (r shl 1) or (1 - t); if (range ushr 24 == 0) { range = range shl 8; code = (code shl 8) or i.need() } }; return r }
    private fun tree(p: ShortArray, o: Int, n: Int): Int { var m = 1; for (k in 0 until n) m = (m shl 1) or bit(p, o + m); return m - (1 shl n) }
    private fun back(p: ShortArray, o: Int, n: Int): Int { var m = 1; var r = 0; for (k in 0 until n) { val b = bit(p, o + m); m = (m shl 1) or b; r = r or (b shl k) }; return r }
    private fun len(p: ShortArray, ps: Int): Int = if (bit(p, 0) == 0) tree(p, 2 + ps * 8, 3) else if (bit(p, 1) == 0) 8 + tree(p, 2 + 128 + ps * 8, 3) else 16 + tree(p, 2 + 256, 8)

    /** Descompacta [size] bytes; -1: até a marca de fim. */
    fun run(size: Long) {
        val end = if (size < 0) Long.MAX_VALUE else w.total + size
        while (w.total < end) {
            val ps = w.total.toInt() and ((1 shl pb) - 1)
            if (bit(match, state * 16 + ps) == 0) {
                val prev = if (w.total > 0) w.back(0) else 0
                val o = 0x300 * (((w.total.toInt() and ((1 shl lp) - 1)) shl lc) + (prev shr (8 - lc)))
                var m = 1
                if (state >= 7) { var x = w.back(r0); while (m < 256) { val b = (x shr 7) and 1; x = x shl 1; val g = bit(lit, o + ((1 + b) shl 8) + m); m = (m shl 1) or g; if (b != g) break } }
                while (m < 256) m = (m shl 1) or bit(lit, o + m)
                w.put(m and 255)
                state = if (state < 4) 0 else if (state < 10) state - 3 else state - 6
                continue
            }
            var n: Int
            if (bit(rep, state) != 0) {
                if (w.total == 0L) throw IOException("O arquivo está com defeito")
                if (bit(rep0, state) == 0) {
                    if (bit(long0, state * 16 + ps) == 0) { state = if (state < 7) 9 else 11; w.copy(r0, 1); continue }
                } else {
                    val d = if (bit(rep1, state) == 0) r1 else { val x = if (bit(rep2, state) == 0) r2 else { val y = r3; r3 = r2; y }; r2 = r1; x }
                    r1 = r0; r0 = d
                }
                n = len(lenB, ps); state = if (state < 7) 8 else 11
            } else {
                r3 = r2; r2 = r1; r1 = r0
                n = len(lenA, ps); state = if (state < 7) 7 else 10
                val s = tree(slot, minOf(n, 3) * 64, 6)
                r0 = if (s < 4) s else {
                    val k = (s shr 1) - 1; val d = (2 or (s and 1)) shl k
                    if (s < 14) d + back(spec, d - s, k) else d + (direct(k - 4) shl 4) + back(align, 0, 4)
                }
                if (r0 == -1) { if (size < 0) return; throw IOException("O arquivo está com defeito") }
            }
            n += 2
            if (w.total + n > end) throw IOException("O arquivo está com defeito")
            w.copy(r0, n)
        }
    }
}

object Desc {
    /** LZMA2: LZMA em pedaços, com trechos sem compactação no meio. */
    fun lzma2(s: Bytes, dict: Int, out: OutputStream) {
        val w = Janela(dict, out); val z = Lzma(w)
        while (true) {
            val c = s.need()
            if (c == 0) break
            if (c < 0x80) { if (c > 2) throw IOException("O arquivo está com defeito"); var n = ((s.need() shl 8) or s.need()) + 1; while (n-- > 0) w.put(s.need()); continue }
            val n = (((c and 31) shl 16) or (s.need() shl 8) or s.need()) + 1; s.need(); s.need()
            when ((c shr 5) and 3) { 1 -> z.reset(); 2, 3 -> z.props(s.need()) }
            z.start(s); z.run(n.toLong())
        }
        w.flush()
    }
    fun dict2(p: Int): Int = if (p > 40) throw IOException("O arquivo está com defeito") else if (p >= 37) throw IOException("Este arquivo pede mais memória do que o aparelho tem") else maxOf(4096, (2 or (p and 1)) shl (p / 2 + 11))
    fun lzma(s: Bytes, props: ByteArray, size: Long, out: OutputStream) {
        val d = (1..4).fold(0L) { a, k -> a or ((props[k].toLong() and 255) shl (8 * (k - 1))) }
        val need = if (size in 0 until d) maxOf(size, 4096) else maxOf(d, 4096)
        if (need > 1 shl 30) throw IOException("Este arquivo pede mais memória do que o aparelho tem")
        val w = Janela(need.toInt(), out); Lzma(w).apply { props(props[0].toInt() and 255); start(s); run(size) }; w.flush()
    }

    /** .xz, com a conferência de cada bloco. */
    fun xz(raw: InputStream, out: OutputStream) {
        val s = Bytes(raw); var first = true
        while (true) {
            var h = s.read()
            // Entre um trecho e outro pode haver zeros.
            while (!first && h == 0) h = s.read()
            if (h < 0) { if (first) throw EOFException("O arquivo está incompleto"); return }
            if (h != 0xFD || s.full(5).toList() != listOf<Byte>(0x37, 0x7A, 0x58, 0x5A, 0)) throw IOException("Este XZ está com defeito")
            first = false; s.need(); val check = s.need(); s.full(4)
            while (true) {
                val z = s.need()
                if (z == 0) break
                val head = Bytes(s.full(z * 4 + 3).inputStream()); val f = head.need()
                fun v(b: Bytes): Long { var r = 0L; var k = 0; while (true) { val x = b.need(); r = r or ((x and 127).toLong() shl k); if (x < 128) return r; k += 7 } }
                if (f and 0x40 != 0) v(head); if (f and 0x80 != 0) v(head)
                val filters = (0..(f and 3)).map { val id = v(head); id to head.full(v(head).toInt()) }
                val sum = when (check) { 1 -> java.util.zip.CRC32(); 4 -> Crc64(); else -> null }
                var o: OutputStream = object : OutputStream() { override fun write(b: Int) { sum?.update(b); out.write(b) }; override fun write(b: ByteArray, a: Int, n: Int) { sum?.update(b, a, n); out.write(b, a, n) } }
                for ((id, p) in filters.dropLast(1)) o = when (id) { 3L -> Delta((p[0].toInt() and 255) + 1, o); 4L -> X86(o); 7L -> Arm(o); 8L -> ArmThumb(o); 10L -> Arm64(o); else -> throw IOException("Este tipo de XZ não é suportado") }
                val (id, p) = filters.last(); if (id != 0x21L) throw IOException("Este tipo de XZ não é suportado")
                val from = s.pos; lzma2(s, dict2(p[0].toInt()), o); (o as? Filtro)?.end()
                var pad = (4 - (s.pos - from) % 4) % 4; while (pad-- > 0) s.need()
                val size = when (check) { 0 -> 0; 1 -> 4; 4 -> 8; in 5..6 -> 16; 10 -> 32; else -> if (check < 4) 4 else 64 }
                var want = 0L; s.full(size).forEachIndexed { k, b -> if (k < 8) want = want or ((b.toLong() and 255) shl (8 * k)) }
                if (sum != null && sum.value != want) throw IOException("O arquivo está com defeito")
            }
            // O índice e o rodapé só repetem os tamanhos.
            var n = 1L; fun v(): Long { var r = 0L; var k = 0; while (true) { val x = s.need(); n++; r = r or ((x and 127).toLong() shl k); if (x < 128) return r; k += 7 } }
            repeat(v().toInt()) { v(); v() }
            while (n % 4 != 0L) { s.need(); n++ }
            s.full(4 + 12)
        }
    }
}
