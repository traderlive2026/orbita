package br.com.orbita.app

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.InputStream
import java.io.OutputStream
import java.net.URLDecoder

/** Um Drive de mentira na memória, que responde como a API. */
class DriveTeste {
    @get:Rule val tmp = TemporaryFolder()

    private class Fake : Gdrive.Web {
        class N(var name: String, var parent: String, val folder: Boolean, var data: ByteArray = ByteArray(0), var trashed: Boolean = false)
        val all = LinkedHashMap<String, N>(); var n = 0; var short = false
        private val pending = HashMap<String, JSONObject>()
        fun add(name: String, parent: String, folder: Boolean, data: String = ""): String { val id = "i${++n}"; all[id] = N(name, parent, folder, data.toByteArray()); return id }
        private fun meta(id: String, f: N) = JSONObject().put("id", id).put("name", f.name).put("mimeType", if (f.folder) Gdrive.FOLDER else "x/y").put("size", "${f.data.size}")
        private fun ok(s: String = "{}", at: String? = null) = Gdrive.Answer(200, s, at)
        override fun send(method: String, url: String, json: String?, from: InputStream?, length: Long, into: OutputStream?): Gdrive.Answer {
            val body = json?.let { JSONObject(it) }
            val path = url.substringBefore('?'); val q = url.substringAfter('?', "")
            val id = path.substringAfter("/drive/v3/files/", "").substringBefore('/')
            if (path.contains("/upload/")) {
                if (method == "POST") { val k = "s${++n}"; pending[k] = body!!; return ok(at = "https://www.googleapis.com/upload/drive/v3/files/x?k=$k") }
                val m = pending.remove(url.substringAfter("k="))!!
                var data = from!!.readBytes(); assertEquals(length, data.size.toLong()); if (short) data = data.copyOf(data.size - 1)
                val made = add(m.getString("name"), m.getJSONArray("parents").getString(0), false); all[made]!!.data = data
                return ok(meta(made, all[made]!!).toString())
            }
            if (path.endsWith("/copy")) { val s = all[id]!!; add(body!!.getString("name"), body.getJSONArray("parents").getString(0), false, String(s.data)); return ok() }
            if (method == "GET" && id.isEmpty()) {
                val parent = URLDecoder.decode(q.substringAfter("q=").substringBefore('&'), "UTF-8").substringAfter('\'').substringBefore('\'')
                val l = all.filter { it.value.parent == parent && !it.value.trashed }.map { meta(it.key, it.value) }
                return ok(JSONObject().put("files", org.json.JSONArray(l)).toString())
            }
            if (method == "GET") { into!!.write(all[id]!!.data); return ok("") }
            if (method == "POST") return ok(JSONObject().put("id", add(body!!.getString("name"), body.getJSONArray("parents").getString(0), true)).toString())
            val f = all[id] ?: return Gdrive.Answer(404, "{}", null)
            body?.let { if (it.has("name")) f.name = it.getString("name"); if (it.optBoolean("trashed")) f.trashed = true }
            if (q.contains("addParents=")) f.parent = q.substringAfter("addParents=").substringBefore('&')
            return ok()
        }
    }

    @Test fun copiarMoverEnviarBaixar() {
        val fake = Fake(); val d = Gdrive(fake)
        val a = fake.add("A", "root", true); val b = fake.add("B", "root", true)
        fake.add("x.txt", a, false, "um")
        val sub = fake.add("sub", a, true); fake.add("y.txt", sub, false, "dois")
        val folderA = d.list().first { it.name == "A" }
        d.copy(folderA, b)
        val copied = d.list(b).single(); assertEquals("A", copied.name)
        assertEquals(listOf("sub", "x.txt"), d.list(copied.id).map { it.name }.sorted())
        assertThrows(Exception::class.java) { d.copy(folderA, sub) }
        assertThrows(Exception::class.java) { d.move(folderA, a) }
        d.move(folderA, b); assertEquals(listOf("B"), d.list().map { it.name })

        val out = tmp.newFolder("baixados")
        val got = d.download(d.list(b).first { it.id == a }, out)
        assertEquals("um", java.io.File(got, "x.txt").readText()); assertEquals("dois", java.io.File(got, "sub/y.txt").readText())

        d.upload(got, "root")
        val up = d.list().first { it.name == "A" }
        assertEquals(listOf("sub", "x.txt"), d.list(up.id).map { it.name }.sorted())
        d.rename(up, "Z"); d.trash(d.list().first { it.name == "Z" })
        assertEquals(listOf("B"), d.list().map { it.name })
        fake.short = true
        assertThrows(Exception::class.java) { d.upload(java.io.File(got, "x.txt"), "root") }
    }
}
