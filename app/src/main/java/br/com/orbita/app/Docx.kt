package br.com.orbita.app

import java.util.zip.ZipFile

/** Word: letras, títulos, listas numeradas, tabelas, figuras, notas, cabeçalho e rodapé. */
class Docx(z: ZipFile) : Office(z) {
    private val main = z.getEntry("word/document.xml")?.name ?: z.entries().asSequence().first { it.name.startsWith("word/document") && it.name.endsWith(".xml") }.name
    private val styles = LinkedHashMap<String, No>(); private val kinds = HashMap<String, String>(); private var base: String? = null
    private class Nivel(val fmt: String, val text: String, val start: Int, val p: No?, val r: No?)
    private val lists = HashMap<String, Pair<String, Map<Int, Nivel>>>(); private val counts = HashMap<String, IntArray>(); private val started = HashSet<String>()
    private var links = rels(main); private val notes = ArrayList<Pair<String, No>>(); private var foot: Map<String, No> = emptyMap(); private var tail: Map<String, No> = emptyMap()
    private fun pt(v: String?): Double? = v?.toDoubleOrNull()?.div(20)

    fun page(): Pagina {
        val t = types(main); load(t["theme"]); val css = StringBuilder(Documento.TEXT)
        val st = t["styles"]?.let { xml(it) }; st?.all("style")?.forEach { s -> val id = s["styleId"] ?: return@forEach; styles[id] = s; kinds[id] = s["type"].orEmpty(); if (s["type"] == "paragraph" && s["default"].let { it == "1" || it == "true" }) base = id }
        val d = st?.kid("docDefaults"); css.append("p{").append(pCss(d?.kid("pPrDefault", "pPr"))).append("}body{").append(rCss(d?.kid("rPrDefault", "rPr"))).append("}")
        for ((id, _) in styles) { val c = chain(id); if (kinds[id] == "paragraph") css.append(".").append(cls(id)).append("{").append(c.joinToString("") { pCss(it.kid("pPr")) + rCss(it.kid("rPr")) }).append("}") else if (kinds[id] == "character") css.append(".").append(cls(id)).append("{").append(c.joinToString("") { rCss(it.kid("rPr")) }).append("}") }
        t["numbering"]?.let { xml(it) }?.let { n ->
            val abs = n.all("abstractNum").associateBy { it["abstractNumId"].orEmpty() }
            fun levels(a: No?): Map<Int, Nivel> = a?.all("lvl")?.associate { l -> (l["ilvl"]?.toIntOrNull() ?: 0) to Nivel(l.kid("numFmt")?.get("val") ?: "decimal", l.kid("lvlText")?.get("val") ?: "", l.kid("start")?.get("val")?.toIntOrNull() ?: 1, l.kid("pPr"), l.kid("rPr")) } ?: emptyMap()
            for (x in n.all("num")) { val aid = x.kid("abstractNumId")?.get("val").orEmpty(); var a = abs[aid]; a?.kid("numStyleLink")?.get("val")?.let { s -> a = styles[s]?.kid("pPr", "numPr", "numId")?.get("val")?.let { k -> n.all("num").firstOrNull { it["numId"] == k }?.kid("abstractNumId")?.get("val")?.let { abs[it] } } ?: a }
                val m = levels(a).toMutableMap(); var own = aid; for (o in x.all("lvlOverride")) { val i = o["ilvl"]?.toIntOrNull() ?: 0; o.kid("lvl")?.let { l -> levels(No("", emptyMap()).apply { kids += l })[i]?.let { m[i] = it } }; o.kid("startOverride")?.get("val")?.toIntOrNull()?.let { s -> m[i]?.let { m[i] = Nivel(it.fmt, it.text, s, it.p, it.r); own = "n" + x["numId"] } } }
                lists[x["numId"].orEmpty()] = own to m }
        }
        foot = t["footnotes"]?.let { xml(it) }?.all("footnote")?.associateBy { it["id"].orEmpty() }.orEmpty(); tail = t["endnotes"]?.let { xml(it) }?.all("endnote")?.associateBy { it["id"].orEmpty() }.orEmpty()
        val doc = xml(main)!!; doc.kid("background")?.get("color")?.takeIf { it.length == 6 }?.let { css.append("body{background:#$it}") }
        val body = doc.kid("body") ?: doc; val o = StringBuilder(); val sect = body.kid("sectPr") ?: body.find("sectPr")
        fun edge(kind: String, c: String) { val l = sect?.all(kind).orEmpty(); val id = (l.firstOrNull { it["type"] == "first" && sect?.on("titlePg") == true } ?: l.firstOrNull { it["type"] == "default" })?.get("r:id") ?: return; val p = links[id] ?: return; val x = xml(p) ?: return; val keep = links; links = rels(p); val s = StringBuilder(); blocks(x, s); links = keep; if (s.contains("<img") || s.replace(Regex("<[^>]+>|\\s|&nbsp;"), "").isNotEmpty()) o.append("<div class=$c>").append(s).append("</div>") }
        edge("headerReference", "h"); blocks(body, o)
        if (notes.isNotEmpty()) { o.append("<hr class=q>"); var i = 0; while (i < notes.size) { o.append("<div id=n$i style=\"font-size:90%\"><a href=#v$i><sup>${notes[i].first}</sup></a> "); blocks(notes[i].second, o); o.append("</div>"); i++ } }
        edge("footerReference", "f")
        return Pagina(Documento.wrap(css.toString(), o.toString()), figure = ::figure)
    }
    private fun cls(id: String) = "s" + id.hashCode().toString().replace('-', '_')
    private fun chain(id: String?): List<No> { val o = ArrayList<No>(); var k = id; while (k != null && o.size < 20) { val s = styles[k] ?: break; o.add(0, s); k = s.kid("basedOn")?.get("val") }; return o }

    private fun hex(c: No?, k: String = "val", t: String = "themeColor"): String? { c ?: return null
        c[t]?.let { n -> val b = theme[mapOf("text1" to "dk1", "dark1" to "dk1", "text2" to "dk2", "dark2" to "dk2", "background1" to "lt1", "light1" to "lt1", "background2" to "lt2", "light2" to "lt2", "hyperlink" to "hlink", "followedHyperlink" to "folHlink")[n] ?: n]; if (b != null) { val pre = if (t == "themeColor") "theme" else "themeFill"; val tint = c[pre + "Tint"]?.toIntOrNull(16); val shade = c[pre + "Shade"]?.toIntOrNull(16); return "#" + when { tint != null -> mix(b) { h, s, l -> Triple(h, s, l * tint / 255.0 + 1 - tint / 255.0) }; shade != null -> mix(b) { h, s, l -> Triple(h, s, l * shade / 255.0) }; else -> b } } }
        return c[k]?.takeIf { it.length == 6 }?.let { "#$it" } }
    private fun line(b: No?): String? = b?.let { val v = it["val"]; if (v == null || v == "nil" || v == "none") "none" else "${n1(maxOf(.75, (it["sz"]?.toDoubleOrNull() ?: 4.0) / 8))}pt ${when (v) { "double" -> "double"; "dotted" -> "dotted"; "dashed", "dashSmallGap" -> "dashed"; else -> "solid" }} ${hex(it, "color") ?: "#444"}" }

    private fun pCss(p: No?): String { p ?: return ""; val o = StringBuilder()
        for (k in p.kids) when (k.n) {
            "jc" -> o.append("text-align:").append(when (k["val"]) { "center" -> "center"; "right", "end" -> "right"; "both", "distribute" -> "justify"; else -> "left" }).append(";")
            "ind" -> { (pt(k["left"] ?: k["start"]))?.let { o.append("margin-left:min(${n1(maxOf(0.0, it))}pt,24vw);") }; pt(k["right"] ?: k["end"])?.let { o.append("margin-right:min(${n1(maxOf(0.0, it))}pt,12vw);") }; pt(k["hanging"])?.let { o.append("text-indent:-${n1(it)}pt;") } ?: pt(k["firstLine"])?.let { o.append("text-indent:min(${n1(it)}pt,16vw);") } }
            "spacing" -> { pt(k["before"])?.let { o.append("margin-top:${n1(it)}pt;") }; pt(k["after"])?.let { o.append("margin-bottom:${n1(it)}pt;") }; k["line"]?.toDoubleOrNull()?.let { if (k["lineRule"].let { r -> r == null || r == "auto" }) o.append("line-height:${n1(it / 240 * 1.2)};") else if (k["lineRule"] == "exact") o.append("line-height:${n1(it / 20)}pt;") } }
            "shd" -> hex(k, "fill", "themeFill")?.let { o.append("background:$it;") }
            "pBdr" -> for (b in k.kids) if (b.n in setOf("top", "bottom", "left", "right")) o.append("border-${b.n}:${line(b)};padding-${b.n}:${b["space"] ?: "1"}pt;")
        }
        return o.toString() }
    private fun rCss(r: No?): String { r ?: return ""; val o = StringBuilder(); var deco = ""
        for (k in r.kids) when (k.n) {
            "b" -> o.append(if (r.on("b") == true) "font-weight:bold;" else "font-weight:normal;"); "i" -> o.append(if (r.on("i") == true) "font-style:italic;" else "font-style:normal;")
            "u" -> if (r.on("u") == true) deco += " underline" else deco += ""; "strike", "dstrike" -> if (r.on(k.n) == true) deco += " line-through"
            "color" -> hex(k)?.let { o.append("color:$it;") }; "sz" -> k["val"]?.toDoubleOrNull()?.let { o.append("font-size:${n1(it / 2)}pt;") }
            "highlight" -> k["val"]?.let { o.append("background:${if (it == "none") "transparent" else it.lowercase()};") }; "shd" -> hex(k, "fill", "themeFill")?.let { o.append("background:$it;") }
            "position" -> k["val"]?.toDoubleOrNull()?.takeIf { it != 0.0 }?.let { o.append("vertical-align:${n1(it / 2)}pt;") }
            "vertAlign" -> when (k["val"]) { "superscript" -> o.append("vertical-align:super;font-size:70%;"); "subscript" -> o.append("vertical-align:sub;font-size:70%;"); else -> {} }
            "rFonts" -> (family(k["ascii"] ?: k["hAnsi"] ?: (k["asciiTheme"] ?: k["hAnsiTheme"])?.let { fonts[if (it.startsWith("major")) "major" else "minor"] }))?.let { o.append("font-family:$it;") }
            "caps" -> o.append(if (r.on("caps") == true) "text-transform:uppercase;" else "text-transform:none;"); "smallCaps" -> if (r.on("smallCaps") == true) o.append("font-variant:small-caps;"); "vanish" -> if (r.on("vanish") == true) o.append("display:none;")
            "spacing" -> pt(k["val"])?.let { o.append("letter-spacing:${n1(it)}pt;") }; "bdr" -> line(k)?.let { o.append("border:$it;") }
        }
        if (deco.isNotEmpty()) o.append("text-decoration:$deco;"); else if (r.kid("u") != null) o.append("text-decoration:none;")
        return o.toString() }

    private fun blocks(n: No, o: StringBuilder) { for (k in n.kids) when (k.n) { "p" -> par(k, o); "tbl" -> table(k, o); "sdt" -> k.kid("sdtContent")?.let { blocks(it, o) }; "ins", "moveTo", "customXml", "smartTag" -> blocks(k, o); "altChunk" -> {}; "oMathPara" -> o.append("<p style=\"text-align:center\">").also { runs(k, o) }.append("</p>") } }

    private fun par(p: No, o: StringBuilder) {
        val pp = p.kid("pPr"); val sid = pp?.kid("pStyle")?.get("val")?.takeIf { it in styles } ?: base; val c = chain(sid)
        val num = pp?.kid("numPr") ?: c.asReversed().firstNotNullOfOrNull { it.kid("pPr", "numPr") }; val id = num?.kid("numId")?.get("val") ?: c.asReversed().firstNotNullOfOrNull { it.kid("pPr", "numPr", "numId")?.get("val") }
        val lv = num?.kid("ilvl")?.get("val")?.toIntOrNull() ?: 0; val list = id?.takeIf { it != "0" }?.let { lists[it] }; val n = list?.second?.get(lv)
        val head = c.asReversed().firstNotNullOfOrNull { s -> s.kid("pPr", "outlineLvl")?.get("val")?.toIntOrNull() } ?: pp?.kid("outlineLvl")?.get("val")?.toIntOrNull()
        if (pp?.on("pageBreakBefore") == true && o.isNotEmpty()) o.append("<hr class=q>")
        val css = (if (n != null) pCss(n.p) else "") + pCss(pp)
        o.append("<p"); if (sid != null) o.append(" class=").append(cls(sid)); if (head != null && head < 9) o.append(" role=heading aria-level=${head + 1}"); if (css.isNotEmpty()) o.append(" style=\"").append(css).append("\""); o.append(">")
        if (n != null && list != null) {
            val k = counts.getOrPut(list.first) { IntArray(9) { -1 } }; k[lv] = if (k[lv] < 0) n.start else k[lv] + 1; for (i in lv + 1..8) k[i] = -1; for (i in 0 until lv) if (k[i] < 0) k[i] = list.second[i]?.start ?: 1
            val t = if (n.fmt == "bullet") bullet(n.text) else if (n.fmt == "none") "" else Regex("%(\\d)").replace(n.text) { m -> val i = m.groupValues[1].toInt() - 1; count(k.getOrElse(i) { 1 }, list.second[i]?.fmt ?: "decimal") }
            val hang = pt((pp?.kid("ind") ?: n.p?.kid("ind"))?.get("hanging")) ?: 18.0
            if (t.isNotEmpty()) o.append("<span class=n style=\"min-width:${n1(hang)}pt;").append(rCss(pp?.kid("rPr")).replace(Regex("text-decoration:[^;]*;"), "")).append(rCss(n.r).replace(Regex("font-family:[^;]*;"), "")).append("\">").append(esc(t)).append("&nbsp;</span>")
        }
        val at = o.length; field = 0; runs(p, o); if (o.length == at) o.append("<br>"); o.append("</p>\n")
        if (pp?.kid("sectPr") != null && pp.kid("sectPr", "type")?.get("val") != "continuous") o.append("<hr class=q>")
    }
    private fun bullet(t: String): String = when (t.firstOrNull()?.code) { null -> "•"; 0xF0B7, 0x2022, 0xB7 -> "•"; 'o'.code -> "◦"; 0xF0A7, 0x25AA -> "▪"; 0xF0D8 -> "➢"; 0xF0FC -> "✓"; 0xF076 -> "❖"; in 0xF000..0xF0FF -> "•"; else -> t }
    companion object {
        fun count(v: Int, f: String): String = when (f) { "lowerLetter", "upperLetter" -> { val c = 'a' + (v - 1).coerceAtLeast(0) % 26; val s = c.toString().repeat(((v - 1).coerceAtLeast(0) / 26 + 1).coerceAtMost(5)); if (f[0] == 'u') s.uppercase() else s }
            "lowerRoman", "upperRoman" -> { var n = v.coerceIn(0, 3999); val s = StringBuilder(); for ((a, b) in listOf(1000 to "m", 900 to "cm", 500 to "d", 400 to "cd", 100 to "c", 90 to "xc", 50 to "l", 40 to "xl", 10 to "x", 9 to "ix", 5 to "v", 4 to "iv", 1 to "i")) while (n >= a) { s.append(b); n -= a }; if (f[0] == 'u') s.toString().uppercase() else s.toString() }
            "decimalZero" -> "%02d".format(v); "ordinal" -> "${v}º"; "bullet", "none" -> ""; else -> v.toString() }
    }

    private var field = 0
    private fun runs(p: No, o: StringBuilder) { for (k in p.kids) when (k.n) {
        "r" -> run(k, o)
        "hyperlink" -> { val to = k["r:id"]?.let { links[it] } ?: k["anchor"]?.let { "#$it" }; if (to != null) o.append("<a href=\"").append(esc(to)).append("\">"); runs(k, o); if (to != null) o.append("</a>") }
        "bookmarkStart" -> k["name"]?.takeIf { it != "_GoBack" }?.let { o.append("<a id=\"").append(esc(it)).append("\"></a>") }
        "ins", "moveTo", "smartTag", "fldSimple", "customXml", "dir", "bdo" -> runs(k, o); "sdt" -> k.kid("sdtContent")?.let { runs(it, o) }
        "oMath", "oMathPara" -> { o.append("<span style=\"font-family:serif;font-style:italic\">"); math(k, o); o.append("</span>") } } }
    private fun run(r: No, o: StringBuilder) {
        val rp = r.kid("rPr"); val s = StringBuilder()
        for (k in r.kids) when (k.n) {
            "t" -> if (field != 1) s.append(esc(k.words()).replace("  ", " &nbsp;")); "tab" -> if (field != 1) s.append("&emsp;"); "cr" -> s.append("<br>"); "noBreakHyphen" -> s.append("‑")
            "br" -> s.append(if (k["type"] == "page") "<hr class=q>" else "<br>")
            "fldChar" -> field = when (k["fldCharType"]) { "begin" -> 1; "separate" -> 2; else -> 0 }
            "sym" -> s.append(k["char"]?.toIntOrNull(16)?.let { esc(bullet(it.toChar().toString())) } ?: "")
            "drawing", "pict", "object" -> draw(k, s); "AlternateContent" -> (k.kid("Choice")?.takeIf { it.find("txbxContent") != null || it.find("chart") != null || it.find("blip") != null } ?: k.kid("Fallback") ?: k.kid("Choice"))?.let { x -> for (y in x.kids) if (y.n == "drawing" || y.n == "pict") draw(y, s) }
            "footnoteReference" -> note(foot[k["id"]], s); "endnoteReference" -> note(tail[k["id"]], s)
        }
        if (s.isEmpty()) return
        val c = rCss(rp); val st = rp?.kid("rStyle")?.get("val")?.takeIf { it in styles }
        if (c.isEmpty() && st == null) o.append(s) else { o.append("<span"); if (st != null) o.append(" class=").append(cls(st)); if (c.isNotEmpty()) o.append(" style=\"").append(c).append("\""); o.append(">").append(s).append("</span>") }
    }
    private fun note(n: No?, s: StringBuilder) { n ?: return; val i = notes.size; notes += "${i + 1}" to n; s.append("<a id=v$i href=#n$i><sup>${i + 1}</sup></a>") }
    private fun draw(d: No, s: StringBuilder) {
        val ex = d.find("extent"); val w = ex?.get("cx")?.toDoubleOrNull()?.div(9525); val h = ex?.get("cy")?.toDoubleOrNull()?.div(9525)
        val box = ArrayList<No>(); d.each("txbxContent") { box += it }
        val ch = d.find("chart")?.get("r:id"); if (ch != null) { s.append("<div style=\"max-width:${n1(w ?: 500.0)}px;margin:8px auto\">").append(chart(links[ch])).append("</div>"); return }
        val pics = ArrayList<String>(); d.each("blip") { b -> (b.find("svgBlip")?.get("r:embed") ?: b["r:embed"] ?: b["r:link"])?.let { x -> links[x]?.let { pics += it } } }
        if (pics.isEmpty()) d.each("imagedata") { b -> b["r:id"]?.let { x -> links[x]?.let { pics += it } } }
        val vw = d.find("shape")?.get("style")?.let { t -> Regex("""(?:^|;)width:([\d.]+)pt""").find(t)?.groupValues?.get(1)?.toDoubleOrNull()?.times(4 / 3.0) }
        val side = d.find("anchor")?.takeIf { it.find("wrapSquare") != null || it.find("wrapTight") != null }?.find("positionH")?.find("align")?.words()
        for (p in pics) s.append(img(p, (if (pics.size == 1) (w ?: vw)?.let { "width:${n1(it)}px;" } ?: "" else "") + (if (pics.size == 1 && w != null && h != null && w > 0) "aspect-ratio:${n1(w)}/${n1(h)};" else "") + (if (side == "left" || side == "right") "float:$side;max-width:45%;margin:4px 10px;" else "")))
        for (b in box) { s.append("<div class=x>"); val f = field; blocks(b, s); field = f; s.append("</div>") }
    }
    private fun math(m: No, o: StringBuilder) { for (k in m.kids) when (k.n) {
        "r" -> k.all("t").forEach { o.append(esc(it.words())) }
        "f" -> { o.append("<span style=\"display:inline-block;vertical-align:middle;text-align:center\"><span style=\"display:block;border-bottom:1px solid\">"); k.kid("num")?.let { math(it, o) }; o.append("</span>"); k.kid("den")?.let { math(it, o) }; o.append("</span>") }
        "sSup", "sSub", "sSubSup" -> { k.kid("e")?.let { math(it, o) }; k.kid("sub")?.let { o.append("<sub>"); math(it, o); o.append("</sub>") }; k.kid("sup")?.let { o.append("<sup>"); math(it, o); o.append("</sup>") } }
        "rad" -> { k.kid("deg")?.takeIf { it.kids.isNotEmpty() }?.let { o.append("<sup>"); math(it, o); o.append("</sup>") }; o.append("√<span style=\"border-top:1px solid\">"); k.kid("e")?.let { math(it, o) }; o.append("</span>") }
        "nary" -> { o.append(esc(k.kid("naryPr", "chr")?.get("val") ?: "∫")); k.kid("sub")?.let { o.append("<sub>"); math(it, o); o.append("</sub>") }; k.kid("sup")?.let { o.append("<sup>"); math(it, o); o.append("</sup>") }; k.kid("e")?.let { math(it, o) } }
        "d" -> { o.append(esc(k.kid("dPr", "begChr")?.get("val") ?: "(")); k.all("e").forEachIndexed { i, e -> if (i > 0) o.append("|"); math(e, o) }; o.append(esc(k.kid("dPr", "endChr")?.get("val") ?: ")")) }
        "m" -> { o.append("<table style=\"display:inline-table;vertical-align:middle\">"); k.all("mr").forEach { r -> o.append("<tr>"); r.all("e").forEach { o.append("<td>"); math(it, o); o.append("</td>") }; o.append("</tr>") }; o.append("</table>") }
        else -> if (!k.n.endsWith("Pr")) math(k, o) } }

    private fun table(t: No, o: StringBuilder) {
        val tp = t.kid("tblPr"); val sc = chain(tp?.kid("tblStyle")?.get("val")); val bd = (sc.mapNotNull { it.kid("tblPr", "tblBorders") } + listOfNotNull(tp?.kid("tblBorders")))
        fun edge(n: String, alt: String? = null) = bd.asReversed().firstNotNullOfOrNull { it.kid(n) ?: alt?.let { a -> it.kid(a) } }
            val look = tp?.kid("tblLook"); val mask = look?.get("val")?.toIntOrNull(16) ?: 0
        fun flag(n: String, bit: Int) = look?.get(n)?.let { it == "1" || it == "true" } ?: (mask and bit != 0)
        val special = HashMap<String, No>(); for (s in sc) for (x in s.all("tblStylePr")) special[x["type"].orEmpty()] = x
        val grid = t.kid("tblGrid")?.all("gridCol")?.map { it["w"]?.toDoubleOrNull() ?: 0.0 }.orEmpty(); val sum = grid.sum()
        val pad = (listOfNotNull(tp?.kid("tblCellMar")) + sc.asReversed().mapNotNull { it.kid("tblPr", "tblCellMar") }).firstOrNull(); val cp = pad?.let { m -> listOf("top" to "top", "right" to "end", "bottom" to "bottom", "left" to "start").joinToString("") { (a, b) -> pt((m.kid(a) ?: m.kid(b))?.get("w"))?.let { v -> "padding-$a:${n1(minOf(v, 12.0))}pt;" } ?: "" } }.orEmpty()
        val rows = ArrayList<No>(); fun collect(n: No) { for (k in n.kids) when (k.n) { "tr" -> rows += k; "sdt" -> k.kid("sdtContent")?.let { collect(it) }; "ins", "customXml" -> collect(k) } }; collect(t)
        fun cells(r: No): List<No> { val l = ArrayList<No>(); fun c(n: No) { for (k in n.kids) when (k.n) { "tc" -> l += k; "sdt" -> k.kid("sdtContent")?.let { c(it) }; "customXml" -> c(k) } }; c(r); return l }
        class Cel(val n: No, val col: Int, val span: Int, val merge: String?)
        val g = rows.map { r -> var c = r.kid("trPr", "gridBefore")?.get("val")?.toIntOrNull() ?: 0; cells(r).map { x -> val sp = (x.kid("tcPr", "gridSpan")?.get("val")?.toIntOrNull() ?: 1).coerceIn(1, 200); Cel(x, c, sp, x.kid("tcPr", "vMerge")?.let { it["val"] ?: "continue" }).also { c += sp } } }
        o.append("<div class=t><table style=\"").append(if (sum > 6000 || tp?.kid("tblW")?.get("type") == "pct") "width:100%;" else ""); when (tp?.kid("jc")?.get("val")) { "center" -> o.append("margin:0 auto;"); "right", "end" -> o.append("margin-left:auto;") }; o.append("\">")
        if (sum > 0) { o.append("<colgroup>"); for (w in grid) o.append("<col style=\"width:${n1(w / sum * 100)}%\">"); o.append("</colgroup>") }
        for ((ri, r) in g.withIndex()) { o.append("<tr>")
            val before = rows[ri].kid("trPr", "gridBefore")?.get("val")?.toIntOrNull() ?: 0; if (before > 0) o.append("<td colspan=$before style=\"border:0\"></td>")
            for ((ci, x) in r.withIndex()) {
                if (x.merge == "continue") continue
                var down = 1; if (x.merge == "restart") while (ri + down < g.size && g[ri + down].any { it.col == x.col && it.merge == "continue" }) down++
                val tc = x.n.kid("tcPr"); val b = tc?.kid("tcBorders"); val css = StringBuilder(cp); var rc = ""
                val ex = listOfNotNull(special["wholeTable"], special["band1Horz"].takeIf { flag("noHBand", 0x200).not() && (ri - (if (flag("firstRow", 0x20)) 1 else 0)) % 2 == 0 }, special["firstCol"].takeIf { flag("firstColumn", 0x80) && ci == 0 }, special["lastRow"].takeIf { flag("lastRow", 0x40) && ri == g.size - 1 }, special["firstRow"].takeIf { flag("firstRow", 0x20) && ri == 0 })
                for (e in ex) { hex(e.kid("tcPr", "shd"), "fill", "themeFill")?.let { css.append("background:$it;") }; rc += rCss(e.kid("rPr")) }
                fun side(n: String, alt: String, outer: Boolean, inner: String) { val l = line(b?.kid(n) ?: b?.kid(alt)) ?: ex.asReversed().firstNotNullOfOrNull { line(it.kid("tcPr", "tcBorders", n)) } ?: line(if (outer) edge(n, alt) else edge(inner)); if (l != null) css.append("border-$n:$l;") }
                side("top", "top", ri == 0, "insideH"); side("bottom", "bottom", ri + down >= g.size, "insideH"); side("left", "start", ci == 0, "insideV"); side("right", "end", ci == r.size - 1, "insideV")
                hex(tc?.kid("shd"), "fill", "themeFill")?.let { css.append("background:$it;") }; when (tc?.kid("vAlign")?.get("val")) { "center" -> css.append("vertical-align:middle;"); "bottom" -> css.append("vertical-align:bottom;") }
                o.append("<td"); if (x.span > 1) o.append(" colspan=").append(x.span); if (down > 1) o.append(" rowspan=").append(down); if (css.isNotEmpty() || rc.isNotEmpty()) o.append(" style=\"").append(css).append(rc).append("\""); o.append(">"); blocks(x.n, o); o.append("</td>")
            }
            o.append("</tr>") }
        o.append("</table></div>")
    }
}
