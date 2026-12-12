package com.calamity.hub

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView

/** Cores do app (estilo vinho/vermelho, parecido com o ExitLag). */
object Tema {
    val BG_TOP = Color.parseColor("#2B0912")
    val BG_BOTTOM = Color.parseColor("#0C0A0D")
    val CARD = Color.parseColor("#1B1317")
    val CARD_STROKE = Color.parseColor("#33242B")
    val RED = Color.parseColor("#E5243B")
    val RED_DARK = Color.parseColor("#9E1328")
    val TEXT = Color.parseColor("#FFFFFF")
    val MUTED = Color.parseColor("#A99AA1")
    val GREEN = Color.parseColor("#3DDC97")
    val AMBER = Color.parseColor("#FFB020")
}

fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

fun Context.shape(color: Int, radius: Int, stroke: Int? = null): GradientDrawable {
    val g = GradientDrawable()
    g.setColor(color)
    g.cornerRadius = dp(radius).toFloat()
    if (stroke != null) g.setStroke(dp(1), stroke)
    return g
}

fun Context.params(top: Int = 0): LinearLayout.LayoutParams {
    val p = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
    )
    p.topMargin = dp(top)
    return p
}

fun Context.label(text: String, size: Float, color: Int, bold: Boolean = false): TextView {
    val t = TextView(this)
    t.text = text
    t.textSize = size
    t.setTextColor(color)
    if (bold) t.setTypeface(t.typeface, Typeface.BOLD)
    return t
}

fun Context.card(): LinearLayout {
    val c = LinearLayout(this)
    c.orientation = LinearLayout.VERTICAL
    c.background = shape(Tema.CARD, 18, Tema.CARD_STROKE)
    c.setPadding(dp(16), dp(14), dp(16), dp(16))
    return c
}

fun Context.sectionTitle(text: String): TextView {
    val t = label(text.uppercase(), 12f, Tema.MUTED, true)
    t.letterSpacing = 0.12f
    t.setPadding(dp(4), dp(22), 0, dp(8))
    return t
}

fun Context.divider(): View {
    val v = View(this)
    v.setBackgroundColor(Tema.CARD_STROKE)
    v.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1)
    return v
}

private fun Button.base(text: String) {
    this.text = text
    isAllCaps = false
    textSize = 15f
    stateListAnimator = null
    minHeight = 0
    minimumHeight = 0
    setPadding(context.dp(16), context.dp(12), context.dp(16), context.dp(12))
}

/** Botão vermelho cheio (ação principal). */
fun Context.solidButton(text: String, onClick: () -> Unit): Button {
    val b = Button(this)
    b.base(text)
    b.setTextColor(Color.WHITE)
    b.setTypeface(b.typeface, Typeface.BOLD)
    val g = GradientDrawable(
        GradientDrawable.Orientation.LEFT_RIGHT,
        intArrayOf(Tema.RED, Tema.RED_DARK)
    )
    g.cornerRadius = dp(14).toFloat()
    b.background = RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), g, shape(Color.WHITE, 14))
    b.setOnClickListener { onClick() }
    return b
}

/** Botão só com contorno (ações secundárias). */
fun Context.ghostButton(
    text: String,
    textColor: Int = Tema.TEXT,
    stroke: Int = Color.parseColor("#4A3840"),
    onClick: () -> Unit
): Button {
    val b = Button(this)
    b.base(text)
    b.setTextColor(textColor)
    b.background = RippleDrawable(
        ColorStateList.valueOf(0x33FFFFFF),
        shape(Color.TRANSPARENT, 14, stroke),
        shape(Color.WHITE, 14)
    )
    b.setOnClickListener { onClick() }
    return b
}

/** Botãozinho pequeno (lado a lado). */
fun Context.chip(text: String, onClick: () -> Unit): Button {
    val b = ghostButton(text, onClick = onClick)
    b.textSize = 12f
    b.setPadding(dp(8), dp(10), dp(8), dp(10))
    return b
}

class SwitchRow(val view: LinearLayout, private val sw: Switch) {
    private var silent = false
    var onToggle: ((Boolean) -> Unit)? = null

    init {
        sw.setOnCheckedChangeListener { _, checked ->
            if (!silent) onToggle?.invoke(checked)
        }
    }

    /** Muda o interruptor sem disparar a ação. */
    fun set(checked: Boolean) {
        if (sw.isChecked == checked) return
        silent = true
        sw.isChecked = checked
        silent = false
    }
}

fun Context.switchRow(title: String, subtitle: String, onToggle: (Boolean) -> Unit): SwitchRow {
    val row = LinearLayout(this)
    row.orientation = LinearLayout.HORIZONTAL
    row.gravity = Gravity.CENTER_VERTICAL
    row.setPadding(0, dp(8), 0, dp(8))

    val texts = LinearLayout(this)
    texts.orientation = LinearLayout.VERTICAL
    texts.addView(label(title, 15f, Tema.TEXT, true))
    texts.addView(label(subtitle, 12f, Tema.MUTED))
    row.addView(
        texts,
        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    )

    val sw = Switch(this)
    val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
    sw.thumbTintList = ColorStateList(
        states, intArrayOf(Tema.RED, Color.parseColor("#8C7F85"))
    )
    sw.trackTintList = ColorStateList(
        states, intArrayOf(Color.parseColor("#6B1A27"), Color.parseColor("#3A3036"))
    )
    row.addView(sw)

    val r = SwitchRow(row, sw)
    r.onToggle = onToggle
    return r
}
