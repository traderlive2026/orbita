package br.com.orbita.app

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.LruCache
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.OverScroller
import java.io.File
import java.util.concurrent.Executors

/** Onde fica cada página na tela, sem nada de Android, para poder testar no computador. */
class Paginas(count: Int, first: Pair<Int, Int>) {
    val sizes = Array(count) { first }
    /** Esquerda, topo, largura e altura de cada página, com aproximação 1. */
    val boxes = Array(count) { FloatArray(4) }
    var rows: List<IntRange> = emptyList()
        private set
    var height = 0f
        private set

    /** Livreto: a capa sozinha e depois as páginas de duas em duas, cabendo inteiras. Página: uma embaixo da outra, na largura da tela. */
    fun arrange(w: Int, h: Int, booklet: Boolean, gap: Float) {
        val n = sizes.size
        rows = if (!booklet) (0 until n).map { it..it } else listOf(0..0) + (1 until n step 2).map { it..minOf(it + 1, n - 1) }
        // A primeira e a última página também podem parar no meio da tela, mesmo quando são menores que ela.
        fun edge(p: Int) = maxOf(gap, (h - minOf(w - 2 * gap, h * 1.15f) * sizes[p].second / sizes[p].first) / 2)
        var y = if (booklet) gap else edge(0)
        for (r in rows) {
            val tall = r.maxOf { sizes[it].second }.toFloat()
            // Numa mesma folha as duas páginas ficam com a mesma altura.
            val wide = r.map { sizes[it].first * tall / sizes[it].second }
            val scale = if (booklet) minOf((w - 2 * gap) / maxOf(wide.sum(), 1f), (h - 2 * gap) / tall) else minOf(w - 2 * gap, h * 1.15f) / wide.sum()
            val rowH = tall * scale
            val slot = if (booklet) maxOf(rowH, h - 2 * gap) else rowH
            var x = (w - wide.sum() * scale) / 2
            for ((k, p) in r.withIndex()) { boxes[p].let { it[0] = x; it[1] = y + (slot - rowH) / 2; it[2] = wide[k] * scale; it[3] = rowH }; x += wide[k] * scale }
            y += slot + gap
        }
        height = if (booklet) y else y - gap + edge(n - 1)
    }

    fun rowOf(page: Int) = rows.indexOfFirst { page in it }.coerceAtLeast(0)
    /** As páginas que aparecem entre duas alturas. */
    fun between(top: Float, bottom: Float): IntRange {
        // As páginas estão em ordem de cima para baixo: busca pela metade, rápida mesmo com milhares.
        var a = 0; var b = boxes.size
        while (a < b) { val m = (a + b) / 2; if (boxes[m][1] + boxes[m][3] < top) a = m + 1 else b = m }
        var e = a
        while (e < boxes.size && boxes[e][1] <= bottom) e++
        return a until maxOf(e, a)
    }
}

/**
 * Leitor de PDF. O desenho das páginas acontece fora da tela, numa fila só: primeiro um rascunho do que está visível,
 * depois a página nítida, depois as próximas. Assim a rolagem nunca espera.
 */
class Leitor(private val a: Activity, private val file: File, private val start: Int, booklet: Boolean,
             private val moved: (page: Int, count: Int) -> Unit, private val tapped: () -> Unit, private val failed: (String) -> Unit) : View(a) {
    private enum class Work { DRAFT, FULL, SHARP, SIZES }
    private class Job(val page: Int, val work: Work, val w: Int, val h: Int, val zoom: Float = 1f, val area: RectF? = null)
    private class Sharp(val page: Int, val zoom: Float, val area: RectF, val bmp: Bitmap)

    // Direto na fila principal: o View.post não roda depois que a tela fecha.
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private var pdf: PdfRenderer? = null
    private var pages: Paginas? = null
    private var measured = 1
    private var closed = false; private var busy = false
    private val room = (Runtime.getRuntime().maxMemory() / 3).coerceIn(40L shl 20, 120L shl 20).toInt()
    private val full = object : LruCache<Int, Bitmap>(room) { override fun sizeOf(k: Int, v: Bitmap) = v.byteCount }
    private val draft = object : LruCache<Int, Bitmap>(room / 6) { override fun sizeOf(k: Int, v: Bitmap) = v.byteCount }
    private val broken = HashSet<Int>()
    private var sharp: List<Sharp> = emptyList()
    /** Aproximação em que faltou memória para a versão nítida: não insiste. */
    private var sharpless = 0f

    private var zoom = 1f; private var sx = 0f; private var sy = 0f
    private var last = -1; private var moving = false; private var pinching = false
    private val gap = a.dp(8).toFloat()
    private val scroller = OverScroller(a)
    private val paper = Paint().apply { color = -1 }
    private val ink = Paint(Paint.FILTER_BITMAP_FLAG)
    private val fold = Paint()
    private val soft = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; textSize = a.dp(15).toFloat() }
    private val handle = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xCCCDBB8A.toInt() }
    private var dragging = false; private var handleSeen = 0L

    /** Deitado, livreto; em pé, página. Até a pessoa escolher no botão. */
    var auto = true
    var changed: () -> Unit = {}
    var booklet = booklet
        set(v) { if (field != v) { val at = current(); field = v; sharp = emptyList(); zoom = 1f; layoutPages(at); changed() } }
    /** A cor da página: o branco vira [paper] e o preto vira a cor da letra. */
    enum class Tom(val nome: String, val paper: Int, val ink: Int) { SEPIA("Sépia", 0xFFF4E8D0.toInt(), 0xFF2E2214.toInt()), CLARO("Claro", -1, 0xFF000000.toInt()), ESCURO("Escuro", 0xFF0B0600.toInt(), 0xFFEBE6DC.toInt()) }
    var tom = Tom.CLARO
        set(v) {
            field = v
            fun k(s: Int) = (v.paper shr s and 255) to (v.ink shr s and 255)
            ink.colorFilter = if (v == Tom.CLARO) null else ColorMatrixColorFilter(ColorMatrix(FloatArray(20).also { m ->
                for ((i, s) in listOf(16, 8, 0).withIndex()) { val (p, t) = k(s); m[i * 6] = (p - t) / 255f; m[i * 5 + 4] = t.toFloat() }; m[18] = 1f }))
            paper.color = v.paper; soft.color = v.ink and 0xFFFFFF or (0x90 shl 24); invalidate()
        }

    init {
        tom = Tom.SEPIA
        isFocusable = true; isFocusableInTouchMode = true; setBackgroundColor(0xFF1A1A1A.toInt())
        if (android.os.Build.VERSION.SDK_INT >= 26) defaultFocusHighlightEnabled = false
        worker.execute {
            val t = android.os.SystemClock.elapsedRealtime()
            try {
                val fd = ParcelFileDescriptor.open(File(file.path), ParcelFileDescriptor.MODE_READ_ONLY)
                val r = try { PdfRenderer(fd) } catch (e: Throwable) { fd.close(); throw e }
                val first = r.openPage(0).use { it.width to it.height }
                android.util.Log.i("Orbita", "pdf aberto em ${android.os.SystemClock.elapsedRealtime() - t} ms, ${r.pageCount} páginas")
                main.post { if (closed) worker.execute { r.close() }.also { worker.shutdown() } else { pdf = r; pages = Paginas(r.pageCount, first); layoutPages(start.coerceIn(0, r.pageCount - 1)) } }
            } catch (e: SecurityException) { main.post { failed("Este PDF tem senha.") } }
            catch (e: Throwable) { main.post { failed("Este PDF está com defeito e não abriu.") } }
        }
    }

    fun close() {
        if (closed) return
        closed = true; scroller.forceFinished(true)
        val r = pdf
        if (r != null) { worker.execute { r.close() }; worker.shutdown() }
        full.evictAll(); draft.evictAll(); sharp = emptyList()
    }

    fun current(): Int {
        val p = pages ?: return start
        val seen = p.between(sy / zoom, (sy + height) / zoom)
        if (seen.isEmpty()) return 0
        val mid = (sy + height / 2f) / zoom
        return seen.firstOrNull { p.boxes[it][1] + p.boxes[it][3] >= mid } ?: seen.last
    }

    private fun layoutPages(keep: Int) {
        val p = pages ?: return
        if (width == 0) return
        p.arrange(width, height, booklet, gap); go(keep)
    }
    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        val p = pages; sharp = emptyList(); side = 0f; slipping = false
        if (p != null && ow == w && oh > 0 && (!booklet || zoom > 1.05f)) {
            // Só a barra de cima apareceu ou sumiu: o mesmo ponto da página continua no meio, com a mesma aproximação.
            val c = current(); val b = p.boxes[c].copyOf()
            val rx = ((sx + w / 2f) / zoom - b[0]) / b[2]; val ry = ((sy + oh / 2f) / zoom - b[1]) / b[3]
            p.arrange(w, h, booklet, gap); val n = p.boxes[c]
            sx = (n[0] + rx * n[2]) * zoom - w / 2f; sy = (n[1] + ry * n[3]) * zoom - h / 2f
            scroller.forceFinished(true); settle(); return
        }
        val keep = if (ow == 0 || p == null) start else current()
        zoom = 1f
        if (auto) booklet = w > h
        layoutPages(keep)
    }

    fun go(page: Int) {
        val p = pages ?: return
        scroller.forceFinished(true)
        side = 0f; slipping = false
        val at = page.coerceIn(0, p.boxes.size - 1)
        sy = place(p, if (booklet) p.rowOf(at) else at)
        settle()
    }
    private fun middle(p: Paginas, row: Int) = p.boxes[p.rows[row].first].let { it[1] + it[3] / 2 } * zoom - height / 2f
    // Folha é o que se vira de uma vez: no livreto, um par de páginas; no modo página, uma página.
    private fun sheet(p: Paginas) = if (booklet) p.rowOf(current()) else current()
    private fun sheets(p: Paginas) = if (booklet) p.rows.size else p.boxes.size
    /** A altura em que a folha fica certa na tela: no meio, ou pelo começo quando é maior que a tela. */
    private fun place(p: Paginas, i: Int): Float {
        val b = p.boxes[if (booklet) p.rows[i].first else i]
        return (if (booklet || b[3] * zoom < height) (b[1] + b[3] / 2) * zoom - height / 2f else (b[1] - gap) * zoom).coerceIn(0f, maxY())
    }

    // ---------- virar de lado ----------
    private var side = 0f; private var base = 0; private var slipTo = -1; private var slipping = false; private var axis = 0; private var flingX = 0f
    private val slip = OverScroller(a, android.view.animation.DecelerateInterpolator())
    /** A folha que está entrando pelo lado. */
    private fun coming(p: Paginas): Int? = if (side == 0f) null else (base + if (side < 0) 1 else -1).takeIf { it in 0 until sheets(p) }
    /** Termina na hora a virada que estava no meio. */
    private fun land() {
        val p = pages ?: return
        if (!slipping) return
        slip.forceFinished(true); slipping = false; side = 0f
        if (slipTo >= 0) { sy = place(p, slipTo.coerceIn(0, sheets(p) - 1)); if (zoom < 1.05f) sx = 0f }
        settle()
    }
    private fun slide(by: Int) {
        val p = pages ?: return
        slipTo = if (by != 0 && base + by in 0 until sheets(p)) base + by else -1
        if (slipTo < 0 && side == 0f) return
        slipping = true; slip.startScroll(side.toInt(), 0, ((if (slipTo < 0) 0f else -by * width.toFloat()) - side).toInt(), 0, 260); postInvalidateOnAnimation(); pump()
    }
    private var aim = 0
    private fun turn(by: Int) {
        val p = pages ?: return
        land(); scroller.forceFinished(true); moving = false; base = sheet(p); if (base + by in 0 until sheets(p)) { side = if (by > 0) -1f else 1f; slide(by) }
    }
    /** Desliza até a folha: no livreto ela sempre para inteira na tela. */
    private fun turnTo(row: Int) {
        val p = pages ?: return
        aim = row.coerceIn(0, p.rows.size - 1)
        val to = middle(p, aim).coerceIn(0f, maxY())
        scroller.forceFinished(true); moving = true; scroller.startScroll(sx.toInt(), sy.toInt(), 0, (to - sy).toInt(), 260); postInvalidateOnAnimation()
    }

    private fun maxX() = maxOf(0f, width * zoom - width)
    private fun maxY() = maxOf(0f, (pages?.height ?: 0f) * zoom - height)
    private fun settle() {
        sx = sx.coerceIn(0f, maxX()); sy = sy.coerceIn(0f, maxY())
        val n = current()
        if (n != last) { last = n; pages?.let { moved(n, it.boxes.size) } }
        invalidate(); pump()
    }

    // ---------- fila de desenho ----------
    private fun next(): Job? {
        val p = pages ?: return null
        val seen = p.between(sy / zoom, (sy + height) / zoom)
        fun want(i: Int, w: Work): Job? {
            if (i !in p.boxes.indices || i in broken || (w == Work.DRAFT && (draft.get(i) != null || full.get(i) != null))) return null
            val b = p.boxes[i]; val k = (if (w == Work.DRAFT) .3f else 1f) * minOf(1f, 2200f / maxOf(b[2], b[3]))
            // A página de outro tamanho continua na tela, esticada, até a nova ficar pronta: nada pisca em branco.
            if (w == Work.FULL) full.get(i)?.let { if (it.width == maxOf(1, (b[2] * k).toInt()) && it.height == maxOf(1, (b[3] * k).toInt())) return null }
            return Job(i, w, maxOf(1, (b[2] * k).toInt()), maxOf(1, (b[3] * k).toInt()))
        }
        for (i in seen) want(i, Work.DRAFT)?.let { return it }
        // Virando de lado, a folha que está entrando também precisa aparecer.
        val enter = coming(p)?.let { val y = place(p, it); p.between(y / zoom, (y + height) / zoom) } ?: IntRange.EMPTY
        for (i in enter) want(i, Work.DRAFT)?.let { return it }
        for (i in seen) want(i, Work.FULL)?.let { return it }
        for (i in enter) want(i, Work.FULL)?.let { return it }
        if (zoom > 1.05f && zoom != sharpless && !moving && !pinching) for (i in seen) {
            val b = p.boxes[i]
            val area = RectF(maxOf(b[0], sx / zoom), maxOf(b[1], sy / zoom), minOf(b[0] + b[2], (sx + width) / zoom), minOf(b[1] + b[3], (sy + height) / zoom))
            if (i in broken || area.width() < 2 || area.height() < 2 || sharp.any { it.page == i && it.zoom == zoom && it.area.left <= area.left + 1 && it.area.top <= area.top + 1 && it.area.right >= area.right - 1 && it.area.bottom >= area.bottom - 1 }) continue
            return Job(i, Work.SHARP, maxOf(1, (area.width() * zoom).toInt()), maxOf(1, (area.height() * zoom).toInt()), zoom, area)
        }
        // Só adianta o que cabe na memória junto com o que está na tela.
        if (seen.isEmpty()) return null
        val each = seen.maxOf { full.get(it)?.byteCount ?: 0 }
        val spare = if (each == 0) 3 else room / each - seen.count()
        for (i in listOf(seen.last + 1, seen.last + 2, seen.first - 1).take(maxOf(0, spare))) want(i, Work.FULL)?.let { return it }
        for (i in seen.last + 3..seen.last + 8) want(i, Work.DRAFT)?.let { return it }
        return if (measured < p.sizes.size && !moving && side == 0f) Job(measured, Work.SIZES, 0, 0) else null
    }

    private fun pump() {
        if (busy || closed) return
        val r = pdf ?: return; val p = pages ?: return
        val j = next() ?: return
        busy = true
        val box = p.boxes[j.page].copyOf()
        worker.execute {
            var bmp: Bitmap? = null; val sizes = ArrayList<Pair<Int, Int>>()
            runCatching {
                if (j.work == Work.SIZES) for (i in j.page until minOf(j.page + 40, p.sizes.size)) sizes += runCatching { r.openPage(i).use { it.width to it.height } }.getOrDefault(p.sizes[i])
                // Página pesada demais para a memória: tenta de novo com metade do tamanho antes de desistir.
                else for (k in if (j.work == Work.FULL) listOf(1, 2, 4) else listOf(1)) { val ok = runCatching { r.openPage(j.page).use { g ->
                    val b = Bitmap.createBitmap(maxOf(1, j.w / k), maxOf(1, j.h / k), Bitmap.Config.ARGB_8888); b.eraseColor(-1)
                    val m = if (j.area == null) null else Matrix().apply {
                        setScale(box[2] * j.zoom / g.width, box[3] * j.zoom / g.height)
                        postTranslate((box[0] - j.area.left) * j.zoom, (box[1] - j.area.top) * j.zoom)
                    }
                    g.render(b, null, m, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY); bmp = b
                } }.onFailure { android.util.Log.w("Orbita", "pdf: página ${j.page + 1}, ${j.w / k}x${j.h / k}", it) }.isSuccess; if (ok) break }
            }
            main.post {
                busy = false
                if (closed) return@post
                val b = bmp
                when {
                    j.work == Work.SIZES -> {
                        val changed = sizes.withIndex().any { (k, s) -> p.sizes[j.page + k] != s }
                        sizes.forEachIndexed { k, s -> p.sizes[j.page + k] = s }
                        measured = j.page + maxOf(sizes.size, 1)
                        // Páginas de tamanhos diferentes: rearruma sem tirar a pessoa de onde está.
                        if (changed) { val c = current(); val off = sy - p.boxes[c][1] * zoom; p.arrange(width, height, booklet, gap); sy = p.boxes[c][1] * zoom + off; sharp = emptyList(); settle() }
                    }
                    b == null -> if (j.work == Work.FULL || j.work == Work.DRAFT) broken.add(j.page) else sharpless = zoom
                    j.work == Work.DRAFT -> draft.put(j.page, b)
                    j.work == Work.FULL -> { full.put(j.page, b); if (b.width != j.w) broken.add(j.page) }
                    else -> if (j.zoom == zoom) sharp = sharp.filter { it.page != j.page && it.zoom == zoom }.takeLast(2) + Sharp(j.page, j.zoom, j.area!!, b)
                }
                invalidate(); pump()
            }
        }
    }

    private val box = RectF()
    override fun onDraw(c: Canvas) {
        val p = pages ?: return
        if (side == 0f) sheet(c, p, sy) else {
            c.save(); c.translate(side, 0f); sheet(c, p, sy); c.restore()
            coming(p)?.let { c.save(); c.translate(side + if (side < 0) width else -width, 0f); sheet(c, p, place(p, it)); c.restore() }
        }
        val idle = android.os.SystemClock.uptimeMillis() - handleSeen
        if (p.boxes.size > 3 && maxY() > 0 && (dragging || idle < 1600)) {
            val y = handleY(); val w = if (dragging) a.dp(8) else a.dp(5)
            c.drawRoundRect(width - w - a.dp(3).toFloat(), y, width - a.dp(3).toFloat(), y + a.dp(56), w / 2f, w / 2f, handle)
            if (!dragging) postInvalidateDelayed(1700 - idle)
        }
    }
    private val blank = HashMap<Int, Long>()
    private fun sheet(c: Canvas, p: Paginas, sy: Float) {
        val seen = p.between(sy / zoom, (sy + height) / zoom)
        for (i in seen) {
            val b = p.boxes[i]
            box.set(b[0] * zoom - sx, b[1] * zoom - sy, (b[0] + b[2]) * zoom - sx, (b[1] + b[3]) * zoom - sy)
            c.drawRect(box, paper)
            val pic = full.get(i) ?: draft.get(i)
            if (pic != null) { blank.remove(i); c.drawBitmap(pic, null, box, ink) } else {
                // Folha ainda sem desenho: diz o que está acontecendo, para não parecer uma página em branco.
                val now = android.os.SystemClock.uptimeMillis(); val since = blank.getOrPut(i) { now }
                if (i in broken) c.drawText("Esta página não abriu", box.centerX(), box.centerY(), soft)
                else if (now - since > 400) c.drawText("Carregando…", box.centerX(), box.centerY(), soft) else postInvalidateDelayed(420)
            }
            for (s in sharp) if (s.page == i && s.zoom == zoom) {
                box.set(s.area.left * zoom - sx, s.area.top * zoom - sy, s.area.right * zoom - sx, s.area.bottom * zoom - sy); c.drawBitmap(s.bmp, null, box, ink)
            }
            // A dobra do meio, como num livreto aberto.
            if (booklet && i > 0) {
                val left = p.rows[p.rowOf(i)].first == i; val edge = (if (left) b[0] + b[2] else b[0]) * zoom - sx; val s = b[2] * zoom * .05f * if (left) -1 else 1
                fold.shader = LinearGradient(edge, 0f, edge + s, 0f, 0x2E000000, 0, Shader.TileMode.CLAMP)
                c.drawRect(minOf(edge, edge + s), b[1] * zoom - sy, maxOf(edge, edge + s), (b[1] + b[3]) * zoom - sy, fold)
            }
        }
    }
    private fun handleY() = (height - a.dp(56)) * sy / maxOf(1f, maxY())

    // ---------- dedos ----------
    private var from = 0; private var flung = false; private var downX = 0f; private var downY = 0f
    private fun wake() { handleSeen = android.os.SystemClock.uptimeMillis() }
    private fun zoomTo(z: Float, x: Float, y: Float) {
        val n = z.coerceIn(1f, 8f); val cx = (sx + x) / zoom; val cy = (sy + y) / zoom
        zoom = n; sx = cx * n - x; sy = cy * n - y; settle()
    }
    private val pinch = ScaleGestureDetector(a, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(d: ScaleGestureDetector): Boolean { pinching = true; side = 0f; axis = 1; return true }
        override fun onScale(d: ScaleGestureDetector): Boolean { zoomTo(zoom * d.scaleFactor, d.focusX, d.focusY); return true }
        override fun onScaleEnd(d: ScaleGestureDetector) { pinching = false; pump() }
    }).apply { isQuickScaleEnabled = false }
    private val touch = GestureDetector(a, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean {
            land(); axis = 0; flingX = 0f
            pages?.let { from = if (moving && booklet) aim else it.rowOf(current()) }
            scroller.forceFinished(true); moving = false; flung = false; downX = e.x; downY = e.y; return true
        }
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean { tapped(); return true }
        override fun onDoubleTap(e: MotionEvent): Boolean { zoomTo(if (zoom > 1.2f) 1f else 2.5f, e.x, e.y); return true }
        override fun onScroll(d: MotionEvent?, e: MotionEvent, dx: Float, dy: Float): Boolean {
            if (pinching) return true
            val p = pages ?: return true
            if (zoom < 1.05f) {
                // O primeiro movimento decide: para o lado vira a folha, para cima e para baixo rola.
                if (axis == 0) { axis = if (kotlin.math.abs(e.x - downX) > kotlin.math.abs(e.y - downY) * 1.2f) 2 else 1; base = if (booklet) from else sheet(p) }
                if (axis == 2) { side = e.x - downX; if (coming(p) == null) side *= .25f; invalidate(); pump(); return true }
            }
            wake(); sx += dx; sy += dy; settle(); return true
        }
        override fun onFling(d: MotionEvent?, e: MotionEvent, vx: Float, vy: Float): Boolean {
            if (pinching) return true
            if (axis == 2) { flingX = vx; return true }
            if (zoom < 1.05f && booklet) { flung = true; turnTo(from + if (vy < 0) 1 else -1); return true }
            moving = true; scroller.fling(sx.toInt(), sy.toInt(), -vx.toInt(), -vy.toInt(), 0, maxX().toInt(), 0, maxY().toInt()); postInvalidateOnAnimation(); return true
        }
    })
    override fun computeScroll() {
        if (slipping) { if (slip.computeScrollOffset()) { side = slip.currX.toFloat(); postInvalidateOnAnimation() } else land() }
        if (scroller.computeScrollOffset()) { wake(); sx = scroller.currX.toFloat(); sy = scroller.currY.toFloat(); settle(); postInvalidateOnAnimation() }
        else if (moving) { moving = false; pump() }
    }
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val n = pages?.boxes?.size ?: 0
        if (e.actionMasked == MotionEvent.ACTION_DOWN && n > 3 && e.x > width - a.dp(32) && e.y in handleY() - a.dp(24)..handleY() + a.dp(80)) { scroller.forceFinished(true); dragging = true }
        if (dragging) {
            if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) dragging = false
            wake(); sy = maxY() * ((e.y - a.dp(28)) / maxOf(1, height - a.dp(56))).coerceIn(0f, 1f); settle(); return true
        }
        pinch.onTouchEvent(e); touch.onTouchEvent(e)
        if (axis == 2 && (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL)) {
            axis = 0
            // Vira se passou de um quinto da tela ou se foi um empurrão para o mesmo lado; senão, a folha volta.
            val by = if (side < 0) 1 else -1; val push = flingX * side > 0; val against = flingX * side < 0
            slide(if (e.actionMasked == MotionEvent.ACTION_UP && (push || (!against && kotlin.math.abs(side) > width / 5f))) by else 0); return true
        }
        // Soltou devagar no meio do caminho: a folha mais perto se encaixa.
        if (e.actionMasked == MotionEvent.ACTION_UP && booklet && zoom < 1.05f && !flung && pages != null && kotlin.math.abs(e.x - downX) + kotlin.math.abs(e.y - downY) > a.dp(12)) {
            turnTo(pages!!.rowOf(current()))
        }
        return true
    }

    // ---------- controle remoto ----------
    override fun onKeyDown(code: Int, e: KeyEvent): Boolean {
        wake()
        val far = zoom > 1.05f
        when (code) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> zoomTo(if (far) 1f else 1.8f, width / 2f, height / 2f)
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (far) { sx += width * .4f; settle() } else turn(1)
            KeyEvent.KEYCODE_DPAD_LEFT -> if (far) { sx -= width * .4f; settle() } else turn(-1)
            KeyEvent.KEYCODE_PAGE_DOWN -> turn(1)
            KeyEvent.KEYCODE_PAGE_UP -> turn(-1)
            KeyEvent.KEYCODE_DPAD_DOWN -> if (booklet && !far) turn(1) else roll(height * .6f)
            KeyEvent.KEYCODE_DPAD_UP -> if (sy <= 0) return false else if (booklet && !far) turn(-1) else roll(-height * .6f)
            else -> return super.onKeyDown(code, e)
        }
        return true
    }
    private fun roll(by: Float) {
        val to = (sy + by).coerceIn(0f, maxY())
        scroller.forceFinished(true); moving = true; scroller.startScroll(sx.toInt(), sy.toInt(), 0, (to - sy).toInt(), 180); postInvalidateOnAnimation()
    }
}
