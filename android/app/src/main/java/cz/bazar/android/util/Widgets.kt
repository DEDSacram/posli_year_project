package cz.bazar.android.util

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ArrayAdapter
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import cz.bazar.android.R

/** Pomocné stavební prvky pro dynamické obrazovky — jednotný vzhled podle webu. */
object Widgets {
    enum class Btn { PRIMARY, NAVY, GRAY, OUTLINE, OUTLINE_GRAY, OUTLINE_BRAND, AMBER, OUTLINE_AMBER }

    fun <T> spinnerAdapter(context: Context, labels: List<T>): ArrayAdapter<T> =
        ArrayAdapter(context, R.layout.item_spinner, labels).apply {
            setDropDownViewResource(R.layout.item_spinner_dropdown)
        }

    fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()

    fun tv(
        context: Context,
        text: String = "",
        sizeSp: Float = 14f,
        colorRes: Int = R.color.text_primary,
        bold: Boolean = false,
    ): TextView = TextView(context).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        setTextColor(ContextCompat.getColor(context, colorRes))
        if (bold) setTypeface(typeface, Typeface.BOLD)
        setLineSpacing(0f, 1.12f)
    }

    fun label(context: Context, text: String): TextView = tv(context, text, 13f, R.color.text_primary).apply {
        setPadding(0, dp(context, 6), 0, dp(context, 3))
    }

    fun card(context: Context, paddingDp: Int = 16): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(context, R.drawable.bg_card)
            setPadding(dp(context, paddingDp), dp(context, paddingDp), dp(context, paddingDp), dp(context, paddingDp))
        }

    fun box(context: Context, drawableRes: Int, paddingDp: Int = 12): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(context, drawableRes)
            setPadding(dp(context, paddingDp), dp(context, paddingDp), dp(context, paddingDp), dp(context, paddingDp))
        }

    fun button(context: Context, text: String, kind: Btn, small: Boolean = false): MaterialButton {
        val b = MaterialButton(context)
        b.text = text
        b.isAllCaps = false
        b.letterSpacing = 0f
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (small) 13f else 14f)
        b.minHeight = dp(context, if (small) 38 else 46)
        b.minimumHeight = dp(context, if (small) 38 else 46)
        b.insetTop = 0
        b.insetBottom = 0
        b.cornerRadius = dp(context, 8)
        b.setPadding(dp(context, 10), 0, dp(context, 10), 0)
        b.stateListAnimator = null
        val bg: Int
        val fg: Int
        val stroke: Int?
        when (kind) {
            Btn.PRIMARY -> { bg = R.color.brand; fg = R.color.white; stroke = null }
            Btn.NAVY -> { bg = R.color.navy; fg = R.color.white; stroke = null }
            Btn.GRAY -> { bg = R.color.btngray; fg = R.color.text_primary; stroke = null }
            Btn.OUTLINE -> { bg = R.color.white; fg = R.color.navy; stroke = R.color.navy }
            Btn.OUTLINE_GRAY -> { bg = R.color.white; fg = R.color.text_primary; stroke = R.color.border }
            Btn.OUTLINE_BRAND -> { bg = R.color.white; fg = R.color.brand; stroke = R.color.brand }
            Btn.AMBER -> { bg = R.color.amber; fg = R.color.white; stroke = null }
            Btn.OUTLINE_AMBER -> { bg = R.color.white; fg = R.color.amber_dark; stroke = R.color.amber }
        }
        b.setTextColor(ContextCompat.getColor(context, fg))
        b.setTypeface(b.typeface, Typeface.BOLD)
        if (stroke != null) {
            b.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(ContextCompat.getColor(context, bg))
                setStroke(dp(context, 1), ContextCompat.getColor(context, stroke))
                cornerRadius = dp(context, 8).toFloat()
            }
            b.backgroundTintList = null
        } else {
            b.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(context, bg))
        }
        return b
    }

    fun badge(
        context: Context,
        text: String,
        bgDrawable: Int,
        textColorRes: Int,
    ): TextView = TextView(context).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(ContextCompat.getColor(context, textColorRes))
        background = ContextCompat.getDrawable(context, bgDrawable)
        setPadding(dp(context, 7), dp(context, 2), dp(context, 7), dp(context, 2))
    }

    fun statusTone(status: String): Pair<Int, Int> = when (status) {
        "completed" -> R.drawable.bg_box_green_bg to R.color.green_dark
        "withdrawn", "pending" -> R.drawable.bg_box_amber_bg to R.color.amber_dark
        "cancelled", "expired" -> R.drawable.bg_box_gray_bg to R.color.text_muted
        else -> R.drawable.bg_box_blue_bg to R.color.blue_text
    }

    fun setMargins(view: View, left: Int = 0, top: Int = 0, right: Int = 0, bottom: Int = 0) {
        val lp = view.layoutParams as? LinearLayout.LayoutParams ?: LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
        lp.setMargins(dp(view.context, left), dp(view.context, top), dp(view.context, right), dp(view.context, bottom))
        view.layoutParams = lp
    }

    fun roundedBackground(color: Int, strokeColor: Int? = null, radiusDp: Int = 10, context: Context): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(ContextCompat.getColor(context, color))
            cornerRadius = dp(context, radiusDp).toFloat()
            if (strokeColor != null) setStroke(dp(context, 1), ContextCompat.getColor(context, strokeColor))
        }

    fun heading(context: Context, text: String): TextView = tv(context, text, 20f, R.color.navydeep, true).apply {
        setPadding(0, 0, 0, dp(context, 8))
    }

    fun divider(context: Context): View = View(context).apply {
        setBackgroundColor(ContextCompat.getColor(context, R.color.border_light))
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(context, 1)).apply {
            setMargins(0, dp(context, 10), 0, dp(context, 10))
        }
    }
}
