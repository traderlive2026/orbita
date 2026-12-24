package br.com.orbita.app

import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

enum class Kind { FOLDER, IMAGE, VIDEO, AUDIO, DOC, APK, OTHER }

fun kindOf(name: String): Kind = when (name.substringAfterLast('.', "").lowercase()) {
    "jpg", "jpeg", "png", "gif", "webp", "heic", "heif", "bmp" -> Kind.IMAGE
    "mp4", "mkv", "webm", "3gp", "avi", "mov", "ts", "m4v" -> Kind.VIDEO
    "mp3", "m4a", "aac", "ogg", "opus", "wav", "flac", "amr" -> Kind.AUDIO
    "pdf", "txt", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "ods", "csv", "epub" -> Kind.DOC
    "apk", "apks", "xapk" -> Kind.APK
    else -> Kind.OTHER
}

fun kind(f: File): Kind = if (f is Entry) f.type else if (f.isDirectory) Kind.FOLDER else kindOf(f.name)

/**
 * Um arquivo com tudo o que a lista mostra (pasta ou não, tamanho, data) já lido do disco, numa consulta só.
 * Ordenar e desenhar a lista não voltam mais ao disco: era isso que deixava as pastas lentas, sobretudo no pendrive.
 * Serve para mostrar; quem copia, move ou apaga usa um File comum, que consulta o disco na hora.
 */
class Entry(path: String, private val folder: Boolean, private val bytes: Long, private val time: Long) : File(path) {
    private val short = path.substringAfterLast(separatorChar)
    val type: Kind = if (folder) Kind.FOLDER else kindOf(short)
    override fun getName() = short
    override fun isDirectory() = folder
    override fun isFile() = !folder
    override fun length() = bytes
    override fun lastModified() = time
    fun plain() = File(path)
}

/** Operações de arquivo sem nada de Android, para poder testar no computador. */
object Core {
    fun entry(path: String): Entry = try {
        val a = java.nio.file.Files.readAttributes(java.nio.file.Paths.get(path), java.nio.file.attribute.BasicFileAttributes::class.java)
        Entry(path, a.isDirectory, if (a.isDirectory) 0 else a.size(), a.lastModifiedTime().toMillis())
    } catch (e: Exception) {
        // Atalho quebrado ou nome estranho: cai no jeito antigo, que nunca falha.
        val f = File(path); Entry(path, f.isDirectory, f.length(), f.lastModified())
    }

    /** O conteúdo de uma pasta, com uma consulta ao disco por item. Pastas grandes são lidas em paralelo. Nulo: sem acesso. */
    fun entries(dir: File, pool: java.util.concurrent.ExecutorService? = null): List<Entry>? {
        val names = dir.list() ?: return null
        val base = dir.path.trimEnd(File.separatorChar) + File.separator
        if (pool == null || names.size < 300) return names.map { entry(base + it) }
        val step = (names.size + 3) / 4
        return try {
            pool.invokeAll((names.indices step step).map { from ->
                java.util.concurrent.Callable { (from until minOf(from + step, names.size)).map { entry(base + names[it]) } }
            }).flatMap { it.get() }
        } catch (e: Exception) { names.map { entry(base + it) } }
    }

    /** Pastas primeiro; depois por nome, data ou tamanho. Tudo na memória. */
    fun <T : File> order(l: List<T>, by: String?, hidden: Boolean): List<T> {
        val c: Comparator<File> = when (by) {
            "data" -> compareByDescending { it.lastModified() }
            "tamanho" -> compareByDescending { it.length() }
            else -> compareBy(String.CASE_INSENSITIVE_ORDER) { it.name }
        }
        return l.filter { hidden || !it.name.startsWith(".") }.sortedWith(compareBy<File> { !it.isDirectory }.then(c))
    }

    /** As duas listas mostram a mesma coisa? Evita redesenhar a tela à toa. */
    fun equal(a: List<File>?, b: List<File>): Boolean {
        if (a == null || a.size != b.size) return false
        for (i in a.indices) {
            val x = a[i]; val y = b[i]
            if (x.path != y.path || x.isDirectory != y.isDirectory || x.length() != y.length() || x.lastModified() != y.lastModified()) return false
        }
        return true
    }

    fun items(n: Int) = "$n " + if (n == 1) "item" else "itens"

    fun size(n: Long): String = when {
        n >= 1L shl 30 -> String.format("%.1f GB", n / (1L shl 30).toDouble())
        n >= 1L shl 20 -> String.format("%.1f MB", n / (1L shl 20).toDouble())
        n >= 1024 -> "${n / 1024} KB"
        else -> "$n B"
    }

    /** Nome que ainda não existe na pasta: "foto.jpg", "foto (2).jpg"... */
    fun free(dir: File, name: String): File {
        var f = File(dir, name); var i = 2
        val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
        while (f.exists()) f = File(dir, name.substring(0, dot) + " (${i++})" + name.substring(dot))
        return f
    }

    fun inside(f: File, dir: File): Boolean {
        val d = dir.canonicalPath; val p = f.canonicalPath
        return p == d || p.startsWith(d + File.separator)
    }

    fun total(f: File): Long = if (f.isDirectory) f.listFiles()?.sumOf { total(it) } ?: 0 else f.length()

    private fun copyTo(src: File, dst: File, moved: (Long) -> Unit) {
        if (src.isDirectory) {
            if (!dst.mkdirs() && !dst.isDirectory) throw IOException("Não deu para criar ${dst.name}")
            val kids = src.listFiles() ?: throw IOException("Sem acesso a ${src.name}")
            for (k in kids) copyTo(k, File(dst, k.name), moved)
        } else {
            src.inputStream().use { i -> dst.outputStream().use { o ->
                val b = ByteArray(1 shl 18)
                while (true) { val n = i.read(b); if (n < 0) break; o.write(b, 0, n); moved(n.toLong()) }
                o.fd.sync()
            } }
            if (dst.length() != src.length()) throw IOException("A cópia de ${src.name} ficou incompleta")
            dst.setLastModified(src.lastModified())
        }
    }

    fun copy(src: File, dir: File, moved: (Long) -> Unit = {}): File {
        if (src.isDirectory && inside(dir, src)) throw IOException("Não dá para copiar uma pasta para dentro dela mesma")
        if (total(src) > dir.usableSpace) throw IOException("Falta espaço")
        val dst = free(dir, src.name)
        try { copyTo(src, dst, moved) } catch (e: Exception) { dst.deleteRecursively(); throw e }
        return dst
    }

    /** O original só é apagado depois que a cópia inteira foi conferida. */
    fun move(src: File, dir: File, moved: (Long) -> Unit = {}): File {
        if (src.parentFile?.canonicalPath == dir.canonicalPath) return src
        if (src.isDirectory && inside(dir, src)) throw IOException("Não dá para mover uma pasta para dentro dela mesma")
        val direct = free(dir, src.name)
        if (src.renameTo(direct)) return direct
        val dst = copy(src, dir, moved)
        if (!src.deleteRecursively()) throw IOException("Foi copiado, mas o original de ${src.name} não pôde ser apagado")
        return dst
    }

    fun salt(): String = hex(ByteArray(16).also { SecureRandom().nextBytes(it) })
    fun hash(password: String, salt: String): String = hex(
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(password.toCharArray(), salt.toByteArray(), 120_000, 256)).encoded)
    fun same(a: String, b: String) = MessageDigest.isEqual(a.toByteArray(), b.toByteArray())
    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
}

/** O cofre: arquivos na área privada do app, com a lembrança de onde cada um estava. */
class Vault(val dir: File, private val index: File) {
    init { dir.mkdirs() }
    private fun read(): MutableMap<String, String> =
        if (!index.exists()) mutableMapOf() else index.readLines().mapNotNull { l -> l.split('\t').takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap().toMutableMap()
    private fun write(m: Map<String, String>) {
        val t = File(index.path + ".novo"); t.writeText(m.entries.joinToString("") { "${it.key}\t${it.value}\n" }); t.renameTo(index)
    }
    fun hide(f: File, moved: (Long) -> Unit = {}): File {
        val from = f.absoluteFile.parent ?: ""
        val d = Core.move(f, dir, moved)
        write(read().apply { put(d.name, from) })
        return d
    }
    /** Traz tudo de outra pasta oculta, lembrando de onde cada arquivo veio. */
    fun absorb(other: Vault) {
        val from = other.read()
        for (f in other.dir.listFiles() ?: return) {
            val d = Core.move(f, dir)
            from[f.name]?.let { origin -> write(read().apply { put(d.name, origin) }) }
        }
    }
    /** Devolve para a pasta de onde veio; se ela não existir mais, para a reserva. */
    fun restore(f: File, fallback: File, moved: (Long) -> Unit = {}): File {
        val m = read()
        val to = m[f.name]?.let { File(it) }?.takeIf { it.isDirectory || it.mkdirs() } ?: fallback.apply { mkdirs() }
        val d = Core.move(f, to, moved)
        m.remove(f.name); write(m)
        return d
    }
}
