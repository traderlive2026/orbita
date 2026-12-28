package br.com.orbita.app

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

private fun bad(): Nothing = throw IOException("O arquivo está com defeito")

/** Tabela de um código de Huffman do RAR (até 15 bits), com atalho para os códigos curtos. */
private class Codigo {
    private val limit = IntArray(17); private val first = IntArray(17); private var num = IntArray(0); private val fast = ShortArray(1024); private val fastLen = ByteArray(1024)
    fun make(len: ByteArray, o: Int, n: Int) {
        val c = IntArray(16); for (i in 0 until n) c[len[o + i].toInt()]++; c[0] = 0
        num = IntArray(n); val at = IntArray(16); var up = 0; var p = 0
        for (l in 1..15) { first[l] = p; at[l] = p; up += c[l] shl (15 - l); limit[l] = up; p += c[l] }
        for (i in 0 until n) { val l = len[o + i].toInt(); if (l > 0) num[at[l]++] = i }
        for (k in 0 until 1024) { val v = k shl 5; var l = 1; while (l <= 10 && v >= limit[l]) l++; if (l <= 10) { fastLen[k] = l.toByte(); fast[k] = value(v, l).toShort() } else fastLen[k] = 0 }
    }
    private fun value(v: Int, l: Int): Int { val i = first[l] + ((v - limit[l - 1]) ushr (15 - l)); return if (i in num.indices) num[i] else 0 }
    fun next(b: Bitos): Int {
        val v = b.peek15(); val k = v ushr 5; val f = fastLen[k].toInt()
        if (f > 0) { b.skip(f); return fast[k].toInt() }
        var l = 11; while (l < 15 && v >= limit[l]) l++
        b.skip(l); return value(v, l)
    }
}
private class Bitos(val s: Bytes) {
    private var hold = 0L; var have = 0; private var over = 0
    var used = 0L
    // Passar um pouco do fim é normal (a leitura é adiantada); passar muito é arquivo cortado.
    private fun more() { while (have <= 48) { val v = s.read(); if (v < 0 && ++over > 64) throw EOFException("O arquivo está incompleto"); hold = (hold shl 8) or maxOf(0, v).toLong(); have += 8 } }
    fun peek15(): Int { if (have < 15) more(); return (hold ushr (have - 15)).toInt() and 0x7FFF }
    fun skip(n: Int) { have -= n; used += n }
    fun get(n: Int): Int { if (n == 0) return 0; if (have < n) more(); have -= n; used += n; return (hold ushr have).toInt() and (if (n == 32) -1 else (1 shl n) - 1) }
    fun align() { val k = ((8 - (used and 7)) and 7).toInt(); if (k > 0) get(k) }
}

/** A janela do RAR: segura o fim até os filtros daquele trecho poderem ser aplicados. */
private class Saida(size: Int) {
    val b = Janela.memory(size); private val mask = size - 1; private val room = minOf(1 shl 20, size / 4)
    var pos = 0L; private var sent = 0L; private var base = 0L; private var end = 0L
    private var out: OutputStream? = null; val filters = ArrayDeque<Trecho>()
    class Trecho(val at: Long, val len: Int, val kind: Int, val channels: Int)
    fun begin(o: OutputStream, size: Long) { out = o; base = pos; sent = pos; end = pos + size; filters.clear() }
    fun put(v: Int) { b[pos.toInt() and mask] = v.toByte(); pos++; if (pos - sent >= room) flush(false) }
    fun copy(d: Long, len: Int) {
        if (d > pos || d > b.size || d <= 0) bad()
        var k = len; var p = pos.toInt() and mask; var q = (pos - d).toInt() and mask
        if (p + len < b.size && q + len < b.size) { if (d >= len) System.arraycopy(b, q, b, p, len) else while (k-- > 0) b[p++] = b[q++] }
        else while (k-- > 0) { b[p] = b[q]; p = (p + 1) and mask; q = (q + 1) and mask }
        pos += len; if (pos - sent >= room) flush(false)
    }
    private fun raw(to: Long) { while (sent < to) { val p = sent.toInt() and mask; val n = minOf(to - sent, (b.size - p).toLong()).toInt(); send(b, p, n, sent); sent += n } }
    private fun send(d: ByteArray, o: Int, n: Int, at: Long) { val k = minOf(n.toLong(), end - at).toInt(); if (k > 0) out!!.write(d, o, k) }
    fun flush(last: Boolean) {
        while (true) {
            val f = filters.firstOrNull() ?: break
            if (f.at > pos) break
            raw(maxOf(sent, f.at))
            if (f.at + f.len > pos) { if (last) break; if (pos - sent > b.size - 8192) bad(); return }
            var d = ByteArray(f.len) { b[(f.at + it).toInt() and mask] }
            // Dois filtros no mesmo trecho: um depois do outro.
            while (filters.firstOrNull()?.let { it.at == f.at && it.len == f.len } == true) { val x = filters.removeFirst(); d = fix(d, x, f.at - base) }
            send(d, 0, d.size, f.at); sent = f.at + f.len
        }
        raw(pos)
    }
    private fun fix(d: ByteArray, f: Trecho, from: Long): ByteArray {
        fun g(i: Int) = d[i].toInt() and 255
        when (f.kind) {
            0 -> { val r = ByteArray(d.size); var s = 0; for (c in 0 until f.channels) { var v = 0; var i = c; while (i < d.size) { v -= d[s++]; r[i] = v.toByte(); i += f.channels } }; return r }
            1, 2 -> { var i = 0; val size = 0x1000000
                while (i + 4 < d.size) { val c = g(i++); if (c == 0xE8 || (c == 0xE9 && f.kind == 2)) {
                    val o = ((i + from) % size).toInt(); val a = g(i) or (g(i + 1) shl 8) or (g(i + 2) shl 16) or (g(i + 3) shl 24)
                    val v = if (a < 0) { if (a + o >= 0) a + size else a } else if (a - size < 0) a - o else a
                    for (k in 0..3) d[i + k] = (v shr (8 * k)).toByte(); i += 4 } } }
            3 -> { var i = 0; while (i + 3 < d.size) { if (g(i + 3) == 0xEB) { val v = (g(i) or (g(i + 1) shl 8) or (g(i + 2) shl 16)) - ((from + i) / 4).toInt(); for (k in 0..2) d[i + k] = (v shr (8 * k)).toByte() }; i += 4 } }
            else -> throw IOException("Este RAR usa um filtro antigo que o Órbita não conhece")
        }
        return d
    }
}

private fun lengths(b: Bitos, bc: Codigo) {
    val l = ByteArray(20); var i = 0
    while (i < 20) { val n = b.get(4); if (n == 15) { var z = b.get(4); if (z == 0) l[i++] = 15 else { z += 2; while (z-- > 0 && i < 20) l[i++] = 0 } } else l[i++] = n.toByte() }
    bc.make(l, 0, 20)
}

/** Descompacta RAR 5 e 7. */
class Rar5(dict: Long) {
    private val w: Saida; private val old = LongArray(4); private var lastLen = 0; private var ready = false
    private val ld = Codigo(); private val dd = Codigo(); private val ldd = Codigo(); private val rd = Codigo(); private val bc = Codigo()
    init { var n = 1L shl 23; while (n < dict) n = n shl 1; if (n > 1L shl 30) throw IOException("Este arquivo pede mais memória do que o aparelho tem"); w = Saida(n.toInt()) }
    fun run(raw: InputStream, out: OutputStream, size: Long, solid: Boolean, v7: Boolean) {
        val b = Bitos(Bytes(raw)); if (!solid) { old.fill(0); lastLen = 0; ready = false; w.pos = 0 }
        w.begin(out, size)
        val stop = w.pos + size; val dc = if (v7) 80 else 64
        var limit = 0L; var final = false
        fun block(): Boolean {
            b.align(); val f = b.get(8); val n = ((f shr 3) and 3) + 1; if (n == 4) bad()
            val sum = b.get(8); var s = 0; for (k in 0 until n) s = s or (b.get(8) shl (8 * k))
            if ((0x5A xor f xor s xor (s shr 8) xor (s shr 16)) and 255 != sum) bad()
            limit = b.used + (s - 1).toLong() * 8 + (f and 7) + 1; final = f and 0x40 != 0
            if (f and 0x80 != 0) {
                lengths(b, bc); val t = ByteArray(306 + dc + 16 + 44); var i = 0
                while (i < t.size) { val x = bc.next(b)
                    if (x < 16) t[i++] = x.toByte()
                    else { var c = if (x and 1 == 0) b.get(3) + 3 else b.get(7) + 11; val v = if (x < 18) { if (i == 0) bad(); t[i - 1] } else 0; while (c-- > 0 && i < t.size) t[i++] = v } }
                ld.make(t, 0, 306); dd.make(t, 306, dc); ldd.make(t, 306 + dc, 16); rd.make(t, 322 + dc, 44); ready = true
            } else if (!ready) bad()
            return true
        }
        fun len(s: Int): Int = if (s < 8) 2 + s else { val k = s / 4 - 1; 2 + ((4 or (s and 3)) shl k) + b.get(k) }
        fun num(): Int { val n = b.get(2) + 1; var v = 0; for (k in 0 until n) v = v or (b.get(8) shl (8 * k)); return v }
        if (size > 0) block()
        while (w.pos < stop) {
            if (b.used >= limit) { if (final) break; block(); continue }
            val s = ld.next(b)
            if (s < 256) { w.put(s); continue }
            if (s >= 262) {
                var l = len(s - 262); val ds = dd.next(b); var d = 1L
                if (ds < 4) d += ds else {
                    val k = ds / 2 - 1; d += (2L or (ds and 1).toLong()) shl k
                    if (k >= 4) { if (k > 4) d += (if (k - 4 > 24) (b.get(k - 28).toLong() shl 24) or b.get(24).toLong() else b.get(k - 4).toLong()) shl 4; d += ldd.next(b) } else d += b.get(k)
                }
                if (d > 0x100) { l++; if (d > 0x2000) { l++; if (d > 0x40000) l++ } }
                old[3] = old[2]; old[2] = old[1]; old[1] = old[0]; old[0] = d; lastLen = l; w.copy(d, l); continue
            }
            if (s == 256) {
                val at = w.pos + (num().toLong() and 0xFFFFFFFFL); val n = num(); val k = b.get(3); val c = if (k == 0) b.get(5) + 1 else 0
                if (n !in 0..0x400000 || k > 3) bad(); if (n > 0) w.filters.addLast(Saida.Trecho(at, n, k, c)); continue
            }
            if (s == 257) { if (lastLen != 0) w.copy(old[0], lastLen); continue }
            val k = s - 258; val d = old[k]; for (i in k downTo 1) old[i] = old[i - 1]; old[0] = d
            lastLen = len(rd.next(b)); w.copy(d, lastLen)
        }
        w.flush(true)
    }
}

/** Descompacta o RAR antigo (versões 3 e 4). O modo de texto (PPM) fica de fora. */
class Rar4(dict: Int) {
    private val w: Saida; private val old = LongArray(4); private var lastLen = 0; private var ready = false; private var low = 0; private var lowRep = 0
    private val table = ByteArray(404); private val ld = Codigo(); private val dd = Codigo(); private val ldd = Codigo(); private val rd = Codigo(); private val bc = Codigo()
    private val kinds = ArrayList<Int>(); private val sizes = ArrayList<Int>(); private var lastKind = 0
    init { var n = 1 shl 23; while (n < dict) n = n shl 1; w = Saida(n) }
    private companion object {
        val LEN = intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 10, 12, 14, 16, 20, 24, 28, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224)
        val LB = IntArray(28) { if (it < 8) 0 else (it - 4) / 4 }
        val SD = intArrayOf(0, 4, 8, 16, 32, 64, 128, 192); val SB = intArrayOf(2, 2, 3, 4, 5, 6, 6, 6)
        val DB = IntArray(60); val DD = IntArray(60)
        init { var d = 0; var s = 0; intArrayOf(4, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 14, 0, 12).forEachIndexed { b, n -> repeat(n) { DB[s] = b; DD[s++] = d; d += 1 shl b } } }
    }
    private fun tables(b: Bitos) {
        b.align()
        if (b.get(1) == 1) throw IOException("Este RAR antigo usa um modo de texto que o Órbita não conhece")
        low = 0; lowRep = 0; if (b.get(1) == 0) table.fill(0)
        lengths(b, bc); var i = 0
        while (i < 404) { val x = bc.next(b)
            if (x < 16) { table[i] = ((x + table[i]) and 15).toByte(); i++ }
            else { var c = if (x and 1 == 0) b.get(3) + 3 else b.get(7) + 11; val v = if (x < 18) { if (i == 0) bad(); table[i - 1] } else 0; while (c-- > 0 && i < 404) table[i++] = v } }
        ld.make(table, 0, 299); dd.make(table, 299, 60); ldd.make(table, 359, 17); rd.make(table, 376, 28); ready = true
    }
    private fun data(b: Bitos): Int = when (b.get(2)) { 0 -> b.get(4); 1 -> { val v = b.get(8); if (v < 16) (0xFFFFFF00.toInt() or (v shl 4) or b.get(4)) else v }; 2 -> b.get(16); else -> b.get(32) }
    private fun filter(b: Bitos) {
        val f = b.get(8); var n = (f and 7) + 1; if (n == 7) n = b.get(8) + 7 else if (n == 8) n = b.get(16)
        val c = Bitos(Bytes(ByteArray(n) { b.get(8).toByte() }.inputStream()))
        val k = if (f and 0x80 != 0) { val v = data(c); if (v == 0) { kinds.clear(); sizes.clear(); 0 } else v - 1 } else lastKind
        if (k !in 0..kinds.size) bad(); lastKind = k
        var at = data(c); if (f and 0x40 != 0) at += 258
        val len = if (f and 0x20 != 0) data(c) else sizes.getOrElse(k) { 0 }
        val r = IntArray(7); if (f and 0x10 != 0) { val m = c.get(7); for (i in 0..6) if (m shr i and 1 == 1) r[i] = data(c) }
        if (k == kinds.size) {
            val code = ByteArray(data(c).also { if (it !in 1..0xFFFF) bad() }) { c.get(8).toByte() }
            val crc = java.util.zip.CRC32().apply { update(code) }.value
            kinds += when (crc) { 0xad576887L -> 1; 0x3cd7e57eL -> 2; 0x0e06077dL -> 0; else -> 99 }; sizes += len
        } else sizes[k] = len
        if (len !in 0..0x400000) bad()
        if (len > 0) w.filters.addLast(Saida.Trecho(w.pos + at, len, kinds[k], maxOf(1, r[0])))
    }
    fun run(raw: InputStream, out: OutputStream, size: Long, solid: Boolean) {
        val b = Bitos(Bytes(raw))
        if (!solid) { old.fill(0); lastLen = 0; ready = false; w.pos = 0; table.fill(0); kinds.clear(); sizes.clear(); lastKind = 0 }
        w.begin(out, size); val stop = w.pos + size
        if (size > 0 && !ready) tables(b)
        while (w.pos < stop) {
            val s = ld.next(b)
            if (s < 256) { w.put(s); continue }
            if (s >= 271) {
                var l = LEN[s - 271] + 3 + b.get(LB[s - 271]); val k = dd.next(b); var d = DD[k] + 1; val n = DB[k]
                if (k > 9) { if (n > 4) d += b.get(n - 4) shl 4
                    if (lowRep > 0) { lowRep--; d += low } else { val x = ldd.next(b); if (x == 16) { lowRep = 15; d += low } else { d += x; low = x } } } else d += b.get(n)
                if (d >= 0x2000) { l++; if (d >= 0x40000) l++ }
                push(d.toLong()); lastLen = l; w.copy(d.toLong(), l); continue
            }
            if (s == 256) { if (b.get(1) == 1) tables(b) else { ready = b.get(1) == 0; break }; continue }
            if (s == 257) { filter(b); continue }
            if (s == 258) { if (lastLen != 0) w.copy(old[0], lastLen); continue }
            if (s < 263) { val k = s - 259; val d = old[k]; for (i in k downTo 1) old[i] = old[i - 1]; old[0] = d; val x = rd.next(b); lastLen = LEN[x] + 2 + b.get(LB[x]); w.copy(d, lastLen); continue }
            val d = SD[s - 263] + 1L + b.get(SB[s - 263]); push(d); lastLen = 2; w.copy(d, 2)
        }
        w.flush(true)
    }
    private fun push(d: Long) { old[3] = old[2]; old[2] = old[1]; old[1] = old[0]; old[0] = d }
}
