package com.tranthor.inapp.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.util.TypedValue
import android.view.Gravity
import android.widget.Button
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat
import com.tranthor.inapp.InAppTheme

/** The item's brand tokens as Android values, with plain defaults for the ones it lacks. */
internal class InAppStyle(private val context: Context, theme: InAppTheme, overImage: Boolean = false) {
    val background: Int = color(theme.background) ?: Color.WHITE
    val text: Int = if (overImage) Color.WHITE else color(theme.text) ?: 0xFF111111.toInt()
    val buttonBackground: Int = color(theme.buttonBackground) ?: 0xFF111111.toInt()
    val buttonText: Int = color(theme.buttonText) ?: Color.WHITE
    val secondaryText: Int = if (overImage) Color.WHITE else color(theme.secondaryButtonText) ?: buttonBackground
    val radius: Float = dp((theme.cornerRadius ?: 12.0).toFloat())
    private val typeface: Typeface? = theme.fontFamily?.let { font(it) }

    fun dp(value: Float): Float = value * context.resources.displayMetrics.density
    fun px(value: Int): Int = Math.round(dp(value.toFloat()))

    fun text(view: TextView, value: String, sp: Float, color: Int = text, bold: Boolean = false) {
        view.text = value
        size(view, sp)
        view.setTextColor(color)
        view.typeface = Typeface.create(typeface ?: Typeface.DEFAULT, if (bold) Typeface.BOLD else Typeface.NORMAL)
    }

    /** In pixels, so the font scale stops at 1.4×. */
    fun size(view: TextView, sp: Float) {
        val configuration = context.resources.configuration
        view.setTextSize(TypedValue.COMPLEX_UNIT_PX, dp(sp) * textScale(configuration.fontScale))
    }

    fun rounded(color: Int, topOnly: Boolean = false, corner: Float = radius): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        if (topOnly) cornerRadii = floatArrayOf(corner, corner, corner, corner, 0f, 0f, 0f, 0f) else cornerRadius = corner
    }

    /** The first button is filled, the second is plain text; both at least 48 dp tall. */
    fun button(label: String, filled: Boolean): Button = Button(context).apply {
        this@InAppStyle.text(this, label, 16f, if (filled) buttonText else secondaryText, bold = true)
        isAllCaps = false
        stateListAnimator = null
        minHeight = px(48)
        minimumHeight = px(48)
        gravity = Gravity.CENTER
        setPadding(px(16), px(10), px(16), px(10))
        // A filled button bounds its ripple by its rounded shape; a plain one needs a mask to ripple at all.
        val content = if (filled) rounded(buttonBackground) else ColorDrawable(Color.TRANSPARENT)
        background = RippleDrawable(ColorStateList.valueOf(0x33888888), content, if (filled) null else ColorDrawable(Color.WHITE))
    }

    private fun font(name: String): Typeface? {
        val resource = name.lowercase().replace(Regex("[^a-z0-9]"), "_")
        val id = context.resources.getIdentifier(resource, "font", context.packageName)
        return if (id == 0) null else try { ResourcesCompat.getFont(context, id) } catch (_: Exception) { null }
    }

    private fun color(value: String?): Int? {
        if (value == null) return null
        val hex = value.removePrefix("#").let { if (it.length == 3) it.map { c -> "$c$c" }.joinToString("") else it }
        return hex.toLongOrNull(16)?.let { (0xFF000000 or it).toInt() }
    }
}
