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
        companion object { var paths: List<String> = emptyList() }
        override fun onCreate() = true
        override fun query(u: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?): Cursor =
            MatrixCursor(arrayOf("_data", "_size", "date_modified", "mime_type")).apply { paths.forEach { addRow(arrayOf<Any>(it, 3L, 1L, "image/jpeg")) } }
        override fun getType(u: Uri): String? = null
        override fun insert(u: Uri, v: ContentValues?): Uri? = null
        override fun delete(u: Uri, s: String?, a: Array<String>?) = 0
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
}
