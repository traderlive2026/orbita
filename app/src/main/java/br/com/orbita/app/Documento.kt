package br.com.orbita.app

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipFile
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler

/** Um pedaço de XML na memória, mais leve que o DOM. O prefixo (w:, a:, p:) sai do nome. */
class No(val n: String, val a: Map<String, String>) {
    val kids = ArrayList<No>(2); var text = ""
    operator fun get(k: String) = a[k]
    fun kid(vararg path: String): No? { var x: No? = this; for (p in path) x = x?.kids?.firstOrNull { it.n == p }; return x }
    fun all(name: String) = kids.filter { it.n == name }
    fun find(name: String): No? { for (k in kids) { if (k.n == name) return k; k.find(name)?.let { return it } }; return null }
    fun each(name: String, to: (No) -> Unit) { for (k in kids) { if (k.n == name) to(k); k.each(name, to) } }
    fun words(): String = if (kids.isEmpty()) text else kids.joinToString("") { it.words() }
    /** Liga e desliga do Word: a marca sozinha quer dizer "sim". */
    fun on(name: String): Boolean? = kid(name)?.let { it["val"].let { v -> v == null || v !in setOf("0", "false", "off", "none") } }
}

object Xml {
    class Chega : org.xml.sax.SAXException()
    /** [cut]: elementos entregues um a um a [each], sem guardar (planilhas enormes). Devolver falso para de ler. */
    fun read(i: InputStream, cut: String? = null, each: (No) -> Boolean = { true }): No {
        val top = No("", emptyMap()); val pile = ArrayList<No>().apply { add(top) }; val text = StringBuilder()
        val h = object : DefaultHandler() {
            fun flush() { if (text.isNotEmpty()) { val p = pile.last(); val t = text.toString(); text.setLength(0); if (p.kids.isEmpty() && p.text.isEmpty()) p.text = t; if (t.isNotBlank() || p.kids.isNotEmpty() || p.text === t) p.kids.add(No("#", emptyMap()).also { it.text = t }) } }
            override fun startElement(u: String?, l: String?, q: String, at: Attributes) {
                flush(); if (pile.size > 400) throw IOException("Documento com defeito")
                val m = HashMap<String, String>(at.length * 2 + 1)
                for (k in 0 until at.length) { val n = at.getQName(k); m[n] = at.getValue(k) }
                for (k in 0 until at.length) { val n = at.getQName(k); val s = n.substringAfter(':'); if (s !== n && s !in m) m[s] = at.getValue(k) }
                pile.add(No(q.substringAfter(':'), m))
            }
            override fun endElement(u: String?, l: String?, q: String) { flush(); val x = pile.removeAt(pile.size - 1); if (cut != null && x.n == cut) { if (!each(x)) throw Chega() } else pile.last().kids.add(x) }
            override fun characters(c: CharArray, s: Int, n: Int) { text.append(c, s, n) }
            // Nada de buscar definições fora do arquivo.
            override fun resolveEntity(p: String?, s: String?) = InputSource(java.io.StringReader(""))
        }
        i.use { try { SAXParserFactory.newInstance().newSAXParser().parse(it, h) } catch (e: Chega) {} catch (e: org.xml.sax.SAXException) { if (cut == null && top.kids.isEmpty() && pile.size < 3) throw IOException("Documento com defeito") else while (pile.size > 1) { val x = pile.removeAt(pile.size - 1); pile.last().kids.add(x) } } }
        return top.kids.firstOrNull { it.n != "#" } ?: top
    }
}

/** Um documento pronto para a tela: a página e de onde tirar as figuras. */
class Pagina(val html: String, val width: Int = 0, val figure: (String) -> ByteArray? = { null }) { var close: (() -> Unit)? = null }

fun esc(s: String): String { if (s.none { it == '<' || it == '>' || it == '&' || it == '"' || it < ' ' }) return s; val o = StringBuilder(s.length + 16); for (c in s) when (c) { '<' -> o.append("&lt;"); '>' -> o.append("&gt;"); '&' -> o.append("&amp;"); '"' -> o.append("&quot;"); '\n', '\t', '\r' -> o.append(c); else -> if (c >= ' ') o.append(c) }; return o.toString() }
fun n1(v: Double): String { val x = Math.round(v * 100); return if (x % 100 == 0L) (x / 100).toString() else (x / 100.0).toString() }
fun family(f: String?): String? = f?.lowercase()?.let { when { it.isBlank() || it.startsWith("+") -> null
    Regex("courier|consol|mono|menlo|lucida con").containsMatchIn(it) -> "monospace"
    Regex("times|georgia|cambria|garamond|palatino|book|roman|serif|century|baskerville|bodoni|didot|liberation serif|minion").containsMatchIn(it) && "sans" !in it && "century gothic" !in it -> "serif"
    Regex("script|brush|hand|vivaldi|monotype corsiva").containsMatchIn(it) -> "cursive"
    Regex("narrow|condensed|calibri").containsMatchIn(it) -> if ("calibri" in it) "'Carlito','Calibri',sans-serif" else "sans-serif-condensed"
    else -> "sans-serif" } }

object Documento {
    val WORD = setOf("docx", "docm", "dotx", "dotm", "doc", "dot", "odt", "ott", "rtf"); val SLIDE = setOf("pptx", "pptm", "ppsx", "ppsm", "potx", "ppt", "pps", "odp"); val SHEET = setOf("xlsx", "xlsm", "xltx", "xls", "ods", "csv", "tsv")
    val WEB = setOf("html", "htm", "xhtml", "mhtml", "svg", "svgz", "epub")
    val ALL = WORD + SLIDE + SHEET + WEB - "mhtml"

    /** O conteúdo decide: um .doc que na verdade é .docx, RTF ou página da internet abre igual. */
    fun open(f: File): Pagina {
        val h = ByteArray(1024); val n = f.inputStream().use { maxOf(0, it.read(h)) }; val e = f.name.substringAfterLast('.', "").lowercase()
        if (n == 0) throw IOException("Este arquivo está vazio")
        fun has(vararg v: Int) = n >= v.size && v.indices.all { h[it].toInt() and 255 == v[it] }
        if (has(0x50, 0x4B, 3, 4)) { val z = ZipFile(File(f.path)); try { return when {
            z.getEntry("word/document.xml") != null || z.entries().asSequence().any { it.name.startsWith("word/document") } -> Docx(z).page()
            z.getEntry("ppt/presentation.xml") != null -> Pptx(z).page(); z.getEntry("xl/workbook.xml") != null -> Xlsx(z).page()
            z.getEntry("META-INF/container.xml") != null -> epub(z); z.getEntry("content.xml") != null -> Odf(z).page()
            else -> throw IOException("Este documento está com defeito") }.also { it.close = { z.close() } } } catch (e: Throwable) { z.close(); throw e } }
        if (has(0xD0, 0xCF, 0x11, 0xE0)) return Antigo.open(f)
        val t = String(h, 0, n, Charsets.ISO_8859_1).trimStart('\u00EF', '\u00BB', '\u00BF', ' ', '\r', '\n', '\t')
        if (t.startsWith("{\\rtf")) return Rtf(f.readBytes()).page()
        if (e == "csv" || e == "tsv") return csv(f, e == "tsv")
        if (e == "svgz") return svg(java.util.zip.GZIPInputStream(f.inputStream()).use { it.readBytes() })
        if (e == "svg") return svg(f.readBytes())
        if (e in WEB || Regex("<(html|!doctype html|body|table|head|meta)", RegexOption.IGNORE_CASE).containsMatchIn(t)) { if (f.length() > 40 shl 20) throw IOException("Esta página é grande demais"); val b = f.readBytes(); val cs = Regex("""charset=["']?([\w-]+)""", RegexOption.IGNORE_CASE).find(t)?.groupValues?.get(1)
            val s = cs?.let { runCatching { String(b, charset(it)) }.getOrNull() } ?: Core.text(b)
            return Pagina(if (Regex("<meta[^>]+viewport", RegexOption.IGNORE_CASE).containsMatchIn(s)) s else VIEW + s) { p -> beside(f, p) } }
        throw IOException("Este documento está com defeito")
    }
    /** Figura que fica ao lado da página, sem sair da pasta dela. */
    private fun beside(f: File, p: String): ByteArray? { val x = File(f.parentFile, p); return if (Core.inside(x, f.parentFile!!) && x.isFile && x.length() < 40 shl 20) x.readBytes() else null }
    private fun svg(b: ByteArray) = Pagina("$VIEW<style>html,body{margin:0;height:100%;background:#fff}img{width:100%;height:100%;object-fit:contain}</style><img src=\"desenho.svg\">") { if (it == "desenho.svg") b else null }

    const val VIEW = "<!doctype html><meta charset=utf-8><meta name=viewport content=\"width=device-width,initial-scale=1,minimum-scale=1,maximum-scale=8\">"
    fun wrap(css: String, body: String, width: Int = 0) = "<!doctype html><html><head><meta charset=utf-8><meta name=viewport content=\"width=${if (width > 0) "$width" else "device-width,initial-scale=1"},minimum-scale=${if (width > 0) "0.1" else "1"},maximum-scale=8\"><style>$css</style></head><body>$body</body></html>"
    const val TEXT = "html{-webkit-text-size-adjust:none}body{margin:0;padding:20px 18px 60px;font:11pt/1.35 sans-serif;color:#1a1a1a;background:#fff;overflow-wrap:break-word}@media(min-width:800px){body{max-width:760px;margin:0 auto;padding:36px 48px 80px}}p{margin:0;min-height:1em}img{max-width:100%;height:auto}table{border-collapse:collapse;max-width:100%}td,th{vertical-align:top;padding:2px 6px}.t{overflow-x:auto;margin:4px 0}a{color:#1f5fae}.q{border:0;border-top:1px dashed #9996;margin:26px 0}.h{color:#777;font-size:90%;border-bottom:1px solid #9994;margin-bottom:16px;padding-bottom:8px}.f{border-top:1px solid #9994;margin-top:24px;padding-top:8px;color:#777;font-size:90%}.x{border:1px solid #9996;padding:6px 8px;margin:6px 0}.n{display:inline-block;text-indent:0}pre{white-space:pre-wrap}.fig{border:1px dashed #999;color:#777;padding:10px;font-size:9pt;display:inline-block}"
    const val PLAN = "body{margin:0;font:10pt sans-serif;color:#1a1a1a;background:#fff}nav{position:sticky;top:0;left:0;background:#eee;white-space:nowrap;overflow-x:auto;z-index:3;width:100vw}nav a{display:inline-block;padding:12px 16px;color:#1c6b38;text-decoration:none;font-weight:bold}section{display:none}section:target{display:block}table{border-collapse:collapse}td{border:1px solid #d8d8d8;padding:3px 6px;white-space:nowrap;max-width:420px;overflow:hidden;text-overflow:ellipsis;vertical-align:bottom;height:1.3em}td.w{white-space:pre-wrap}th{background:#f1f1f1;color:#777;font-weight:normal;border:1px solid #d8d8d8;padding:3px 6px;position:sticky;left:0}tr:first-child th{top:42px;z-index:2}.r{text-align:right}.o{padding:14px;color:#777}"

    /** Uma folha por vez, com os nomes das folhas em cima. */
    fun sheets(l: List<Pair<String, String>>, css: String, figure: (String) -> ByteArray? = { null }) = Pagina(wrap(PLAN + css, (if (l.size > 1) "<nav>" + l.withIndex().joinToString("") { "<a href=\"#s${it.index}\">${esc(it.value.first)}</a>" } + "</nav>" else "") + l.withIndex().joinToString("") { "<section id=s${it.index}>${it.value.second}</section>" } + if (l.size == 1) "<style>section{display:block}tr:first-child th{top:0}</style>" else "<style>section:first-of-type{display:block}section:target~section,body:has(section:target) section:not(:target){display:none}</style>"), figure = figure)
    fun column(i: Int): String { var n = i + 1; var s = ""; while (n > 0) { n--; s = ('A' + n % 26) + s; n /= 26 }; return s }
    const val CELLS = 120_000
    const val CUT = "<div class=o>A planilha continua. Aqui aparece só o começo, para abrir rápido.</div>"

    private fun csv(f: File, tab: Boolean): Pagina {
        val b = f.inputStream().use { i -> val o = ByteArray(minOf(f.length(), 12L shl 20).toInt()); var p = 0; while (p < o.size) { val r = i.read(o, p, o.size - p); if (r < 0) break; p += r }; o }
        val s = Core.text(b); val head = s.take(4000).lineSequence().firstOrNull().orEmpty()
        val sep = if (tab) '\t' else listOf(';', ',', '\t', '|').maxByOrNull { c -> head.count { it == c } }!!
        val o = StringBuilder("<table>"); var i = 0; var cells = 0; var row = 0; var wide = 0; val body = StringBuilder()
        while (i < s.length && cells < CELLS) {
            body.append("<tr><th>").append(++row).append("</th>"); var c = 0
            while (true) {
                val t = StringBuilder()
                if (i < s.length && s[i] == '"') { i++; while (i < s.length) { if (s[i] == '"') { if (i + 1 < s.length && s[i + 1] == '"') { t.append('"'); i += 2; continue }; i++; break }; t.append(s[i++]) } }
                while (i < s.length && s[i] != sep && s[i] != '\n' && s[i] != '\r') t.append(s[i++])
                body.append(if (t.isNotEmpty() && t.all { it.isDigit() || it in ".,-+ %" }) "<td class=r>" else "<td>").append(esc(t.toString())).append("</td>"); c++; cells++
                if (i < s.length && s[i] == sep) i++ else break
            }
            if (i < s.length && s[i] == '\r') i++; if (i < s.length && s[i] == '\n') i++
            body.append("</tr>"); wide = maxOf(wide, c)
        }
        o.append("<tr><th></th>"); for (k in 0 until wide) o.append("<th>").append(column(k)).append("</th>"); o.append("</tr>").append(body).append("</table>")
        if (i < s.length || f.length() > b.size) o.append(CUT)
        return sheets(listOf(f.name to o.toString()), "")
    }

    private fun epub(z: ZipFile): Pagina {
        fun get(p: String) = z.getEntry(p)?.let { z.getInputStream(it) }
        val opf = Xml.read(get("META-INF/container.xml")!!).find("rootfile")?.get("full-path") ?: throw IOException("Este livro está com defeito")
        val base = opf.substringBeforeLast('/', ""); val o = Xml.read(get(opf) ?: throw IOException("Este livro está com defeito"))
        if (z.getEntry("META-INF/rights.xml") != null) throw IOException("Este livro é protegido e só abre no app da loja")
        val files = HashMap<String, String>(); o.kid("manifest")?.all("item")?.forEach { files[it["id"] ?: ""] = path(base, it["href"] ?: "") }
        val s = StringBuilder(); var left = 60L shl 20
        val spine = o.kid("spine")?.all("itemref")?.mapNotNull { files[it["idref"]] }.orEmpty(); val at = spine.withIndex().associate { it.value to it.index }
        for ((k, p) in spine.withIndex()) {
            val t = get(p)?.use { Core.text(it.readBytes()) } ?: continue; left -= t.length; if (left < 0) break; val dir = p.substringBeforeLast('/', "")
            var b = Regex("<body[^>]*>(.*)</body>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)).find(t)?.groupValues?.get(1) ?: continue
            b = Regex("<(script|style)\\b.*?</\\1>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)).replace(b, "")
            b = Regex("""(src|xlink:href)\s*=\s*["']([^"':]+)["']""").replace(b) { "src=\"" + esc(path(dir, it.groupValues[2])) + "\"" }.replace("<image ", "<img ")
            b = Regex("""\bhref\s*=\s*["']([^"':]*)["']""").replace(b) { m -> val h = m.groupValues[1]; val x = h.substringAfter('#', ""); val to = if (h.startsWith("#")) k else at[path(dir, h.substringBefore('#'))]; "href=\"#" + (if (x.isNotEmpty()) "c${to}_$x" else "c$to") + "\"" }
            b = Regex("""\bid\s*=\s*["']([^"']+)["']""").replace(b) { "id=\"c${k}_${it.groupValues[1]}\"" }
            b = Regex("</?svg[^>]*>|<a\\s+(id=\"[^\"]*\")\\s*/>", RegexOption.IGNORE_CASE).replace(b) { if (it.groupValues[1].isNotEmpty()) "<a ${it.groupValues[1]}></a>" else "" }
            s.append("<div id=c$k>").append(b).append("</div><hr class=q>")
        }
        return Pagina(wrap("$TEXT body{font:13pt/1.55 serif}p{margin:.5em 0}", s.toString())) { p -> get(p)?.use { it.readBytes() } }
    }
    fun path(dir: String, href: String): String { val h = runCatching { java.net.URLDecoder.decode(href.replace("+", "%2B"), "UTF-8") }.getOrDefault(href); val o = ArrayList<String>(); if (!h.startsWith("/")) o.addAll(dir.split('/').filter { it.isNotEmpty() }); for (p in h.split('/')) when (p) { "", "." -> {}; ".." -> o.removeLastOrNull(); else -> o.add(p) }; return o.joinToString("/") }
}

/** O que Word, PowerPoint e Excel têm em comum: ligações, cores do tema e gráficos. */
abstract class Office(protected val z: ZipFile) {
    protected fun xml(p: String): No? = z.getEntry(p)?.let { Xml.read(z.getInputStream(it)) }
    protected fun rels(p: String): Map<String, String> { val d = p.substringBeforeLast('/', ""); return xml("$d/_rels/${p.substringAfterLast('/')}.rels".trimStart('/'))?.all("Relationship")?.associate { (it["Id"] ?: "") to (if (it["TargetMode"] == "External") it["Target"] ?: "" else Documento.path(d, it["Target"] ?: "")) } ?: emptyMap() }
    protected fun types(p: String): Map<String, String> { val d = p.substringBeforeLast('/', ""); return xml("$d/_rels/${p.substringAfterLast('/')}.rels")?.all("Relationship")?.associate { (it["Type"] ?: "").substringAfterLast('/') to Documento.path(d, it["Target"] ?: "") } ?: emptyMap() }
    protected var theme = HashMap<String, String>(); protected var fonts = HashMap<String, String>()
    protected fun load(p: String?) { theme = HashMap(); val t = p?.let { xml(it) } ?: return
        t.find("clrScheme")?.kids?.forEach { k -> (k.kid("srgbClr")?.get("val") ?: k.kid("sysClr")?.get("lastClr"))?.let { theme[k.n] = it } }
        fonts["major"] = t.find("majorFont")?.kid("latin")?.get("typeface").orEmpty(); fonts["minor"] = t.find("minorFont")?.kid("latin")?.get("typeface").orEmpty() }
    protected fun accent(i: Int) = "#" + (theme["accent${i % 6 + 1}"] ?: listOf("4472C4", "ED7D31", "A5A5A5", "FFC000", "5B9BD5", "70AD47")[i % 6])
    protected fun figure(p: String): ByteArray? { val b = z.getEntry(p)?.let { e -> z.getInputStream(e).use { it.readBytes() } } ?: return null; return b }
    protected fun img(p: String?, style: String): String = when { p == null -> ""; "://" in p -> "<span class=fig>Figura que não veio dentro do arquivo</span>"; p.substringAfterLast('.').lowercase() in setOf("emf", "wmf", "wdp") -> "<span class=fig style=\"$style\">Figura em formato antigo do Windows</span>"; else -> "<img loading=lazy src=\"${esc(p)}\" style=\"$style\">" }
    protected fun mix(hex: String, f: (Double, Double, Double) -> Triple<Double, Double, Double>): String { val v = hex.toIntOrNull(16) ?: return hex; val (h, s, l) = hsl(v); val (a, b, c) = f(h, s, l); return rgb(a, b.coerceIn(0.0, 1.0), c.coerceIn(0.0, 1.0)) }
    private fun hsl(v: Int): Triple<Double, Double, Double> { val r = (v shr 16 and 255) / 255.0; val g = (v shr 8 and 255) / 255.0; val b = (v and 255) / 255.0; val x = maxOf(r, g, b); val n = minOf(r, g, b); val l = (x + n) / 2; if (x == n) return Triple(0.0, 0.0, l); val d = x - n; val s = if (l > .5) d / (2 - x - n) else d / (x + n); val h = when (x) { r -> (g - b) / d + (if (g < b) 6 else 0); g -> (b - r) / d + 2; else -> (r - g) / d + 4 }; return Triple(h / 6, s, l) }
    private fun rgb(h: Double, s: Double, l: Double): String { fun k(p: Double, q: Double, t0: Double): Double { val t = (t0 + 1) % 1; return if (t < 1 / 6.0) p + (q - p) * 6 * t else if (t < .5) q else if (t < 2 / 3.0) p + (q - p) * (2 / 3.0 - t) * 6 else p }; val q = if (l < .5) l * (1 + s) else l + s - l * s; val p = 2 * l - q; return listOf(h + 1 / 3.0, h, h - 1 / 3.0).joinToString("") { "%02X".format(Math.round((if (s == 0.0) l else k(p, q, it)) * 255).toInt()) } }
    protected var map: Map<String, String> = emptyMap()
    /** Cor do DrawingML: a do tema, clareada ou escurecida como o arquivo manda. */
    protected fun color(n: No?, own: String? = null): String? {
        val c = n?.kids?.firstOrNull { it.n.endsWith("Clr") } ?: return null
        var h = when (c.n) { "srgbClr" -> c["val"]; "sysClr" -> c["lastClr"] ?: if (c["val"] == "window") "FFFFFF" else "000000"; "schemeClr" -> c["val"].let { v -> if (v == "phClr") own?.removePrefix("#")?.take(6) else theme[map[v] ?: mapOf("tx1" to "dk1", "tx2" to "dk2", "bg1" to "lt1", "bg2" to "lt2")[v] ?: v] }
            "prstClr" -> return c["val"]?.lowercase()?.replace("dk", "dark")?.replace("lt", "light"); "scrgbClr" -> listOf("r", "g", "b").joinToString("") { "%02X".format(((c[it]?.toDoubleOrNull() ?: 0.0) * 255 / 100000).toInt().coerceIn(0, 255)) }; else -> null } ?: return null
        var alpha = 1.0
        for (m in c.kids) { val v = (m["val"]?.removeSuffix("%")?.toDoubleOrNull() ?: continue) / 100000; when (m.n) { "lumMod" -> h = mix(h) { a, b, l -> Triple(a, b, l * v) }; "lumOff" -> h = mix(h) { a, b, l -> Triple(a, b, l + v) }; "satMod" -> h = mix(h) { a, b, l -> Triple(a, b * v, l) }; "shade" -> h = mix(h) { a, b, l -> Triple(a, b, l * (.4 + .6 * v)) }; "tint" -> h = mix(h) { a, b, l -> Triple(a, b, l + (1 - l) * (1 - v)) }; "alpha" -> alpha = v } }
        return if (alpha < 1) "#$h%02X".format((alpha * 255).toInt()) else "#$h"
    }

    /** Gráfico redesenhado com os números que vêm gravados no arquivo. */
    protected fun chart(p: String?): String {
        val c = p?.let { xml(it) } ?: return ""; val area = c.find("plotArea") ?: return ""; val title = c.find("chart")?.kid("title")?.let { t -> val s = StringBuilder(); t.each("t") { s.append(it.words()) }; s.toString() }.orEmpty()
        class Serie(val name: String, val v: List<Double?>, val kind: String, val color: String, val points: Map<Int, String>)
        val series = ArrayList<Serie>(); var cats = listOf<String>()
        fun pts(n: No?): List<String?> { val r = n?.find("strCache") ?: n?.find("numCache") ?: n?.find("numLit") ?: n?.find("strLit") ?: n?.find("lvl") ?: return emptyList(); val k = r.kid("ptCount")?.get("val")?.toIntOrNull() ?: r.all("pt").size; val o = arrayOfNulls<String>(minOf(k, 400)); for (x in r.all("pt")) { val i = x["idx"]?.toIntOrNull() ?: continue; if (i in o.indices) o[i] = x.kid("v")?.words() }; return o.toList() }
        var bars = false
        for (g in area.kids) if (g.n.endsWith("Chart")) { if (g.kid("barDir")?.get("val") == "bar") bars = true
            for (s in g.all("ser")) { val cs = pts(s.kid("cat") ?: s.kid("xVal")).map { it.orEmpty() }; if (cs.size > cats.size) cats = cs
                series += Serie(pts(s.kid("tx")).firstOrNull() ?: s.kid("tx")?.words().orEmpty(), pts(s.kid("val") ?: s.kid("yVal")).map { it?.toDoubleOrNull() }, g.n, color(s.kid("spPr", "solidFill")) ?: color(s.kid("spPr", "ln", "solidFill")) ?: accent(series.size), s.all("dPt").mapNotNull { d -> val i = d.kid("idx")?.get("val")?.toIntOrNull(); val k = color(d.kid("spPr", "solidFill")); if (i != null && k != null) i to k else null }.toMap()) } }
        if (series.isEmpty() || series.all { s -> s.v.all { it == null } }) return ""
        val o = StringBuilder("<svg viewBox=\"0 0 600 360\" style=\"width:100%;height:100%;max-height:100%\" font-family=sans-serif font-size=12 fill=#444>"); if (title.isNotEmpty()) o.append("<text x=300 y=22 text-anchor=middle font-size=17>${esc(title)}</text>")
        fun legend(l: List<Pair<String, String>>) { var x = 20.0; var y = 350.0; for ((n, k) in l.take(12)) { val w = 24 + n.take(22).length * 6.6; if (x + w > 590) break; o.append("<rect x=${n1(x)} y=${y - 9} width=10 height=10 fill=\"$k\"/><text x=${n1(x + 14)} y=$y>${esc(n.take(22))}</text>"); x += w } }
        if (series[0].kind.startsWith("pie") || series[0].kind.startsWith("doughnut") || series[0].kind.startsWith("ofPie")) {
            val s = series[0]; val sum = s.v.sumOf { maxOf(0.0, it ?: 0.0) }; if (sum <= 0) return ""; var a = -Math.PI / 2; val hole = series[0].kind.startsWith("dough"); val names = ArrayList<Pair<String, String>>()
            s.v.forEachIndexed { i, v -> val k = s.points[i] ?: accent(i); names += (cats.getOrNull(i) ?: "${i + 1}") to k; if (v == null || v <= 0) return@forEachIndexed; val d = v / sum * Math.PI * 2; val b = a + d; fun x(t: Double, r: Int) = n1(300 + r * Math.cos(t))
            fun y(t: Double, r: Int) = n1(180 + r * Math.sin(t))
                if (d > 6.28) o.append("<circle cx=300 cy=180 r=140 fill=\"$k\"/>") else o.append("<path d=\"M300 180L${x(a, 140)} ${y(a, 140)}A140 140 0 ${if (d > Math.PI) 1 else 0} 1 ${x(b, 140)} ${y(b, 140)}Z\" fill=\"$k\" stroke=#fff />"); if (d > .25) o.append("<text x=${x(a + d / 2, 100)} y=${y(a + d / 2, 100)} text-anchor=middle fill=#fff>${Math.round(v / sum * 100)}%</text>"); a = b }
            if (hole) o.append("<circle cx=300 cy=180 r=75 fill=#fff />"); legend(names)
        } else {
            val n = maxOf(1, series.maxOf { it.v.size }); val stack = area.find("grouping")?.get("val").orEmpty().contains("tacked"); fun top(i: Int) = series.filter { it.kind.startsWith("bar") }.sumOf { maxOf(0.0, it.v.getOrNull(i) ?: 0.0) }
            var hi = maxOf(0.0, series.maxOf { s -> s.v.maxOf { it ?: 0.0 } }); if (stack) hi = maxOf(hi, (0 until n).maxOf { top(it) }); val lo = minOf(0.0, series.minOf { s -> s.v.minOf { it ?: 0.0 } }); if (hi == lo) hi = lo + 1
            val step = Math.pow(10.0, Math.floor(Math.log10((hi - lo) / 4))).let { u -> val q = (hi - lo) / 4 / u; u * if (q > 5) 10 else if (q > 2) 5 else if (q > 1) 2 else 1 }; val mx = Math.ceil(hi / step) * step; val mn = Math.floor(lo / step) * step
            val barList = series.filter { it.kind.startsWith("bar") }
            if (bars) { fun x(v: Double) = 130 + (v - mn) / (mx - mn) * 450
            var g = mn; while (g <= mx + step / 9) { o.append("<path d=\"M${n1(x(g))} 36V310\" stroke=#ddd /><text x=${n1(x(g))} y=326 text-anchor=middle>${n1(g)}</text>"); g += step }; val h = 274.0 / n
                for (i in 0 until n) { val y0 = 310 - (i + 1) * h; o.append("<text x=124 y=${n1(y0 + h / 2 + 4)} text-anchor=end>${esc(cats.getOrNull(i).orEmpty().take(18))}</text>"); var at = 0.0; barList.forEachIndexed { k, s -> val v = s.v.getOrNull(i) ?: return@forEachIndexed; val t = if (stack) h * .7 else h * .8 / barList.size; val y = y0 + h * .1 + if (stack) 0.0 else t * (barList.size - 1 - k); val a = x(minOf(at, at + v)); val b = x(maxOf(at, at + v)); o.append("<rect x=${n1(a)} y=${n1(y)} width=${n1(b - a)} height=${n1(t)} fill=\"${s.points[i] ?: s.color}\"/>"); if (stack) at += v } } }
            else { fun y(v: Double) = 310 - (v - mn) / (mx - mn) * 274
            var g = mn; while (g <= mx + step / 9) { o.append("<path d=\"M56 ${n1(y(g))}H590\" stroke=#ddd /><text x=52 y=${n1(y(g) + 4)} text-anchor=end>${n1(g)}</text>"); g += step }; val w = 534.0 / n; val skip = maxOf(1, (n * 46) / 534 + if (cats.any { it.length > 7 } && n > 6) 1 else 0)
                for (i in 0 until n) { val x0 = 56 + i * w; if (i % skip == 0) o.append("<text x=${n1(x0 + w / 2)} y=326 text-anchor=middle>${esc(cats.getOrNull(i).orEmpty().take(maxOf(4, (w * skip / 6.4).toInt())))}</text>"); var at = 0.0
                    barList.forEachIndexed { k, s -> val v = s.v.getOrNull(i) ?: return@forEachIndexed; val t = if (stack) w * .7 else w * .8 / barList.size; val x = x0 + w * .1 + if (stack) 0.0 else t * k; val a = y(maxOf(at, at + v)); val b = y(minOf(at, at + v)); o.append("<rect x=${n1(x)} y=${n1(a)} width=${n1(t)} height=${n1(b - a)} fill=\"${s.points[i] ?: s.color}\"/>"); if (stack) at += v } }
                for (s in series) if (!s.kind.startsWith("bar")) { val l = s.v.mapIndexedNotNull { i, v -> v?.let { "${n1(56 + (i + .5) * w)} ${n1(y(it))}" } }; if (s.kind.startsWith("area") && l.isNotEmpty()) o.append("<polygon points=\"${l.first().substringBefore(' ')} ${n1(y(0.0))} ${l.joinToString(" ")} ${l.last().substringBefore(' ')} ${n1(y(0.0))}\" fill=\"${s.color}\" fill-opacity=.6 />") else o.append("<polyline points=\"${l.joinToString(" ")}\" fill=none stroke=\"${s.color}\" stroke-width=3 />") } }
            if (series.size > 1 || series[0].name.isNotEmpty()) legend(series.map { it.name to it.color })
        }
        return o.append("</svg>").toString()
    }
}
