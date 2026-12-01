package com.parchipos.app

import android.content.Context
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.widget.TextView
import kotlin.math.ceil

/**
 * The type scale for text set from code. Sizes are dimens (res/values*),
 * so they step up on wider screens and follow the font-size setting; faces
 * are the portal's (Fonts). Rupees use tabular figures, so a column of
 * amounts lines up digit under digit.
 */
object Type {
    enum class Role(val dimen: Int) {
        FIGURE(R.dimen.type_figure), AMOUNT(R.dimen.type_amount), TITLE(R.dimen.type_title),
        BODY(R.dimen.type_body), META(R.dimen.type_meta), LABEL(R.dimen.type_label), PILL(R.dimen.type_pill),
    }

    fun px(c: Context, role: Role): Float = c.resources.getDimension(role.dimen)

    /** Just the size of a role, keeping the view's face and weight. */
    fun size(v: TextView, role: Role) = v.setTextSize(TypedValue.COMPLEX_UNIT_PX, px(v.context, role))

    /**
     * For helpers handed a size in sp: the scale's role for the sizes the
     * screens were drawn at on a 360dp phone (16 amount, 15 title, 14 body,
     * 13 meta, 12 label, 11 pill), so they step with the screen like the
     * rest; titles and figures keep their own size.
     */
    fun scaled(v: TextView, sp: Float) {
        val role = when (sp) { 16f -> Role.AMOUNT; 15f -> Role.TITLE; 14f -> Role.BODY; 13f -> Role.META; 12f -> Role.LABEL; 11f -> Role.PILL; else -> null }
        if (role != null) size(v, role) else v.textSize = sp
    }

    /** One line of text in a role; [lines] above 1 wraps, then ends in "…". */
    fun text(
        c: Context, s: CharSequence, role: Role, colour: Int = R.color.ink, bold: Boolean = false,
        mono: Boolean = false, figures: Boolean = false, lines: Int = 1,
    ) = TextView(c).apply {
        text = s
        style(this, role, bold, mono, figures)
        setTextColor(c.getColor(colour))
        maxLines = lines
        ellipsize = TextUtils.TruncateAt.END
    }

    fun style(v: TextView, role: Role, bold: Boolean = false, mono: Boolean = false, figures: Boolean = false) {
        v.setTextSize(TypedValue.COMPLEX_UNIT_PX, px(v.context, role))
        v.typeface = if (mono) Fonts.mono(v.context, bold) else Fonts.sans(v.context, bold)
        v.fontFeatureSettings = if (figures) "tnum" else null
    }

    /** How wide the widest of [texts] sets in that role, in px: a column sized to its content. */
    fun widest(c: Context, texts: List<String>, role: Role, bold: Boolean = false, mono: Boolean = false, figures: Boolean = false): Int {
        val p = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply {
            textSize = px(c, role)
            typeface = if (mono) Fonts.mono(c, bold) else Fonts.sans(c, bold)
            if (figures) fontFeatureSettings = "tnum"
        }
        return ceil(texts.maxOfOrNull { p.measureText(it) } ?: 0f).toInt()
    }

    /** Smaller until it fits [width] px on one line, down to 75%: a big amount shrinks rather than wraps. */
    fun fit(v: TextView, width: Int) {
        val start = v.textSize
        var size = start
        val p = TextPaint(v.paint)
        while (size > start * 0.75f) {
            p.textSize = size
            if (p.measureText(v.text.toString()) <= width) break
            size -= start * 0.05f
        }
        v.setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
        v.maxLines = 1
    }
}
