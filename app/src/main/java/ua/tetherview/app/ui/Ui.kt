package ua.tetherview.app.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.util.TypedValue
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView

/** Темна мінімалістична палітра й готові елементи інтерфейсу. */
object Ui {
    val BG = 0xFF000000.toInt()
    val SURFACE = 0xFF151515.toInt()
    val SURFACE_2 = 0xFF242424.toInt()
    val TEXT = 0xFFFFFFFF.toInt()
    val TEXT_2 = 0xFF9A9A9A.toInt()
    val TEXT_3 = 0xFF5E5E5E.toInt()
    val ICON_OFF = 0xFF8A8A8A.toInt()
    val OK = 0xFF3DDC84.toInt()
    val WARN = 0xFFFFB020.toInt()
    val ERR = 0xFFFF5A52.toInt()

    fun dp(ctx: Context, v: Number): Int = (v.toFloat() * ctx.resources.displayMetrics.density + 0.5f).toInt()

    fun text(ctx: Context, s: CharSequence, sp: Float, color: Int = TEXT, bold: Boolean = false): TextView =
        TextView(ctx).apply {
            text = s
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
            setTextColor(color)
            typeface = Typeface.create(if (bold) "sans-serif-medium" else "sans-serif", Typeface.NORMAL)
        }

    fun roundRect(color: Int, radius: Float, strokePx: Int = 0, strokeColor: Int = 0): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(color)
            if (strokePx > 0) setStroke(strokePx, strokeColor)
        }

    fun oval(color: Int, strokePx: Int = 0, strokeColor: Int = 0): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
            if (strokePx > 0) setStroke(strokePx, strokeColor)
        }

    fun pillButton(ctx: Context, label: String, primary: Boolean, onClick: () -> Unit): TextView {
        val r = dp(ctx, 28).toFloat()
        return text(ctx, label, 16f, if (primary) Color.BLACK else TEXT, bold = true).apply {
            gravity = Gravity.CENTER
            val bg = if (primary) roundRect(TEXT, r) else roundRect(Color.TRANSPARENT, r, dp(ctx, 1), 0x55FFFFFF)
            background = RippleDrawable(
                ColorStateList.valueOf(if (primary) 0x22000000 else 0x33FFFFFF),
                bg, roundRect(Color.WHITE, r),
            )
            minHeight = dp(ctx, 54)
            setPadding(dp(ctx, 20), 0, dp(ctx, 20), 0)
            isClickable = true
            setOnClickListener { onClick() }
        }
    }

    fun card(ctx: Context): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        background = roundRect(SURFACE, dp(ctx, 18).toFloat())
        val p = dp(ctx, 18)
        setPadding(p, p, p, p)
    }

    fun matchWrap(ctx: Context, topDp: Int = 0): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(ctx, topDp) }
}
