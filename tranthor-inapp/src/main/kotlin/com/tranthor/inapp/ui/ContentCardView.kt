package com.tranthor.inapp.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.ViewOutlineProvider
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.tranthor.inapp.InAppButton
import com.tranthor.inapp.InAppImage
import com.tranthor.inapp.InAppImagePlacement
import com.tranthor.inapp.InAppItem
import com.tranthor.inapp.R
import com.tranthor.inapp.TranthorInApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * One content card. [bind] connects it to [TranthorInApp]: it reports the card seen, marks it read on a tap, dismisses
 * it on a swipe and handles its buttons. To handle those yourself, call [setItem] and set the three callbacks.
 */
public class ContentCardView(context: Context) : FrameLayout(context) {
    /** A button, or the card itself when null. */
    public var onTap: (InAppButton?) -> Unit = {}
    public var onDismiss: () -> Unit = {}
    /** At least half the card has been on screen for a second. */
    public var onSeen: () -> Unit = {}

    /** Whether the window is on screen at all; replaced in tests. */
    internal var windowShown: () -> Boolean = { windowVisibility == VISIBLE }

    private var item: InAppItem? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var loading: Job? = null
    private var seen = SeenTimer()
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var startX = 0f
    private var startY = 0f
    private val watch = object : Runnable {
        override fun run() {
            if (!isAttachedToWindow || seen.isDone) return
            if (seen.update(visibleFraction(), SystemClock.uptimeMillis())) onSeen() else postDelayed(this, 250)
        }
    }

    init {
        isClickable = true
        isFocusable = true
        setOnClickListener { onTap(null) }
    }

    public fun bind(inApp: TranthorInApp, item: InAppItem) {
        bind(item, inApp::launchTap, { inApp.launchDismiss(it.id) }, { inApp.launchShown(it.id) })
    }

    /** Each callback is given whatever the card shows when it runs, not what it showed when it was bound. */
    internal fun bind(item: InAppItem, tap: (InAppItem, InAppButton?) -> Unit, dismiss: (InAppItem) -> Unit, seen: (InAppItem) -> Unit) {
        onTap = { button -> this.item?.let { tap(it, button) } }
        onDismiss = { this.item?.let(dismiss) }
        onSeen = { this.item?.let(seen) }
        setItem(item)
    }

    /** A swipe far enough to dismiss is on its way out and has not been reported yet. */
    private var swipedAway = false

    public fun setItem(item: InAppItem) {
        // Lists and Compose bind again and again: the same item, still on screen, is left as it is, swipe included.
        if (item == this.item && alpha > 0f) return
        val sameCard = this.item?.id == item.id
        // A swipe of the item shown before must not carry this one away, and still dismisses the one it was made on.
        if (swipedAway) { swipedAway = false; onDismiss() }
        animate().cancel()
        this.item = item
        translationX = 0f
        alpha = 1f
        if (!sameCard) {
            seen = SeenTimer()
            if (isAttachedToWindow) { removeCallbacks(watch); post(watch) }
        }
        draw(item)
    }

    private fun draw(item: InAppItem) {
        loading?.cancel()
        removeAllViews()
        val content = item.content
        val behind = content.image?.placement == InAppImagePlacement.BEHIND
        val style = InAppStyle(context, item.theme, overImage = behind)
        background = style.rounded(style.background)
        clipToOutline = true
        outlineProvider = ViewOutlineProvider.BACKGROUND
        elevation = style.dp(2f)
        contentDescription = listOfNotNull("Unread".takeIf { !item.read }, content.title, content.body).joinToString(". ")

        if (behind) {
            val picture = picture(content.image!!)
            addView(picture, LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(View(context).apply {
                background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0x55000000, 0xCC000000.toInt()))
            }, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        if (!behind && content.image != null) {
            column.addView(picture(content.image), LinearLayout.LayoutParams(MATCH_PARENT, style.px(160)))
        }
        val words = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(style.px(16), style.px(14), style.px(16), style.px(14))
            if (behind) { gravity = Gravity.BOTTOM; minimumHeight = style.px(180) }
        }
        content.title?.let { value ->
            val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            row.addView(TextView(context).apply { style.text(this, value, 17f, bold = true) },
                LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            if (!item.read) {
                row.addView(View(context).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(if (behind) Color.WHITE else style.buttonBackground)
                    }
                }, LinearLayout.LayoutParams(style.px(8), style.px(8)).apply { marginStart = style.px(8) })
            }
            words.addView(row)
        }
        content.body?.let { value ->
            words.addView(TextView(context).apply { style.text(this, value, 15f) },
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = style.px(4) })
        }
        if (content.buttons.isNotEmpty()) {
            val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            content.buttons.forEachIndexed { index, button ->
                val view = style.button(button.label, filled = index == 0)
                view.tag = "tranthor.button.${button.id}"
                view.setOnClickListener { onTap(button) }
                row.addView(view, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = style.px(8) })
            }
            words.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = style.px(12) })
        }
        column.addView(words)
        addView(column, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    private fun picture(image: InAppImage): ImageView = ImageView(context).apply {
        tag = "tranthor.image"
        scaleType = ImageView.ScaleType.CENTER_CROP
        if (image.alt.isEmpty()) importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO else contentDescription = image.alt
        loading = scope.launch {
            val bitmap = HttpImageSource.load(image)
            if (bitmap != null) setImageBitmap(bitmap) else if (image.placement == InAppImagePlacement.ABOVE) visibility = GONE
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        post(watch)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(watch)
        seen.interrupt()
        super.onDetachedFromWindow()
    }

    private fun visibleFraction(): Float {
        val visible = Rect()
        if (!isShown || !windowShown() || width == 0 || height == 0 || !getGlobalVisibleRect(visible)) return 0f
        return visible.width().toFloat() * visible.height() / (width.toFloat() * height)
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.addAction(AccessibilityNodeInfo.AccessibilityAction(R.id.tranthor_inapp_dismiss, "Dismiss"))
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        if (action == R.id.tranthor_inapp_dismiss) {
            onDismiss()
            return true
        }
        return super.performAccessibilityAction(action, arguments)
    }

    // A sideways swipe dismisses; anything else is left to the list around the card.
    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> { startX = event.rawX; startY = event.rawY }
            MotionEvent.ACTION_MOVE -> if (sideways(event)) { parent?.requestDisallowInterceptTouchEvent(true); return true }
        }
        return false
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val dx = event.rawX - startX
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> { startX = event.rawX; startY = event.rawY }
            MotionEvent.ACTION_MOVE -> if (translationX != 0f || sideways(event)) {
                parent?.requestDisallowInterceptTouchEvent(true)
                translationX = dx
                alpha = 1f - minOf(1f, Math.abs(dx) / width) * 0.6f
                isPressed = false
                return true
            }
            MotionEvent.ACTION_UP -> if (translationX != 0f) {
                if (Math.abs(dx) > width * 0.4f) {
                    swipedAway = true
                    animate().translationX(Math.signum(dx) * width).alpha(0f).setDuration(150)
                        .withEndAction { if (swipedAway) { swipedAway = false; onDismiss() } }
                } else {
                    animate().translationX(0f).alpha(1f).setDuration(150)
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> { translationX = 0f; alpha = 1f }
        }
        return super.onTouchEvent(event)
    }

    private fun sideways(event: MotionEvent): Boolean {
        val dx = Math.abs(event.rawX - startX)
        return dx > slop && dx > Math.abs(event.rawY - startY)
    }
}
