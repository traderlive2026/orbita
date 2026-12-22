package br.com.orbita.app

import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/** Operações de arquivo sem nada de Android, para poder testar no computador. */
object Core {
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
