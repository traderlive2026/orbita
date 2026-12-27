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
        var y = gap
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
        height = y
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

    private var zoom = 1f; private var sx = 0f; private var sy = 0f
    private var last = -1; private var moving = false; private var pinching = false
    private val gap = a.dp(8).toFloat()
    private val scroller = OverScroller(a)
    private val paper = Paint().apply { color = -1 }
    private val ink = Paint(Paint.FILTER_BITMAP_FLAG)
    private val fold = Paint()
    private val handle = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xCCCDBB8A.toInt() }
    private var dragging = false; private var handleSeen = 0L

    /** Deitado, livreto; em pé, página. Até a pessoa escolher no botão. */
    var auto = true
    var changed: () -> Unit = {}
    var booklet = booklet
        set(v) { if (field != v) { val at = current(); field = v; sharp = emptyList(); zoom = 1f; layoutPages(at); changed() } }
    var night = false
        set(v) {
            field = v
            ink.colorFilter = if (v) ColorMatrixColorFilter(ColorMatrix(floatArrayOf(-.88f, 0f, 0f, 0f, 235f, 0f, -.88f, 0f, 0f, 230f, 0f, 0f, -.88f, 0f, 220f, 0f, 0f, 0f, 1f, 0f))) else null
            paper.color = if (v) 0xFF141414.toInt() else -1; invalidate()
        }

    init {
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
        val p = pages; sharp = emptyList()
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
        val at = page.coerceIn(0, p.boxes.size - 1)
        sy = if (booklet) middle(p, p.rowOf(at)) else (p.boxes[at][1] - gap) * zoom
        settle()
    }
    private fun middle(p: Paginas, row: Int) = p.boxes[p.rows[row].first].let { it[1] + it[3] / 2 } * zoom - height / 2f
    private var aim = 0
    private fun turn(by: Int) {
        val p = pages ?: return
        if (booklet) turnTo((if (moving) aim else p.rowOf(current())) + by) else go(current() + by)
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
        for (i in seen) want(i, Work.FULL)?.let { return it }
        if (zoom > 1.05f && !moving && !pinching) for (i in seen) {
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
        return if (measured < p.sizes.size && !moving) Job(measured, Work.SIZES, 0, 0) else null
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
                else r.openPage(j.page).use { g ->
                    val b = Bitmap.createBitmap(j.w, j.h, Bitmap.Config.ARGB_8888); b.eraseColor(-1)
                    val m = if (j.area == null) null else Matrix().apply {
                        setScale(box[2] * j.zoom / g.width, box[3] * j.zoom / g.height)
                        postTranslate((box[0] - j.area.left) * j.zoom, (box[1] - j.area.top) * j.zoom)
                    }
                    g.render(b, null, m, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY); bmp = b
                }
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
                    b == null -> broken.add(j.page)
                    j.work == Work.DRAFT -> draft.put(j.page, b)
                    j.work == Work.FULL -> full.put(j.page, b)
                    else -> if (j.zoom == zoom) sharp = sharp.filter { it.page != j.page && it.zoom == zoom }.takeLast(2) + Sharp(j.page, j.zoom, j.area!!, b)
                }
                invalidate(); pump()
            }
        }
    }

    private val box = RectF()
    override fun onDraw(c: Canvas) {
        val p = pages ?: return
        val seen = p.between(sy / zoom, (sy + height) / zoom)
        for (i in seen) {
            val b = p.boxes[i]
            box.set(b[0] * zoom - sx, b[1] * zoom - sy, (b[0] + b[2]) * zoom - sx, (b[1] + b[3]) * zoom - sy)
            c.drawRect(box, paper)
            (full.get(i) ?: draft.get(i))?.let { c.drawBitmap(it, null, box, ink) }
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
        val idle = android.os.SystemClock.uptimeMillis() - handleSeen
        if (p.boxes.size > 3 && maxY() > 0 && (dragging || idle < 1600)) {
            val y = handleY(); val w = if (dragging) a.dp(8) else a.dp(5)
            c.drawRoundRect(width - w - a.dp(3).toFloat(), y, width - a.dp(3).toFloat(), y + a.dp(56), w / 2f, w / 2f, handle)
            if (!dragging) postInvalidateDelayed(1700 - idle)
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
        override fun onScaleBegin(d: ScaleGestureDetector): Boolean { pinching = true; return true }
        override fun onScale(d: ScaleGestureDetector): Boolean { zoomTo(zoom * d.scaleFactor, d.focusX, d.focusY); return true }
        override fun onScaleEnd(d: ScaleGestureDetector) { pinching = false; pump() }
    }).apply { isQuickScaleEnabled = false }
    private val touch = GestureDetector(a, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean {
            pages?.let { from = if (moving && booklet) aim else it.rowOf(current()) }
            scroller.forceFinished(true); moving = false; flung = false; downX = e.x; downY = e.y; return true
        }
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean { tapped(); return true }
        override fun onDoubleTap(e: MotionEvent): Boolean { zoomTo(if (zoom > 1.2f) 1f else 2.5f, e.x, e.y); return true }
        override fun onScroll(d: MotionEvent?, e: MotionEvent, dx: Float, dy: Float): Boolean { if (!pinching) { wake(); sx += dx; sy += dy; settle() }; return true }
        override fun onFling(d: MotionEvent?, e: MotionEvent, vx: Float, vy: Float): Boolean {
            if (pinching) return true
            if (zoom < 1.05f && booklet) { flung = true; turnTo(from + if ((if (kotlin.math.abs(vx) > kotlin.math.abs(vy)) vx else vy) < 0) 1 else -1); return true }
            if (zoom < 1.05f && kotlin.math.abs(vx) > kotlin.math.abs(vy) * 1.5f) { turn(if (vx < 0) 1 else -1); return true }
            moving = true; scroller.fling(sx.toInt(), sy.toInt(), -vx.toInt(), -vy.toInt(), 0, maxX().toInt(), 0, maxY().toInt()); postInvalidateOnAnimation(); return true
        }
    })
    override fun computeScroll() {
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
        // Soltou devagar no meio do caminho: a folha mais perto se encaixa.
        if (e.actionMasked == MotionEvent.ACTION_UP && booklet && zoom < 1.05f && !flung && pages != null && kotlin.math.abs(e.x - downX) + kotlin.math.abs(e.y - downY) > a.dp(12)) {
            val dx = e.x - downX
            if (kotlin.math.abs(dx) > width / 7f && kotlin.math.abs(dx) > kotlin.math.abs(e.y - downY)) turnTo(from + if (dx < 0) 1 else -1) else turnTo(pages!!.rowOf(current()))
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
            KeyEvent.KEYCODE_DPAD_DOWN -> if (booklet && !far) turn(1) else slide(height * .6f)
            KeyEvent.KEYCODE_DPAD_UP -> if (sy <= 0) return false else if (booklet && !far) turn(-1) else slide(-height * .6f)
            else -> return super.onKeyDown(code, e)
        }
        return true
    }
    private fun slide(by: Float) {
        val to = (sy + by).coerceIn(0f, maxY())
        scroller.forceFinished(true); moving = true; scroller.startScroll(sx.toInt(), sy.toInt(), 0, (to - sy).toInt(), 180); postInvalidateOnAnimation()
    }
}
