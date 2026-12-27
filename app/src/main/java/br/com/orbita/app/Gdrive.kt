package br.com.orbita.app

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** A API do Google Drive, sem bibliotecas. "Apagar" sempre manda para a lixeira do Drive. */
class Gdrive(private val web: Web) {
    class Item(val id: String, val name: String, val mime: String, val size: Long, val parent: String, val thumb: String = "") {
        val folder get() = mime == FOLDER
        /** Documentos do Google não têm bytes próprios: saem como PDF. */
        val google get() = mime.startsWith("application/vnd.google-apps.") && !folder
    }
    class Answer(val code: Int, val text: String, val location: String?)
    /** O Google respondeu, mas negou o pedido. */
    class Refused(val code: Int, message: String) : IOException(message)
    /** Um pedido à internet. Trocado nos testes. */
    interface Web {
        fun send(method: String, url: String, json: String? = null, from: InputStream? = null, length: Long = 0, into: OutputStream? = null): Answer
    }

    companion object {
        const val FOLDER = "application/vnd.google-apps.folder"
        private const val API = "https://www.googleapis.com/drive/v3/files"
        private const val UP = "https://www.googleapis.com/upload/drive/v3/files"
        private const val FIELDS = "id,name,mimeType,size,thumbnailLink"

        fun skippedText(l: List<String>) = "O resto foi baixado. O Google não deixa baixar estes itens, que continuam no Drive:\n\n" +
            l.take(10).joinToString("\n") + if (l.size > 10) "\n…e mais ${l.size - 10}" else ""
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun call(method: String, url: String, body: JSONObject? = null, into: OutputStream? = null): String {
        val a = web.send(method, url, body?.toString(), into = into)
        check(a)
        return a.text
    }
    private fun check(a: Answer) {
        if (a.code in 200..299) return
        val why = runCatching { JSONObject(a.text).getJSONObject("error").getString("message") }.getOrNull()
        throw Refused(a.code, if (a.code == 403 && why?.contains("has not been used") == true) "Falta ativar a API do Drive no cadastro do Google" else "O Google respondeu ${a.code}" + (why?.let { ": $it" } ?: ""))
    }

    private fun item(o: JSONObject, parent: String) = Item(o.getString("id"), o.optString("name", "arquivo"), o.optString("mimeType"), o.optString("size", "0").toLongOrNull() ?: 0, parent, o.optString("thumbnailLink"))

    fun list(parent: String = "root"): List<Item> {
        val out = ArrayList<Item>()
        var page = ""
        do {
            val o = JSONObject(call("GET", "$API?q=${enc("'$parent' in parents and trashed=false")}&fields=${enc("nextPageToken,files($FIELDS)")}&orderBy=${enc("folder,name_natural")}&pageSize=1000$page"))
            val l = o.getJSONArray("files")
            for (i in 0 until l.length()) out.add(item(l.getJSONObject(i), parent))
            page = o.optString("nextPageToken").let { if (it.isEmpty()) "" else "&pageToken=${enc(it)}" }
        } while (page.isNotEmpty())
        return out
    }

    /** A miniatura que o próprio Drive gera. O endereço precisa ser do Google, porque leva o token. */
    fun thumbnail(i: Item): ByteArray? {
        val host = runCatching { URL(i.thumb).host }.getOrNull() ?: return null
        if (!i.thumb.startsWith("https://") || !(host.endsWith(".googleusercontent.com") || host.endsWith(".google.com"))) return null
        val out = ByteArrayOutputStream()
        return if (web.send("GET", i.thumb, into = out).code in 200..299) out.toByteArray() else null
    }

    fun newFolder(name: String, parent: String): String =
        JSONObject(call("POST", "$API?fields=id", JSONObject().put("name", name).put("mimeType", FOLDER).put("parents", JSONArray().put(parent)))).getString("id")

    fun rename(it: Item, name: String) { call("PATCH", "$API/${it.id}?fields=id", JSONObject().put("name", name)) }
    fun trash(it: Item) { call("PATCH", "$API/${it.id}?fields=id", JSONObject().put("trashed", true)) }

    private fun inside(folder: Item, target: String, depth: Int = 0): Boolean {
        if (folder.id == target) return true
        if (depth > 30) return true
        return list(folder.id).any { it.folder && inside(it, target, depth + 1) }
    }

    /** Há documento do Google? Ele baixa como PDF, então o original não pode ir para a lixeira. */
    fun hasGoogle(it: Item): Boolean = it.google || (it.folder && list(it.id).any { k -> hasGoogle(k) })

    fun move(it: Item, to: String) {
        if (it.parent == to) return
        if (it.folder && inside(it, to)) throw IOException("Não dá para mover uma pasta para dentro dela mesma")
        call("PATCH", "$API/${it.id}?addParents=${enc(to)}&removeParents=${enc(it.parent)}&fields=id")
    }

    fun copy(it: Item, to: String) {
        if (it.folder) {
            if (inside(it, to)) throw IOException("Não dá para copiar uma pasta para dentro dela mesma")
            copyTree(it, to)
        } else call("POST", "$API/${it.id}/copy?fields=id", JSONObject().put("name", it.name).put("parents", JSONArray().put(to)))
    }
    private fun copyTree(it: Item, to: String) {
        val kids = list(it.id)
        val made = newFolder(it.name, to)
        for (k in kids) if (k.folder) copyTree(k, made) else copy(k, made)
    }

    private fun local(it: Item): String {
        val name = it.name.replace('/', '_').replace('\u0000', '_').trimStart('.').ifEmpty { "arquivo" }
        return if (it.google && !name.endsWith(".pdf", true)) "$name.pdf" else name
    }

    /**
     * Baixa um arquivo ou uma pasta inteira para dentro de uma pasta do aparelho, sem escrever por cima.
     * Dentro de uma pasta, o que o Google não transforma em PDF (formulários, atalhos…) é pulado e avisado em [skipped].
     */
    fun download(it: Item, dir: File, moved: (Long) -> Unit = {}, skipped: (String) -> Unit = {}): File =
        Core.staged(dir, local(it)) { f -> pull(it, f, moved, skipped) }

    private fun pull(it: Item, f: File, moved: (Long) -> Unit, skipped: (String) -> Unit) {
        if (it.folder) {
            if (!f.mkdirs()) throw IOException("Não deu para criar a pasta ${it.name}")
            for (k in list(it.id)) {
                val to = Core.free(f, local(k))
                try { pull(k, to, moved, skipped) } catch (e: Refused) {
                    // Só pula o que é mesmo recusa do item; internet, acesso vencido ou excesso de pedidos interrompem.
                    if (!k.google || e.code !in listOf(400, 403, 404)) throw e
                    to.delete(); skipped(k.name)
                }
            }
            return
        }
        f.outputStream().use { o -> call("GET", if (it.google) "$API/${it.id}/export?mimeType=${enc("application/pdf")}" else "$API/${it.id}?alt=media", into = o) }
        if (!it.google && f.length() != it.size) throw IOException("O download de ${it.name} ficou incompleto")
        moved(f.length())
    }

    /** Envia um arquivo ou uma pasta inteira. Só volta sem erro se o Drive confirmar o tamanho. */
    fun upload(f: File, parent: String, moved: (Long) -> Unit = {}) {
        if (f.isDirectory) {
            val kids = f.listFiles() ?: throw IOException("Sem acesso a ${f.name}")
            val made = newFolder(f.name, parent)
            for (k in kids) upload(k, made, moved)
            return
        }
        val meta = JSONObject().put("name", f.name).put("parents", JSONArray().put(parent))
        val start = web.send("POST", "$UP?uploadType=resumable&fields=id,size", meta.toString())
        check(start)
        val to = start.location?.takeIf { it.startsWith("https://www.googleapis.com/") } ?: throw IOException("O Google não aceitou o envio")
        val length = f.length()
        val end = f.inputStream().use { web.send("PUT", to, from = it, length = length) }
        check(end)
        if (JSONObject(end.text).optString("size", "-1").toLongOrNull() != length) throw IOException("O envio de ${f.name} ficou incompleto")
        moved(length)
    }
}

/** A internet de verdade, com o token da conta Google do aparelho. */
class GoogleWeb(private val token: (renew: String?) -> String) : Gdrive.Web {
    override fun send(method: String, url: String, json: String?, from: InputStream?, length: Long, into: OutputStream?): Gdrive.Answer {
        var t = token(null)
        var a = once(t, method, url, json, from, length, into)
        // Token vencido: pede outro e repete. O corpo de um arquivo não dá para reenviar.
        if (a.code == 401 && from == null) { t = token(t); a = once(t, method, url, json, null, 0, into) }
        return a
    }

    private fun once(t: String, method: String, url: String, json: String?, from: InputStream?, length: Long, into: OutputStream?): Gdrive.Answer {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = 10_000; c.readTimeout = 60_000
            c.instanceFollowRedirects = method == "GET"
            c.setRequestProperty("Authorization", "Bearer $t")
            val body = json?.toByteArray()
            if (body != null || from != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", if (from == null) "application/json; charset=UTF-8" else "application/octet-stream")
                c.setFixedLengthStreamingMode(if (from == null) body!!.size.toLong() else length)
                c.outputStream.use { o -> if (from != null) from.copyTo(o, 1 shl 16) else o.write(body!!) }
            }
            val code = c.responseCode
            var text = ""
            if (code in 200..299 && into != null) c.inputStream.use { it.copyTo(into, 1 shl 16) }
            else text = (if (code < 400) c.inputStream else c.errorStream)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
            return Gdrive.Answer(code, text, c.getHeaderField("Location"))
        } finally { c.disconnect() }
    }
}
