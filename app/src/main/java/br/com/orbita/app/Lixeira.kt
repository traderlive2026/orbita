package br.com.orbita.app

import java.io.File
import java.io.IOException

/**
 * A lixeira: cada item apagado vai para uma pasta escondida do MESMO armazenamento (aparelho, cartão ou pendrive).
 * Assim é só trocar de lugar, na hora, mesmo com vídeos enormes. Dentro dela: "<quando>-<código>/<o item>",
 * e ao lado "<quando>-<código>.origem", com o caminho de onde ele saiu.
 */
object Lixeira {
    const val NAME = ".Lixeira do Orbita"
    const val DAYS = 30
    private const val DAY = 86_400_000L
    private const val FROM = ".origem"
    private val BOX = Regex("(\\d+)-[0-9a-f]{8}")
    /** Antes disto o relógio está errado (TV que ficou sem energia volta para 1970): não serve para contar os dias. */
    private const val SANE = 1_704_067_200_000L

    fun holds(f: File) = f.path.split('/').contains(NAME)
    private fun box(root: File) = File(root, NAME)
    private fun boxes(root: File): List<File> = box(root).listFiles()?.filter { BOX.matches(it.name) && it.isDirectory } ?: emptyList()
    private fun time(box: File) = BOX.matchEntire(box.name)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
    private fun note(box: File) = File(box.path + FROM)

    fun put(f: File, root: File, now: Long = System.currentTimeMillis()): File {
        if (holds(f)) throw IOException("${f.name} já está na lixeira")
        if (!f.exists()) throw IOException("${f.name} não existe mais")
        val b = box(root)
        if (!b.isDirectory && !b.mkdirs()) throw IOException("Não deu para usar a lixeira neste armazenamento. ${f.name} não foi apagado.")
        runCatching { File(b, ".nomedia").createNewFile() }
        val d = File(b, "$now-" + java.util.UUID.randomUUID().toString().take(8))
        try {
            if (!d.mkdir()) throw IOException()
            note(d).writeText(f.absolutePath)
            val to = File(d, f.name)
            if (!f.renameTo(to)) throw IOException()
            return to
        } catch (e: IOException) { note(d).delete(); d.delete(); throw IOException("Não deu para mandar ${f.name} para a lixeira. Ele continua onde estava.") }
    }

    /** O que está na lixeira, do apagado há menos tempo para o mais antigo. */
    fun items(roots: Collection<File>): List<File> = roots.flatMap { boxes(it) }.sortedByDescending { time(it) }.mapNotNull { b -> b.listFiles()?.firstOrNull()?.let { Core.entry(it.path) } }
    fun count(roots: Collection<File>) = roots.sumOf { boxes(it).size }

    fun daysLeft(f: File, now: Long = System.currentTimeMillis()): Int = (DAYS - (now - time(f.parentFile!!)) / DAY).coerceIn(0L, DAYS.toLong()).toInt()
    fun from(f: File): File? = runCatching { note(f.parentFile!!).readText() }.getOrNull()?.takeIf { it.startsWith("/") }?.let { File(it) }

    /** Volta para a pasta de onde saiu (recriada, se preciso). Se não der, vai para a reserva. Nunca escreve por cima. */
    fun restore(f: File, fallback: File, moved: (Long) -> Unit = {}): File {
        val b = f.parentFile!!
        val to = from(f)?.parentFile?.takeIf { it.isDirectory || it.mkdirs() } ?: fallback.apply { mkdirs() }
        val d = Core.move(f, to, moved)
        note(b).delete(); b.delete()
        return d
    }

    fun erase(f: File) {
        val b = f.parentFile!!
        if (!BOX.matches(b.name) || b.parentFile?.name != NAME) throw IOException("${f.name} não está na lixeira")
        if (!b.deleteRecursively()) throw IOException("Não deu para apagar ${f.name}")
        note(b).delete()
    }

    /** Apaga de vez o que passou dos 30 dias. */
    fun purge(roots: Collection<File>, now: Long = System.currentTimeMillis()): Int {
        if (now < SANE) return 0
        var n = 0
        for (b in roots.flatMap { boxes(it) }) {
            val t = time(b)
            if (t < SANE) {
                // Apagado com o relógio errado: os 30 dias começam a contar agora.
                val to = File(b.parentFile, "$now-" + b.name.substringAfter('-')); if (b.renameTo(to)) note(b).renameTo(note(to))
            } else if (now - t >= DAYS * DAY && b.deleteRecursively()) { note(b).delete(); n++ }
        }
        return n
    }
}
