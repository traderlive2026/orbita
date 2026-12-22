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
    private fun open(f: File): ZipFile = runCatching { ZipFile(f).also { z -> z.entries().toList() } }
        .getOrElse { runCatching { ZipFile(f, Charset.forName("IBM437")) }.getOrElse { throw IOException("Este ZIP está com defeito") } }

    /** Extrai para uma pasta nova ao lado. Se algo falhar, a pasta incompleta é apagada. */
    fun extract(zip: File, dir: File, moved: (Long) -> Unit = {}): File {
        open(zip).use { z ->
            val all = z.entries().toList()
            if (all.sumOf { maxOf(it.size, 0L) } > dir.usableSpace) throw IOException("Falta espaço")
            val to = Core.free(dir, zip.nameWithoutExtension.trimStart('.').ifEmpty { "arquivos" })
            if (!to.mkdirs()) throw IOException("Não deu para criar a pasta")
            try {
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
            } catch (x: Exception) { to.deleteRecursively(); throw x }
            return to
        }
    }

    fun compress(files: List<File>, dir: File, moved: (Long) -> Unit = {}): File {
        val out = Core.free(dir, (files.singleOrNull()?.nameWithoutExtension ?: "Arquivos") + ".zip")
        try {
            ZipOutputStream(out.outputStream().buffered(1 shl 16)).use { z ->
                fun add(f: File, name: String) {
                    if (f == out) return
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
        } catch (e: Exception) { out.delete(); throw e }
        return out
    }
}
