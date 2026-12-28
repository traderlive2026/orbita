package br.com.orbita.app

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

class Crc64 : java.util.zip.Checksum {
    private var c = -1L
    private companion object { val t = LongArray(256) { var r = it.toLong(); repeat(8) { r = if (r and 1L != 0L) (r ushr 1) xor -0x3693a86a2878f0beL else r ushr 1 }; r } }
    override fun update(b: Int) { c = t[(c.toInt() xor b) and 255] xor (c ushr 8) }
    override fun update(b: ByteArray, o: Int, n: Int) { var x = c; for (i in o until o + n) x = t[(x.toInt() xor b[i].toInt()) and 255] xor (x ushr 8); c = x }
    override fun getValue() = c.inv()
    override fun reset() { c = -1 }
}

/** Desfaz o ajuste que os compactadores fazem em programas e sons antes de compactar. Junta os bytes e passa adiante. */
abstract class Filtro(protected val out: OutputStream) : OutputStream() {
    private val b = ByteArray(1 shl 16); private var n = 0; protected var now = 0
    /** Arruma o começo de [b] e diz quantos bytes já podem sair. */
    protected abstract fun fix(b: ByteArray, n: Int): Int
    override fun write(v: Int) { b[n++] = v.toByte(); if (n == b.size) pass() }
    override fun write(v: ByteArray, o: Int, l: Int) { var p = o; var left = l; while (left > 0) { val k = minOf(left, b.size - n); System.arraycopy(v, p, b, n, k); n += k; p += k; left -= k; if (n == b.size) pass() } }
    private fun pass() { val k = fix(b, n); out.write(b, 0, k); System.arraycopy(b, k, b, 0, n - k); n -= k; now += k }
    fun end() { pass(); if (n > 0) out.write(b, 0, n); n = 0; (out as? Filtro)?.end() }
    protected fun ByteArray.at(i: Int) = this[i].toInt() and 255
}
class Delta(private val dist: Int, o: OutputStream) : Filtro(o) {
    private val old = ByteArray(256); private var p = 0
    override fun fix(b: ByteArray, n: Int): Int { for (i in 0 until n) { val v = (b[i] + old[(dist + p) and 255]).toByte(); b[i] = v; old[p and 255] = v; p = (p - 1) and 255 }; return n }
}
class X86(o: OutputStream) : Filtro(o) {
    private var mask = 0; private var prev = -5
    private fun edge(b: Int) = b == 0 || b == 255
    override fun fix(b: ByteArray, n: Int): Int {
        if (n < 5) return 0
        if (now - prev > 5) prev = now - 5
        var i = 0
        while (i <= n - 5) {
            val c = b.at(i)
            if (c != 0xE8 && c != 0xE9) { i++; continue }
            val gap = now + i - prev; prev = now + i
            if (gap > 5) mask = 0 else repeat(gap) { mask = (mask and 0x77) shl 1 }
            val top = b.at(i + 4); val m = mask ushr 1
            if (edge(top) && m < 16 && (m and 7).let { it == 0 || it == 1 || it == 2 || it == 4 }) {
                var src = (top shl 24) or (b.at(i + 3) shl 16) or (b.at(i + 2) shl 8) or b.at(i + 1); var d: Int
                while (true) {
                    d = src - (now + i + 5)
                    if (mask == 0) break
                    val k = intArrayOf(0, 1, 2, 2, 3, 3, 3, 3)[m and 7]
                    if (!edge((d ushr (24 - k * 8)) and 255)) break
                    src = d xor ((1 shl (32 - k * 8)).let { if (k == 0) 0 else it } - 1)
                }
                b[i + 4] = if ((d ushr 24) and 1 == 1) -1 else 0; b[i + 3] = (d shr 16).toByte(); b[i + 2] = (d shr 8).toByte(); b[i + 1] = d.toByte()
                i += 5; mask = 0
            } else { i++; mask = mask or 1; if (edge(top)) mask = mask or 16 }
        }
        return i
    }
}
class Arm(o: OutputStream) : Filtro(o) {
    override fun fix(b: ByteArray, n: Int): Int { var i = 0; while (i + 4 <= n) { if (b.at(i + 3) == 0xEB) { val d = (((b.at(i + 2) shl 16) or (b.at(i + 1) shl 8) or b.at(i)) shl 2) - (now + i + 8) ushr 2; b[i + 2] = (d shr 16).toByte(); b[i + 1] = (d shr 8).toByte(); b[i] = d.toByte() }; i += 4 }; return i }
}
class ArmThumb(o: OutputStream) : Filtro(o) {
    override fun fix(b: ByteArray, n: Int): Int {
        var i = 0
        while (i + 4 <= n) {
            if (b.at(i + 1) and 0xF8 == 0xF0 && b.at(i + 3) and 0xF8 == 0xF8) {
                val s = ((b.at(i + 1) and 7) shl 19) or (b.at(i) shl 11) or ((b.at(i + 3) and 7) shl 8) or b.at(i + 2)
                val d = ((s shl 1) - (now + i + 4)) ushr 1
                b[i + 1] = (0xF0 or ((d ushr 19) and 7)).toByte(); b[i] = (d ushr 11).toByte(); b[i + 3] = (0xF8 or ((d ushr 8) and 7)).toByte(); b[i + 2] = d.toByte(); i += 2
            }
            i += 2
        }
        return i
    }
}
class Arm64(o: OutputStream) : Filtro(o) {
    override fun fix(b: ByteArray, n: Int): Int {
        var i = 0
        while (i + 4 <= n) {
            var v = b.at(i) or (b.at(i + 1) shl 8) or (b.at(i + 2) shl 16) or (b.at(i + 3) shl 24); val pc = now + i; val was = v
            if (v ushr 26 == 0x25) v = 0x94000000.toInt() or ((v - (pc ushr 2)) and 0x03FFFFFF)
            else if (v and 0x9F000000.toInt() == 0x90000000.toInt()) {
                val s = ((v ushr 29) and 3) or ((v ushr 3) and 0x1FFFFC)
                if ((s + 0x20000) and 0x1C0000 == 0) { val d = s - (pc ushr 12); v = (v and 0x9000001F.toInt()) or ((d and 3) shl 29) or ((d and 0x3FFFC) shl 3) or (-(d and 0x20000) and 0xE00000) }
            }
            if (v != was) for (k in 0..3) b[i + k] = (v shr (8 * k)).toByte()
            i += 4
        }
        return i
    }
}
/** O ajuste de programas do 7-Zip: os endereços vêm em dois fluxos separados. */
class Bcj2(private val call: Bytes, private val jump: Bytes, private val rc: Bytes, private val o: OutputStream) : OutputStream() {
    private val p = IntArray(258) { 1024 }; private var range = -1; private var code = 0; private var prev = 0; private var pos = 0
    init { for (k in 0..4) code = (code shl 8) or rc.need() }
    private fun put(v: Int) { o.write(v); pos++ }
    override fun write(v: Int) {
        val b = v and 255; put(b)
        if (b and 0xFE == 0xE8 || (prev == 0x0F && b and 0xF0 == 0x80)) {
            val k = if (b == 0xE8) prev else if (b == 0xE9) 256 else 257
            val bound = (range ushr 11) * p[k]
            val one = if (code + Int.MIN_VALUE < bound + Int.MIN_VALUE) { range = bound; p[k] += (2048 - p[k]) shr 5; false } else { range -= bound; code -= bound; p[k] -= p[k] shr 5; true }
            if (range ushr 24 == 0) { range = range shl 8; code = (code shl 8) or maxOf(0, rc.read()) }
            if (one) { val s = if (b == 0xE8) call else jump; var a = 0; for (x in 0..3) a = (a shl 8) or s.need(); val d = a - (pos + 4); for (x in 0..3) put((d shr (8 * x)) and 255); prev = d ushr 24; return }
        }
        prev = b
    }
}

/** bzip2: blocos de até 900 KB, cada um conferido. */
object Bz2 {
    private val crc = IntArray(256) { var r = it shl 24; repeat(8) { r = if (r < 0) (r shl 1) xor 0x04C11DB7 else r shl 1 }; r }
    private fun bad(): Nothing = throw IOException("O arquivo está com defeito")
    private class Bits(val s: Bytes) {
        var hold = 0; var have = 0
        fun get(n: Int): Int { while (have < n) { hold = (hold shl 8) or s.need(); have += 8 }; have -= n; return (hold ushr have) and ((1 shl n) - 1) }
        fun word() = (get(16) shl 16) or get(16)
    }
    fun run(raw: InputStream, out: OutputStream) {
        val s = raw as? Bytes ?: Bytes(raw); var any = false; val buf = ByteArray(1 shl 16); var bn = 0
        while (true) {
            val h = s.read()
            if (h != 'B'.code) { if (any) return; if (h < 0) throw EOFException("O arquivo está incompleto"); bad() }
            if (s.need() != 'Z'.code || s.need() != 'h'.code) bad()
            any = true
            val max = (s.need() - '0'.code) * 100_000; if (max !in 100_000..900_000) bad()
            val tt = IntArray(max); val i = Bits(s); var all = 0
            while (true) {
                val m1 = i.get(24); val m2 = i.get(24)
                if (m1 == 0x177245 && m2 == 0x385090) { if (i.word() != all) bad(); break }
                if (m1 != 0x314159 || m2 != 0x265359) bad()
                val want = i.word(); if (i.get(1) != 0) bad(); val orig = i.get(24)
                val map = i.get(16); val seq = ByteArray(256); var used = 0
                for (a in 0..15) if (map and (0x8000 shr a) != 0) { val m = i.get(16); for (b in 0..15) if (m and (0x8000 shr b) != 0) seq[used++] = (a * 16 + b).toByte() }
                val groups = i.get(3); val nsel = i.get(15); if (groups !in 2..6 || nsel < 1 || used == 0) bad()
                val order = IntArray(groups) { it }
                val sel = ByteArray(nsel) { var j = 0; while (i.get(1) == 1) if (++j >= groups) bad(); val v = order[j]; while (j > 0) { order[j] = order[j - 1]; j-- }; order[0] = v; v.toByte() }
                val alpha = used + 2
                val limit = Array(groups) { IntArray(22) { Int.MAX_VALUE } }; val base = Array(groups) { IntArray(22) }; val perm = Array(groups) { IntArray(alpha) }; val least = IntArray(groups)
                for (g in 0 until groups) {
                    var c = i.get(5); val ln = IntArray(alpha)
                    for (a in 0 until alpha) { while (true) { if (c !in 1..20) bad(); if (i.get(1) == 0) break; c += if (i.get(1) == 0) 1 else -1 }; ln[a] = c }
                    var lo = 20; var hi = 1; for (l in ln) { if (l < lo) lo = l; if (l > hi) hi = l }
                    least[g] = lo; var p = 0; var code = 0
                    for (l in lo..hi) { base[g][l] = p - code; for (a in 0 until alpha) if (ln[a] == l) { perm[g][p++] = a; code++ }; limit[g][l] = code - 1; code = code shl 1 }
                    for (l in hi + 1..21) limit[g][l] = Int.MAX_VALUE
                    least[g] = lo
                }
                val count = IntArray(256); var n = 0; var run = 0; var step = 1; var gi = 0; var left = 0; var g = 0
                while (true) {
                    if (left == 0) { if (gi >= nsel) bad(); g = sel[gi++].toInt(); left = 50 }
                    left--
                    var l = least[g]; var v = i.get(l); val lim = limit[g]
                    while (v > lim[l]) { if (++l > 20) bad(); v = (v shl 1) or i.get(1) }
                    val q = base[g][l] + v; if (q !in 0 until alpha) bad()
                    val sym = perm[g][q]
                    if (sym <= 1) { run += step shl sym; step = step shl 1; if (run > max || run < 0) bad(); continue }
                    if (run > 0) { val b = seq[0].toInt() and 255; if (n + run > max) bad(); count[b] += run; while (run > 0) { tt[n++] = b; run-- } }
                    step = 1
                    if (sym == alpha - 1) break
                    val j = sym - 1; val b = seq[j]; System.arraycopy(seq, 0, seq, 1, j); seq[0] = b
                    if (n >= max) bad()
                    val u = b.toInt() and 255; count[u]++; tt[n++] = u
                }
                if (orig >= n) bad()
                var sum = 0; for (a in 0..255) { val c = count[a]; count[a] = sum; sum += c }
                for (a in 0 until n) { val b = tt[a] and 255; tt[count[b]] = tt[count[b]] or (a shl 8); count[b]++ }
                var pos = tt[orig] ushr 8; var c = -1; var same = 0; var last = -1; var k = 0
                while (k < n) {
                    pos = tt[pos]; val b = pos and 255; pos = pos ushr 8; k++
                    var times = 1
                    if (same == 4) { times = b; same = 0 } else { same = if (b == last) same + 1 else 1; last = b }
                    // Depois de quatro iguais vem a conta de quantos mais.
                    if (times != 1 || same == 0) { repeat(times) { c = (c shl 8) xor crc[(c ushr 24) xor last]; buf[bn++] = last.toByte(); if (bn == buf.size) { out.write(buf, 0, bn); bn = 0 } }; last = -1; continue }
                    c = (c shl 8) xor crc[(c ushr 24) xor b]; buf[bn++] = b.toByte(); if (bn == buf.size) { out.write(buf, 0, bn); bn = 0 }
                }
                if (c.inv() != want) bad()
                all = ((all shl 1) or (all ushr 31)) xor want
            }
            out.write(buf, 0, bn); bn = 0
        }
    }
}
