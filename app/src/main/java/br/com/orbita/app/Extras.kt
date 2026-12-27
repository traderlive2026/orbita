package br.com.orbita.app

import java.io.File
import java.io.IOException
import java.nio.charset.Charset
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

object Limpeza {
    private fun mark(f: File, part: Boolean = false): String {
        val md = MessageDigest.getInstance("SHA-256")
        java.io.RandomAccessFile(f.path, "r").use { r ->
            val b = ByteArray(1 shl 17)
            if (part) {
                // Só o começo e o fim: basta para separar quase tudo o que é diferente sem ler vídeos inteiros.
                val n = r.read(b); if (n > 0) md.update(b, 0, n)
                r.seek(maxOf(0L, r.length() - b.size)); val e = r.read(b); if (e > 0) md.update(b, 0, e)
            } else while (true) {
                if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
                val n = r.read(b); if (n < 0) break; md.update(b, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** Arquivos de conteúdo igual. O que fica é o mais antigo; [copies] são os outros. */
    class Grupo(val keep: Entry, val copies: List<Entry>)

    fun groups(files: List<File>, step: (Int, Int) -> Unit = { _, _ -> }): List<Grupo> {
        val out = ArrayList<Grupo>()
        val same = files.distinctBy { runCatching { it.canonicalPath }.getOrDefault(it.path) }.groupBy { it.length() }.filter { it.key > 0 && it.value.size > 1 }
        val all = same.values.sumOf { it.size }; var done = 0
        fun split(l: List<File>, part: Boolean) = l.groupBy { runCatching { mark(it, part) }.getOrNull() }.filterKeys { it != null }.values.filter { it.size > 1 }
        for ((_, l) in same.entries.sortedByDescending { it.key }) {
            if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
            // O conteúdo só é lido quando o tamanho empata, e inteiro só quando o começo e o fim também empatam.
            for (maybe in split(l, true)) for (g in split(maybe, false)) {
                val s = g.sortedWith(compareBy<File> { it.lastModified() }.thenBy { it.path.length }).map { Core.entry(it.path) }
                out += Grupo(s[0], s.drop(1))
            }
            done += l.size; step(done, all)
        }
        return out
    }

    /** Só as cópias a mais: apagar tudo o que aparece aqui nunca apaga o último exemplar. */
    fun repeated(files: List<File>): List<File> = groups(files).flatMap { it.copies }

    class Achados(val groups: List<Grupo>, val temp: List<File>, val apks: List<File>, val empty: List<File>) {
        private val byCopy = HashMap<String, Grupo>().apply { for (g in groups) for (c in g.copies) put(c.path, g) }
        fun copies(): List<File> = groups.filter { File(it.keep.path).exists() }.flatMap { g -> g.copies.filter { File(it.path).exists() } }
        private fun same(e: Entry) = Core.entry(e.path).let { File(e.path).isFile && it.length() == e.length() && it.lastModified() == e.lastModified() }
        /** Na hora de apagar, confere de novo: o exemplar que fica continua lá, e nenhum dos dois mudou desde a comparação. */
        fun safe(f: File): Boolean { val g = byCopy[f.path] ?: return false; return same(g.keep) && same(g.copies.first { it.path == f.path }) }
    }

    private val LEFT = setOf("tmp", "temp", "crdownload", "part", "partial")
    private const val DAY = 86_400_000L

    fun look(root: File, files: List<File>, installed: (File) -> Boolean, step: (Int, Int) -> Unit = { _, _ -> }): Achados {
        val temp = ArrayList<File>(); val empty = ArrayList<File>(); val old = System.currentTimeMillis() - DAY
        // A pasta Android é dos apps, e as que começam com ponto são guardadas por eles: não entram. A exceção são as miniaturas, que o Android refaz.
        fun walk(d: File, depth: Int, minis: Boolean) {
            if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
            val l = Core.entries(d) ?: return
            for (e in l) {
                if (e.isDirectory) {
                    if (depth == 0 && e.name.equals("Android", true)) continue
                    if (e.name == ".thumbnails") { walk(e, depth + 1, true); continue }
                    if (e.name.startsWith(".") || depth > 30) continue
                    // As pastas da raiz (Músicas, Documentos…) ficam, mesmo vazias. O que é de hoje também.
                    if (depth > 0 && e.lastModified() < old && File(e.path).list()?.isEmpty() == true) empty += e else walk(e, depth + 1, minis)
                } else if (e.lastModified() < old && !e.name.startsWith(".") && (if (minis) kindOf(e.name) == Kind.IMAGE else e.length() == 0L || e.name.substringAfterLast('.', "").lowercase() in LEFT)) temp += e
            }
        }
        walk(root, 0, false)
        return Achados(groups(files, step), temp.sortedByDescending { it.length() }, files.filter { kindOf(it.name) == Kind.APK && installed(it) }, empty)
    }
}

object Zip {
    /** Algum arquivo do ZIP pede senha? Lê só o índice, que fica no fim do arquivo. */
    private fun locked(f: File): Boolean = runCatching {
        java.io.RandomAccessFile(f, "r").use { r ->
            fun bytes(at: Long, n: Int) = ByteArray(n).also { r.seek(at); r.readFully(it) }
            fun ByteArray.u2(i: Int) = (this[i].toInt() and 255) or ((this[i + 1].toInt() and 255) shl 8)
            fun ByteArray.u4(i: Int) = u2(i).toLong() or (u2(i + 2).toLong() shl 16)
            val n = minOf(r.length(), 65_557L).toInt()
            val tail = bytes(r.length() - n, n)
            val end = (n - 22 downTo 0).first { tail.u4(it) == 0x06054b50L }
            val size = tail.u4(end + 12); val at = tail.u4(end + 16)
            // ZIP gigante (mais de 4 GB): olha só o primeiro arquivo.
            if (at == 0xFFFFFFFFL || size > 64L shl 20) return@use bytes(0, 8).u2(6) and 1 == 1
            val index = bytes(at, size.toInt())
            var i = 0
            while (i + 46 <= index.size && index.u4(i) == 0x02014b50L) {
                if (index.u2(i + 8) and 1 == 1) return@use true
                i += 46 + index.u2(i + 28) + index.u2(i + 30) + index.u2(i + 32)
            }
            false
        }
    }.getOrDefault(false)

    private fun open(f: File): ZipFile = if (locked(f)) throw IOException("ZIP com senha não é suportado") else runCatching { ZipFile(f).also { z -> z.entries().toList() } }
        .getOrElse { runCatching { ZipFile(f, Charset.forName("IBM437")) }.getOrElse { throw IOException("Este ZIP está com defeito") } }

    /** Extrai para uma pasta nova ao lado. Se algo falhar, a pasta incompleta é apagada. */
    fun extract(zip: File, dir: File, moved: (Long) -> Unit = {}): File {
        open(zip).use { z ->
            val all = z.entries().toList()
            if (all.sumOf { maxOf(it.size, 0L) } > dir.usableSpace) throw IOException("Falta espaço")
            return Core.staged(dir, zip.nameWithoutExtension.trimStart('.').ifEmpty { "arquivos" }) { to ->
                if (!to.mkdirs()) throw IOException("Não deu para criar a pasta")
                for (e in all) {
                    val f = File(to, e.name)
                    // Um nome com "../" não pode escrever fora da pasta.
                    if (!Core.inside(f, to)) throw IOException("Este ZIP tem um caminho perigoso e não foi extraído")
                    if (e.isDirectory) { f.mkdirs(); continue }
                    f.parentFile?.mkdirs()
                    val target = Core.free(f.parentFile!!, f.name)
                    try {
                        z.getInputStream(e).use { i -> target.outputStream().use { o ->
                            val b = ByteArray(1 shl 16)
                            while (true) { val n = i.read(b); if (n < 0) break; if (dir.usableSpace < 50L shl 20) throw IOException("Falta espaço"); o.write(b, 0, n); moved(n.toLong()) }
                        } }
                    } catch (x: java.util.zip.ZipException) { throw IOException("Não deu para extrair. ZIP com senha não é suportado.") }
                }
            }
        }
    }

    /** "Fotos 12.05" é uma pasta, não um arquivo com final ".05"; e um ZIP não pode nascer escondido por um ponto. */
    private fun name(files: List<File>): String {
        val one = files.singleOrNull() ?: return "Arquivos"
        return (if (one.isDirectory) one.name else one.nameWithoutExtension.ifEmpty { one.name }).trimStart('.').ifEmpty { "Arquivos" }
    }

    fun compress(files: List<File>, dir: File, moved: (Long) -> Unit = {}): File {
        return Core.staged(dir, name(files) + ".zip") { out ->
            ZipOutputStream(out.outputStream().buffered(1 shl 16)).use { z ->
                fun add(f: File, name: String) {
                    if (f.name.startsWith(Core.PART)) return
                    if (f.isDirectory) {
                        z.putNextEntry(ZipEntry("$name/")); z.closeEntry()
                        for (k in f.listFiles() ?: throw IOException("Sem acesso a ${f.name}")) add(k, "$name/${k.name}")
                    } else {
                        z.putNextEntry(ZipEntry(name))
                        f.inputStream().use { i -> val b = ByteArray(1 shl 16); while (true) { val n = i.read(b); if (n < 0) break; z.write(b, 0, n); moved(n.toLong()) } }
                        z.closeEntry()
                    }
                }
                val used = HashSet<String>()
                for (f in files) { var n = f.name; var i = 2; while (!used.add(n)) n = "${i++} ${f.name}"; add(f, n) }
            }
        }
    }
}
