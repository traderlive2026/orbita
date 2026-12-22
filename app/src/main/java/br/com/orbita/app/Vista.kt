package br.com.orbita.app

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.text.TextUtils
import android.util.LruCache
import android.view.Gravity
import android.view.Menu
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.BaseAdapter
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import java.util.concurrent.Executors

/** Lista, ícones ou miniaturas, para as telas de nuvem. */
class Vista(private val a: Activity, private val grid: GridView) {
    class Entry(val key: String, val name: String, val sub: String, val icon: Int, val thumb: (() -> ByteArray?)? = null)

    private val prefs = a.getSharedPreferences("vista", Activity.MODE_PRIVATE)
    var mode = prefs.getInt("modo", 0)
        private set
    private val pool = Executors.newFixedThreadPool(2)
    private val cache = object : LruCache<String, Bitmap>(12 shl 20) { override fun sizeOf(key: String, value: Bitmap) = value.byteCount }
    private var entries: List<Entry> = emptyList()
    private var marked: (String) -> Boolean = { false }

    private val adapter = object : BaseAdapter() {
        override fun getCount() = entries.size
        override fun getItem(i: Int) = entries[i]
        override fun getItemId(i: Int) = i.toLong()
        override fun getView(i: Int, old: View?, p: ViewGroup) = cell(entries[i])
    }

    fun show(l: List<Entry>, isMarked: (String) -> Boolean = { false }) {
        entries = l; marked = isMarked
        layout(); grid.adapter = adapter
    }

    /** A tela inicial da nuvem é sempre uma lista simples. */
    fun plain(l: List<Entry>) { entries = l; marked = { false }; grid.numColumns = 1; grid.adapter = adapter }

    fun refresh() = adapter.notifyDataSetChanged()

    private fun layout() {
        if (mode == 0) grid.numColumns = 1
        else { grid.numColumns = GridView.AUTO_FIT; grid.columnWidth = a.dp(if (mode == 1) 100 else 160); grid.stretchMode = GridView.STRETCH_COLUMN_WIDTH }
    }

    fun menu(m: Menu, changed: () -> Unit) {
        val sub = m.addSubMenu("Exibir como")
        listOf("Lista", "Ícones", "Miniaturas").forEachIndexed { i, t ->
            sub.add(1, i, i, t).setOnMenuItemClickListener { mode = i; prefs.edit().putInt("modo", i).apply(); changed(); true }
        }
        sub.setGroupCheckable(1, true, true)
        sub.getItem(mode).isChecked = true
    }

    private fun cell(e: Entry): View = LinearLayout(a).apply {
        background = a.focusable(if (marked(e.key)) 0xFF3A3115.toInt() else 0, 12)
        val picture = ImageView(a).apply { setImageResource(e.icon); tag = e.key }
        if (mode == 0) {
            gravity = Gravity.CENTER_VERTICAL; setPadding(a.dp(12), a.dp(6), a.dp(12), a.dp(6))
            addView(picture, LinearLayout.LayoutParams(a.dp(48), a.dp(48)))
            addView(LinearLayout(a).apply {
                orientation = LinearLayout.VERTICAL
                addView(a.label(e.name, 15f).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE })
                if (e.sub.isNotEmpty()) addView(a.label(e.sub, 12f, SOFT))
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = a.dp(12) })
        } else {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(a.dp(6), a.dp(8), a.dp(6), a.dp(8))
            addView(picture, LinearLayout.LayoutParams(if (mode == 1) a.dp(60) else MATCH_PARENT, a.dp(if (mode == 1) 60 else 128)))
            addView(a.label(e.name, 12f).apply { setLines(2); gravity = Gravity.CENTER; ellipsize = TextUtils.TruncateAt.END })
        }
        if (mode == 2 && e.thumb != null) load(picture, e.key, e.thumb)
    }

    private fun load(into: ImageView, key: String, fetch: () -> ByteArray?) {
        fun put(b: Bitmap) { into.scaleType = ImageView.ScaleType.CENTER_CROP; into.setImageBitmap(b) }
        cache.get(key)?.let { return put(it) }
        fun start() = pool.execute {
            // Se a tela já mudou, não gasta internet com o que saiu dela.
            if (a.isDestroyed || !into.isAttachedToWindow) return@execute
            val b = runCatching {
                val data = fetch() ?: return@execute
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(data, 0, data.size, o)
                o.inSampleSize = 1
                while (maxOf(o.outWidth, o.outHeight) / o.inSampleSize > 400) o.inSampleSize *= 2
                o.inJustDecodeBounds = false
                BitmapFactory.decodeByteArray(data, 0, data.size, o)
            }.getOrNull() ?: return@execute
            cache.put(key, b)
            a.runOnUiThread { if (into.tag == key) put(b) }
        }
        if (into.isAttachedToWindow) start()
        else into.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) { into.removeOnAttachStateChangeListener(this); start() }
            override fun onViewDetachedFromWindow(v: View) {}
        })
    }

    fun close() { pool.shutdownNow() }
}

fun iconFor(name: String, folder: Boolean): Int = if (folder) R.drawable.t_folder else when (kind(java.io.File(name))) {
    Kind.IMAGE -> R.drawable.t_img; Kind.VIDEO -> R.drawable.t_vid; Kind.AUDIO -> R.drawable.t_aud
    Kind.DOC -> R.drawable.t_doc; Kind.APK -> R.drawable.t_app; else -> R.drawable.t_file
}
