package br.com.orbita.app

import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

enum class Kind { FOLDER, IMAGE, VIDEO, AUDIO, DOC, APK, OTHER }

fun kindOf(name: String): Kind = when (name.substringAfterLast('.', "").lowercase()) {
    in Imagem.NAMES -> Kind.IMAGE
    "mp4", "mkv", "webm", "3gp", "avi", "mov", "ts", "m4v", "mpg", "mpeg", "flv", "wmv", "m2ts", "mts", "vob", "3g2", "ogv" -> Kind.VIDEO
    "mp3", "m4a", "aac", "ogg", "opus", "wav", "flac", "amr", "wma", "m4b", "aif", "aiff", "oga", "mka", "ac3" -> Kind.AUDIO
    "pdf", "txt", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "ods", "csv", "epub", "mobi", "azw3", "rtf", "odp", "md", "docm", "dotx", "dot", "ott", "pptm", "ppsx", "pps", "potx", "xlsm", "xltx", "tsv", "html", "htm", "xhtml", "svg", "log" -> Kind.DOC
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
        val names = dir.list()?.filter { !it.startsWith(PART) && it != Lixeira.NAME } ?: return null
        val base = dir.path.trimEnd(File.separatorChar) + File.separator
        if (pool == null || names.size < 300) return names.map { entry(base + it) }
        val step = (names.size + 3) / 4
        return try {
            pool.invokeAll((names.indices step step).map { from ->
                java.util.concurrent.Callable { (from until minOf(from + step, names.size)).map { entry(base + names[it]) } }
            }).flatMap { it.get() }
        } catch (e: Exception) { names.map { entry(base + it) } }
    }

    // Pasta de trabalho que o sistema larga em Downloads ("downloaded_apex"): não é da pessoa, então conta como oculta.
    private val APEX = Regex("downloa[a-z]*[_-]?apex", RegexOption.IGNORE_CASE)
    /** O que só aparece com "Mostrar arquivos ocultos" marcado. */
    fun veiled(name: String) = name.startsWith(".") || (name.endsWith("apex", true) && APEX.matches(name))
    /** Um arquivo comum dentro de uma pasta oculta também está oculto. */
    fun veiledPath(path: String) = path.split('/').any { it.isNotEmpty() && veiled(it) }

    /** Pastas primeiro; depois por nome, tipo, data ou tamanho. Tudo na memória. No tipo, o mais recente de cada um vem antes. */
    fun <T : File> order(l: List<T>, by: String?, hidden: Boolean): List<T> {
        val c: Comparator<File> = when (by) {
            "data" -> compareByDescending { it.lastModified() }
            "antigos" -> compareBy { it.lastModified() }
            "tipo" -> compareBy<File> { kind(it) }.thenBy { if (kind(it) == Kind.DOC || kind(it) == Kind.OTHER) it.name.substringAfterLast('.', "").lowercase() else "" }.thenByDescending { it.lastModified() }
            "tamanho" -> compareByDescending { it.length() }
            else -> compareBy(String.CASE_INSENSITIVE_ORDER) { it.name }
        }
        return l.filter { hidden || !veiled(it.name) }.sortedWith(compareBy<File> { !it.isDirectory }.then(c))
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

    /** Começo do nome de tudo o que ainda está sendo gravado. */
    const val PART = ".orbita-parte-"
    private val writing = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /**
     * Grava com um nome provisório e só dá o nome certo quando tudo terminou: se o app for encerrado no meio,
     * não sobra um arquivo pela metade parecendo inteiro. O resto que ficou para trás sai na próxima gravação nesta pasta.
     */
    fun staged(dir: File, name: String, make: (File) -> Unit): File {
        dir.listFiles { f -> f.name.startsWith(PART) && f.name !in writing }?.forEach { it.deleteRecursively() }
        // Um nome que o destino não aceita (dois-pontos no pendrive, por exemplo) falha agora, e não depois de copiar tudo.
        val probe = free(dir, name)
        val made = try { probe.createNewFile() } catch (e: IOException) { throw IOException("Não deu para criar $name nesta pasta") }
        if (made) probe.delete()
        val t = File(dir, PART + java.util.UUID.randomUUID())
        writing.add(t.name)
        try {
            make(t)
            val dst = free(dir, name)
            if (!t.renameTo(dst)) throw IOException("Não deu para concluir $name")
            return dst
        } catch (e: Throwable) { t.deleteRecursively(); throw e } finally { writing.remove(t.name) }
    }

    /** Muda o nome sem escrever por cima de outro arquivo. Trocar só maiúsculas e minúsculas também vale. Nulo: não deu. */
    fun rename(f: File, name: String): File? {
        val to = File(f.parentFile, name)
        if (to.path == f.path) return f
        if (!to.exists()) return if (f.renameTo(to)) to else null
        // O Android trata "Foto.jpg" e "foto.jpg" como o mesmo arquivo: passa por um nome provisório.
        if (!name.equals(f.name, true) || f.parentFile?.list()?.contains(name) != false) return null
        val t = File(f.parentFile, PART + java.util.UUID.randomUUID())
        writing.add(t.name)
        try {
            if (!f.renameTo(t)) return null
            if (t.renameTo(to)) return to
            t.renameTo(f); return null
        } finally { writing.remove(t.name) }
    }

    val TEXTS = setOf("txt", "md", "log", "srt", "text", "json", "xml", "ini", "cfg", "conf", "js", "css", "py", "java", "kt", "kts", "c", "cpp", "h", "hpp", "cs", "go", "rs", "rb", "sh", "bat", "cmd", "ps1", "yaml", "yml", "toml", "properties", "sql", "lua", "php", "gradle", "tex", "ass", "ssa", "sub", "vtt", "nfo", "tsx", "jsx", "swift", "dart", "m3u", "m3u8", "pls", "cue", "url", "vcf", "ics", "eml", "reg", "env", "opf", "ncx", "plist", "gpx", "kml", "diff", "patch")
    /** O que o próprio Órbita abre, pelo nome. */
    fun viewable(name: String): Boolean = Tipo.of(name) != null

    /** Qual imagem de dentro de um EPUB é a capa: a que se chama assim; senão, a maior. */
    fun cover(l: List<Pair<String, Long>>): String? {
        val pics = l.filter { kindOf(it.first) == Kind.IMAGE }
        return (pics.filter { it.first.substringAfterLast('/').lowercase().let { n -> "cover" in n || "capa" in n } }.ifEmpty { pics }).maxByOrNull { it.second }?.first
    }

    /** Texto em UTF-8; se não for, no formato antigo do Windows, para os acentos saírem certos. */
    fun text(b: ByteArray, n: Int = b.size): String {
        fun at(i: Int) = if (i < n) b[i].toInt() and 255 else -1
        if (at(0) == 0xFF && at(1) == 0xFE) return String(b, 2, n - 2, Charsets.UTF_16LE)
        if (at(0) == 0xFE && at(1) == 0xFF) return String(b, 2, n - 2, Charsets.UTF_16BE)
        val from = if (at(0) == 0xEF && at(1) == 0xBB && at(2) == 0xBF) 3 else 0
        val out = java.nio.CharBuffer.allocate(n + 1)
        // "false": uma letra cortada bem no fim do trecho lido não conta como erro.
        val r = Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(b, from, n - from), out, false)
        return if (r.isError) String(b, 0, n, charset("windows-1252")) else { out.flip(); out.toString() }
    }

    /** Quanto reduzir uma foto ao abrir. O Android fecha o app se tentar desenhar uma imagem de mais de 100 MB. */
    fun sample(w: Int, h: Int, size: Int): Int {
        var s = 1
        while (maxOf(w, h) / (s * 2) >= size) s *= 2
        while ((w / s).toLong() * (h / s) > 24_000_000) s *= 2
        return s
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
            for (k in kids) if (!k.name.startsWith(PART)) copyTo(k, File(dst, k.name), moved)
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
        return staged(dir, src.name) { copyTo(src, it, moved) }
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
    // A tela e o "Compartilhar" podem mexer na lista ao mesmo tempo.
    private companion object { val lock = Any() }
    init { dir.mkdirs() }
    private fun change(what: (MutableMap<String, String>) -> Unit) = synchronized(lock) { write(read().also(what)) }
    /** Mudou de nome dentro do cofre: a origem vai junto. */
    fun renamed(old: String, new: String) = change { m -> val from = m.remove(old); if (from == null) m.remove(new) else m[new] = from }
    /** Saiu do cofre, ou chegou sem origem: um nome igual não pode herdar a pasta do antigo. */
    fun forget(name: String) = change { it.remove(name) }
    private fun read(): MutableMap<String, String> =
        if (!index.exists()) mutableMapOf() else index.readLines().mapNotNull { l -> l.split('\t').takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap().toMutableMap()
    private fun write(m: Map<String, String>) {
        val t = File(index.path + ".novo"); t.writeText(m.entries.joinToString("") { "${it.key}\t${it.value}\n" }); t.renameTo(index)
    }
    fun hide(f: File, moved: (Long) -> Unit = {}): File {
        val from = f.absoluteFile.parent ?: ""
        val d = Core.move(f, dir, moved)
        change { it[d.name] = from }
        return d
    }
    /** Traz tudo de outra pasta oculta, lembrando de onde cada arquivo veio. */
    fun absorb(other: Vault) {
        val from = synchronized(lock) { other.read() }
        for (f in other.dir.listFiles() ?: return) {
            if (f.name.startsWith(Core.PART)) continue
            val d = Core.move(f, dir)
            val origin = from[f.name]
            if (origin == null) forget(d.name) else change { it[d.name] = origin }
        }
    }
    /** Devolve para a pasta de onde veio; se ela não existir mais, para a reserva. */
    fun restore(f: File, fallback: File, moved: (Long) -> Unit = {}): File {
        val to = synchronized(lock) { read() }[f.name]?.let { File(it) }?.takeIf { it.isDirectory || it.mkdirs() } ?: fallback.apply { mkdirs() }
        val d = Core.move(f, to, moved)
        forget(f.name)
        return d
    }
}
