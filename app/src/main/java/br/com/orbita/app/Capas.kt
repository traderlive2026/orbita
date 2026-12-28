package br.com.orbita.app

import android.content.Context
import android.graphics.Bitmap
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * A capa de uma música que não traz a capa dentro: primeiro uma imagem na pasta, depois a internet.
 * Do que está no Reservado nada é perguntado fora do aparelho.
 */
object Capas {
    class Achado(val artist: String, val track: String, val album: String, val image: String)
    private val NAMES = listOf("cover", "folder", "front", "capa", "albumart", "album")
    private val PICS = setOf("jpg", "jpeg", "png", "webp")

    fun allowed(c: Context) = c.getSharedPreferences("orbita", 0).getBoolean("capas", true)

    /** A imagem da pasta: com o nome da música ou com nome de capa. */
    fun beside(f: File): File? {
        val l = File(f.path).parentFile?.listFiles { x -> x.extension.lowercase() in PICS && x.isFile } ?: return null
        val own = f.nameWithoutExtension.lowercase()
        return l.firstOrNull { it.nameWithoutExtension.lowercase() == own }
            ?: NAMES.firstNotNullOfOrNull { n -> l.firstOrNull { it.nameWithoutExtension.lowercase() == n } }
            ?: l.filter { it.name.startsWith("AlbumArt", true) }.maxByOrNull { it.length() }
    }

    /** Palavras sem acento e sem sinais, para comparar nomes escritos de jeitos diferentes. */
    fun words(s: String): Set<String> = java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "").split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }.toSet()
    private fun bare(s: String) = s.replace(Regex("[(\\[{].*?[)\\]}]"), " ").replace(Regex("\\s-\\s.*(remaster|version|vers[aã]o|live|ao vivo|edit).*", RegexOption.IGNORE_CASE), " ")
    /** "03 - Artista_-_Música (Official Video) 320kbps" vira "Artista - Música". */
    fun clean(s: String) = bare(s.replace('_', ' ')).replace(Regex("^\\s*\\d{1,3}\\s*[-.)]\\s*|^\\s*0\\d\\s+"), "").replace(Regex("\\b(\\d{2,3}\\s?kbps|official|oficial|audio|v[ií]deo|clipe|lyrics?|letra|hd|hq|4k)\\b", RegexOption.IGNORE_CASE), " ").replace(Regex("\\s+"), " ").trim(' ', '-')

    /** Só serve se o artista e o nome da música estiverem os dois no que se procura. Capa errada é pior que nenhuma. */
    fun choose(name: String, album: String?, l: List<Achado>): Achado? {
        val want = words(name); val all = want + words(album ?: ""); if (want.size < 2) return null
        return l.mapNotNull { r ->
            val who = words(r.artist.split(Regex("\\s*[,&;/]\\s*|\\s(feat|ft|e|and|with)\\.?\\s", RegexOption.IGNORE_CASE)).first()); val song = words(bare(r.track)).ifEmpty { words(r.track) }
            val hit = (who + song).count { it in want } / want.size.toFloat()
            if (who.isEmpty() || song.isEmpty() || !want.containsAll(who) || !want.containsAll(song) || (song - who).isEmpty() && hit < 1f || hit < .6f) null
            else r to hit + (if (album != null && words(bare(r.album)).let { it.isNotEmpty() && all.containsAll(it) }) .5f else 0f)
        }.maxByOrNull { it.second }?.first
    }

    private fun get(u: String, max: Int): ByteArray {
        val c = URL(u).openConnection() as HttpURLConnection
        try { c.connectTimeout = 6000; c.readTimeout = 8000; c.setRequestProperty("User-Agent", "Mozilla/5.0"); if (c.responseCode != 200) throw java.io.IOException("${c.responseCode}")
            return c.inputStream.use { i -> val o = java.io.ByteArrayOutputStream(); val b = ByteArray(16384); while (true) { val n = i.read(b); if (n < 0) break; o.write(b, 0, n); if (o.size() > max) throw java.io.IOException("grande demais") }; o.toByteArray() }
        } finally { c.disconnect() }
    }
    private fun ask(q: String, second: Boolean): List<Achado> {
        val t = URLEncoder.encode(q, "UTF-8"); val j = JSONObject(String(get(if (second) "https://itunes.apple.com/search?media=music&entity=song&limit=10&country=BR&term=$t" else "https://api.deezer.com/search?limit=10&q=$t", 2_000_000)))
        val l = j.optJSONArray(if (second) "results" else "data") ?: throw java.io.IOException("sem resposta")
        return (0 until l.length()).mapNotNull { n -> l.optJSONObject(n)?.let { r ->
            if (second) Achado(r.optString("artistName"), r.optString("trackName"), r.optString("collectionName"), r.optString("artworkUrl100").replace("100x100bb", "600x600bb"))
            else { val b = r.optJSONObject("album"); Achado(r.optJSONObject("artist")?.optString("name").orEmpty(), r.optString("title"), b?.optString("title").orEmpty(), b?.optString("cover_xl").orEmpty()) } } }.filter { it.image.startsWith("https://") }
    }

    /** Procura e guarda. O que não existe também é lembrado por um mês, para não perguntar toda hora. */
    @Synchronized fun find(c: Context, f: Peca, i: Data.About, secret: Boolean, size: Int): Bitmap? {
        f.file?.let { beside(it) }?.let { b -> Data.decode(b, size)?.let { return it } }
        if (secret || !allowed(c)) return null
        val file = clean(f.name.substringBeforeLast('.')); val names = listOfNotNull(if (i.title != null && i.artist != null) clean("${i.artist} - ${i.title}") else null, file).distinct().filter { words(it).size > 1 }
        if (names.isEmpty()) return null
        val dir = File(c.cacheDir, "capas"); val kept = File(dir, java.security.MessageDigest.getInstance("SHA-1").digest(names.joinToString("|").lowercase().toByteArray()).joinToString("") { "%02x".format(it) })
        if (kept.length() > 0) Data.decode(kept, size)?.let { return it }
        if (kept.exists() && System.currentTimeMillis() - kept.lastModified() < 30L * 86_400_000) return null
        var answered = true
        for (n in names) for (second in listOf(false, true)) {
            val r = try { choose(n, i.album, ask(n, second)) } catch (e: Exception) { answered = false; null } ?: continue
            try { val b = get(r.image, 4_000_000); val pic = Data.decode(b, size) ?: continue; dir.mkdirs(); kept.writeBytes(b); Minis.trim(dir, 40L shl 20); return pic } catch (e: Exception) { answered = false }
        }
        // Sem internet não é resposta: tenta de novo na próxima vez.
        if (answered) runCatching { dir.mkdirs(); kept.writeBytes(ByteArray(0)) }
        return null
    }
}
