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

enum class Kind { FOLDER, IMAGE, VIDEO, AUDIO, DOC, APK, OTHER }

fun kind(f: File): Kind = if (f.isDirectory) Kind.FOLDER else when (f.extension.lowercase()) {
    "jpg", "jpeg", "png", "gif", "webp", "heic", "heif", "bmp" -> Kind.IMAGE
    "mp4", "mkv", "webm", "3gp", "avi", "mov", "ts", "m4v" -> Kind.VIDEO
    "mp3", "m4a", "aac", "ogg", "opus", "wav", "flac", "amr" -> Kind.AUDIO
    "pdf", "txt", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "ods", "csv", "epub" -> Kind.DOC
    "apk", "apks", "xapk" -> Kind.APK
    else -> Kind.OTHER
}

object Data {
    fun root(): File = Environment.getExternalStorageDirectory()
    fun downloads() = File(root(), Environment.DIRECTORY_DOWNLOADS)

    /** Tudo de um tipo, pelo índice do Android (rápido, sem varrer o aparelho). Do mais novo para o mais velho. */
    fun all(c: Context, want: Kind?, limit: Int = Int.MAX_VALUE): List<File> {
        val out = ArrayList<File>()
        @Suppress("DEPRECATION")
        runCatching {
            c.contentResolver.query(MediaStore.Files.getContentUri("external"), arrayOf(MediaStore.MediaColumns.DATA), null, null,
                MediaStore.MediaColumns.DATE_MODIFIED + " DESC")?.use { q ->
                while (out.size < limit && q.moveToNext()) {
                    val f = File(q.getString(0) ?: continue)
                    if (!f.isFile || f.name.startsWith(".")) continue
                    if (want == null || kind(f) == want) out.add(f)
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
            if (media.isDirectory) media.walkTopDown().filter { it.isFile && kind(it).let { k -> k == Kind.IMAGE || k == Kind.VIDEO } }.forEach { out.add(it) }
        }
        return out.sortedByDescending { it.lastModified() }
    }

    /** Miniatura. Só fica na memória: nada do cofre é gravado em disco. */
    fun thumb(f: File, size: Int): Bitmap? = runCatching {
        when (kind(f)) {
            Kind.IMAGE -> decode(f, size)
            Kind.VIDEO -> MediaMetadataRetriever().let { r ->
                try { r.setDataSource(f.path); r.frameAtTime?.let { b -> val s = size.toFloat() / maxOf(b.width, b.height)
                    Bitmap.createScaledBitmap(b, maxOf(1, (b.width * s).toInt()), maxOf(1, (b.height * s).toInt()), true) } } finally { r.release() }
            }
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
