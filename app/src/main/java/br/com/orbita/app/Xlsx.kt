package br.com.orbita.app

import java.util.zip.ZipFile

/** Excel: cada folha como tabela, com os números escritos do jeito que a planilha manda. */
class Xlsx(z: ZipFile) : Office(z) {
    private val words = ArrayList<String>(); private class Jeito(val css: String, val fmt: String, val align: Boolean, val wrap: Boolean)
    fun page(): Pagina {
        val wb = xml("xl/workbook.xml")!!; val r = rels("xl/workbook.xml"); val t = types("xl/workbook.xml"); load(t["theme"]); val old = wb.kid("workbookPr")?.get("date1904").let { it == "1" || it == "true" }
        t["sharedStrings"]?.let { z.getEntry(it) }?.let { e -> Xml.read(z.getInputStream(e), "si") { s -> val b = StringBuilder(); fun go(n: No) { for (k in n.kids) if (k.n == "t") b.append(k.words()) else if (k.n == "r") go(k) }; go(s); words += b.toString(); true } }
        val st = t["styles"]?.let { xml(it) }; val jeitos = st?.let { looks(it) }.orEmpty(); val css = StringBuilder(); jeitos.forEachIndexed { i, j -> if (j.css.isNotEmpty()) css.append(".c$i{${j.css}}") }
        val l = wb.kid("sheets")?.all("sheet").orEmpty().filter { it["state"].let { s -> s == null || s == "visible" } }.mapNotNull { s -> val p = r[s["r:id"]] ?: return@mapNotNull null; if (z.getEntry(p) == null) return@mapNotNull null; (s["name"] ?: "Folha") to if ("chartsheets" in p) charts(p) else sheet(p, jeitos, old) }
        return Documento.sheets(l, css.toString(), ::figure)
    }
    private fun rgb(c: No?): String? = c?.let { x -> val b = x["rgb"]?.takeLast(6) ?: x["theme"]?.toIntOrNull()?.let { theme[listOf("lt1", "dk1", "lt2", "dk2", "accent1", "accent2", "accent3", "accent4", "accent5", "accent6", "hlink", "folHlink").getOrNull(it)] } ?: x["indexed"]?.toIntOrNull()?.let { Cores.at(it) } ?: return null; val t = x["tint"]?.toDoubleOrNull() ?: 0.0; "#" + if (t == 0.0) b else mix(b) { h, s, l -> Triple(h, s, if (t < 0) l * (1 + t) else l + (1 - l) * t) } }
    private fun looks(s: No): List<Jeito> {
        val fm = s.kid("numFmts")?.all("numFmt")?.associate { it["numFmtId"] to it["formatCode"].orEmpty() }.orEmpty()
        val fo = s.kid("fonts")?.all("font").orEmpty().mapIndexed { i, f -> (if (f.on("b") == true) "font-weight:bold;" else "") + (if (f.on("i") == true) "font-style:italic;" else "") + (if (f.on("u") == true) "text-decoration:underline;" else if (f.on("strike") == true) "text-decoration:line-through;" else "") + (rgb(f.kid("color"))?.takeIf { it.uppercase() != "#000000" }?.let { "color:$it;" } ?: "") + (f.kid("sz")?.get("val")?.toDoubleOrNull()?.takeIf { i > 0 && it != 11.0 }?.let { "font-size:${n1(it * .92)}pt;" } ?: "") }
        val fi = s.kid("fills")?.all("fill").orEmpty().map { f -> val p = f.kid("patternFill"); if (p != null && p["patternType"].let { it != null && it != "none" && it != "gray125" }) rgb(p.kid("fgColor"))?.let { "background:$it;" } ?: "" else f.kid("gradientFill", "stop")?.let { rgb(it.kid("color")) }?.let { "background:$it;" } ?: "" }
        val bo = s.kid("borders")?.all("border").orEmpty().map { b -> listOf("left", "right", "top", "bottom").joinToString("") { k -> val e = b.kid(k); val v = e?.get("style"); if (v == null || v == "none") "" else "border-$k:${if (v == "thick") 3 else if (v.startsWith("medium")) 2 else if (v == "double") 3 else 1}px ${if (v == "double") "double" else if ("ash" in v) "dashed" else if (v == "dotted" || v == "hair") "dotted" else "solid"} ${rgb(e.kid("color")) ?: "#000"};" } }
        return s.kid("cellXfs")?.all("xf").orEmpty().map { x -> val a = x.kid("alignment"); fun at(l: List<String>, k: String) = l.getOrElse(x[k]?.toIntOrNull() ?: 0) { "" }
            val h = a?.get("horizontal")?.takeIf { it != "general" }
            Jeito(at(fo, "fontId") + at(fi, "fillId") + at(bo, "borderId") + (h?.let { "text-align:${when (it) { "center", "centerContinuous" -> "center"; "right" -> "right"; "justify" -> "justify"; else -> "left" }};" } ?: "") + (a?.get("vertical")?.let { "vertical-align:${when (it) { "top" -> "top"; "center" -> "middle"; else -> "bottom" }};" } ?: "") + (a?.get("indent")?.toIntOrNull()?.takeIf { it > 0 }?.let { "padding-left:${it * 9 + 6}px;" } ?: ""), fm[x["numFmtId"]] ?: Numero.built(x["numFmtId"]?.toIntOrNull() ?: 0), h != null, a?.get("wrapText").let { it == "1" || it == "true" }) }
    }
    private fun spot(r: String): Pair<Int, Int> { var c = 0; var i = 0; while (i < r.length && r[i].isLetter()) c = c * 26 + (r[i++].uppercaseChar() - 'A' + 1); return (r.substring(i).toIntOrNull() ?: 1) - 1 to c - 1 }
    private fun sheet(p: String, js: List<Jeito>, old: Boolean): String {
        val rows = ArrayList<No>(); var cells = 0; var cut = false; var rest: No? = null
        rest = Xml.read(z.getInputStream(z.getEntry(p)), "row") { r -> if (r["hidden"] != "1") { rows += r; cells += r.kids.size }; if (cells > Documento.CELLS) { cut = true; false } else true }
        // Depois de cortar, as junções de células do fim não são lidas: não fazem falta no começo.
        val merge = HashMap<Pair<Int, Int>, Pair<Int, Int>>(); val under = HashSet<Pair<Int, Int>>(); var wide = 0
        for (m in rest.kid("mergeCells")?.all("mergeCell").orEmpty()) { val (a, b) = (m["ref"] ?: continue).split(':').let { if (it.size < 2) return@let null else spot(it[0]) to spot(it[1]) } ?: continue; if ((b.first - a.first + 1L) * (b.second - a.second + 1) > 20000) continue; merge[a] = (b.first - a.first + 1) to (b.second - a.second + 1); for (y in a.first..b.first) for (x in a.second..b.second) if (y to x != a) under += y to x; wide = maxOf(wide, b.second + 1) }
        for (r in rows) r.kids.lastOrNull { it.n == "c" }?.get("r")?.let { wide = maxOf(wide, spot(it).second + 1) }; wide = minOf(wide, 400)
        val width = HashMap<Int, Double>(); val hide = HashSet<Int>(); rest.kid("cols")?.all("col")?.forEach { c -> for (i in (c["min"]?.toIntOrNull() ?: 1) - 1..minOf((c["max"]?.toIntOrNull() ?: 1) - 1, wide)) { if (c["hidden"] == "1") hide += i; c["width"]?.toDoubleOrNull()?.let { width[i] = it * 7 + 5 } } }
        val o = StringBuilder(charts(p)); if (rows.isEmpty()) return o.append("<div class=o>Esta folha está vazia.</div>").toString()
        o.append("<table><tr><th></th>"); for (c in 0 until wide) if (c !in hide) o.append("<th style=\"min-width:${n1((width[c] ?: 64.0).coerceAtMost(400.0) - 13)}px\">").append(Documento.column(c)).append("</th>"); o.append("</tr>")
        var y = -1
        for (r in rows) {
            val at = (r["r"]?.toIntOrNull() ?: (y + 2)) - 1; val gap = at - y - 1; if (gap in 1..60 && y >= -1) for (g in y + 1 until at) { o.append("<tr><th>${g + 1}</th>"); for (c in 0 until wide) if (c !in hide && (g to c) !in under) o.append("<td></td>"); o.append("</tr>") }; y = at
            o.append("<tr><th>").append(y + 1).append("</th>"); var c = 0; val cs = r.kids.filter { it.n == "c" }.iterator(); var k = if (cs.hasNext()) cs.next() else null; var auto = 0
            while (c < wide) {
                val col = k?.get("r")?.let { spot(it).second } ?: auto; val n = if (k != null && col == c) k.also { auto = c + 1; k = if (cs.hasNext()) cs.next() else null } else null
                if (c in hide || (y to c) in under) { c++; continue }
                val s = n?.get("s")?.toIntOrNull(); val j = s?.let { js.getOrNull(it) }; var right = false; var red = false
                val v = n?.kid("v")?.words(); val t = when (n?.get("t")) { "s" -> v?.toIntOrNull()?.let { words.getOrNull(it) }.orEmpty(); "inlineStr" -> { val b = StringBuilder(); n.kid("is")?.each("t") { b.append(it.words()) }; b.toString() }; "b" -> if (v == "1") "VERDADEIRO" else "FALSO"; "str", "e" -> v.orEmpty()
                    else -> v?.toDoubleOrNull()?.let { d -> right = true; Numero.show(d, j?.fmt ?: "General", old).also { red = d < 0 && "[red]" in (j?.fmt?.lowercase() ?: "") } } ?: v.orEmpty() }
                o.append("<td"); val cl = (if (j != null && j.css.isNotEmpty()) "c$s " else "") + (if (right && j?.align != true) "r " else "") + if (j?.wrap == true || '\n' in t) "w" else ""; if (cl.isNotBlank()) o.append(" class=\"").append(cl.trim()).append("\""); merge[y to c]?.let { (a, b) -> if (a > 1) o.append(" rowspan=$a"); if (b > 1) o.append(" colspan=${(c until c + b).count { it !in hide }}") }; if (red) o.append(" style=\"color:red\""); o.append(">").append(esc(t)).append("</td>"); c++
            }
            o.append("</tr>")
        }
        o.append("</table>"); if (cut) o.append(Documento.CUT); return o.toString()
    }
    private fun charts(p: String): String { val d = types(p)["drawing"] ?: return ""; val x = xml(d) ?: return ""; val l = rels(d); val o = StringBuilder(); x.each("chart") { c -> l[c["r:id"]]?.let { val s = chart(it); if (s.isNotEmpty()) o.append("<div style=\"max-width:560px;margin:10px\">").append(s).append("</div>") } }; x.each("blip") { b -> l[b["r:embed"]]?.let { o.append(img(it, "max-width:92vw;max-height:60vh;margin:8px")) } }; return o.toString() }
}

object Cores {
    private const val T = "000000FFFFFFFF000000FF000000FFFFFF00FF00FF00FFFF000000FFFFFFFF000000FF000000FFFFFF00FF00FF00FFFF800000008000000080808000800080008080C0C0C08080809999FF993366FFFFCCCCFFFF660066FF80800066CCCCCCFF000080FF00FFFFFF0000FFFF8000808000000080800000FF00CCFFCCFFFFCCFFCCFFFF9999CCFFFF99CCCC99FFFFCC993366FF33CCCC99CC00FFCC00FF9900FF6600666699969696003366339966003300333300993300993366333399333333"
    fun at(i: Int): String? = if (i == 64) "000000" else if (i == 65) "FFFFFF" else if (i in 0..63) T.substring(i * 6, i * 6 + 6) else null
}

/** Escreve um número no formato da célula: moeda, porcentagem, data, hora, casas decimais. */
object Numero {
    fun built(i: Int) = when (i) { 1 -> "0"; 2 -> "0.00"; 3 -> "#,##0"; 4 -> "#,##0.00"; 5, 6 -> "\"R$\" #,##0"; 7, 8 -> "\"R$\" #,##0.00"; 9 -> "0%"; 10 -> "0.00%"; 11 -> "0.00E+00"; 12, 13 -> "# ?/?"; 14 -> "dd/mm/yyyy"; 15 -> "d-mmm-yy"; 16 -> "d-mmm"; 17 -> "mmm-yy"; 18 -> "h:mm AM/PM"; 19 -> "h:mm:ss AM/PM"; 20 -> "h:mm"; 21 -> "h:mm:ss"; 22 -> "dd/mm/yyyy h:mm"; 37, 38 -> "#,##0"; 39, 40 -> "#,##0.00"; 41, 42 -> "#,##0"; 43 -> "#,##0.00"; 44 -> "\"R$\" #,##0.00"; 45 -> "mm:ss"; 46 -> "[h]:mm:ss"; 47 -> "mm:ss.0"; 48 -> "##0.0E+0"; 49 -> "@"; else -> "General" }
    private val month = listOf("janeiro", "fevereiro", "março", "abril", "maio", "junho", "julho", "agosto", "setembro", "outubro", "novembro", "dezembro"); private val week = listOf("domingo", "segunda-feira", "terça-feira", "quarta-feira", "quinta-feira", "sexta-feira", "sábado")
    private fun plain(v: Double): String { if (v == Math.rint(v) && Math.abs(v) < 1e15) return v.toLong().toString(); if (Math.abs(v) >= 1e15 || Math.abs(v) < 1e-6) return "%.5E".format(java.util.Locale.US, v).replace('.', ','); return java.math.BigDecimal(v).round(java.math.MathContext(11)).stripTrailingZeros().toPlainString().replace('.', ',') }
    fun show(v: Double, f0: String, old: Boolean = false): String {
        if (f0.isEmpty() || f0.equals("General", true) || f0 == "@") return plain(v)
        val part = split(f0); var f = if (part.size > 1 && v < 0) part[1] else if (part.size > 2 && v == 0.0) part[2] else part[0]; val own = part.size > 1 && v < 0
        f = Regex("""\[\$([^\]-]*)(-[^\]]*)?]""").replace(f) { "\"" + it.groupValues[1] + "\"" }; f = Regex("""\[(?![hms]+])[^\]]*]""", RegexOption.IGNORE_CASE).replace(f, "")
        val bare = Regex("\"[^\"]*\"|\\\\.|_.|\\*.").replace(f, ""); if (bare.contains("General", true)) return literal(f.replace(Regex("General", RegexOption.IGNORE_CASE), plain(if (own) -v else v)))
        if (Regex("[dymhs]", RegexOption.IGNORE_CASE).containsMatchIn(bare.replace(Regex("E[+-]"), "")) && v >= 0) return date(v, f, old)
        if (bare.none { it == '0' || it == '#' || it == '?' }) return literal(f)
        var x = if (own) -v else v; if ('%' in bare) x *= 100
        if (Regex("E[+-]", RegexOption.IGNORE_CASE).containsMatchIn(bare)) { val d = bare.substringAfter('.', "").takeWhile { it == '0' || it == '#' }.length; return "%.${d}E".format(java.util.Locale.US, x).replace('.', ',') }
        if ('/' in bare) return plain(x)
        // As posições dos dígitos: antes e depois da vírgula, com o texto em volta preservado.
        val s = StringBuilder(); var i = 0; var done = false; val end = lastDigit(f); val num = StringBuilder()
        while (i < f.length) { val c = f[i]; when {
            c == '"' -> { val e = f.indexOf('"', i + 1).let { if (it < 0) f.length else it }; s.append(f, i + 1, e); i = e + 1 }
            c == '\\' && i + 1 < f.length -> { s.append(f[i + 1]); i += 2 }; c == '_' -> { s.append(' '); i += 2 }; c == '*' -> i += 2
            c in "0#?.," && !done -> { var j = i; while (j <= end) { val q = f[j]; if (q in "0#?.,") num.append(q); if (q == '"') j = f.indexOf('"', j + 1).let { if (it < 0) f.length else it }; j++ }; done = true; i = end + 1; s.append(number(x, num.toString())) }
            else -> { if (c !in "0#?") s.append(c); i++ } } }
        return s.toString().trim()
    }
    private fun lastDigit(f: String): Int { var q = false; var r = -1; var i = 0; while (i < f.length) { if (f[i] == '"') q = !q else if (!q && f[i] == '\\') i++ else if (!q && f[i] in "0#?.,") r = i; i++ }; return r }
    private fun number(x: Double, f0: String): String { val f = f0.trimEnd(','); var v = x; repeat(f0.length - f.length) { v /= 1000 }; val int = f.substringBefore('.'); val dec = f.substringAfter('.', "").filter { it != ',' }; val must = dec.count { it == '0' }; val min = int.count { it == '0' }
        val b = java.math.BigDecimal(v).let { d -> if (Math.abs(v) < 1e15) java.math.BigDecimal(java.lang.Double.toString(v)) else d }.setScale(dec.length, java.math.RoundingMode.HALF_UP); var a = b.abs().toPlainString(); var frac = a.substringAfter('.', ""); a = a.substringBefore('.'); while (frac.length > must && frac.endsWith("0")) frac = frac.dropLast(1); if (min == 0 && a == "0") a = ""; a = a.padStart(min, '0'); if (',' in int) a = a.reversed().chunked(3).joinToString(".").reversed(); return (if (b.signum() < 0) "-" else "") + a + if (frac.isNotEmpty()) ",$frac" else "" }
    private fun literal(f: String): String { val s = StringBuilder(); var i = 0; while (i < f.length) when (f[i]) { '"' -> { val e = f.indexOf('"', i + 1).let { if (it < 0) f.length else it }; s.append(f, i + 1, e); i = e + 1 }; '\\' -> { if (i + 1 < f.length) s.append(f[i + 1]); i += 2 }; '_', '*' -> i += 2; else -> s.append(f[i++]) }; return s.toString().trim() }
    private fun split(f: String): List<String> { val o = ArrayList<String>(); val b = StringBuilder(); var q = false; var i = 0; while (i < f.length) { val c = f[i]; if (c == '"') q = !q; if (c == '\\' && !q && i + 1 < f.length) { b.append(c).append(f[i + 1]); i += 2; continue }; if (c == ';' && !q) { o += b.toString(); b.setLength(0) } else b.append(c); i++ }; o += b.toString(); return o }
    private fun date(v: Double, f: String, old: Boolean): String {
        var days = Math.floor(v).toLong(); var sec = Math.round((v - days) * 86400); if (sec >= 86400) { sec -= 86400; days++ }; val d0 = if (old) days + 1462 else days
        val g = java.util.GregorianCalendar(java.util.TimeZone.getTimeZone("UTC")); g.timeInMillis = (d0 - (if (d0 > 59 || old) 25569 else 25568)) * 86_400_000L; val y = g.get(1); val m = g.get(2); val d = g.get(5); val w = g.get(7) - 1; val h = (sec / 3600).toInt(); val mi = (sec / 60 % 60).toInt(); val se = (sec % 60).toInt(); val pm = Regex("AM/PM|A/P", RegexOption.IGNORE_CASE).containsMatchIn(f); val s = StringBuilder(); var i = 0; var clock = false
        while (i < f.length) { val c = f[i].lowercaseChar(); when {
            c == '"' -> { val e = f.indexOf('"', i + 1).let { if (it < 0) f.length else it }; s.append(f, i + 1, e); i = e + 1 }; c == '\\' -> { if (i + 1 < f.length) s.append(f[i + 1]); i += 2 }; c == '_' || c == '*' -> i += 2
            f.startsWith("AM/PM", i, true) -> { s.append(if (h < 12) "AM" else "PM"); i += 5 }; f.startsWith("A/P", i, true) -> { s.append(if (h < 12) "A" else "P"); i += 3 }
            c == '[' -> { val e = f.indexOf(']', i).let { if (it < 0) f.length - 1 else it }; val all = Math.round(v * 86400); s.append(when (f.getOrElse(i + 1) { 'h' }.lowercaseChar()) { 'h' -> all / 3600; 'm' -> all / 60; else -> all }); clock = true; i = e + 1 }
            c in "ymdhs" -> { var n = 1; while (i + n < f.length && f[i + n].lowercaseChar() == c) n++; fun p(x: Int) = if (n > 1) "%02d".format(x) else "$x"
                when (c) { 'y' -> s.append(if (n > 2) "$y" else "%02d".format(y % 100)); 'd' -> s.append(when (n) { 1, 2 -> p(d); 3 -> week[w].take(3); else -> week[w] }); 'h' -> { s.append(p(if (pm) (h + 11) % 12 + 1 else h)); clock = true }; 's' -> { s.append(p(se)); clock = false }
                    else -> { var k = i + n; while (k < f.length && !f[k].isLetter()) k++; if (n <= 2 && (clock || (k < f.length && f[k].lowercaseChar() == 's'))) { s.append(p(mi)); clock = false } else s.append(when (n) { 1, 2 -> p(m + 1); 3 -> month[m].take(3); 5 -> month[m].take(1).uppercase(); else -> month[m] }) } }; i += n }
            c == '.' && i + 1 < f.length && f[i + 1] == '0' -> { i++; while (i < f.length && f[i] == '0') i++ }
            else -> { s.append(f[i]); i++ } } }
        return s.toString().trim()
    }
}
