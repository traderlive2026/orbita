package br.com.orbita.app

import android.app.Activity
import android.app.Dialog
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.AbsListView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView

/** Quanto tempo segurar para as opções aparecerem. */
const val HOLD = 1000L

class Opcao(val name: String, val icon: Int, val danger: Boolean = false, val art: android.graphics.drawable.Drawable? = null, val run: () -> Unit)

/** O quadro de opções que aparece ao segurar um arquivo. */
fun Activity.options(title: String, info: String, l: List<Opcao>): Dialog {
    val d = Dialog(this); d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
    val rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(8), dp(4), dp(8), dp(10)) }
    for (o in l) rows.addView(LinearLayout(this).apply {
        val color = if (o.danger) 0xFFE57373.toInt() else TEXT
        gravity = Gravity.CENTER_VERTICAL; background = focusable(0, 14); isFocusable = true; isClickable = true; setPadding(dp(14), 0, dp(14), 0); contentDescription = o.name
        addView(ImageView(this@options).apply { if (o.art != null) setImageDrawable(o.art) else { setImageResource(o.icon); setColorFilter(if (o.danger) color else GOLD); setPadding(dp(4), dp(4), dp(4), dp(4)) } }, LinearLayout.LayoutParams(dp(32), dp(32)))
        addView(label(o.name, 16f, color).apply { setPadding(dp(14), 0, 0, 0) })
        setOnClickListener { d.dismiss(); o.run() }
    }, LinearLayout.LayoutParams(MATCH_PARENT, dp(50)))
    d.setContentView(LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply { cornerRadius = dp(22).toFloat(); setColor(BAR); setStroke(dp(1), 0xFF3A3628.toInt()) }
        addView(label(title, 16f, GOLD).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE; setTypeface(typeface, android.graphics.Typeface.BOLD); setPadding(dp(22), dp(18), dp(22), 0) })
        addView(label(info, 13f, SOFT).apply { setPadding(dp(22), dp(2), dp(22), dp(8)) })
        addView(ScrollView(this@options).apply { addView(rows) }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1f))
    })
    d.window!!.apply { setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0)); setLayout(minOf(dp(360), resources.displayMetrics.widthPixels - dp(32)), WRAP_CONTENT) }
    d.setCanceledOnTouchOutside(true); d.show(); rows.getChildAt(0)?.requestFocus()
    return d
}

/** Segurar [HOLD] abre as opções. Soltar antes vale como um toque comum. No controle remoto, segurar OK já abre. */
@android.annotation.SuppressLint("ClickableViewAccessibility")
fun AbsListView.hold(menu: (Int) -> Unit) {
    var down = false; var x = 0f; var y = 0f; var at = -1; var v: android.view.View? = null
    fun calm() { v?.animate()?.scaleX(1f)?.scaleY(1f)?.setDuration(120)?.start(); v = null; at = -1 }
    val open = Runnable { val i = at; calm(); if (i >= 0) { performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); menu(i) } }
    setOnTouchListener { _, e ->
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { down = true; x = e.x; y = e.y }
            MotionEvent.ACTION_MOVE -> if (kotlin.math.abs(e.x - x) + kotlin.math.abs(e.y - y) > dp(24)) { down = false; removeCallbacks(open); calm() }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> { down = false; removeCallbacks(open); calm() }
            MotionEvent.ACTION_UP -> { down = false; removeCallbacks(open); val i = at; val c = v; calm(); if (i >= 0 && c != null) performItemClick(c, i, i.toLong()) }
        }
        false
    }
    isHapticFeedbackEnabled = true
    setOnItemLongClickListener { _, c, i, _ ->
        if (!down) menu(i) else {
            val rest = maxOf(0L, HOLD - ViewConfiguration.getLongPressTimeout())
            at = i; v = c; c.animate().scaleX(.93f).scaleY(.93f).setDuration(rest).start(); postDelayed(open, rest)
        }
        true
    }
}
