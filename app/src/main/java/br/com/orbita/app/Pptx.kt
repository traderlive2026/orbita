package br.com.orbita.app

import java.util.zip.ZipFile

/** PowerPoint: cada slide na posição certa, com fundo, formas, figuras, tabelas e gráficos. */
class Pptx(z: ZipFile) : Office(z) {
    private fun px(v: String?): Double = (v?.toDoubleOrNull() ?: 0.0) / 12700
    private inner class Folha(val path: String) { val x = xml(path); val links = rels(path); val kinds = types(path); val tree = x?.kid("cSld", "spTree") }
    private class Caixa(val x: Double, val y: Double, val w: Double, val h: Double, val rot: Double = 0.0, val fx: Boolean = false, val fy: Boolean = false)
    private var links: Map<String, String> = emptyMap(); private var slide: Folha? = null; private var layout: Folha? = null; private var master: Folha? = null; private var number = 0
    private var defaults: No? = null; private var styles: List<No> = emptyList()

    fun page(): Pagina {
        val p = xml("ppt/presentation.xml")!!; val r = rels("ppt/presentation.xml"); val sz = p.kid("sldSz"); val w = px(sz?.get("cx")).takeIf { it > 0 } ?: 960.0; val h = px(sz?.get("cy")).takeIf { it > 0 } ?: 540.0
        defaults = p.kid("defaultTextStyle"); val o = StringBuilder(); val layouts = HashMap<String, Folha>(); var last = ""
        for (id in p.kid("sldIdLst")?.all("sldId").orEmpty()) {
            number++; val s = Folha(r[id["r:id"]] ?: continue); slide = s
            layout = s.kinds["slideLayout"]?.let { layouts.getOrPut(it) { Folha(it) } }; master = layout?.kinds?.get("slideMaster")?.let { layouts.getOrPut(it) { Folha(it) } }
            val th = master?.kinds?.get("theme").orEmpty(); if (th != last) { load(th); last = th }
            map = (s.x?.kid("clrMapOvr", "overrideClrMapping") ?: master?.x?.kid("clrMap"))?.a.orEmpty()
            o.append("<div class=s style=\"width:${n1(w)}px;height:${n1(h)}px;").append(back()).append("\">")
            val m = master; val l = layout
            if (m?.tree != null && s.x?.get("showMasterSp") != "0" && l?.x?.get("showMasterSp") != "0") { links = m.links; tree(m.tree, o, true) }
            if (l?.tree != null && s.x?.get("showMasterSp") != "0") { links = l.links; tree(l.tree, o, true) }
            links = s.links; s.tree?.let { tree(it, o, false) }
            o.append("</div>\n")
        }
        val css = "html{-webkit-text-size-adjust:none}body{margin:0;background:#2a2a2a;font:18px sans-serif}.s{position:relative;overflow:hidden;margin:0 auto 14px;background:#fff;color:#000;contain:strict;content-visibility:auto;contain-intrinsic-size:${n1(w)}px ${n1(h)}px}.b,.v{position:absolute;box-sizing:border-box}.b{display:flex;flex-direction:column}.b>div{width:100%;overflow-wrap:break-word}p{margin:0;min-height:1em;line-height:1.2;white-space:pre-wrap;position:relative}svg.v{overflow:visible}table{border-collapse:collapse;width:100%;height:100%;table-layout:fixed}td{overflow-wrap:break-word}img{display:block}.fig{font-size:12px;color:#777;border:1px dashed #999;display:block}a{color:inherit}"
        return Pagina(Documento.wrap(css, o.toString(), Math.ceil(w).toInt()), Math.ceil(w).toInt(), ::figure)
    }
    private fun back(): String { for (f in listOf(slide, layout, master)) { val b = f?.x?.kid("cSld", "bg") ?: continue; links = f.links; b.kid("bgPr")?.let { fill(it)?.let { c -> return "background:$c;" } }; b.kid("bgRef")?.let { color(it)?.let { c -> return "background:$c;" } } }; return "" }
    /** Cor, degradê ou figura de preenchimento. Vazio: sem preenchimento; nulo: não diz. */
    private fun fill(n: No?): String? { n ?: return null; for (k in n.kids) when (k.n) { "noFill" -> return "transparent"; "solidFill" -> return color(k)
        "gradFill" -> { val st = k.kid("gsLst")?.all("gs")?.mapNotNull { g -> color(g)?.let { (g["pos"]?.toDoubleOrNull() ?: 0.0) / 1000 to it } }?.sortedBy { it.first }.orEmpty(); if (st.isEmpty()) return null; val l = st.joinToString(",") { "${it.second} ${n1(it.first)}%" }; return if (k.kid("path") != null) "radial-gradient($l)" else "linear-gradient(${n1((k.kid("lin")?.get("ang")?.toDoubleOrNull() ?: 5400000.0) / 60000 + 90)}deg,$l)" }
        "blipFill" -> { val p = links[k.kid("blip")?.get("r:embed")] ?: return null; return "url('${esc(p).replace("'", "%27")}') center/100% 100% no-repeat" }; "pattFill" -> { val a = color(k.kid("fgClr")) ?: return null; val z = color(k.kid("bgClr")) ?: return a; return blend(a, z, k["prst"]?.removePrefix("pct")?.toDoubleOrNull()?.div(100) ?: .15) } }; return null }

    private fun tree(t: No, o: StringBuilder, back: Boolean) { for (k in t.kids) item(k, o, back, null) }
    private fun item(k: No, o: StringBuilder, back: Boolean, g: ((Caixa) -> Caixa)?) { when (k.n) {
        "sp", "cxnSp" -> shape(k, o, back, g); "pic" -> { if (back && k.kid("nvPicPr", "nvPr", "ph") != null) return; picture(k, o, g) }
        "grpSp" -> { val x = k.kid("grpSpPr", "xfrm"); val a = box(x); val co = x?.kid("chOff"); val ce = x?.kid("chExt"); val cx = px(co?.get("x")); val cy = px(co?.get("y")); val sx = px(ce?.get("cx")).let { if (it > 0 && a != null) a.w / it else 1.0 }; val sy = px(ce?.get("cy")).let { if (it > 0 && a != null) a.h / it else 1.0 }
            val f: (Caixa) -> Caixa = { c -> val r = if (a == null) c else Caixa(a.x + (c.x - cx) * sx, a.y + (c.y - cy) * sy, c.w * sx, c.h * sy, c.rot, c.fx, c.fy); g?.invoke(r) ?: r }
            val turn = a != null && (a.rot != 0.0 || a.fx || a.fy); if (turn) { val b = g?.invoke(a!!) ?: a!!; o.append("<div style=\"position:absolute;left:0;top:0;transform-origin:${n1(b.x + b.w / 2)}px ${n1(b.y + b.h / 2)}px;${turn(b)}\">") }
            for (i in k.kids) item(i, o, back, f); if (turn) o.append("</div>") }
        "graphicFrame" -> frame(k, o, g); "AlternateContent" -> (k.kid("Fallback")?.takeIf { it.kids.any { x -> x.n != "#" } } ?: k.kid("Choice"))?.kids?.forEach { item(it, o, back, g) } } }
    private fun box(x: No?): Caixa? { val a = x?.kid("off") ?: return null; val e = x.kid("ext"); return Caixa(px(a["x"]), px(a["y"]), px(e?.get("cx")), px(e?.get("cy")), (x["rot"]?.toDoubleOrNull() ?: 0.0) / 60000, x["flipH"] == "1", x["flipV"] == "1") }
    private fun turn(b: Caixa) = if (b.rot == 0.0 && !b.fx && !b.fy) "" else "transform:" + (if (b.rot != 0.0) "rotate(${n1(b.rot)}deg) " else "") + (if (b.fx || b.fy) "scale(${if (b.fx) -1 else 1},${if (b.fy) -1 else 1})" else "") + ";"
    private fun at(b: Caixa) = "left:${n1(b.x)}px;top:${n1(b.y)}px;width:${n1(b.w)}px;height:${n1(b.h)}px;"

    /** O mesmo lugar reservado no layout e no modelo: de lá vêm posição e letra quando o slide não diz. */
    private fun holders(ph: No?): List<No> { ph ?: return emptyList(); val type = ph["type"] ?: "body"; val idx = ph["idx"]
        fun list(f: Folha?) = f?.tree?.kids?.filter { it.kid("nvSpPr", "nvPr", "ph") != null || it.kid("nvPicPr", "nvPr", "ph") != null }.orEmpty()
            fun p(n: No) = (n.kid("nvSpPr") ?: n.kid("nvPicPr"))?.kid("nvPr", "ph")!!
        fun kind(t: String?) = when (t ?: "body") { "ctrTitle", "title" -> "title"; "subTitle", "obj", "body", "half", "chart", "tbl", "pic", "media", "dgm" -> "body"; else -> t!! }
        val a = (if (idx != null) list(layout).firstOrNull { p(it)["idx"] == idx } else null) ?: list(layout).firstOrNull { (p(it)["type"] ?: "body") == type } ?: list(layout).firstOrNull { kind(p(it)["type"]) == kind(type) && kind(type) == "title" }
        val mt = kind(a?.let { p(it)["type"] } ?: type); val b = list(master).firstOrNull { kind(p(it)["type"]) == mt }; return listOfNotNull(a, b) }

    private fun shape(s: No, o: StringBuilder, back: Boolean, g: ((Caixa) -> Caixa)?) {
        val nv = s.kid("nvSpPr") ?: s.kid("nvCxnSpPr"); if (nv?.kid("cNvPr")?.get("hidden") == "1") return; val ph = nv?.kid("nvPr", "ph"); if (back && ph != null) return
        val up = holders(ph); val sp = s.kid("spPr"); val raw = box(sp?.kid("xfrm")) ?: up.firstNotNullOfOrNull { box(it.kid("spPr", "xfrm")) } ?: return; val b = g?.invoke(raw) ?: raw
        val st = s.kid("style"); val props = listOfNotNull(sp) + up.mapNotNull { it.kid("spPr") }
        val geo = props.firstNotNullOfOrNull { it.kid("prstGeom")?.get("prst") } ?: "rect"; val own = sp?.kid("custGeom")
        val f = (props.firstNotNullOfOrNull { fill(it) } ?: st?.kid("fillRef")?.takeIf { it["idx"] != "0" }?.let { color(it) })?.takeIf { it != "transparent" && s.kid("nvSpPr", "cNvSpPr") != null || s.n == "sp" && it != "transparent" }
        val ln = props.firstNotNullOfOrNull { it.kid("ln") }; val lc = if (ln?.kid("noFill") != null) null else color(ln?.kid("solidFill")) ?: ln?.kid("gradFill", "gsLst")?.all("gs")?.firstOrNull()?.let { color(it) } ?: st?.kid("lnRef")?.takeIf { it["idx"] != "0" }?.let { color(it) }
        val lw = px(ln?.get("w")).let { if (it > 0) it else 1.0 }; val dash = ln?.kid("prstDash")?.get("val")?.takeIf { it != "solid" }
        val flat = own == null && geo in setOf("rect", "roundRect", "ellipse", "flowChartProcess", "flowChartAlternateProcess", "flowChartConnector", "round2SameRect", "snip1Rect", "actionButtonBlank"); val css = StringBuilder(at(b)).append(turn(b))
        if (flat) { if (f != null) css.append("background:$f;"); if (lc != null) css.append("border:${n1(lw)}px ${if (dash != null) "dashed" else "solid"} $lc;")
            val adj = (sp?.kid("prstGeom", "avLst")?.all("gd")?.firstOrNull()?.get("fmla")?.removePrefix("val ")?.toDoubleOrNull() ?: 16667.0) / 100000; when (geo) { "roundRect", "flowChartAlternateProcess", "round2SameRect" -> css.append("border-radius:${n1(minOf(b.w, b.h) * adj)}px;"); "ellipse", "flowChartConnector" -> css.append("border-radius:50%;") } }
        else if (f != null || lc != null) {
            val d = if (own != null) custom(own, b) else preset(geo, maxOf(b.w, .01), maxOf(b.h, .01)) { i, d -> (sp?.kid("prstGeom", "avLst")?.all("gd")?.getOrNull(i)?.get("fmla")?.removePrefix("val ")?.toDoubleOrNull() ?: d) / 100000 }; val line = geo.contains("onnector") || geo == "line"
            val gid = "g${o.length}"; val grad = f?.startsWith("linear") == true || f?.startsWith("radial") == true; val first = if (grad) Regex("#[0-9A-Fa-f]{6}").findAll(f!!).map { it.value }.toList() else emptyList()
            o.append("<svg class=v style=\"$css\">"); if (first.size > 1) o.append("<linearGradient id=$gid gradientTransform=\"rotate(90)\"><stop offset=0 stop-color=\"${first.first()}\"/><stop offset=1 stop-color=\"${first.last()}\"/></linearGradient>")
            val heads = listOf("tailEnd", "headEnd").filter { ln?.kid(it)?.get("type").let { t -> t != null && t != "none" } }; if (heads.isNotEmpty()) o.append("<marker id=m$gid viewBox=\"0 0 10 10\" refX=8 refY=5 markerWidth=5 markerHeight=5 orient=auto-start-reverse><path d=\"M0 0L10 5L0 10z\" fill=\"$lc\"/></marker>")
            o.append("<path d=\"$d\" fill=\"${if (line || f == null) "none" else if (first.size > 1) "url(#$gid)" else if (f.startsWith("#") || f.all { it.isLetter() }) f else first.firstOrNull() ?: "none"}\"").append(if (lc != null) " stroke=\"$lc\" stroke-width=${n1(lw)}" else "").append(if (dash != null) " stroke-dasharray=\"${n1(lw * 4)} ${n1(lw * 3)}\"" else "").append(if ("tailEnd" in heads) " marker-end=\"url(#m$gid)\"" else "").append(if ("headEnd" in heads) " marker-start=\"url(#m$gid)\"" else "").append(" /></svg>")
        }
        val tb = s.kid("txBody"); val has = tb?.all("p")?.any { it.find("t") != null } == true
        if (!has) { if (flat && (f != null || lc != null)) o.append("<div class=v style=\"$css\"></div>"); return }
        val bp = listOfNotNull(tb!!.kid("bodyPr")) + up.mapNotNull { it.kid("txBody", "bodyPr") }; fun bpa(k: String) = bp.firstNotNullOfOrNull { it[k] }
        val c = StringBuilder(if (flat) css else at(b) + (if (b.rot != 0.0) "transform:rotate(${n1(b.rot)}deg);" else "")); val room = if (own == null) inset(geo) else null; fun ins(k: String, d: Double) = n1((bpa(k)?.let { px(it) } ?: d) + (room?.let { r -> when (k) { "lIns" -> r[0] * b.w; "tIns" -> r[1] * b.h; "rIns" -> r[2] * b.w; else -> r[3] * b.h } } ?: 0.0))
        c.append("padding:${ins("tIns", 3.6)}px ${ins("rIns", 7.2)}px ${ins("bIns", 3.6)}px ${ins("lIns", 7.2)}px;justify-content:").append(when (bpa("anchor")) { "ctr" -> "center"; "b" -> "flex-end"; else -> "flex-start" }).append(";")
        if (bpa("wrap") == "none") c.append("white-space:nowrap;"); if (bpa("anchorCtr") == "1") c.append("align-items:center;"); when (bpa("vert")) { "vert" -> c.append("writing-mode:vertical-rl;"); "vert270" -> c.append("writing-mode:vertical-rl;rotate:180deg;"); else -> {} }
        val fs = (bp.firstOrNull()?.kid("normAutofit")?.get("fontScale")?.removeSuffix("%")?.toDoubleOrNull() ?: 100000.0).let { if (it <= 100) it / 100 else it / 100000 }
        val kind = ph?.let { val t = it["type"] ?: "body"; if (t == "title" || t == "ctrTitle") "titleStyle" else if (t in setOf("dt", "ftr", "sldNum")) "otherStyle" else "bodyStyle" }
        styles = listOfNotNull(tb.kid("lstStyle")) + up.mapNotNull { it.kid("txBody", "lstStyle") } + listOfNotNull(kind?.let { master?.x?.kid("txStyles", it) } ?: if (kind == null) defaults else null)
        o.append("<div class=b style=\"$c\"><div${if (bpa("anchorCtr") == "1") " style=\"width:auto;max-width:100%\"" else ""}>"); text(tb, o, fs, color(st?.kid("fontRef"))); o.append("</div></div>")
    }
    private fun text(tb: No, o: StringBuilder, scale: Double, base: String?) {
        val counts = IntArray(10)
        for (p in tb.all("p")) {
            val pp = p.kid("pPr"); val lv = (pp?.get("lvl")?.toIntOrNull() ?: 0).coerceIn(0, 8); val ls = styles.mapNotNull { it.kid("lvl${lv + 1}pPr") }; val ps = listOfNotNull(pp) + ls; val rs = ls.mapNotNull { it.kid("defRPr") }
            fun a(k: String) = ps.firstNotNullOfOrNull { it[k] }
            fun sp(k: String) = ps.firstNotNullOfOrNull { it.kid(k) }
            val size = (p.kids.firstOrNull { it.n == "r" || it.n == "fld" }?.kid("rPr")?.get("sz") ?: p.kid("endParaRPr")?.get("sz") ?: rs.firstNotNullOfOrNull { it["sz"] })?.toDoubleOrNull()?.div(100) ?: 18.0
            fun space(k: String) = sp(k)?.let { it.kid("spcPts")?.get("val")?.toDoubleOrNull()?.div(100) ?: it.kid("spcPct")?.get("val")?.removeSuffix("%")?.toDoubleOrNull()?.div(100000)?.times(size) }
            o.append("<p style=\""); when (a("algn")) { "ctr" -> o.append("text-align:center;"); "r" -> o.append("text-align:right;"); "just" -> o.append("text-align:justify;"); else -> {} }
            space("spcBef")?.let { o.append("margin-top:${n1(it * scale)}px;") }; space("spcAft")?.let { o.append("margin-bottom:${n1(it * scale)}px;") }; sp("lnSpc")?.let { l -> l.kid("spcPct")?.get("val")?.removeSuffix("%")?.toDoubleOrNull()?.let { o.append("line-height:${n1(it / 100000 * 1.18)};") } ?: l.kid("spcPts")?.get("val")?.toDoubleOrNull()?.let { o.append("line-height:${n1(it / 100)}px;") } }
            val ml = px(a("marL")); val ind = px(a("indent")); if (ml != 0.0) o.append("margin-left:${n1(ml)}px;"); if (ind != 0.0) o.append("text-indent:${n1(ind)}px;"); o.append("font-size:${n1(size * scale)}px\">")
            val bu = ps.firstNotNullOfOrNull { x -> x.kids.firstOrNull { it.n == "buNone" || it.n == "buChar" || it.n == "buAutoNum" || it.n == "buBlip" } }; val full = p.find("t") != null
            if (full && bu != null && bu.n != "buNone") { for (i in lv + 1..9) counts[i] = 0
                val m = if (bu.n == "buAutoNum") { val k = counts[lv]++ + (bu["startAt"]?.toIntOrNull() ?: 1); val t = bu["type"].orEmpty(); val n = Docx.count(k, when { t.startsWith("alphaLc") -> "lowerLetter"; t.startsWith("alphaUc") -> "upperLetter"; t.startsWith("romanLc") -> "lowerRoman"; t.startsWith("romanUc") -> "upperRoman"; else -> "decimal" }); if (t.endsWith("ParenBoth")) "($n)" else if (t.endsWith("ParenR")) "$n)" else if (t.endsWith("Plain")) n else "$n." } else { val ch = bu["char"] ?: "•"; val sym = ps.firstNotNullOfOrNull { it.kid("buFont") }?.get("typeface").orEmpty(); if (sym.startsWith("Wingdings") || sym == "Symbol" || ch.any { it.code in 0xF000..0xF0FF }) when (ch.firstOrNull()) { 'ü', '\uF0FC' -> "✓"; 'Ø', '\uF0D8' -> "➢"; 'q', '\uF071' -> "❑"; '§', '\uF0A7' -> "▪"; 'v' -> "❖"; else -> "•" } else ch }
                val bc = ps.firstNotNullOfOrNull { it.kid("buClr") }?.let { color(it) } ?: rs.firstNotNullOfOrNull { color(it.kid("solidFill")) }; val k = ps.firstNotNullOfOrNull { it.kid("buSzPct") }?.get("val")?.toDoubleOrNull()?.div(1000)
                o.append("<span style=\"display:inline-block;text-indent:0;min-width:${n1(maxOf(0.0, -ind))}px;").append(bc?.let { "color:$it;" } ?: "").append(k?.let { "font-size:${n1(it)}%;" } ?: "").append("\">").append(esc(m)).append(if (ind == 0.0) " " else "").append("</span>") } else if (full) counts[lv] = 0
            for (r in p.kids) when (r.n) { "br" -> o.append("<br>")
                "r", "fld" -> { val rp = listOfNotNull(r.kid("rPr")) + rs; fun q(k: String) = rp.firstNotNullOfOrNull { it[k] }
                    val link = r.kid("rPr", "hlinkClick")?.get("r:id")?.let { links[it] }?.takeIf { it.startsWith("http") || it.startsWith("mailto") }; if (link != null) o.append("<a href=\"${esc(link)}\">")
                    o.append("<span style=\""); q("sz")?.toDoubleOrNull()?.let { o.append("font-size:${n1(it / 100 * scale)}px;") }; if (q("b").let { it == "1" || it == "true" }) o.append("font-weight:bold;"); if (q("i").let { it == "1" || it == "true" }) o.append("font-style:italic;")
                    if (q("u").let { it != null && it != "none" }) o.append("text-decoration:underline;") else if (q("strike").let { it != null && it != "noStrike" }) o.append("text-decoration:line-through;"); (r.kid("rPr")?.let { fill(it) } ?: if (link != null) theme["hlink"]?.let { "#$it" } else base ?: rs.firstNotNullOfOrNull { fill(it) })?.let { o.append(if (it.contains("gradient")) "background:$it;-webkit-background-clip:text;color:transparent;" else "color:$it;") } 
                    q("baseline")?.toDoubleOrNull()?.takeIf { it != 0.0 }?.let { o.append("vertical-align:${if (it > 0) "super" else "sub"};font-size:65%;") }; if (q("cap") == "all") o.append("text-transform:uppercase;"); q("spc")?.toDoubleOrNull()?.let { o.append("letter-spacing:${n1(it / 100)}px;") }
                    family(rp.firstNotNullOfOrNull { it.kid("latin")?.get("typeface") }?.let { if (it.startsWith("+mj")) fonts["major"] else if (it.startsWith("+")) fonts["minor"] else it } ?: fonts["minor"])?.let { o.append("font-family:$it;") }
                    o.append("\">").append(if (r.n == "fld" && r["type"] == "slidenum") "$number" else esc(r.kid("t")?.words().orEmpty()).replace("\u000b", "<br>")).append("</span>"); if (link != null) o.append("</a>") } }
            if (!full) o.append("<br>"); o.append("</p>")
        }
    }
    private fun picture(k: No, o: StringBuilder, g: ((Caixa) -> Caixa)?) {
        val up = holders(k.kid("nvPicPr", "nvPr", "ph")); val raw = box(k.kid("spPr", "xfrm")) ?: up.firstNotNullOfOrNull { box(it.kid("spPr", "xfrm")) } ?: return; val b = g?.invoke(raw) ?: raw; val bf = k.kid("blipFill"); val blip = bf?.kid("blip"); val p = links[blip?.find("svgBlip")?.get("r:embed") ?: blip?.get("r:embed")]
        val c = bf?.kid("srcRect"); fun cut(s: String) = (c?.get(s)?.removeSuffix("%")?.toDoubleOrNull() ?: 0.0) / 100000
            val l = cut("l"); val t = cut("t"); val w = 1 - l - cut("r"); val h = 1 - t - cut("b"); val geo = k.kid("spPr", "prstGeom")?.get("prst")
        val ln = k.kid("spPr", "ln"); val lc = color(ln?.kid("solidFill")); o.append("<div class=v style=\"overflow:hidden;${at(b)}${turn(b)}${if (geo == "ellipse") "border-radius:50%;" else if (geo == "roundRect") "border-radius:${n1(minOf(b.w, b.h) * .1667)}px;" else ""}${if (lc != null) "border:${n1(maxOf(1.0, px(ln?.get("w"))))}px solid $lc;" else ""}\">")
        o.append(img(p, if (w > 0 && h > 0) "position:absolute;width:${n1(100 / w)}%;height:${n1(100 / h)}%;left:${n1(-l / w * 100)}%;top:${n1(-t / h * 100)}%" else "width:100%;height:100%")).append("</div>")
    }
    private fun frame(k: No, o: StringBuilder, g: ((Caixa) -> Caixa)?) {
        val raw = box(k.kid("xfrm")) ?: return; val b = g?.invoke(raw) ?: raw; val d = k.kid("graphic", "graphicData") ?: return
        d.kid("chart")?.get("r:id")?.let { o.append("<div class=v style=\"${at(b)}\">").append(chart(links[it])).append("</div>"); return }
        d.kid("relIds")?.let { r -> // SmartArt: o PowerPoint grava junto o desenho pronto.
            val data = links[r["r:dm"]]; val n = Regex("""data(\d*)\.xml""").find(data.orEmpty())?.groupValues?.get(1); val p = links.values.firstOrNull { it.endsWith("/drawing$n.xml") && "diagram" in it } ?: "ppt/diagrams/drawing$n.xml"; val x = xml(p) ?: return; val keep = links; links = rels(p); for (s in x.kid("spTree")?.kids.orEmpty()) item(s, o, false) { c -> val q = Caixa(b.x + c.x, b.y + c.y, c.w, c.h, c.rot, c.fx, c.fy); q }; links = keep; return }
        d.kid("oleObj")?.let { x -> x.find("pic")?.let { picture(it, o, g) }; return }
        val t = d.kid("tbl") ?: return; val cols = t.kid("tblGrid")?.all("gridCol")?.map { px(it["w"]) }.orEmpty(); val tp = t.kid("tblPr"); val styled = tp?.kid("tableStyleId")?.words()?.let { it.isNotEmpty() && it != "{2D5ABB26-0587-4C30-8999-92F81FD0307C}" && it != "{5940675A-B579-460E-94D1-54222C63F5DA}" } == true; val grid = tp?.kid("tableStyleId")?.words() == "{5940675A-B579-460E-94D1-54222C63F5DA}"
        o.append("<div class=v style=\"left:${n1(b.x)}px;top:${n1(b.y)}px;width:${n1(cols.sum().takeIf { it > 0 } ?: b.w)}px\"><table><colgroup>"); for (c in cols) o.append("<col style=\"width:${n1(c)}px\">"); o.append("</colgroup>"); styles = listOfNotNull(defaults)
        t.all("tr").forEachIndexed { ri, r -> o.append("<tr style=\"height:${n1(px(r["h"]))}px\">"); for (c in r.all("tc")) { if (c["hMerge"] == "1" || c["vMerge"] == "1") continue; val cp = c.kid("tcPr"); val head = styled && ri == 0 && tp?.get("firstRow") == "1"
            val bg = fill(cp) ?: if (head) accent(0) else if (styled && tp?.get("bandRow") == "1") "#" + mix(accent(0).drop(1)) { h, s, l -> Triple(h, s, if ((ri + (if (tp["firstRow"] == "1") 1 else 0)) % 2 == 0) .85 else .93) } else null
            o.append("<td"); c["gridSpan"]?.toIntOrNull()?.let { o.append(" colspan=$it") }; c["rowSpan"]?.toIntOrNull()?.let { o.append(" rowspan=$it") }; o.append(" style=\"padding:${n1(cp?.get("marT")?.let { px(it) } ?: 3.6)}px ${n1(cp?.get("marR")?.let { px(it) } ?: 7.2)}px;vertical-align:${when (cp?.get("anchor")) { "ctr" -> "middle"; "b" -> "bottom"; else -> "top" }};"); if (bg != null) o.append("background:$bg;"); if (head) o.append("font-weight:bold;")
            for ((n, s) in listOf("lnL" to "left", "lnR" to "right", "lnT" to "top", "lnB" to "bottom")) { val l = cp?.kid(n); val k2 = color(l?.kid("solidFill")); if (k2 != null) o.append("border-$s:${n1(maxOf(.75, px(l?.get("w"))))}px solid $k2;") else if (styled) o.append("border-$s:1px solid #fff;") else if (grid) o.append("border-$s:1px solid #000;") }
            o.append("\">"); c.kid("txBody")?.let { text(it, o, 1.0, if (head) "#" + (theme["lt1"] ?: "FFFFFF") else null) }; o.append("</td>") }; o.append("</tr>") }
        o.append("</table></div>")
    }
    private fun custom(c: No, b: Caixa): String { val s = StringBuilder(); for (p in c.kid("pathLst")?.all("path").orEmpty()) { val w = p["w"]?.toDoubleOrNull()?.takeIf { it > 0 } ?: (b.w * 12700); val h = p["h"]?.toDoubleOrNull()?.takeIf { it > 0 } ?: (b.h * 12700); var cx = 0.0; var cy = 0.0
        fun pt(n: No): String { cx = (n["x"]?.toDoubleOrNull() ?: 0.0) / w * b.w; cy = (n["y"]?.toDoubleOrNull() ?: 0.0) / h * b.h; return "${n1(cx)} ${n1(cy)} " }
        for (k in p.kids) when (k.n) { "moveTo" -> s.append("M").append(k.all("pt").joinToString("") { pt(it) }); "lnTo" -> s.append("L").append(k.all("pt").joinToString("") { pt(it) }); "cubicBezTo" -> s.append("C").append(k.all("pt").joinToString("") { pt(it) }); "quadBezTo" -> s.append("Q").append(k.all("pt").joinToString("") { pt(it) }); "close" -> s.append("Z")
            "arcTo" -> { val rx = (k["wR"]?.toDoubleOrNull() ?: 0.0) / w * b.w; val ry = (k["hR"]?.toDoubleOrNull() ?: 0.0) / h * b.h; val a = Math.toRadians((k["stAng"]?.toDoubleOrNull() ?: 0.0) / 60000); val d = Math.toRadians((k["swAng"]?.toDoubleOrNull() ?: 0.0) / 60000); val ox = cx - rx * Math.cos(a); val oy = cy - ry * Math.sin(a); for (i in 1..2) { val t = a + d * i / 2; cx = ox + rx * Math.cos(t); cy = oy + ry * Math.sin(t); s.append("A${n1(rx)} ${n1(ry)} 0 0 ${if (d > 0) 1 else 0} ${n1(cx)} ${n1(cy)} ") } } } }; return s.toString() }
    companion object {
        fun blend(a: String, b: String, k: Double): String { val x = a.drop(1).take(6).toIntOrNull(16) ?: return b; val y = b.drop(1).take(6).toIntOrNull(16) ?: return a; return "#" + listOf(16, 8, 0).joinToString("") { "%02x".format(((x shr it and 255) * k + (y shr it and 255) * (1 - k)).toInt()) } }
        /** Onde o texto cabe dentro de cada forma: esquerda, em cima, direita, embaixo. */
        fun inset(g: String): DoubleArray? = when (g) { "ellipse", "flowChartConnector", "donut" -> doubleArrayOf(.146, .146, .146, .146); "rightArrow", "leftArrow", "leftRightArrow" -> doubleArrayOf(0.0, .25, 0.0, .25); "upArrow", "downArrow" -> doubleArrayOf(.25, 0.0, .25, 0.0); "triangle", "flowChartExtract" -> doubleArrayOf(.25, .5, .25, 0.0); "diamond", "flowChartDecision" -> doubleArrayOf(.25, .25, .25, .25); "star5" -> doubleArrayOf(.31, .38, .31, .24); else -> null }
        fun preset(g: String, w: Double, h: Double, adj: (Int, Double) -> Double): String {
            fun poly(vararg p: Double) = "M" + p.toList().chunked(2).joinToString("L") { "${n1(it[0] * w)} ${n1(it[1] * h)}" } + "Z"
            val m = minOf(w, h)
        return when (g) { "line", "straightConnector1" -> "M0 0L${n1(w)} ${n1(h)}"; "bentConnector3", "bentConnector2" -> { val a = adj(0, 50000.0) * w; if (g.endsWith("2")) "M0 0H${n1(w)}V${n1(h)}" else "M0 0H${n1(a)}V${n1(h)}H${n1(w)}" }; "curvedConnector3" -> "M0 0C${n1(w / 2)} 0 ${n1(w / 2)} ${n1(h)} ${n1(w)} ${n1(h)}"
            "triangle", "flowChartExtract" -> { val a = adj(0, 50000.0); poly(a, 0.0, 1.0, 1.0, 0.0, 1.0) }; "rtTriangle" -> poly(0.0, 0.0, 1.0, 1.0, 0.0, 1.0); "diamond", "flowChartDecision" -> poly(.5, 0.0, 1.0, .5, .5, 1.0, 0.0, .5); "parallelogram", "flowChartInputOutput" -> { val a = adj(0, 25000.0) * m / w; poly(a, 0.0, 1.0, 0.0, 1 - a, 1.0, 0.0, 1.0) }; "trapezoid" -> { val a = adj(0, 25000.0) * m / w; poly(a, 0.0, 1 - a, 0.0, 1.0, 1.0, 0.0, 1.0) }
            "homePlate" -> { val a = 1 - adj(0, 50000.0) * m / w; poly(0.0, 0.0, a, 0.0, 1.0, .5, a, 1.0, 0.0, 1.0) }; "chevron" -> { val a = adj(0, 50000.0) * m / w; poly(0.0, 0.0, 1 - a, 0.0, 1.0, .5, 1 - a, 1.0, 0.0, 1.0, a, .5) }; "hexagon" -> { val a = adj(0, 25000.0) * m / w; poly(a, 0.0, 1 - a, 0.0, 1.0, .5, 1 - a, 1.0, a, 1.0, 0.0, .5) }; "octagon" -> poly(.29, 0.0, .71, 0.0, 1.0, .29, 1.0, .71, .71, 1.0, .29, 1.0, 0.0, .71, 0.0, .29); "pentagon" -> poly(.5, 0.0, 1.0, .38, .81, 1.0, .19, 1.0, 0.0, .38)
            "rightArrow", "leftArrow" -> { val t = (1 - adj(0, 50000.0)) / 2; val a = adj(1, 50000.0) * m / w; val p = doubleArrayOf(0.0, t, 1 - a, t, 1 - a, 0.0, 1.0, .5, 1 - a, 1.0, 1 - a, 1 - t, 0.0, 1 - t); if (g[0] == 'l') for (i in p.indices step 2) p[i] = 1 - p[i]; poly(*p) }
            "upArrow", "downArrow" -> { val t = (1 - adj(0, 50000.0)) / 2; val a = adj(1, 50000.0) * m / h; val p = doubleArrayOf(t, 0.0, t, 1 - a, 0.0, 1 - a, .5, 1.0, 1.0, 1 - a, 1 - t, 1 - a, 1 - t, 0.0); if (g[0] == 'u') for (i in 1 until p.size step 2) p[i] = 1 - p[i]; poly(*p) }
            "leftRightArrow" -> { val a = .5 * m / w; poly(0.0, .5, a, 0.0, a, .25, 1 - a, .25, 1 - a, 0.0, 1.0, .5, 1 - a, 1.0, 1 - a, .75, a, .75, a, 1.0) }; "plus", "mathPlus" -> poly(.33, 0.0, .67, 0.0, .67, .33, 1.0, .33, 1.0, .67, .67, .67, .67, 1.0, .33, 1.0, .33, .67, 0.0, .67, 0.0, .33, .33, .33)
            "star5" -> poly(.5, 0.0, .62, .38, 1.0, .38, .69, .62, .81, 1.0, .5, .76, .19, 1.0, .31, .62, 0.0, .38, .38, .38); "star4" -> poly(.5, 0.0, .62, .38, 1.0, .5, .62, .62, .5, 1.0, .38, .62, 0.0, .5, .38, .38)
            "wedgeRectCallout", "wedgeRoundRectCallout" -> "M0 0H${n1(w)}V${n1(h)}H${n1(w * .4)}L${n1(w * (.5 + adj(0, -20833.0)))} ${n1(h * (.5 + adj(1, 62500.0)))}L${n1(w * .17)} ${n1(h)}H0Z"; "arc" -> "M${n1(w / 2)} 0A${n1(w / 2)} ${n1(h / 2)} 0 0 1 ${n1(w)} ${n1(h / 2)}"; "leftBrace", "leftBracket" -> "M${n1(w)} 0Q0 0 0 ${n1(h / 2)}Q0 ${n1(h)} ${n1(w)} ${n1(h)}"; "rightBrace", "rightBracket" -> "M0 0Q${n1(w)} 0 ${n1(w)} ${n1(h / 2)}Q${n1(w)} ${n1(h)} 0 ${n1(h)}"
            "can", "flowChartMagneticDisk" -> { val r = h * .12; "M0 ${n1(r)}A${n1(w / 2)} ${n1(r)} 0 0 1 ${n1(w)} ${n1(r)}V${n1(h - r)}A${n1(w / 2)} ${n1(r)} 0 0 1 0 ${n1(h - r)}Z" }; "donut" -> { val a = adj(0, 25000.0) * m; "M0 ${n1(h / 2)}A${n1(w / 2)} ${n1(h / 2)} 0 1 1 ${n1(w)} ${n1(h / 2)}A${n1(w / 2)} ${n1(h / 2)} 0 1 1 0 ${n1(h / 2)}ZM${n1(a)} ${n1(h / 2)}A${n1(w / 2 - a)} ${n1(h / 2 - a)} 0 1 0 ${n1(w - a)} ${n1(h / 2)}A${n1(w / 2 - a)} ${n1(h / 2 - a)} 0 1 0 ${n1(a)} ${n1(h / 2)}Z" }
            else -> "M0 0H${n1(w)}V${n1(h)}H0Z" }
    } }
}
