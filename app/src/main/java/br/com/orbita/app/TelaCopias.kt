package br.com.orbita.app

import android.app.Activity
import android.content.pm.ApplicationInfo
import android.graphics.drawable.Drawable
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView

/** Um app na tela: uma cópia que já existe ou um app que dá para duplicar. */
class Item(val name: String, val pkg: String, val group: Int, val icon: () -> Drawable?, val hold: (() -> Unit)? = null, val on: Boolean = false, val open: () -> Unit) { val key = "$group|$pkg|$name|$on"; val plain = plain(name) }

/** Sem acento e em minúsculas, para a busca achar "Bússola" com "bussola". */
fun plain(s: String) = java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "").trim()

/** Com [more], a tela das cópias: só elas e o botão de duplicar. Sem, a lista de apps para escolher, com a busca. */
class TelaCopias(private val a: Activity, private val columns: Int, first: String, private val icons: MutableMap<String, Drawable>, private val work: java.util.concurrent.Executor, private val more: (() -> Unit)? = null, hider: View? = null, private val typed: (String) -> Unit) : LinearLayout(a) {
    companion object {
        const val MINE = 0; const val COMMON = 1; const val OTHER = 2; const val PHONE = 3
        private val TITLES = listOf("Suas cópias", "Mais comuns de ter em dobro", "Outros apps", "Apps do celular")
        private val KNOWN = setOf("com.whatsapp", "com.whatsapp.w4b", "org.telegram.messenger", "com.instagram.android", "com.instagram.barcelona", "com.facebook.katana", "com.facebook.lite", "com.facebook.orca", "com.facebook.mlite",
            "com.zhiliaoapp.musically", "com.ss.android.ugc.trill", "com.kwai.video", "com.twitter.android", "com.snapchat.android", "com.discord", "com.linkedin.android", "com.pinterest", "com.skype.raider", "org.thoughtcrime.securesms")
        fun group(i: ApplicationInfo) = if (i.packageName in KNOWN) COMMON else if (i.flags and ApplicationInfo.FLAG_SYSTEM != 0) PHONE else OTHER
        /** Quem começa com o que foi digitado vem antes de quem só contém. */
        fun search(l: List<Item>, q: String): List<Item> { val p = plain(q); return if (p.isEmpty()) l else l.filter { p in it.plain }.sortedBy { if (it.plain.startsWith(p)) 0 else if (" $p" in it.plain) 1 else 2 } }
    }
    private var all: List<Item> = emptyList(); private var rows: List<Any> = emptyList()
    val list = ListView(a).apply { divider = null; selector = android.graphics.drawable.ColorDrawable(0); itemsCanFocus = true; clipToPadding = false; setPadding(a.dp(8), 0, a.dp(8), a.dp(16)); isVerticalScrollBarEnabled = false }
    private val wipe = Botao(a, Botao.Forma.FECHAR, "Limpar a busca") { box.setText("") }
    val box: EditText = EditText(a).apply {
        hint = "Buscar app"; setText(first); setSelection(first.length); textSize = 16f; setTextColor(TEXT); setHintTextColor(SOFT); background = null; setSingleLine(); setPadding(a.dp(4), 0, 0, 0)
        inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS; imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        setOnEditorActionListener { _, _, _ -> hideKeys(); true }
        addTextChangedListener(object : TextWatcher { override fun beforeTextChanged(s: CharSequence?, x: Int, y: Int, z: Int) {}; override fun onTextChanged(s: CharSequence?, x: Int, y: Int, z: Int) {}
            override fun afterTextChanged(s: Editable) { typed(s.toString()); refresh(); list.setSelection(0) } })
    }
    private val book = object : BaseAdapter() {
        override fun getCount() = rows.size
        override fun getItem(i: Int) = rows[i]
        override fun getItemId(i: Int) = i.toLong()
        override fun getViewTypeCount() = 2
        override fun getItemViewType(i: Int) = if (rows[i] is String) 0 else 1
        override fun isEnabled(i: Int) = false
        override fun getView(i: Int, old: View?, p: ViewGroup): View {
            val r = rows[i]
            if (r is String) return ((old as? android.widget.TextView) ?: a.label("", 13f, GOLD).apply { setPadding(a.dp(10), a.dp(16), a.dp(10), a.dp(6)) }).apply { text = r }
            val line = (old as? LinearLayout) ?: LinearLayout(a).apply { repeat(columns) { addView(cell(), LayoutParams(0, WRAP_CONTENT, 1f)) } }
            @Suppress("UNCHECKED_CAST") val l = r as List<Item>
            for (n in 0 until columns) fill(line.getChildAt(n) as LinearLayout, l.getOrNull(n))
            return line
        }
    }

    init {
        orientation = VERTICAL; isFocusableInTouchMode = true   // o teclado só abre quando a pessoa toca na busca
        if (more != null) addView(a.label("+  Duplicar aplicativo", 16f, BG).apply { gravity = Gravity.CENTER; isFocusable = true; isClickable = true; background = a.focusable(GOLD, 24)
            setOnFocusChangeListener { _, on -> setTextColor(if (on) GOLD else BG) }; setOnClickListener { more.invoke() } }, LayoutParams(MATCH_PARENT, a.dp(50)).apply { setMargins(a.dp(14), a.dp(14), a.dp(14), a.dp(4)) })
        else addView(LinearLayout(a).apply {
            gravity = Gravity.CENTER_VERTICAL; background = a.focusable(BAR, 24)
            addView(Botao(a, Botao.Forma.BUSCAR, "Buscar app") { box.requestFocus(); keys().showSoftInput(box, 0) }.apply { tinta = SOFT; background = null }, LayoutParams(a.dp(44), a.dp(48)))
            addView(box, LayoutParams(0, a.dp(48), 1f)); addView(wipe, LayoutParams(a.dp(44), a.dp(44)))
        }, LayoutParams(MATCH_PARENT, a.dp(48)).apply { setMargins(a.dp(14), a.dp(12), a.dp(14), a.dp(2)) })
        if (hider != null) addView(hider, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(a.dp(20), a.dp(6), a.dp(20), 0) })
        list.adapter = book; addView(list, LayoutParams(MATCH_PARENT, 0, 1f)); wipe.visibility = if (first.isEmpty()) INVISIBLE else VISIBLE
        list.setOnScrollListener(object : android.widget.AbsListView.OnScrollListener { override fun onScroll(v: android.widget.AbsListView, x: Int, y: Int, z: Int) {}
            override fun onScrollStateChanged(v: android.widget.AbsListView, s: Int) { if (s == 1) hideKeys() } })
    }
    private fun keys() = a.getSystemService(InputMethodManager::class.java)
    private fun hideKeys() { if (box.hasFocus()) { keys().hideSoftInputFromWindow(windowToken, 0); requestFocus() } }

    fun show(l: List<Item>) { if (l.map { it.key } != all.map { it.key } || rows.isEmpty()) { all = l; refresh() } }
    private fun refresh() {
        val q = box.text.toString(); val l = search(all, q); val out = ArrayList<Any>(); wipe.visibility = if (q.isEmpty()) INVISIBLE else VISIBLE
        for (g in TITLES.indices) { val part = l.filter { it.group == g }; if (part.isNotEmpty()) { out.add(TITLES[g] + if (g == MINE) "  ·  segure para abrir direto" else ""); out.addAll(part.chunked(columns)) } }
        if (l.isEmpty()) out.add(if (more != null) "Nenhum app duplicado ainda." else if (all.isEmpty()) "Carregando…" else "Nenhum app com esse nome")
        rows = out; book.notifyDataSetChanged()
    }

    private fun cell() = LinearLayout(a).apply {
        orientation = VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(a.dp(4), a.dp(10), a.dp(4), a.dp(8)); background = a.focusable(); isFocusable = true
        addView(ImageView(a), LayoutParams(a.dp(54), a.dp(54))); addView(a.label("", 12f).apply { gravity = Gravity.CENTER; maxLines = 1; ellipsize = TextUtils.TruncateAt.END; setPadding(0, a.dp(4), 0, 0) })
    }
    private fun fill(c: LinearLayout, i: Item?) {
        c.visibility = if (i == null) INVISIBLE else VISIBLE; c.tag = i?.key; if (i == null) return
        val pic = c.getChildAt(0) as ImageView; (c.getChildAt(1) as android.widget.TextView).text = i.name
        c.setOnClickListener { hideKeys(); i.open() }; if (i.hold != null) c.setOnLongClickListener { i.hold.invoke(); true } else { c.setOnLongClickListener(null); c.isLongClickable = false }
        val known = icons[i.key]; pic.setImageDrawable(known); if (known != null) return
        // O nome aparece já; o desenho chega em seguida, sem travar a rolagem.
        runCatching { work.execute { if (c.tag == i.key) { val d = runCatching { i.icon() }.getOrNull(); if (d != null) { icons[i.key] = d; post { if (c.tag == i.key) pic.setImageDrawable(d) } } } } }
    }
}
