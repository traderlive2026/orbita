package br.com.orbita.app

import android.app.Activity
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.view.View
import android.widget.TextView

const val BG = 0xFF121212.toInt()
const val BAR = 0xFF1E1E1E.toInt()
const val TEXT = 0xFFEEEEEE.toInt()
const val SOFT = 0xFF999999.toInt()
const val GOLD = 0xFFCDBB8A.toInt()

fun View.dp(v: Int) = (v * resources.displayMetrics.density + .5f).toInt()
fun Activity.dp(v: Int) = (v * resources.displayMetrics.density + .5f).toInt()

fun Activity.label(text: CharSequence, size: Float, color: Int = TEXT) = TextView(this).apply { this.text = text; textSize = size; setTextColor(color) }

/** Fundo com destaque dourado quando o controle remoto para em cima ou o dedo toca. */
fun Activity.focusable(normal: Int = 0, radius: Int = 16): StateListDrawable {
    fun box(fill: Int, line: Int) = GradientDrawable().apply { cornerRadius = dp(radius).toFloat(); setColor(fill); if (line != 0) setStroke(dp(2), line) }
    return StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_focused), box(0xFF2A2413.toInt(), GOLD))
        addState(intArrayOf(android.R.attr.state_pressed), box(0xFF2A2413.toInt(), 0))
        addState(intArrayOf(android.R.attr.state_activated), box(0xFF2A2413.toInt(), 0xFF8F7A4A.toInt()))
        addState(intArrayOf(), box(normal, 0))
    }
}

/** A pizza de espaço em uso, desenhada com o número real. */
class Pie(c: android.content.Context, var used: Float = 0f) : View(c) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(g: Canvas) {
        val s = minOf(width, height) * .8f; val x = (width - s) / 2; val y = (height - s) / 2
        p.style = Paint.Style.FILL; p.color = 0xFF211D13.toInt(); g.drawOval(x, y, x + s, y + s, p)
        p.color = 0xFFBDA874.toInt(); g.drawArc(x, y, x + s, y + s, -90f, 360 * used, true, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = dp(1).toFloat(); p.color = 0xFF6E6141.toInt(); g.drawOval(x, y, x + s, y + s, p)
    }
}
