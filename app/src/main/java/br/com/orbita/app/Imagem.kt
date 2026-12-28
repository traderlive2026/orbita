package br.com.orbita.app

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/** Uma imagem já decodificada: um inteiro por ponto, em ARGB. [turn]: quantos graus girar para ficar em pé. */
class Quadro(val w: Int, val h: Int, val px: IntArray, val turn: Int = 0)

/** Os formatos de imagem que o Android não conhece: TIFF, Photoshop, TGA, PBM/PGM/PPM, PCX, ICNS e a foto que as câmeras guardam dentro do RAW. */
object Imagem {
    val RAW = setOf("dng", "cr2", "cr3", "nef", "nrw", "arw", "sr2", "orf", "rw2", "pef", "srw", "raf", "3fr", "erf", "kdc", "mrw", "x3f")
    private val OWN = setOf("tif", "tiff", "psd", "psb", "tga", "ppm", "pgm", "pbm", "pnm", "pcx", "icns")
    val NAMES = setOf("jpg", "jpeg", "jpe", "jfif", "png", "apng", "gif", "webp", "heic", "heif", "avif", "bmp", "dib", "ico", "cur", "wbmp") + OWN + RAW
    fun own(name: String) = name.substringAfterLast('.', "").lowercase().let { it in OWN || it in RAW }

    /** Monta a imagem linha a linha, já reduzindo quando ela é grande demais para a memória (média dos pontos, sem serrilhado). */
    private class Tela(val w: Int, val h: Int, max: Int) {
        val s: Int; val ow: Int; val oh: Int; val px: IntArray; private val sum: IntArray; private var cur = -1; private var n = 0
        init { if (w <= 0 || h <= 0 || w > 200_000 || h > 200_000) throw IOException("Imagem com defeito"); var k = 1; while (maxOf(w, h) / (k * 2) >= max) k *= 2; while ((w / k).toLong() * (h / k) > 16_000_000) k *= 2; s = k; ow = (w + s - 1) / s; oh = (h + s - 1) / s; px = IntArray(ow * oh); sum = IntArray(if (s > 1) ow * 5 else 0) }
        fun row(y: Int, l: IntArray) { if (y !in 0 until h) return; if (s == 1) { System.arraycopy(l, 0, px, y * w, w); return }; val g = y / s; if (g != cur) { flush(); cur = g }
            for (x in 0 until w) { val c = l[x]; val i = x / s * 5; sum[i] += c ushr 24; sum[i + 1] += c shr 16 and 255; sum[i + 2] += c shr 8 and 255; sum[i + 3] += c and 255; sum[i + 4]++ } }
        private fun flush() { if (cur < 0) return; for (x in 0 until ow) { val i = x * 5; val k = maxOf(1, sum[i + 4]); px[cur * ow + x] = (sum[i] / k shl 24) or (sum[i + 1] / k shl 16) or (sum[i + 2] / k shl 8) or (sum[i + 3] / k) }; sum.fill(0) }
        fun done(turn: Int = 0): Quadro { if (s > 1) flush(); return Quadro(ow, oh, px, turn) }
    }
    private const val FULL = 0xFF shl 24
    private fun rgb(r: Int, g: Int, b: Int) = FULL or (r shl 16) or (g shl 8) or b
    private fun ByteBuffer.u(i: Int) = get(i).toInt() and 255
    private fun ByteBuffer.s(i: Int) = getShort(i).toInt() and 65535
    private fun ByteBuffer.cut(at: Int, n: Int): ByteArray { if (at < 0 || n < 0 || at > capacity()) throw IOException("Imagem com defeito"); val o = ByteArray(minOf(n, capacity() - at)); val d = duplicate(); d.position(at); d.get(o); return o }

    /** [jpeg]: quem sabe abrir um JPEG (o próprio Android). [page]: a página de um TIFF com várias. */
    fun open(f: File, size: Int, page: Int = 0, jpeg: (ByteArray) -> Quadro?): Quadro? {
        if (f.length() !in 12..Int.MAX_VALUE.toLong()) return null; val e = f.name.substringAfterLast('.', "").lowercase()
        java.io.RandomAccessFile(File(f.path), "r").use { r -> val b = r.channel.map(FileChannel.MapMode.READ_ONLY, 0, r.length()); val a = b.u(0); val c = b.u(1)
            try { return when {
                e in RAW -> inside(b)?.let { jpeg(it) }
                a == 0x49 && c == 0x49 && b.u(2) == 42 || a == 0x4D && c == 0x4D && b.u(3) == 42 -> Tiff(b).page(page, size, jpeg)
                b.getInt(0) == 0x38425053 -> psd(b, size)
                a == 'P'.code && c in '1'.code..'6'.code -> pnm(b, size)
                b.getInt(0) == 0x69636E73 -> inside(b)?.let { jpeg(it) }
                a == 10 && b.u(2) == 1 && e == "pcx" -> pcx(b, size)
                e == "tga" -> tga(b, size)
                else -> null
            } } catch (x: IndexOutOfBoundsException) { throw IOException("Imagem com defeito") } }
    }
    fun pages(f: File): Int = runCatching { java.io.RandomAccessFile(File(f.path), "r").use { r -> Tiff(r.channel.map(FileChannel.MapMode.READ_ONLY, 0, r.length())).pages.size } }.getOrDefault(1).coerceAtLeast(1)

    /** A maior foto JPEG ou PNG guardada dentro do arquivo. É a prévia que a própria câmera gravou, em geral do tamanho da foto. */
    fun inside(b: ByteBuffer): ByteArray? { var best = -1; var area = 0L; var i = 0; val n = b.capacity(); var tries = 0
        while (i < n - 24 && tries < 4000) { val c = b.get(i)
            if (c == 0xFF.toByte() && b.get(i + 1) == 0xD8.toByte() && b.get(i + 2) == 0xFF.toByte()) { tries++; val a = measure(b, i); if (a > area) { area = a; best = i } }
            else if (c == 0x89.toByte() && b.get(i + 1).toInt() == 0x50 && b.get(i + 2).toInt() == 0x4E && b.get(i + 3).toInt() == 0x47) { val a = b.getInt(i + 16).toLong() * b.getInt(i + 20); if (a > area) { area = a; best = i } }
            i++ }
        return if (best < 0) null else b.cut(best, n - best) }
    /** Tamanho de um JPEG comum; zero quando é o tipo sem perda, que só a câmera usa. */
    private fun measure(b: ByteBuffer, at: Int): Long { var p = at + 2; var g = 0; while (p + 9 < b.capacity() && g++ < 200) { if (b.u(p) != 0xFF) return 0; val m = b.u(p + 1); if (m == 0xFF) { p++; continue }; if (m == 0xC0 || m == 0xC1 || m == 0xC2) return b.s(p + 5).toLong() * b.s(p + 7); if (m in 0xC3..0xCF && m != 0xC4 && m != 0xC8 && m != 0xCC || m == 0xDA || m == 0xD9) return 0; p += 2 + b.s(p + 2) }; return 0 }

    private fun psd(b: ByteBuffer, size: Int): Quadro { val big = b.s(4) == 2; val ch = b.s(12); val h = b.getInt(14); val w = b.getInt(18); val depth = b.s(22); val mode = b.s(24); var p = 26; val pal = if (mode == 2) p + 4 else -1; p += 4 + b.getInt(p); p += 4 + b.getInt(p); p += if (big) 8 + b.getLong(p).toInt() else 4 + b.getInt(p)
        val how = b.s(p); p += 2; if (how > 1 || depth !in intArrayOf(1, 8, 16)) throw IOException("Este tipo de Photoshop ainda não abre"); val t = Tela(w, h, size); val line = (w * depth + 7) / 8; val use = minOf(ch, if (mode == 4) 5 else if (mode == 1 || mode == 8 || mode == 2 || mode == 0) 1 else 4)
        val at = if (how == 1) { val z = if (big) 4 else 2; var q = p + ch * h * z; IntArray(ch * h) { i -> val n = if (big) b.getInt(p + i * 4) else b.s(p + i * 2); q.also { q += n } } } else null
        val rows = Array(use) { ByteArray(line) }; val o = IntArray(w); val st = if (depth == 16) 2 else 1
        for (y in 0 until h) { for (c in 0 until use) { val r = rows[c]; if (at == null) { val d = b.duplicate(); d.position(p + (c * h + y) * line); d.get(r) } else { var q = at[c * h + y]; var x = 0; while (x < line) { val k = b.get(q++).toInt(); if (k >= 0) { for (i in 0..k) { if (x < line) r[x++] = b.get(q); q++ } } else if (k != -128) { val v = b.get(q++); for (i in 0..-k) if (x < line) r[x++] = v } } } }
            fun v(c: Int, x: Int) = rows[c][x * st].toInt() and 255
            for (x in 0 until w) o[x] = when { mode == 0 -> if (rows[0][x shr 3].toInt() shr (7 - (x and 7)) and 1 == 1) FULL else -1; mode == 2 -> { val i = v(0, x); rgb(b.u(pal + i), b.u(pal + 256 + i), b.u(pal + 512 + i)) }; mode == 4 && use >= 4 -> { val k = v(3, x); rgb(v(0, x) * k / 255, v(1, x) * k / 255, v(2, x) * k / 255) }
                use < 3 -> v(0, x).let { rgb(it, it, it) }; else -> (if (use > 3) v(3, x) shl 24 else FULL) or (v(0, x) shl 16) or (v(1, x) shl 8) or v(2, x) }; t.row(y, o) }
        return t.done() }

    private fun pnm(b: ByteBuffer, size: Int): Quadro { val k = b.u(1) - '0'.code; var p = 2; fun num(): Int { while (true) { val c = b.u(p); if (c == '#'.code) { while (b.u(p) != 10) p++ } else if (c in 48..57) break else p++ }; var v = 0; while (p < b.capacity() && b.u(p) in 48..57) v = v * 10 + b.u(p++) - 48; return v }
        val w = num(); val h = num(); val max = if (k == 1 || k == 4) 1 else maxOf(1, num()); if (k > 3) p++; val t = Tela(w, h, size); val o = IntArray(w); val wide = max > 255; fun v(): Int { val x = if (k < 4) num() else if (wide) { p += 2; b.s(p - 2) } else b.u(p++); return minOf(255, x * 255 / max) }
        fun bit(): Int { while (b.u(p) !in 48..49) p++; return b.u(p++) - 48 }
        for (y in 0 until h) { when (k) { 1 -> for (x in 0 until w) o[x] = if (bit() == 1) FULL else -1; 4 -> { for (x in 0 until w) o[x] = if (b.u(p + (x shr 3)) shr (7 - (x and 7)) and 1 == 1) FULL else -1; p += (w + 7) / 8 }; 2, 5 -> for (x in 0 until w) o[x] = v().let { rgb(it, it, it) }; else -> for (x in 0 until w) { val r = v(); val g = v(); o[x] = rgb(r, g, v()) } }; t.row(y, o) }
        return t.done() }

    private fun tga(b0: ByteBuffer, size: Int): Quadro { val b = b0.duplicate().order(ByteOrder.LITTLE_ENDIAN); val kind = b.u(2); val w = b.s(12); val h = b.s(14); val bpp = b.u(16); val d = b.u(17); val cn = b.s(5); val cb = b.u(7); var p = 18 + b.u(0); if (kind and 7 !in 1..3 || kind and 0xF0 != 0 || bpp !in intArrayOf(8, 15, 16, 24, 32)) throw IOException("Imagem com defeito")
        fun color(at: Int, n: Int): Int = when (n) { 8 -> b.u(at).let { rgb(it, it, it) }; 15, 16 -> { val v = b.s(at); rgb((v shr 10 and 31) * 255 / 31, (v shr 5 and 31) * 255 / 31, (v and 31) * 255 / 31) }; 24 -> rgb(b.u(at + 2), b.u(at + 1), b.u(at)); else -> (if (d and 15 == 0) 255 else b.u(at + 3)) shl 24 or (b.u(at + 2) shl 16) or (b.u(at + 1) shl 8) or b.u(at) }
        val pal = if (b.u(1) == 1) IntArray(cn) { color(p + it * ((cb + 7) / 8), cb) }.also { p += cn * ((cb + 7) / 8) } else null; val z = (bpp + 7) / 8; val first = b.s(3); fun one(at: Int) = if (kind and 7 == 1 && pal != null) pal.getOrElse(b.u(at) - first) { FULL } else color(at, bpp)
        val t = Tela(w, h, size); val o = IntArray(w); var run = 0; var raw = false; var v = 0; for (j in 0 until h) { for (i in 0 until w) { if (kind < 8) { v = one(p); p += z } else { if (run == 0) { val c = b.u(p++); run = (c and 127) + 1; raw = c < 128; if (!raw) { v = one(p); p += z } }; if (raw) { v = one(p); p += z }; run-- }; o[if (d and 16 != 0) w - 1 - i else i] = v }; t.row(if (d and 32 != 0) j else h - 1 - j, o) }
        return t.done() }

    private fun pcx(b0: ByteBuffer, size: Int): Quadro { val b = b0.duplicate().order(ByteOrder.LITTLE_ENDIAN); val bits = b.u(3); val w = b.s(8) - b.s(4) + 1; val h = b.s(10) - b.s(6) + 1; val pl = b.u(65); val bl = b.s(66); var p = 128; val t = Tela(w, h, size); val l = ByteArray(bl * pl); val o = IntArray(w); val end = b.capacity() - 768; val pal = if (bits == 8 && pl == 1 && end > 128) end else 16
        var n = 0; var v: Byte = 0; for (y in 0 until h) { for (i in l.indices) { if (n == 0) { val c = b.u(p++); if (c >= 0xC0) { n = c and 63; v = b.get(p++) } else { n = 1; v = c.toByte() } }; l[i] = v; n-- }
            for (x in 0 until w) o[x] = if (bits == 8 && pl >= 3) rgb(l[x].toInt() and 255, l[bl + x].toInt() and 255, l[bl * 2 + x].toInt() and 255) else { var i = 0; if (bits == 8) i = l[x].toInt() and 255 else for (k in 0 until pl) i = i or ((l[k * bl + x * bits / 8].toInt() and 255 shr (8 - bits - x * bits % 8) and ((1 shl bits) - 1)) shl (k * bits)); if (bits == 1 && pl == 1) (if (i == 1) -1 else FULL) else rgb(b.u(pal + i * 3), b.u(pal + i * 3 + 1), b.u(pal + i * 3 + 2)) }; t.row(y, o) }
        return t.done() }

    /** TIFF: digitalizações, fax e fotos de gráfica. */
    private class Tiff(b0: ByteBuffer) {
        private val b: ByteBuffer = b0.duplicate().order(if (b0.u(0) == 0x49) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN)
        val pages = ArrayList<Map<Int, LongArray>>()
        init { var p = b.getInt(4); val seen = HashSet<Int>(); while (p > 0 && p < b.capacity() - 2 && seen.add(p) && pages.size < 2000) { val m = ifd(p); if (256 in m && (m[254]?.get(0) ?: 0) and 1 == 0L || pages.isEmpty()) pages += m; p = b.getInt(p + 2 + b.s(p) * 12) } }
        private fun ifd(p: Int): Map<Int, LongArray> { val m = HashMap<Int, LongArray>(); for (i in 0 until b.s(p)) { val q = p + 2 + i * 12; val ty = b.s(q + 2); val n = b.getInt(q + 4); val z = when (ty) { 1, 2, 6, 7 -> 1; 3, 8 -> 2; 4, 9, 11 -> 4; else -> 8 }; if (n <= 0 || n > 10_000_000) continue; val at = if (n.toLong() * z <= 4) q + 8 else b.getInt(q + 8); if (at < 0 || at + n.toLong() * z > b.capacity()) continue; m[b.s(q)] = LongArray(n) { k -> when (z) { 1 -> b.u(at + k).toLong(); 2 -> b.s(at + k * 2).toLong(); 4 -> b.getInt(at + k * 4).toLong() and 0xFFFFFFFFL; else -> b.getInt(at + k * 8).toLong() } } }; return m }
        fun page(i: Int, size: Int, jpeg: (ByteArray) -> Quadro?): Quadro {
            val d = pages.getOrNull(i) ?: throw IOException("Imagem com defeito"); fun g(t: Int, x: Long) = (d[t]?.get(0) ?: x).toInt()
            val w = g(256, 0); val h = g(257, 0); val how = g(259, 1); val ph = g(262, 1); val spp = g(277, 1); val bps = g(258, 1); val pred = g(317, 1); val split = g(284, 1) == 2 && spp > 1; val fill = g(266, 1); val turn = when (g(274, 1)) { 3 -> 180; 6 -> 90; 8 -> 270; else -> 0 }
            if (how == 6) { val at = g(513, -1); if (at < 0) throw IOException("Este tipo de TIFF ainda não abre"); return jpeg(b.cut(at, g(514, (b.capacity() - at).toLong()))) ?: throw IOException("Imagem com defeito") }
            val t = Tela(w, h, size); val tiled = 322 in d; val bw = if (tiled) g(322, 0) else w; val bh = if (tiled) g(323, 0) else minOf(h, g(278, h.toLong()).let { if (it <= 0) h else it }); if (bw <= 0 || bh <= 0) throw IOException("Imagem com defeito")
            val at = d[if (tiled) 324 else 273] ?: throw IOException("Imagem com defeito"); val len = d[if (tiled) 325 else 279]; val across = (w + bw - 1) / bw; val down = (h + bh - 1) / bh; val n = if (split) 1 else spp; val line = (bw * n * bps + 7) / 8; val cmap = d[320]; val alpha = if (spp > (if (ph == 5) 4 else if (ph == 2 || ph == 6) 3 else 1)) (d[338]?.get(0) ?: 0).toInt() else 0
            if (bps !in intArrayOf(1, 2, 4, 8, 16)) throw IOException("Este tipo de TIFF ainda não abre")
            val rows = Array(bh) { IntArray(across * bw) }
            for (r in 0 until down) { val tall = minOf(bh, h - r * bh)
                for (c in 0 until across) { val k = r * across + c; fun raw(x: Int): ByteArray { val o = at.getOrElse(x) { throw IOException("Imagem com defeito") }.toInt(); return b.cut(o, len?.getOrNull(x)?.toInt()?.takeIf { it > 0 } ?: (b.capacity() - o)) }
                    if (how == 7) { val tab = d[347]?.let { l -> ByteArray(l.size) { l[it].toByte() } }; val z = raw(k); val o = ByteArrayOutputStream(); o.write(0xFF); o.write(0xD8); if (ph == 2) o.write(byteArrayOf(-1, 0xEE.toByte(), 0, 14, 65, 100, 111, 98, 101, 0, 100, 0, 0, 0, 0, 0)); if (tab != null && tab.size > 4) o.write(tab, 2, tab.size - 4); o.write(z, 2, z.size - 2)
                        val q = jpeg(o.toByteArray()) ?: throw IOException("Imagem com defeito"); for (y in 0 until minOf(tall, q.h)) System.arraycopy(q.px, y * q.w, rows[y], c * bw, minOf(q.w, bw)); continue }
                    val parts = Array(if (split) spp else 1) { s -> val z = raw(k + s * across * down); val real = if (tiled) bh else tall; val o = plain(z, how, line * real, bw, real, fill, g(292, 0), ph); undo(o, pred, n, bps, bw, line, real); o }
                    val st = if (bps == 16) 2 else 1; val hi = if (bps == 16 && b.order() == ByteOrder.LITTLE_ENDIAN) 1 else 0
                    for (y in 0 until tall) { val o = rows[y]; val base = y * line; fun v(x: Int, s: Int): Int = if (bps >= 8) (if (split) parts[s][base + x * st + hi] else parts[0][base + (x * spp + s) * st + hi]).toInt() and 255 else { val q = (if (split) x else x * spp + s) * bps; parts[if (split) s else 0][base + (q shr 3)].toInt() and 255 shr (8 - bps - (q and 7)) and ((1 shl bps) - 1) }
                        val top = if (bps >= 8) 255 else (1 shl bps) - 1
                        for (x in 0 until bw) { var p = when (ph) { 0 -> (255 - v(x, 0) * 255 / top).let { rgb(it, it, it) }; 3 -> { val i2 = v(x, 0); val m = 1 shl minOf(bps, 8); if (cmap == null || cmap.size < m * 3) rgb(i2, i2, i2) else rgb(cmap[i2].toInt() shr 8, cmap[m + i2].toInt() shr 8, cmap[m * 2 + i2].toInt() shr 8) }
                            5 -> { val q = 255 - v(x, 3); rgb((255 - v(x, 0)) * q / 255, (255 - v(x, 1)) * q / 255, (255 - v(x, 2)) * q / 255) }; 2 -> rgb(v(x, 0) * 255 / top, v(x, 1) * 255 / top, v(x, 2) * 255 / top); 6 -> { val yy = v(x, 0); val cb = v(x, 1) - 128; val cr = v(x, 2) - 128; rgb((yy + 1.402 * cr).toInt().coerceIn(0, 255), (yy - .344 * cb - .714 * cr).toInt().coerceIn(0, 255), (yy + 1.772 * cb).toInt().coerceIn(0, 255)) }; else -> (v(x, 0) * 255 / top).let { rgb(it, it, it) } }
                            if (alpha != 0) { val q = v(x, spp - 1); if (alpha == 1 && q in 1..254) { fun k2(z: Int) = minOf(255, (p shr z and 255) * 255 / q) shl z
            p = k2(16) or k2(8) or k2(0) }; p = p and 0xFFFFFF or (q shl 24) }; o[c * bw + x] = p } } }
                for (y in 0 until tall) t.row(r * bh + y, rows[y]) }
            return t.done(turn)
        }
        private fun undo(o: ByteArray, pred: Int, n: Int, bps: Int, w: Int, line: Int, h: Int) { if (pred != 2) return; for (y in 0 until h) { val a = y * line; if (bps == 8) for (x in n until w * n) o[a + x] = (o[a + x] + o[a + x - n]).toByte() else if (bps == 16) { val lo = if (b.order() == ByteOrder.LITTLE_ENDIAN) 0 else 1; for (x in n until w * n) { val i = a + x * 2; val j = i - n * 2; val v = (o[i + lo].toInt() and 255) + (o[i + 1 - lo].toInt() and 255 shl 8) + (o[j + lo].toInt() and 255) + (o[j + 1 - lo].toInt() and 255 shl 8); o[i + lo] = v.toByte(); o[i + 1 - lo] = (v shr 8).toByte() } } } }
        private fun plain(z: ByteArray, how: Int, n: Int, w: Int, h: Int, fill: Int, opt: Int, ph: Int): ByteArray { val o = if (how == 1 && z.size >= n) return z else ByteArray(n); when (how) { 1 -> System.arraycopy(z, 0, o, 0, z.size)
            8, 32946 -> { val i = java.util.zip.Inflater(); i.setInput(z); var p = 0; try { while (p < n) { val k = i.inflate(o, p, n - p); if (k <= 0) break; p += k } } catch (e: java.util.zip.DataFormatException) { if (p == 0) throw IOException("Imagem com defeito") } finally { i.end() } }
            32773 -> { var p = 0; var i = 0; while (i < z.size && p < n) { val k = z[i++].toInt(); if (k >= 0) { val c = minOf(k + 1, n - p, z.size - i); System.arraycopy(z, i, o, p, c); p += c; i += k + 1 } else if (k != -128) { if (i >= z.size) break; val v = z[i++]; for (j in 0..-k) if (p < n) o[p++] = v } } }
            5 -> lzw(z, o); 2, 3, 4 -> { if (fill == 2) for (i in z.indices) z[i] = (Integer.reverse(z[i].toInt()) ushr 24).toByte(); Fax(z, o, w, h, how, opt).run() }
            else -> throw IOException("Este tipo de TIFF ainda não abre") }; return o }
        private fun lzw(z: ByteArray, o: ByteArray) { val pre = IntArray(4096); val ch = ByteArray(4096); val size = IntArray(4096); for (i in 0..255) { ch[i] = i.toByte(); size[i] = 1 }; var next = 258; var bits = 9; var hold = 0; var have = 0; var old = -1; var p = 0; var i = 0
            while (p < o.size) { while (have < bits) { if (i >= z.size) return; hold = (hold shl 8) or (z[i++].toInt() and 255); have += 8 }; val c = hold ushr (have - bits) and ((1 shl bits) - 1); have -= bits; hold = hold and ((1 shl have) - 1)
                if (c == 257) return; if (c == 256) { next = 258; bits = 9; old = -1; continue }; if (c > next || c == next && old < 0) throw IOException("Imagem com defeito"); val s = if (c < next) c else old; val n = size[s]; var k = s; var q = p + n - 1; while (true) { if (q < o.size) o[q] = ch[k]; if (q == p) break; q--; k = pre[k] }; val first = ch[k]; if (c == next) { if (p + n < o.size) o[p + n] = first; p += n + 1 } else p += n
                if (old >= 0 && next < 4096) { pre[next] = old; ch[next] = first; size[next] = size[old] + 1; next++; if (next + 1 >= 1 shl bits && bits < 12) bits++ }; old = c } }
    }

    /** Fax em preto e branco (grupos 3 e 4), o formato dos documentos digitalizados. */
    private class Fax(val z: ByteArray, val o: ByteArray, val w: Int, val h: Int, val how: Int, val opt: Int) {
        var p = 0; val end = z.size * 8
        fun peek(n: Int): Int { var v = 0; for (i in 0 until n) { val q = p + i; v = v shl 1 or (if (q < end) z[q shr 3].toInt() shr (7 - (q and 7)) and 1 else 0) }; return v }
        fun run(black: Boolean): Int { var sum = 0; while (true) { val t = if (black) BLACK else WHITE; var v = 0; var k = -1; for (n in 1..13) { val q = p + n - 1; if (q >= end) return -1; v = v shl 1 or (z[q shr 3].toInt() shr (7 - (q and 7)) and 1); k = t[(n shl 13) or v]?.toInt() ?: -1; if (k >= 0) { p += n; break } }; if (k < 0) return -1; sum += k; if (k < 64) return sum } }
        fun run() { val line = (w + 7) / 8; var ref = intArrayOf(w, w, w, w); var cur = IntArray(w + 8); var y = 0
            while (y < h) { if (how == 2) p = (p + 7) / 8 * 8; var flat = how == 2; if (how == 3) { var q = 0; while (p + 12 <= end) { if (peek(12) == 1) { p += 12; q++; if (opt and 1 == 0) { if (peek(12) == 1) return }; break } else if (peek(11) == 0) p++ else break }; flat = if (opt and 1 != 0) peek(1) == 1 && q > 0 else true; if (opt and 1 != 0) p++ }
                if (p >= end) return; var n = 0; var a = 0; var black = false; var ok = true
                if (flat) { while (a < w) { val r = run(black); if (r < 0) { ok = false; break }; a = minOf(w, a + r); cur[n++] = a; black = !black } }
                else { a = -1; var bi = 0; while (a < w) { val from = a; while (bi > 0 && ref[bi - 1] > from) bi--; while (bi < ref.size - 2 && (ref[bi] <= from || (bi and 1 == 1) != black)) bi++; val b1 = minOf(w, ref[bi]); val b2 = minOf(w, ref[minOf(bi + 1, ref.size - 1)])
                    if (peek(1) == 1) { p += 1; a = b1; cur[n++] = a; black = !black } else when (peek(3)) { 3 -> { p += 3; a = b1 + 1; cur[n++] = minOf(a, w); black = !black }; 2 -> { p += 3; a = b1 - 1; cur[n++] = a; black = !black }
                        1 -> { p += 3; val r1 = run(black); val r2 = run(!black); if (r1 < 0 || r2 < 0) { ok = false; break }; val s = maxOf(a, 0); cur[n++] = minOf(w, s + r1); a = minOf(w, s + r1 + r2); cur[n++] = a }
                        else -> if (peek(4) == 1) { p += 4; a = b2 } else if (peek(6) == 3) { p += 6; a = b1 + 2; cur[n++] = minOf(a, w); black = !black } else if (peek(6) == 2) { p += 6; a = b1 - 2; cur[n++] = a; black = !black } else if (peek(7) == 3) { p += 7; a = b1 + 3; cur[n++] = minOf(a, w); black = !black } else if (peek(7) == 2) { p += 7; a = b1 - 3; cur[n++] = a; black = !black } else { ok = false; break } }
                    if (n > w + 3) { ok = false; break } } }
                if (!ok && how == 4) return
                val at = y * line; var x = 0; for (i in 0 until n) { val e = cur[i].coerceIn(0, w); if (i and 1 == 1) for (q in x until e) o[at + (q shr 3)] = (o[at + (q shr 3)].toInt() or (128 shr (q and 7))).toByte(); x = maxOf(x, e) }
                ref = IntArray(n + 4) { if (it < n) cur[it] else w }; y++; if (!ok) { while (p + 12 <= end && peek(12) != 1) p++ } } }
        companion object {
            private fun table(short: String, long: String): HashMap<Int, Short> { val m = HashMap<Int, Short>(); fun put(s: String, v: Int) { m[(s.length shl 13) or s.toInt(2)] = v.toShort() }; short.split(' ').forEachIndexed { i, s -> put(s, i) }; long.split(' ').forEachIndexed { i, s -> put(s, (i + 1) * 64) }; "00000001000 00000001100 00000001101 000000010010 000000010011 000000010100 000000010101 000000010110 000000010111 000000011100 000000011101 000000011110 000000011111".split(' ').forEachIndexed { i, s -> put(s, 1792 + i * 64) }; return m }
            val WHITE = table("00110101 000111 0111 1000 1011 1100 1110 1111 10011 10100 00111 01000 001000 000011 110100 110101 101010 101011 0100111 0001100 0001000 0010111 0000011 0000100 0101000 0101011 0010011 0100100 0011000 00000010 00000011 00011010 00011011 00010010 00010011 00010100 00010101 00010110 00010111 00101000 00101001 00101010 00101011 00101100 00101101 00000100 00000101 00001010 00001011 01010010 01010011 01010100 01010101 00100100 00100101 01011000 01011001 01011010 01011011 01001010 01001011 00110010 00110011 00110100",
                "11011 10010 010111 0110111 00110110 00110111 01100100 01100101 01101000 01100111 011001100 011001101 011010010 011010011 011010100 011010101 011010110 011010111 011011000 011011001 011011010 011011011 010011000 010011001 010011010 011000 010011011")
            val BLACK = table("0000110111 010 11 10 011 0011 0010 00011 000101 000100 0000100 0000101 0000111 00000100 00000111 000011000 0000010111 0000011000 0000001000 00001100111 00001101000 00001101100 00000110111 00000101000 00000010111 00000011000 000011001010 000011001011 000011001100 000011001101 000001101000 000001101001 000001101010 000001101011 000011010010 000011010011 000011010100 000011010101 000011010110 000011010111 000001101100 000001101101 000011011010 000011011011 000001010100 000001010101 000001010110 000001010111 000001100100 000001100101 000001010010 000001010011 000000100100 000000110111 000000111000 000000100111 000000101000 000001011000 000001011001 000000101011 000000101100 000001011010 000001100110 000001100111",
                "0000001111 000011001000 000011001001 000001011011 000000110011 000000110100 000000110101 0000001101100 0000001101101 0000001001010 0000001001011 0000001001100 0000001001101 0000001110010 0000001110011 0000001110100 0000001110101 0000001110110 0000001110111 0000001010010 0000001010011 0000001010100 0000001010101 0000001011010 0000001011011 0000001100100 0000001100101")
        }
    }
}
