package dev.moth

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import kotlin.math.roundToInt

/**
 * Small programmatic UI kit for the settings screens, matching the
 * Omalauncher settings look: monospace lowercase labels, dark rounded
 * cards, segmented pills, (− value +) steppers and sliders.
 */
object SettingsUi {

    fun dp(context: Context, v: Int): Int =
        (v * context.resources.displayMetrics.density).roundToInt()

    fun rounded(context: Context, color: Int, radiusDp: Int, strokeColor: Int? = null, strokeDp: Int = 1): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(context, radiusDp).toFloat()
            setColor(color)
            if (strokeColor != null) setStroke(dp(context, strokeDp), strokeColor)
        }

    fun text(context: Context, value: String, sizeSp: Float, color: Int, bold: Boolean = false): TextView =
        TextView(context).apply {
            text = value
            textSize = sizeSp
            setTextColor(color)
            typeface = if (bold) Typeface.MONOSPACE else Typeface.MONOSPACE
            if (bold) setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
        }

    fun sectionTitle(context: Context, value: String): TextView {
        val theme = MothSettings.theme(context)
        return text(context, value, 16f, theme.dim).apply {
            setPadding(0, dp(context, 18), 0, dp(context, 6))
        }
    }

    fun cardParams(context: Context): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            setMargins(dp(context, 6), dp(context, 6), dp(context, 6), dp(context, 6))
        }

    fun card(context: Context, theme: MothSettings.Theme): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(context, theme.surface, 18)
            setPadding(dp(context, 16), dp(context, 14), dp(context, 16), dp(context, 14))
            layoutParams = cardParams(context)
        }

    /** A settings list row: title + subtitle + chevron, inside a card. Returns (row, subtitleView). */
    fun rowCard(context: Context, theme: MothSettings.Theme, title: String, subtitle: String): Pair<View, TextView> {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(context, theme.surface, 18)
            setPadding(dp(context, 16), dp(context, 14), dp(context, 12), dp(context, 14))
            layoutParams = cardParams(context)
            isClickable = true
        }
        val texts = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        texts.addView(text(context, title, 19f, theme.fg))
        val sub = text(context, subtitle, 13f, theme.dim).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(context, 3) }
        }
        texts.addView(sub)
        row.addView(texts)
        row.addView(text(context, "›", 24f, theme.dim))
        return row to sub
    }

    /** Segmented pill control like [black|grey]; selected segment is black-on-white inverted by theme fg. */
    fun segmented(context: Context, options: List<String>, selected: Int, onPick: (Int) -> Unit): LinearLayout {
        val theme = MothSettings.theme(context)
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val segments = mutableListOf<TextView>()
        fun paint(index: Int) {
            segments.forEachIndexed { i, view ->
                val isSel = i == index
                view.background = rounded(
                    context,
                    color = if (isSel) theme.fg else 0xFF2C2C2C.toInt(),
                    radiusDp = 12,
                    strokeColor = if (isSel) null else 0xFF3D3D3D.toInt()
                )
                view.setTextColor(if (isSel) theme.bg else 0xFFBDBDBD.toInt())
            }
        }
        options.forEachIndexed { index, label ->
            val seg = text(context, label, 14f, theme.fg).apply {
                gravity = Gravity.CENTER
                setPadding(dp(context, 14), dp(context, 9), dp(context, 14), dp(context, 9))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(context, 6) }
                setOnClickListener {
                    paint(index)
                    onPick(index)
                }
            }
            segments.add(seg)
            container.addView(seg)
        }
        paint(selected)
        return container
    }

    /** Label (left, dim) + control (right) row inside a card. */
    fun controlRow(
        context: Context, theme: MothSettings.Theme, label: String, control: View
    ): LinearLayout {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(context, 7), 0, dp(context, 7))
        }
        val labelView = text(context, label, 15f, theme.dim).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        row.addView(labelView)
        row.addView(control)
        return row
    }

    /** (− value +) stepper pill. Returns (pill, valueView). */
    fun stepper(context: Context, theme: MothSettings.Theme, initial: String): Pair<View, TextView> {
        val pill = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(context, theme.surface, 18, strokeColor = 0xFF444444.toInt())
            setPadding(dp(context, 6), dp(context, 4), dp(context, 6), dp(context, 4))
        }
        val minus = text(context, "−", 18f, theme.fg).apply {
            gravity = Gravity.CENTER
            setPadding(dp(context, 14), dp(context, 8), dp(context, 14), dp(context, 8))
            isClickable = true
        }
        val value = text(context, initial, 15f, theme.fg).apply {
            gravity = Gravity.CENTER
            minWidth = dp(context, 72)
        }
        val plus = text(context, "+", 18f, theme.fg).apply {
            gravity = Gravity.CENTER
            setPadding(dp(context, 14), dp(context, 8), dp(context, 14), dp(context, 8))
            isClickable = true
        }
        pill.addView(minus)
        pill.addView(value)
        pill.addView(plus)
        // minus/plus actions are wired by the caller via tags returned through value view:
        value.setTag(R.tag_minus_view, minus)
        value.setTag(R.tag_plus_view, plus)
        return pill to value
    }

    fun stepperActions(valueView: TextView, onMinus: () -> Unit, onPlus: () -> Unit) {
        valueView.getTag(R.tag_minus_view)?.let {
            (it as View).setOnClickListener { onMinus() }
        }
        valueView.getTag(R.tag_plus_view)?.let {
            (it as View).setOnClickListener { onPlus() }
        }
    }

    /** Hairline divider between control rows inside a card. */
    fun divider(context: Context): View =
        View(context).apply {
            setBackgroundColor(0xFF262626.toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(context, 1)
            ).apply {
                topMargin = dp(context, 2)
                bottomMargin = dp(context, 2)
                marginStart = dp(context, 2)
                marginEnd = dp(context, 2)
            }
        }

    fun seekBar(context: Context, theme: MothSettings.Theme, min: Int, max: Int, value: Int): SeekBar =
        SeekBar(context).apply {
            this.min = min
            this.max = max
            progress = value
            progressTintList = android.content.res.ColorStateList.valueOf(theme.fg)
            thumbTintList = android.content.res.ColorStateList.valueOf(theme.fg)
            layoutParams = LinearLayout.LayoutParams(dp(context, 150), ViewGroup.LayoutParams.WRAP_CONTENT)
        }

    /** IDs for view tags (stepper minus/plus wiring). */
    object R {
        const val tag_minus_view = 0x7F0A0001
        const val tag_plus_view = 0x7F0A0002
    }
}
