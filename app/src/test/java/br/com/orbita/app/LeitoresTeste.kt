package br.com.orbita.app

import java.io.File
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Os leitores do próprio Órbita: documentos, compactados, textos e imagens que o Android não conhece. */
@RunWith(RobolectricTestRunner::class) @Config(sdk = [34])
class LeitoresTeste {
    @get:Rule val t = TemporaryFolder()
    private fun zip(name: String, vararg l: Pair<String, String>) = File(t.root, name).also { f -> ZipOutputStream(f.outputStream()).use { z -> for ((n, s) in l) { z.putNextEntry(ZipEntry(n)); z.write(s.toByteArray()); z.closeEntry() } } }
    private fun raw(name: String, b64: String) = File(t.root, name).also { it.writeBytes(Base64.getDecoder().decode(b64)) }
    private fun fails(part: String, run: () -> Unit) { val m = try { run(); null } catch (e: java.io.IOException) { e.message }; assertTrue("$m", m != null && part in m) }

    @Test fun word() {
        val f = zip("a.docx", "word/document.xml" to """<w:document xmlns:w="w"><w:body><w:p><w:pPr><w:jc w:val="center"/></w:pPr><w:r><w:rPr><w:b/></w:rPr><w:t>Olá &lt;script&gt;</w:t></w:r></w:p><w:tbl><w:tr><w:tc><w:p><w:r><w:t>célula</w:t></w:r></w:p></w:tc></w:tr></w:tbl></w:body></w:document>""")
        val h = Documento.open(f).html
        assertTrue("Olá &lt;script&gt;" in h); assertFalse("<script" in h); assertTrue("font-weight:bold" in h); assertTrue("text-align:center" in h); assertTrue("<td" in h && "célula" in h)
        // O conteúdo decide: .doc que na verdade é .docx.
        val g = File(t.root, "b.doc"); f.copyTo(g); assertTrue("célula" in Documento.open(g).html)
    }
    @Test fun excel() {
        val f = zip("a.xlsx", "xl/workbook.xml" to """<workbook xmlns:r="r"><sheets><sheet name="Contas" r:id="r1"/></sheets></workbook>""", "xl/_rels/workbook.xml.rels" to """<Relationships><Relationship Id="r1" Type="x/worksheet" Target="worksheets/s.xml"/></Relationships>""",
            "xl/worksheets/s.xml" to """<worksheet><sheetData><row r="1"><c r="A1" t="inlineStr"><is><t>Pão</t></is></c><c r="B1"><v>12.5</v></c></row></sheetData></worksheet>""")
        val h = Documento.open(f).html; assertTrue("Pão" in h); assertTrue("12,5" in h)
    }
    @Test fun powerPoint() {
        val f = zip("a.pptx", "ppt/presentation.xml" to """<p:presentation xmlns:p="p" xmlns:r="r"><p:sldIdLst><p:sldId id="1" r:id="r1"/></p:sldIdLst><p:sldSz cx="9144000" cy="5143500"/></p:presentation>""", "ppt/_rels/presentation.xml.rels" to """<Relationships><Relationship Id="r1" Type="x/slide" Target="slides/s1.xml"/></Relationships>""",
            "ppt/slides/s1.xml" to """<p:sld xmlns:p="p" xmlns:a="a"><p:cSld><p:spTree><p:sp><p:nvSpPr><p:nvPr/></p:nvSpPr><p:spPr><a:xfrm><a:off x="127000" y="0"/><a:ext cx="1270000" cy="635000"/></a:xfrm></p:spPr><p:txBody><a:bodyPr/><a:p><a:r><a:t>Título</a:t></a:r></a:p></p:txBody></p:sp></p:spTree></p:cSld></p:sld>""")
        val p = Documento.open(f); assertEquals(720, p.width); assertTrue("Título" in p.html); assertTrue("left:10px" in p.html)
    }
    @Test fun rtfECsv() {
        val r = File(t.root, "a.rtf").apply { writeText("{\\rtf1\\ansi\\ansicpg1252 cora\\'e7\\'e3o \\b forte\\b0\\par}") }; val h = Documento.open(r).html; assertTrue("coração" in h); assertTrue("font-weight:bold" in h)
        val c = File(t.root, "a.csv").apply { writeText("nome;valor\n\"a;b\";10\n") }; val k = Documento.open(c).html; assertTrue("a;b" in k); assertTrue(">10<" in k)
    }
    @Test fun documentoComDefeito() {
        fails("vazio") { Documento.open(File(t.root, "v.docx").apply { createNewFile() }) }
        fails("defeito") { Documento.open(File(t.root, "x.docx").apply { writeText("isto não é um documento") }) }
        fails("defeito") { Documento.open(zip("y.docx", "nada.txt" to "x")) }
    }
    @Test fun compactados() {
        for ((n, b) in listOf("a.7z" to LZMA2, "b.7z" to BZIP2, "c.tar.xz" to XZ)) {
            // Com o nome errado também abre.
            for (f in listOf(raw(n, b), raw("errado_$n.rar", b))) Pacote.open(f).use { p ->
                val o = java.io.ByteArrayOutputStream(); p.read(null) { i -> if (i.name.endsWith("leia.txt") && "._" !in i.name) o else null }; assertEquals(n, "olá, coração\nsegunda linha\n", o.toString("UTF-8"))
                val d = Pacote.extract(p, t.newFolder(), "saiu", null); assertEquals(2801, File(d, "dentro/Fotos/longo.txt").length()) }
        }
    }
    @Test fun compactadoPerigoso() {
        val f = zip("mau.zip", "../fora.txt" to "x"); Pacote.open(f).use { p -> fails("perigoso") { Pacote.extract(p, t.newFolder(), "s", null) } }; assertNull(Pacote.safe("a/../../b")); assertEquals("a/b", Pacote.safe("/a\\b"))
        fails("defeito") { Pacote.open(File(t.root, "lixo.rar").apply { writeText("não é um compactado, é só um texto") }) }
    }
    @Test fun ordemNatural() = assertEquals(listOf("Foto 2", "Foto 10", "foto 11"), listOf("foto 11", "Foto 10", "Foto 2").sortedWith { a, b -> TelaPacote.natural(a, b) })
    @Test fun textoGrande() {
        val f = File(t.root, "g.txt"); f.outputStream().bufferedWriter().use { w -> for (i in 0 until 50_000) w.write("linha $i com acentuação\r\n"); w.write("x".repeat(9000)) }
        val l = Linhas(f); l.index {}; assertEquals("linha 0 com acentuação", l[0]); assertEquals("linha 49999 com acentuação", l[49_999]); assertEquals(9000, (50_000 until l.count).sumOf { l[it].length }); l.close()
        val u = Linhas(File(t.root, "u.txt").apply { writeBytes(byteArrayOf(-1, -2) + "olá\nção".toByteArray(Charsets.UTF_16LE)) }); u.index {}; assertEquals(listOf("olá", "ção"), (0 until u.count).map { u[it] }); u.close()
        val w = Linhas(File(t.root, "w.txt").apply { writeBytes("maçã\nfim".toByteArray(charset("windows-1252"))) }); w.index {}; assertEquals("maçã", w[0]); w.close()
    }
    @Test fun imagens() {
        val q = Imagem.open(raw("fax.tiff", FAX), 5000) { null }!!; assertEquals(401 to 600, q.w to q.h); val black = q.px.count { it == -0x1000000 }; assertEquals(q.px.size, black + q.px.count { it == -1 }); assertTrue("$black", black in 200_000..239_000)
        val p = Imagem.open(File(t.root, "p.ppm").apply { writeBytes("P6 2 1 255\n".toByteArray() + byteArrayOf(-1, 0, 0, 0, 0, -1)) }, 100) { null }!!; assertEquals(listOf(-0x10000, -0xFFFF01), p.px.toList())
        val g = File(t.root, "g.tga").apply { writeBytes(byteArrayOf(0, 0, 10, 0, 0, 0, 0, 0, 0, 0, 0, 0, 3, 0, 1, 0, 24, 32, -126, 1, 2, 3)) }; assertEquals(List(3) { 0xFF030201.toInt() }, Imagem.open(g, 100) { null }!!.px.toList())
    }
    @Test fun qualLeitor() {
        assertEquals(Leitor2.DOCUMENTO, Tipo.of("a.DOCX")); assertEquals(Leitor2.PACOTE, Tipo.of("a.rar")); assertEquals(Leitor2.FOTO, Tipo.of("a.tif")); assertEquals(Leitor2.TEXTO, Tipo.of("a.json")); assertNull(Tipo.of("a.apk")); assertNull(Tipo.of("semnome"))
        assertEquals(Leitor2.TEXTO, Tipo.guess(File(t.root, "LEIAME").apply { writeText("um texto qualquer") })); assertEquals(Leitor2.PACOTE, Tipo.guess(zip("semfinal", "a.txt" to "x"))); assertEquals(Leitor2.DOCUMENTO, Tipo.guess(zip("sem2", "[Content_Types].xml" to "x"))); assertNull(Tipo.guess(File(t.root, "bin").apply { writeBytes(ByteArray(50) { it.toByte() }) })); assertNull(Tipo.guess(zip("app", "AndroidManifest.xml" to "x")))
    }
    private companion object {
        const val LZMA2 = "N3q8ryccAAMMahDW5wAAAAAAAAAcAAAAAAAAADuXFBPgCw4APV0AN5sUpsDgLLdkSrICD3E0S+1qb4zQDmjtKFTnJbFUNfaGJvqM5fzOdHU8yHCA89jCxvoSJuBFUNSnWNUAAADgASUAml0AAIEzB64P0jOAPUDAkNL/dKH4cgkQh/trBdRX" +
            "qIKvy+4bjZHsHykqdJFOTyVELgOE1GBU0rk/ST8WgZ3IavTdzH1O+x+PQPiFcZ+3VUAIDEtIMpvV2H06FE5raxiRo8SJKCONmKtm9UUL4izk9CExHmcdGrVW+LCsWBb4ImQS+0te607dzCXpDcHhUrdtTAvV5niOdI0QAAAAAAAXBkUBCYCi" +
            "AAcLAQABISEBFgyBJgoBFv/RJgAA"
        const val BZIP2 = "N3q8ryccAAOlnDscAgEAAAAAAAAiAAAAAAAAAJ2Bmu1CWmg2MUFZJlNZR/LZYgADKlGUABBABC7l3gAogAgAIABQo0ZA0aZGgiqNNNNAPRNMpc0nLNVAbb1827gAQY0AEGABBrOKdWteLVAEHWiqA6EgBBvh3x9+LuSKcKEgj+WyxAAAgTMH" +
            "rg/TqbJ9QMCQzuXLdvZVPbtIjGptiEhzlvN8DU9Fj1E+tL0863chJCIyjTX8R1I8ku34oq7kLEv8YNMO5selSwOKvxxNl+9kseCoYV/2+5KN2PDC5nEhkwAqpIFNKBsKHRaQE46yintzSM19VIg271gs46a5ua/kiE8+5MJJ+1CbfExK62Ba" +
            "ing5P1U+eoDRGL+tiOzN//cBQAAXBmIBCYCgAAcLAQABIwMBAQVdAACAAAyBJgoBbxc4pAAA"
        const val XZ = "/Td6WFoAAATm1rRGAgAhARYAAAB0L+Wj4Cn/AZVdACgYSwSGSBse52ct1oJU3h1fbcQCl85ymoXD1VffI8J68ntR061kcinwYFG198D5xj54osEIeCvBwU9xZ6T/SRdDw9vmkRUwZrIlXYniK294gWZqJDu1g5aGdvt3VhnwTVgIoAy/SaoC" +
            "7pBpA3roQ+KNEoPySIBVNI+nxEd3v2uIOzDS8R7g8Wq9cCOnIr3smZYEmhQVoBOsSO8kv4krZxr+5+oyDzFgfJQXVgtHHVp339R3dlvSPFcqmW2ijlhT/kz7YJY4vaYFq0RvyhsN6pSgFrHijs6gMFXmDsa6MNLr53qtlyf4TuYEFRciNYzB" +
            "RVO8OKcHreYoTeL+ycGZbDsvIxAvrxWHDByi0pcL9wP7RfrP8lOkeqKqrdZAP2DlnnCSnq9s5YJ63rtZcMpuX3uuvkakMUeyPbNp/CdlGxajZtzVasj4bUGTL2FfxZ1S3kCfGBDttXUID9assaMoV50oY2CgkXW6f7vnHOIvsJxdjy7aM+qH" +
            "z8gtfIM5DD7mzJWqAB/ECEc44+WZVlTix3O/yvAxAAAAAAD5NGqzZKfJjQABsQOAVAAAil6P07HEZ/sCAAAAAARZWg=="
        const val FAX = "TU0AKgAAB/YrzX////////////53iKEcRHR5F0f+Ezf9r/r/f/kdWIIF9iCKH+IcRxIxx//////8mP///+OP///hwyx845FHLHXEREQcf/4////neIjouuhp//BAl/+dPSQ9mQuuJQ/m19Pr/fkdBSOvYPxx+74xxH+zIDX/1//LH/jH/zIa" +
            "XnHKHKH/ERH//jmU1////////////////nff/////zeUf11/X/SkUcodkf/yhxEX/6+l/2////j+3/v+8hR/+W+Yf/FghH///9D8f//////////////+dmA50CnQL/W/9/zuAx6/7/6f//7///+//f/OgY//p/3////3/+//f/nef/71////" +
            "7////8zRHCH/vz+R0dER1/+QXH//HfnP6H/3H/m0R1///+ER1EQ/zj///+vv/////x/w4//xv//5If///+P////+v//D///////8cqAvhFDy6/wpHX9f9f/v/+v//7j/j//8R8m54////3ZQ///////9f8EU8cf8OP+Pkb////v///X////X" +
            "//9ff//8YRQ/Lr/yOv/+v+Fv/+R1//Io//6/////f7////71////5Y///////+/+H6/1j3j/+P+/3/////////////v////S/X///qEUPrLr/C5HX//9f/7/+v/////7r//////////3////8X+K//HX/Hx/w4/3////3//67X/87u+v//34" +
            "////x//r8IodEf/wpHXBF0by6Oi///9/6mFkdfX///XxSH////8WR0R4j0Mjojr7////KHERER//1////7+v1xx/Gx/w47yGB///+ER1Ix////9////+h35Mf//r9f//+vf+EUOi6/wpHXrLHMOcezv/+v/3sYiIiPjX///////196/+cf4/" +
            "5JH///4v/iNfxH/H////////r/////////3//j7/6f/////7////yLX/4//9//XxEf////////O7vr////3/N//Nr8EXWP/khyhylP/iP/yh////9f///H////3////M0XX/x/H/x/8k0bzsLRULa5DyOlyhFQirRBr8f3fkf8ujaUwi6LrL" +
            "r/yKOHDiDI9Io5tKYTiLkyBBkehkcf+I/+I5Q//v///x/H//j+ER1H//6/4Ij//kIPj+I4//X/8w/9Tj5Y9hMt7v1LHXxEREGCaEiIRGCH+Ij8f/////////////////nd/OucR/OkYRCIl0XRLouirRry6NrX9rrj/rfw+4QLHUILCC8Qgv" +
            "X82iOvxmEMIjr/y6CC+FCI6HlD//5Tr117t/CCj/j9///vX/+Hhke9VjH/3+MIjrwguL4t5ToIof/19xmF/1zqgRTxI6jcetIuh03y6+P4iOHfHEcaEeP4iIiI//lD//CI6///4j/4MqF/Efv8f///////////52TBj8M8Gf52Oi6Loui6MI" +
            "jpO//iI///Lour////f//BFP////f/////f///7//////+I4i//x//////////+P87xdf7////X/nwp0D//7+ER1///OZtc1Bj9fj/3yGB/3/f//+4aB//7/j69kc/+CI////9////9e+P745h/zwY/v//3//x////+v/8EXX//7/nHMP//3" +
            "+oiP//+P////+QXH/9f//vH/x///+/////5FH///r///Ujf//+v///1///6///9f/////9fr//////////////////1///////u///////////6O////////////+////////F///+7///////////ZH///8iv////3///3////H/+d9////" +
            "//H/+bX/f/+//LH/+v///+s8v///8SME/////9v//////1//////1f/6//////giPf////////7dL///+N//SDO5VgiOv///4iI/9//3////////H/////f////////9f//////////r/////////////6///9f//8f//kIP9f/8fr//////" +
            "///+P//v////////////1//+F//+C///X//2UE+//H/////f/f///+RL//6p3kFx/53b8Klr/14wv////v/2F/18qPH/67zeS+R1/8R49D//+TpvhFD//zCsEU/neAvIj/4IuoiGCf+3j/lD/52GLr9//9D+P/53gL8ER/+RB/Xf/gi6j/52" +
            "GLwv+OK/1///r///X/LfPH/IED/xZWoXOzUNjx8eP/3//4//r/49kHQQchfER////////////5GIq2YR1RKETNfyIECqbSkV/+R8wiOoQXI60zyNEfRfyI4MxWR0cX4hx/EnMRyY4jJDBY4hhf/H//Ix///+OPr//8mOYf7//jhBfjkEH8cf" +
            "+P+TH63/ecdkcV/jX/uMocJncIHZhwRH5UZY6ZUFD2UOYcKUOccp/xERERERGCBhCLBCIiI1/Ef4j/53WvksRHRoijMLzu3//X/EmPiTH6/4+CI+eXj/wpdf//KF/////xZHYIFBkc//FcR33r/+DPYRULr//+R1/6Ef/+P/H+vkEH////8t" +
            "9D4wykFDlReQaLog0bRHzqiOi6KdEdGERCLoq0S6LrcREX+dcjq/v///4RHVhYiEhFBEdKIhREILYX0I/zaI6/yIX/jXvv/sjoLr//vjvt//+L4enH/+NDtd44/I6CKHZhEdQ7KdBFD0sjrI69eH7beMPRdILr4iIiIiIiIiI///////////" +
            "//53i99f+ER+ACACAAAPAQAAAwAAAAEBkQAAAQEAAwAAAAECWAAAAQIAAwAAAAEAAQAAAQMAAwAAAAEABAAAAQYAAwAAAAEAAQAAAQoAAwAAAAEAAQAAAREABAAAAAEAAAAIARIAAwAAAAEAAQAAARUAAwAAAAEAAQAAARYAAwAAAAECWAAA" +
            "ARcABAAAAAEAAAftARwAAwAAAAEAAQAAASgAAwAAAAEAAgAAAVMAAwAAAAEAAQAAh3MABwAAB+QAAAiwAAAAAAAAB+RhcHBsAiAAAG1udHJHUkFZWFlaIAfQAAIADgAMAAAAAGFjc3BBUFBMAAAAAG5vbmUAAAAAAAAAAAAAAAAAAAAAAAD2" +
            "1gABAAAAANMtYXBwbAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAABWRlc2MAAADAAAAAb2RzY20AAAEwAAAGVmNwcnQAAAeIAAAAOHd0cHQAAAfAAAAAFGtUUkMAAAfUAAAADmRlc2MAAAAAAAAAFUdl" +
            "bmVyaWMgR3JheSBQcm9maWxlAAAAAAAAAAAAAAAVR2VuZXJpYyBHcmF5IFByb2ZpbGUAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAABtbHVjAAAAAAAAAB8AAAAMc2tTSwAAACoAAAGEZGFESwAAACQA" +
            "AAGuY2FFUwAAACwAAAHSdmlWTgAAACwAAAH+cHRCUgAAACoAAAIqdWtVQQAAACwAAAJUZnJGVQAAACoAAAKAaHVIVQAAAC4AAAKqemhUVwAAABAAAALYa29LUgAAABgAAALobmJOTwAAACwAAAMAY3NDWgAAACQAAAMsaGVJTAAAACAAAANQ" +
            "cm9STwAAACQAAANwZGVERQAAADoAAAOUaXRJVAAAAC4AAAPOc3ZTRQAAAC4AAAP8emhDTgAAABAAAAQqamFKUAAAABYAAAQ6ZWxHUgAAACQAAARQcHRQTwAAADgAAAR0bmxOTAAAACoAAASsZXNFUwAAACgAAATWdGhUSAAAACQAAAT+dHJU" +
            "UgAAACIAAAUiZmlGSQAAACwAAAVEaHJIUgAAADoAAAVwcGxQTAAAADYAAAWqcnVSVQAAACYAAAXgZW5VUwAAACgAAAYGYXJFRwAAACgAAAYuAFYBYQBlAG8AYgBlAGMAbgD9ACAAcwBpAHYA/QAgAHAAcgBvAGYAaQBsAEcAZQBuAGUAcgBl" +
            "AGwAIABnAHIA5QAtAHAAcgBvAGYAaQBsAFAAZQByAGYAaQBsACAAZABlACAAZwByAGkAcwAgAGcAZQBuAOgAcgBpAGMAQx6lAHUAIABoAOwAbgBoACAATQDgAHUAIAB4AOEAbQAgAEMAaAB1AG4AZwBQAGUAcgBmAGkAbAAgAEMAaQBuAHoA" +
            "YQAgAEcAZQBuAOkAcgBpAGMAbwQXBDAEMwQwBDsETAQ9BDgEOQAgBD8EQAQ+BEQEMAQ5BDsAIABHAHIAYQB5AFAAcgBvAGYAaQBsACAAZwDpAG4A6QByAGkAcQB1AGUAIABnAHIAaQBzAMEAbAB0AGEAbADhAG4AbwBzACAAcwB6APwAcgBr" +
            "AGUAIABwAHIAbwBmAGkAbJAadShwcJaOgnJfaWPPj/DHfLwYACAARwByAGEAeQAg1QS4XNMMx3wARwBlAG4AZQByAGkAcwBrACAAZwByAOUAdABvAG4AZQBwAHIAbwBmAGkAbABPAGIAZQBjAG4A/QAgAWEAZQBkAP0AIABwAHIAbwBmAGkA" +
            "bAXkBegF1QXkBdkF3AAgAEcAcgBhAHkAIAXbBdwF3AXZAFAAcgBvAGYAaQBsACAAZwByAGkAIABnAGUAbgBlAHIAaQBjAEEAbABsAGcAZQBtAGUAaQBuAGUAcwAgAEcAcgBhAHUAcwB0AHUAZgBlAG4ALQBQAHIAbwBmAGkAbABQAHIAbwBm" +
            "AGkAbABvACAAZwByAGkAZwBpAG8AIABnAGUAbgBlAHIAaQBjAG8ARwBlAG4AZQByAGkAcwBrACAAZwByAOUAcwBrAGEAbABlAHAAcgBvAGYAaQBsZm6QGnBwXqZjz4/wZYdO9k4AgiwwsDDsMKQw1zDtMNUwoTCkMOsDkwO1A70DuQO6A8wA" +
            "IAPAA8EDvwPGA68DuwAgA7MDugPBA7kAUABlAHIAZgBpAGwAIABnAGUAbgDpAHIAaQBjAG8AIABkAGUAIABjAGkAbgB6AGUAbgB0AG8AcwBBAGwAZwBlAG0AZQBlAG4AIABnAHIAaQBqAHMAcAByAG8AZgBpAGUAbABQAGUAcgBmAGkAbAAg" +
            "AGcAcgBpAHMAIABnAGUAbgDpAHIAaQBjAG8OQg4bDiMORA4fDiUOTA4qDjUOQA4XDjIOFw4xDkgOJw5EDhsARwBlAG4AZQBsACAARwByAGkAIABQAHIAbwBmAGkAbABpAFkAbABlAGkAbgBlAG4AIABoAGEAcgBtAGEAYQBwAHIAbwBmAGkA" +
            "aQBsAGkARwBlAG4AZQByAGkBDQBrAGkAIABwAHIAbwBmAGkAbAAgAHMAaQB2AGkAaAAgAHQAbwBuAG8AdgBhAFUAbgBpAHcAZQByAHMAYQBsAG4AeQAgAHAAcgBvAGYAaQBsACAAcwB6AGEAcgBvAVsAYwBpBB4EMQRJBDgEOQAgBEEENQRA" +
            "BEsEOQAgBD8EQAQ+BEQEOAQ7BEwARwBlAG4AZQByAGkAYwAgAEcAcgBhAHkAIABQAHIAbwBmAGkAbABlBkUGRAZBACAGKgY5BjEGSgZBACAARwByAGEAeQAgBicGRAY5BicGRQAAdGV4dAAAAABDb3B5cmlnaHQgMjAwNyBBcHBsZSBJbmMu" +
            "LCBhbGwgcmlnaHRzIHJlc2VydmVkLgBYWVogAAAAAAAA81EAAQAAAAEWzGN1cnYAAAAAAAAAAQHNAAA="
    }
}
