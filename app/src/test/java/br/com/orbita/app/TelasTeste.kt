package br.com.orbita.app

import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Looper
import android.widget.GridView
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowEnvironment
import org.robolectric.shadows.ShadowToast
import java.io.File
import java.io.IOException

/** O simulador não sabe responder se o acesso a todos os arquivos foi dado. */
@Implements(android.os.Environment::class)
class ComAcesso : ShadowEnvironment() {
    companion object { @JvmStatic @Implementation fun isExternalStorageManager() = true }
}

/** As telas de verdade, num Android simulado: o que foi corrigido na 0.9.3 e só aparece usando o app. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h800dp-port", shadows = [ComAcesso::class])
class TelasTeste {
    private fun <T> field(o: Any, n: String): T { val f = o.javaClass.getDeclaredField(n).apply { isAccessible = true }; @Suppress("UNCHECKED_CAST") return f.get(o) as T }
    private fun put(o: Any, n: String, v: Any?) { o.javaClass.getDeclaredField(n).apply { isAccessible = true }.set(o, v) }
    private fun call(o: Any, n: String, vararg a: Any?): Any? =
        o.javaClass.declaredMethods.first { it.name == n && it.parameterCount == a.size }.apply { isAccessible = true }.invoke(o, *a)
    private fun until(what: String, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + 8000
        while (System.currentTimeMillis() < end) { shadowOf(Looper.getMainLooper()).idle(); if (ok()) return; Thread.sleep(20) }
        fail("não aconteceu: $what")
    }

    @Before fun start() { Area.clear() }
    @After fun end() { Area.clear() }

    private fun main() = Robolectric.buildActivity(MainActivity::class.java).setup()

    @Test fun perguntaDoReservadoNaoSobraAoSairDoApp() {
        val c = main(); val a = c.get()
        put(a, "unlocked", true); a.openSecret(); assertTrue(a.screen.secret)
        call(a, "newPassword", {})
        val d = ShadowDialog.getLatestDialog(); assertTrue(d.isShowing)
        c.pause().stop()
        assertFalse(a.screen.secret); assertFalse("a troca de senha continuou aberta", d.isShowing)
    }

    @Test fun arquivoDoReservadoChegaNaNuvemEEsquecidoAoSair() {
        val c = main(); val a = c.get()
        val f = File(a.vault.dir, "foto.jpg").apply { writeText("a") }
        Area.files = listOf(f)
        c.pause(); val n = Robolectric.buildActivity(Nuvem::class.java).setup(); c.stop()
        assertEquals("sumiu ao abrir a Nuvem", listOf(f), Area.files)
        n.pause().stop()
        assertEquals("ficou na memória com o app fechado", emptyList<File>(), Area.files)
    }

    @Test fun girarRefazAsColunas() {
        val c = main(); val a = c.get()
        fun grid(): GridView { val b = field<android.widget.FrameLayout>(a, "body"); return b.getChildAt(0) as GridView }
        fun wanted() = maxOf(3, a.resources.configuration.screenWidthDp / 150)
        val number = GridView::class.java.getDeclaredField("mRequestedNumColumns").apply { isAccessible = true }
        assertEquals(3, number.get(grid()))
        RuntimeEnvironment.setQualifiers("w800dp-h400dp-land"); c.configurationChange(); shadowOf(Looper.getMainLooper()).idle()
        assertEquals(5, wanted()); assertEquals(5, number.get(grid()))
    }

    private fun cloud(): Pair<org.robolectric.android.controller.ActivityController<Nuvem>, Nuvem> {
        val c = Robolectric.buildActivity(Nuvem::class.java).setup(); val n = c.get()
        // Porta fechada: toda tentativa de abrir falha, como sem internet.
        put(n, "dav", Dav("https://127.0.0.1:1", "u", "p")); put(n, "path", "/remote.php/webdav/")
        put(n, "items", listOf(Dav.Item("Fotos", "/remote.php/webdav/Fotos/", true, 0)))
        return c to n
    }

    @Test fun pastaDaNuvemQueNaoAbreNaoEstragaOVoltar() {
        val (_, n) = cloud()
        call(n, "tap", 0); until("terminar") { !field<Boolean>(n, "busy") }
        assertEquals("o Voltar ficou com uma parada a mais", 0, field<ArrayList<String>>(n, "trail").size)
        assertEquals("/remote.php/webdav/", field<String>(n, "path"))
    }

    @Test fun nuvemFechadaNoMeioAvisaComoTerminou() {
        val (c, n) = cloud()
        val go = java.util.concurrent.CountDownLatch(1)
        ShadowToast.reset()
        call(n, "work", "Enviando", "Enviado", {}, { go.await(); throw IOException("caiu") })
        c.pause().stop().destroy(); go.countDown()
        until("aviso") { ShadowToast.shownToastCount() > 0 }
        assertTrue(ShadowToast.getTextOfLatestToast().contains("caiu"))
    }

    /** O índice do Android demora a saber que um arquivo foi apagado. */
    class Index : ContentProvider() {
        companion object { var paths: List<String> = emptyList(); val erased = ArrayList<String>() }
        override fun onCreate() = true
        override fun query(u: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?): Cursor =
            MatrixCursor(arrayOf("_data", "_size", "date_modified", "mime_type")).apply { paths.forEach { addRow(arrayOf<Any>(it, 3L, 1L, "image/jpeg")) } }
        override fun getType(u: Uri): String? = null
        override fun insert(u: Uri, v: ContentValues?): Uri? = null
        override fun delete(u: Uri, s: String?, a: Array<String>?): Int { erased += a!![0]; return 1 }
        override fun update(u: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0
    }

    @Test fun apagadoSaiDaListaDeImagensNaHora() {
        val dir = Data.root().apply { mkdirs() }
        val x = File(dir, "x.jpg").apply { writeText("abc") }; val y = File(dir, "y.jpg").apply { writeText("abc") }
        Index.paths = listOf(x.path, y.path)
        Robolectric.buildContentProvider(Index::class.java).create(ProviderInfo().apply { authority = "media" })
        val a = main().get()
        a.go(MainActivity.Screen("Imagens") { Data.all(a, Kind.IMAGE) })
        until("lista") { a.screen.items?.size == 2 }
        call(a, "delete", listOf(x))
        (ShadowDialog.getLatestDialog() as android.app.AlertDialog).getButton(-1).performClick()
        until("apagar") { !x.exists() && !field<Boolean>(a, "busy") && a.screen.items != null }
        assertEquals(listOf("y.jpg"), a.screen.items!!.map { it.name })
    }

    @Test fun compartilharTextoAvisa() {
        ShadowToast.reset()
        Robolectric.buildActivity(Receber::class.java, android.content.Intent(android.content.Intent.ACTION_SEND).putExtra(android.content.Intent.EXTRA_TEXT, "oi")).create()
        assertEquals(1, ShadowToast.shownToastCount())
    }

    @Test fun zipDePastaComPontoNoNome() {
        val d = File(RuntimeEnvironment.getApplication().cacheDir, "Fotos 12.05").apply { mkdirs() }; File(d, "a").writeText("a")
        val out = File(d.parentFile, "saida").apply { mkdirs() }
        assertEquals("Fotos 12.05.zip", Zip.compress(listOf(d), out).name)
        val h = File(d.parentFile, ".nomedia").apply { writeText("a") }
        assertFalse(Zip.compress(listOf(h), out).name == ".zip")
    }

    @Test fun controleRemotoVoltaParaOndeEstava() {
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        val a = main().get(); shadowOf(Looper.getMainLooper()).idle()
        fun grid() = field<android.widget.FrameLayout>(a, "body").getChildAt(0) as GridView
        val g = grid(); assertFalse(g.isInTouchMode)
        g.performItemClick(null, 1, 1L)
        until("Downloads") { a.screen.title == "Downloads" }
        @Suppress("DEPRECATION") a.onBackPressed(); shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, grid().selectedItemPosition)
    }

    @Test fun mudarSoAMaiusculaNaTela() {
        val a = main().get()
        val f = File(Data.root().apply { mkdirs() }, "foto.jpg").apply { writeText("a") }
        call(a, "rename", f)
        val d = ShadowDialog.getLatestDialog() as android.app.AlertDialog
        fun edit(v: android.view.View): android.widget.EditText? = if (v is android.widget.EditText) v else (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { edit(g.getChildAt(it)) } }
        edit(d.window!!.decorView)!!.setText("Foto.jpg"); d.getButton(-1).performClick(); shadowOf(Looper.getMainLooper()).idle()
        assertTrue("Foto.jpg" in f.parentFile!!.list()!!)
    }

    @Test fun abrirComSoAceitaOQueOutroAppEntrega() {
        fun ends(u: String) = Robolectric.buildActivity(Abrir::class.java, android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse(u))).create().get().isFinishing
        assertTrue(ends("file:///data/data/br.com.orbita.app/files/cofre/foto.jpg"))
        assertTrue(ends("content://br.com.orbita.app.arquivos/data/x.pdf"))
    }

    private fun texts(v: android.view.View): List<String> = when (v) {
        is android.widget.TextView -> listOf(v.text.toString()); is android.view.ViewGroup -> (0 until v.childCount).flatMap { texts(v.getChildAt(it)) }; else -> emptyList()
    }

    private fun words(v: android.view.View): List<String> = texts(v).filter { it.isNotEmpty() }

    @Test fun segurarMarcaEAsAcoesTomamOLugarDosPontinhos() {
        val a = main().get(); val f = File(a.cacheDir, "carta.pdf").apply { writeText("x") }
        ShadowDialog.reset(); call(a, "held", f)
        assertNull("segurar não abre mais o quadro", ShadowDialog.getLatestDialog())
        assertEquals(1, field<Set<File>>(a, "selected").size)
        call(a, "held", File(a.cacheDir, "outra.pdf")); assertEquals(2, field<Set<File>>(a, "selected").size)
        val o = field<android.view.View>(a, "opts"); assertEquals(android.view.View.VISIBLE, o.visibility); assertEquals(listOf("Nenhum", "Apagar", "Copiar", "Compartilhar"), words(o))
        assertEquals("2 marcados", field<android.widget.TextView>(a, "title").text.toString())
        field<android.view.View>(a, "dots").performClick()
        val l = words(ShadowDialog.getLatestDialog().window!!.decorView)
        assertEquals("2 itens", l[0]); assertEquals(listOf("Apagar", "Copiar", "Compartilhar", "Mover", "Selecionar tudo", "Desmarcar tudo"), l.subList(2, 8))
        assertEquals("a barra de baixo voltou", android.view.View.GONE, field<android.view.View>(a, "actions").visibility)
        @Suppress("DEPRECATION") a.onBackPressed(); assertEquals(android.view.View.GONE, o.visibility)
    }

    @Test fun botaoDoTopoMarcaEDesmarcaTudo() {
        val a = main().get(); val l = (1..5).map { File(a.cacheDir, "f$it.jpg").apply { writeText("x") } }
        MainActivity::class.java.getDeclaredField("files").apply { isAccessible = true }.set(a, l)
        call(a, "held", l[2]); val o = field<android.view.ViewGroup>(a, "opts")
        assertEquals("Tudo", words(o)[0]); assertEquals("Selecionar tudo", o.getChildAt(0).contentDescription)
        o.getChildAt(0).performClick()
        assertEquals(l.toSet(), field<Set<File>>(a, "selected").toSet()); assertEquals("5 marcados", field<android.widget.TextView>(a, "title").text.toString())
        assertEquals("Desmarcar tudo", o.getChildAt(0).contentDescription)
        o.getChildAt(0).performClick()
        assertEquals(0, field<Set<File>>(a, "selected").size); assertEquals(android.view.View.GONE, o.visibility)
    }

    private fun yes() = (ShadowDialog.getLatestDialog() as android.app.AlertDialog).getButton(-1).performClick()
    private fun menuOf(a: MainActivity): android.view.Menu { field<android.view.View>(a, "dots").performClick(); return org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu().menu }
    private fun android.view.Menu.names() = (0 until size()).map { getItem(it).title.toString() }

    @Test fun colarVemPrimeiroNosPontinhos() {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
        val r = Data.root().apply { mkdirs() }; val from = File(r, "De").apply { mkdirs() }; val to = File(r, "Para").apply { mkdirs() }; val f = File(from, "a.txt").apply { writeText("oi") }
        val a = main().get(); a.folder(to); until("pasta") { a.screen.items != null }
        assertFalse(menuOf(a).names().any { "Colar" in it })
        call(a, "take", listOf(f), false)
        val m = menuOf(a); assertEquals(listOf("Colar aqui (1 item)", "Colar em uma pasta nova", "Desistir de copiar"), m.names().take(3))
        call(a, "paste", to); until("colar") { File(to, "a.txt").exists() && !field<Boolean>(a, "busy") }
        assertTrue(f.exists()); assertFalse(menuOf(a).names().any { "Colar" in it })
    }

    @Test fun apagarVaiParaALixeiraVoltaEEsvazia() {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
        val r = Data.root().apply { mkdirs() }; val d = File(r, "Docs").apply { mkdirs() }
        val x = File(d, "x.txt").apply { writeText("um") }; val sub = File(d, "Pasta").apply { mkdirs() }; File(sub, "dentro.txt").writeText("dois")
        val a = main().get(); a.folder(d); until("pasta") { a.screen.items?.size == 2 }
        call(a, "delete", listOf(x, sub)); assertTrue("apagou sem perguntar", x.exists()); yes()
        until("apagar") { !x.exists() && !sub.exists() && !field<Boolean>(a, "busy") && a.screen.items?.isEmpty() == true }
        call(a, "goTrash"); until("lixeira") { a.screen.items?.size == 2 }
        assertEquals("Esvaziar lixeira", menuOf(a).names()[0]); assertEquals(30, Lixeira.daysLeft(a.screen.items!![0]))
        call(a, "held", a.screen.items!![0]); assertEquals(listOf("Tudo", "Apagar", "Restaurar"), words(field(a, "opts"))); call(a, "toggle", a.screen.items!![0])
        call(a, "untrash", a.screen.items!!.map { File(it.path) }); until("restaurar") { x.exists() && File(sub, "dentro.txt").exists() && !field<Boolean>(a, "busy") }
        assertEquals("um", x.readText()); assertEquals(0, Lixeira.count(listOf(r)))
        call(a, "delete", listOf(x)); yes(); until("apagar 2") { !x.exists() && !field<Boolean>(a, "busy") && a.screen.items?.size == 1 }
        call(a, "emptyTrash"); until("pergunta") { (ShadowDialog.getLatestDialog() as? android.app.AlertDialog)?.let { "Esvaziar" in it.getButton(-1).text } == true }
        assertEquals("esvaziou sem perguntar", 1, Lixeira.count(listOf(r))); yes()
        until("esvaziar") { Lixeira.count(listOf(r)) == 0 && !field<Boolean>(a, "busy") }
        assertEquals(listOf(".nomedia"), File(r, Lixeira.NAME).list()!!.toList()); assertTrue(File(sub, "dentro.txt").exists())
    }

    @Test fun apagarDoReservadoNaoPassaPelaLixeira() {
        val a = main().get(); put(a, "unlocked", true); a.openSecret(); val f = File(a.vault.dir, "s.jpg").apply { writeText("a") }
        call(a, "delete", listOf(f)); yes(); until("apagar") { !f.exists() && !field<Boolean>(a, "busy") }
        assertEquals(0, Lixeira.count(listOf(Data.root())))
    }

    @Test fun segurarAbreESoltarAntesSoToca() {
        val a = main().get(); val g = GridView(a); var menu = 0; var tap = 0
        g.adapter = android.widget.ArrayAdapter(a, android.R.layout.simple_list_item_1, listOf("um", "dois"))
        g.hold { menu++ }; g.setOnItemClickListener { _, _, _, _ -> tap++ }
        a.setContentView(g); shadowOf(Looper.getMainLooper()).idle()
        fun press(ms: Long) {
            val t = android.os.SystemClock.uptimeMillis()
            fun send(k: Int) = android.view.MotionEvent.obtain(t, android.os.SystemClock.uptimeMillis(), k, 20f, 20f, 0).let { g.dispatchTouchEvent(it); it.recycle() }
            send(android.view.MotionEvent.ACTION_DOWN); while (android.os.SystemClock.uptimeMillis() < t + ms) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(10)) }; send(android.view.MotionEvent.ACTION_UP)
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(300))
        }
        // Sem isto a animação do ícone adianta o relógio do simulador.
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        press(100); assertEquals(0 to 1, menu to tap)
        press(1000); assertEquals("soltou antes: é toque", 0 to 2, menu to tap)
        press(1600); assertEquals("segurou: só o menu", 1 to 2, menu to tap)
    }

    private fun menuDe(a: MainActivity): android.view.Menu {
        call(a, "menu", a.window.decorView); return org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu().menu
    }
    private fun android.view.Menu.item(t: String): android.view.MenuItem = (0 until size()).map { getItem(it) }.first { it.title == t }

    @Test fun menuNovoTrocaOModoEMostraOcultos() {
        val dir = File(Data.root().apply { mkdirs() }, "Aulas").apply { mkdirs() }
        File(dir, "a.pdf").writeText("a"); File(dir, "b.txt").writeText("b"); File(dir, ".segredo").writeText("c")
        val a = main().get(); a.folder(dir); until("lista") { a.screen.items?.size == 2 }
        val names = menuDe(a).let { m -> (0 until m.size()).map { m.getItem(it).title.toString() } }
        assertEquals(listOf("Modo de exibir", "Ordenar por", "Mostrar arquivos ocultos", "Nova pasta", "Selecionar tudo", "Atualizar tela", "Limpar o celular", "Lixeira", "Configurações"), names.filter { it != "Permitir acesso" })
        assertEquals("sem escolha, PDF na pasta é estante", 3, field<Int>(a, "gridLook"))
        for ((i, t) in listOf("Lista" to 0, "Ícones" to 4, "Miniaturas" to 3)) {
            menuDe(a).item("Modo de exibir").subMenu!!.item(i).let { it.javaClass.getDeclaredMethod("invoke").apply { isAccessible = true }.invoke(it) }
            until(i) { field<Int>(a, "gridLook") == t && a.screen.items != null }
            assertTrue(menuDe(a).item("Modo de exibir").subMenu!!.item(i).isChecked)
        }
        File(dir, "a.pdf").setLastModified(1_600_000_000_000); File(dir, "b.txt").setLastModified(1_700_000_000_000)
        val sub = menuDe(a).item("Ordenar por").subMenu!!
        assertEquals(listOf("Nome", "Tipo de arquivo", "Data: mais recentes", "Data: mais antigos", "Tamanho"), (0 until sub.size()).map { sub.getItem(it).title.toString() }); assertTrue(sub.getItem(0).isChecked)
        for ((o, first) in listOf("Data: mais recentes" to "b.txt", "Data: mais antigos" to "a.pdf", "Tipo de arquivo" to "a.pdf")) {
            menuDe(a).item("Ordenar por").subMenu!!.item(o).let { it.javaClass.getDeclaredMethod("invoke").apply { isAccessible = true }.invoke(it) }
            until(o) { a.screen.items?.firstOrNull()?.name == first }
            assertTrue(menuDe(a).item("Ordenar por").subMenu!!.item(o).isChecked)
        }
        val m = menuDe(a).item("Mostrar arquivos ocultos"); assertFalse(m.isChecked)
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        val click = m.javaClass.getDeclaredMethod("invoke").apply { isAccessible = true }; click.invoke(m)
        until("ocultos") { a.screen.items?.size == 3 }
        assertTrue(menuDe(a).item("Mostrar arquivos ocultos").isChecked)
    }

    @Test fun whatsappEhOPrimeiroDoCompartilhar() {
        val pm = shadowOf(RuntimeEnvironment.getApplication().packageManager)
        val send = android.content.IntentFilter(android.content.Intent.ACTION_SEND).apply { addCategory("android.intent.category.DEFAULT"); addDataType("*/*") }
        for (n in listOf("com.outro/.Um", "br.com.cometa.app/.Envio", "com.whatsapp/.StatusActivity", "com.whatsapp/.ContactPicker")) {
            val c = android.content.ComponentName.unflattenFromString(n)!!; pm.addActivityIfNotPresent(c); pm.addIntentFilterForActivity(c, send)
        }
        val a = main().get(); val f = File(Data.root().apply { mkdirs() }, "carta.pdf").apply { writeText("x") }
        call(a, "send", listOf(f), true)
        val l = texts(ShadowDialog.getLatestDialog().window!!.decorView).filter { it.isNotEmpty() }
        assertEquals(listOf("Compartilhar", "carta.pdf", "WhatsApp", "Cometa", "Outros apps", "Abrir em outro app"), l)
        fun row(v: android.view.View): android.view.View? = if (v.contentDescription == "WhatsApp") v else (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { row(g.getChildAt(it)) } }
        row(ShadowDialog.getLatestDialog().window!!.decorView)!!.performClick()
        val i = shadowOf(a).nextStartedActivity
        assertEquals("com.whatsapp.ContactPicker", i.component!!.className); assertEquals("application/pdf", i.type)
        assertTrue(i.flags and android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
    }

    @Test fun limparApagaSoAsCopias() {
        val root = Data.root().apply { mkdirs() }; val d = File(root, "Filmes").apply { mkdirs() }
        val x = File(d, "x.mp4").apply { writeText("igual"); setLastModified(1_000_000) }; val y = File(d, "y.mp4").apply { writeText("igual"); setLastModified(2_000_000) }
        val t = File(d, "z.crdownload").apply { writeText("meio"); setLastModified(1_000_000) }
        Index.paths = listOf(x.path, y.path); Robolectric.buildContentProvider(Index::class.java).create(ProviderInfo().apply { authority = "media" })
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
        val a = main().get(); call(a, "goClean")
        fun shown() = texts(field<android.widget.FrameLayout>(a, "body"))
        until("busca") { shown().any { it.startsWith("Apagar todas as cópias (1)") } }
        assertTrue(shown().any { it == "Vídeos repetidos" }); assertTrue(shown().any { it.startsWith("Apagar tudo em definitivo (1)") })
        fun find(v: android.view.View, s: String): android.view.View? {
            if (v is android.widget.TextView && v.text.toString().startsWith(s)) return v
            return (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it), s) } }
        }
        fun press(s: String) { find(field<android.widget.FrameLayout>(a, "body"), s)!!.performClick() }
        press("Apagar todas"); assertTrue("apagou sem confirmar", y.exists())
        (ShadowDialog.getLatestDialog() as android.app.AlertDialog).getButton(-1).performClick()
        until("copias") { !y.exists() && !field<Boolean>(a, "busy") }; assertTrue(x.exists()); assertTrue(t.exists())
        press("Apagar tudo em"); (ShadowDialog.getLatestDialog() as android.app.AlertDialog).getButton(-1).performClick()
        until("inuteis") { !t.exists() && !field<Boolean>(a, "busy") }; assertTrue(x.exists())
        assertTrue(shown().any { it.startsWith("Nada para limpar") })
    }

    @Test fun abreEmSepiaETrocaACor() {
        val a = main().get(); val l = Leitor(a, File("nada.pdf"), 0, false, { _, _ -> }, {}, {})
        assertEquals(Leitor.Tom.SEPIA, l.tom); val ink = field<android.graphics.Paint>(l, "ink"); assertNotNull(ink.colorFilter)
        l.tom = Leitor.Tom.CLARO; assertNull(ink.colorFilter); l.close()
    }

    private fun columns(a: MainActivity) = GridView::class.java.getDeclaredField("mRequestedNumColumns").apply { isAccessible = true }.get(field<GridView>(a, "grid")) as Int

    @Test @Config(sdk = [34], qualifiers = "w1000dp-h650dp-land", shadows = [ComAcesso::class]) fun poucosArquivosNumaListaSo() {
        val d = File(Data.root().apply { mkdirs() }, "Tablet").apply { mkdirs() }; File(d, "a.txt").writeText("a"); File(d, "b.txt").writeText("b")
        val a = main().get(); a.folder(d); until("lista") { a.screen.items?.size == 2 }
        assertEquals(1, columns(a))
        for (i in 1..30) File(d, "n$i.txt").writeText("a")
        call(a, "forgetAll"); a.render(); until("muitos") { a.screen.items?.size == 32 }; assertEquals(2, columns(a))
    }

    @Test fun pastaDoSistemaSoComOcultosMarcado() {
        val d = File(Data.root().apply { mkdirs() }, "Baixados").apply { mkdirs() }
        File(d, "downloaded_apex").mkdirs(); File(d, "Telegram").mkdirs(); File(d, "carta.txt").writeText("a"); File(d, ".x").writeText("a")
        val a = main().get(); a.folder(d); until("lista") { a.screen.items != null }
        assertEquals(listOf("Telegram", "carta.txt"), a.screen.items!!.map { it.name })
        assertTrue(Core.veiledPath("/storage/emulated/0/.x/foto.jpg")); assertFalse(Core.veiledPath("/storage/emulated/0/Download/apex.pdf"))
    }

    @Test fun afastarPedeASenhaEJuntarAbreAsCopias() {
        for (out in listOf(true, false)) {
            ShadowDialog.reset(); val a = main().get(); shadowOf(Looper.getMainLooper()).idle()
            val t = android.os.SystemClock.uptimeMillis()
            fun send(action: Int, n: Int, gap: Float, k: Int) {
                val pr = Array(n) { i -> android.view.MotionEvent.PointerProperties().apply { id = i; toolType = android.view.MotionEvent.TOOL_TYPE_FINGER } }
                val co = Array(n) { i -> android.view.MotionEvent.PointerCoords().apply { x = 200f; y = 400f + (if (i == 0) -gap else gap); pressure = 1f; size = 1f } }
                a.dispatchTouchEvent(android.view.MotionEvent.obtain(t, t + k * 16, action, n, pr, co, 0, 0, 1f, 1f, 0, 0, 0, 0))
            }
            val from = if (out) 120f else 350f; val step = if (out) 12f else -12f
            send(0, 1, from, 0); send(5 or (1 shl 8), 2, from, 1); for (k in 1..18) send(2, 2, from + step * k, k + 1)
            // Na TV não há cópias: os dois jeitos continuam na senha.
            if (!out && !BuildConfig.TV) { assertEquals("copies", a.screen.kindOf); assertNull(ShadowDialog.getLatestDialog()); a.onBackPressed(); assertEquals("home", a.screen.kindOf); continue }
            val d = ShadowDialog.getLatestDialog(); assertNotNull("afastar=$out", d)
            assertTrue(texts(d.window!!.decorView).any { "senha" in it.lowercase() })
        }
    }

    @Test fun semSuporteAsCopiasExplicam() {
        val a = main().get(); a.openCopies(); shadowOf(Looper.getMainLooper()).idle()
        assertTrue(texts(a.window.decorView).any { "não deixa duplicar" in it }); assertEquals(Copias.Estado.NAO_DA, Copias.state(a))
        a.openCopies(); a.onBackPressed(); assertEquals("home", a.screen.kindOf)   // o gesto repetido não empilha telas
    }

    @Test fun oQueEhOcultadoSomeDeTudo() {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
        val d = File(Data.root().apply { mkdirs() }, "Fotos").apply { mkdirs() }
        val x = File(d, "segredo.jpg").apply { writeText("abc") }; val y = File(d, "normal.jpg").apply { writeText("outro") }
        Index.paths = listOf(x.path, y.path); Index.erased.clear(); Robolectric.buildContentProvider(Index::class.java).create(ProviderInfo().apply { authority = "media" })
        val a = main().get(); a.getSharedPreferences("orbita", 0).edit().putString("senha", "x").commit()
        Area.files = listOf(x)
        a.folder(d); until("pasta") { a.screen.items?.size == 2 }
        call(a, "hide", listOf(x)); (ShadowDialog.getLatestDialog() as android.app.AlertDialog).getButton(-1).performClick()
        until("ocultar") { !x.exists() && !field<Boolean>(a, "busy") && a.screen.items?.size == 1 }
        assertTrue(File(a.vault.dir, "segredo.jpg").exists()); assertEquals("índice do Android", listOf(x.absolutePath), Index.erased.toList())
        assertTrue("copiado para colar", Area.files.isEmpty())
        a.getSharedPreferences("orbita", 0).edit().putBoolean("ocultos", true).commit()
        for (k in listOf(null, Kind.IMAGE)) assertEquals(listOf("normal.jpg"), Data.all(a, k).map { it.name })
        val r = Limpeza.look(Data.root(), Data.all(a, null), { false }); assertTrue((r.temp + r.copies()).none { "segredo" in it.name })
        assertFalse(Arquivos.allowed(a, File(a.vault.dir, "segredo.jpg")))
    }
}
