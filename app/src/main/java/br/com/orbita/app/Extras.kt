package br.com.orbita.app

import java.io.File
import java.io.IOException
import java.nio.charset.Charset
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

object Limpeza {
    private fun mark(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { i -> val b = ByteArray(1 shl 16); while (true) { val n = i.read(b); if (n < 0) break; md.update(b, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * Só as cópias a mais: de cada conteúdo igual, o arquivo mais antigo fica de fora da lista,
     * então apagar tudo o que aparece nunca apaga o último exemplar.
     */
    fun repeated(files: List<File>): List<File> {
        val out = ArrayList<File>()
        val sizes = files.distinctBy { runCatching { it.canonicalPath }.getOrDefault(it.path) }.groupBy { it.length() }
        for ((size, same) in sizes.entries.sortedByDescending { it.key }) {
            if (size <= 0 || same.size < 2) continue
            // O conteúdo só é lido quando o tamanho empata.
            for (group in same.groupBy { runCatching { mark(it) }.getOrNull() }.filterKeys { it != null }.values)
                if (group.size > 1) out.addAll(group.sortedWith(compareBy<File> { it.lastModified() }.thenBy { it.path.length }).drop(1))
        }
        return out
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
