package br.com.orbita.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.media.MediaMetadataRetriever
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import java.io.File

object Data {
    fun root(): File = Environment.getExternalStorageDirectory()
    fun downloads() = File(root(), Environment.DIRECTORY_DOWNLOADS)

    /**
     * Tudo de um tipo, pelo índice do Android. Do mais novo para o mais velho.
     * Tamanho e data vêm do próprio índice: o disco só é consultado nos poucos casos em que o índice não diz se é pasta.
     */
    fun all(c: Context, want: Kind?, limit: Int = Int.MAX_VALUE): List<File> {
        val out = ArrayList<File>()
        @Suppress("DEPRECATION")
        runCatching {
            c.contentResolver.query(MediaStore.Files.getContentUri("external"),
                arrayOf(MediaStore.MediaColumns.DATA, MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_MODIFIED, MediaStore.MediaColumns.MIME_TYPE), null, null,
                MediaStore.MediaColumns.DATE_MODIFIED + " DESC")?.use { q ->
                while (out.size < limit && q.moveToNext()) {
                    val path = q.getString(0) ?: continue
                    val name = path.substringAfterLast('/')
                    if (name.startsWith(".")) continue
                    val k = kindOf(name)
                    if (want != null && k != want) continue
                    // As pastas ficam no índice sem tipo. Sem tipo e sem extensão conhecida: pergunta ao disco.
                    if (q.isNull(3) && k == Kind.OTHER && !File(path).isFile) continue
                    val size = if (q.isNull(1)) 0L else q.getLong(1)
                    out.add(Entry(path, false, if (size > 0) size else File(path).length(), q.getLong(2) * 1000))
                }
            }
        }
        return out
    }

    /** Fotos e vídeos do WhatsApp deste espaço, inclusive os que a galeria não mostra. */
    fun whatsapp(root: File = root()): List<File> {
        val out = ArrayList<File>()
        for (base in listOf("Android/media/com.whatsapp/WhatsApp", "Android/media/com.whatsapp.w4b/WhatsApp Business", "WhatsApp", "WhatsApp Business")) {
            val media = File(root, "$base/Media")
            if (media.isDirectory) media.walkTopDown().filter { kindOf(it.name).let { k -> k == Kind.IMAGE || k == Kind.VIDEO } }
                .map { Core.entry(it.path) }.filter { it.isFile }.forEach { out.add(it) }
        }
        return out.sortedByDescending { it.lastModified() }
    }

    /** Miniatura feita na hora, a partir do arquivo. */
    fun thumb(f: File, size: Int): Bitmap? = quick(f, size) ?: runCatching {
        when (kind(f)) {
            Kind.IMAGE -> decode(f, size)
            Kind.VIDEO -> MediaMetadataRetriever().let { r ->
                try { r.setDataSource(f.path); r.frameAtTime?.let { b -> val s = size.toFloat() / maxOf(b.width, b.height)
                    Bitmap.createScaledBitmap(b, maxOf(1, (b.width * s).toInt()), maxOf(1, (b.height * s).toInt()), true) } } finally { r.release() }
            }
            else -> null
        }
    }.getOrNull()

    /** O caminho curto do Android 10 em diante: aproveita a miniatura que a câmera já grava dentro da foto, quando serve. */
    private fun quick(f: File, size: Int): Bitmap? = if (android.os.Build.VERSION.SDK_INT < 29) null else runCatching {
        val s = android.util.Size(size, size)
        when (kind(f)) {
            Kind.IMAGE -> android.media.ThumbnailUtils.createImageThumbnail(File(f.path), s, null)
            Kind.VIDEO -> android.media.ThumbnailUtils.createVideoThumbnail(File(f.path), s, null)
            else -> null
        }
    }.getOrNull()

    fun decode(f: File, size: Int): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        if (o.outWidth <= 0) return null
        var s = 1
        while (maxOf(o.outWidth, o.outHeight) / (s * 2) >= size) s *= 2
        val b = BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = s }) ?: return null
        val turn = runCatching {
            when (android.media.ExifInterface(f.path).getAttributeInt("Orientation", 1)) { 3 -> 180f; 6 -> 90f; 8 -> 270f; else -> 0f }
        }.getOrDefault(0f)
        return if (turn == 0f) b else Bitmap.createBitmap(b, 0, 0, b.width, b.height, android.graphics.Matrix().apply { postRotate(turn) }, true)
    }

    fun pdfPage(f: File, page: Int, width: Int): Pair<Bitmap, Int>? = runCatching {
        ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY).use { d -> PdfRenderer(d).use { r ->
            r.openPage(page).use { p ->
                val b = Bitmap.createBitmap(width, maxOf(1, width * p.height / p.width), Bitmap.Config.ARGB_8888)
                b.eraseColor(-1); p.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY); b to r.pageCount
            }
        } }
    }.getOrNull()
}

/**
 * Miniaturas guardadas na área de cache do app, para a pasta de fotos abrir de novo sem decodificar tudo outra vez.
 * Nada do que está oculto entra aqui, e o que vai ser ocultado sai antes.
 */
object Minis {
    private fun mark(path: String) = "%08x%08x".format(path.hashCode(), path.reversed().hashCode())
    fun name(f: File, px: Int) = "${mark(f.path)}_${f.length()}_${f.lastModified()}_$px"

    fun load(dir: File?, f: File, px: Int): Bitmap? {
        val saved = dir?.let { File(it, name(f, px)) }
        if (saved != null && saved.isFile) BitmapFactory.decodeFile(saved.path)?.let { return it }
        val b = Data.thumb(f, px) ?: return null
        if (saved != null) runCatching {
            dir.mkdirs()
            val t = File(dir, saved.name + ".tmp" + Thread.currentThread().id)
            t.outputStream().use { o -> b.compress(if (b.hasAlpha()) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 85, o) }
            if (!t.renameTo(saved)) t.delete()
        }
        return b
    }

    /** O arquivo vai ser ocultado: a miniatura dele não pode ficar para trás. */
    fun forget(dir: File, f: File) { val m = mark(f.path) + "_"; dir.listFiles { _, n -> n.startsWith(m) }?.forEach { it.delete() } }

    /** Mantém a pasta dentro de um limite, apagando as mais antigas. */
    fun trim(dir: File, max: Long = 96L shl 20) {
        val all = dir.listFiles() ?: return
        var sum = all.sumOf { it.length() }
        if (sum <= max) return
        for (f in all.sortedBy { it.lastModified() }) { if (sum <= max * 3 / 4) break; sum -= f.length(); f.delete() }
    }
}
