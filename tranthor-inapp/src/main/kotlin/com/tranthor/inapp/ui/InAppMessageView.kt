package com.tranthor.inapp.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.tranthor.inapp.InAppBannerPosition
import com.tranthor.inapp.InAppButton
import com.tranthor.inapp.InAppDismissReason
import com.tranthor.inapp.InAppFormat
import com.tranthor.inapp.InAppImagePlacement
import com.tranthor.inapp.InAppItem
import kotlinx.coroutines.withTimeoutOrNull

/** One message, drawn over a screen. A modal and a full screen cover it; a banner is only as tall as itself. */
@SuppressLint("ViewConstructor")
internal class InAppMessageView(
    context: Context,
    private val item: InAppItem,
    private val image: Bitmap?,
    private val actions: Actions,
    private val allowedHosts: List<String>? = null,
) : FrameLayout(context) {
    interface Actions {
        fun button(button: InAppButton)
        fun body()
        /** A link in an HTML message, on [button] when that goes somewhere too. */
        fun link(link: String, button: InAppButton?)
        fun close(reason: InAppDismissReason)
        /** The web view of an HTML message failed: nothing of it is left to look at. */
        fun gone() = Unit
    }

    private val format = item.format ?: InAppFormat.MODAL
    val isBanner: Boolean = format == InAppFormat.BANNER
    private val atBottom = isBanner && item.content.banner?.position == InAppBannerPosition.BOTTOM
    private val behind = !isBanner && image != null && item.content.image?.placement == InAppImagePlacement.BEHIND
    private val style = InAppStyle(context, item.theme, overImage = behind)
    private val sheet = format == InAppFormat.MODAL &&
        modalLayout(item.content.modalStyle, context.resources.configuration.smallestScreenWidthDp) == ModalLayout.SHEET
    private var title: TextView? = null
    private var bodyText: TextView? = null
    private var html: InAppHtmlView? = null
    private val panel: View

    /** The window's own insets; replaced in tests. */
    var windowInsets: (View) -> WindowInsetsCompat? = { ViewCompat.getRootWindowInsets(it) }

    /** Where TalkBack starts reading a modal or full screen. */
    val accessibilityTarget: View? get() = title ?: bodyText ?: html?.webView

    init {
        tag = "tranthor.message"
        panel = when {
            isBanner -> banner()
            format == InAppFormat.HTML -> InAppHtmlView(context, item, style, allowedHosts, actions).also { html = it }
            format == InAppFormat.FULLSCREEN -> fullScreen()
            else -> modal()
        }
        html?.let { addView(it, LayoutParams(MATCH_PARENT, MATCH_PARENT)) }
        panel.tag = "tranthor.panel"
        panel.isClickable = true
        // An HTML message reports its own taps; the strips beside its web view are not the message.
        if (item.content.tapAction != null && html == null) panel.setOnClickListener { actions.body() }
        if (!isBanner) {
            isFocusable = true
            isFocusableInTouchMode = true
            descendantFocusability = FOCUS_BEFORE_DESCENDANTS
            ViewCompat.setAccessibilityPaneTitle(panel, item.content.title ?: "Message")
        }
        insets()
    }

    /** Moves TalkBack and the keyboard into a modal or full screen; a banner is announced and takes nothing. */
    fun announce() {
        if (isBanner) {
            val spoken = listOfNotNull(item.content.title, item.content.body).joinToString(". ")
            if (spoken.isNotEmpty()) post { @Suppress("DEPRECATION") announceForAccessibility(spoken) }
        } else {
            requestFocus()
            post { accessibilityTarget?.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null) }
        }
    }

    /** False when the device has no working WebView: nothing of an HTML message can be drawn. */
    val canDraw: Boolean get() = html?.let { it.webView != null } ?: true

    /** Lays an HTML message out at the size of the screen and waits until it is drawn, up to [millis]. */
    suspend fun load(width: Int, height: Int, millis: Long) {
        val page = html ?: return
        measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
        layout(0, 0, width, height)
        withTimeoutOrNull(millis) { page.loaded.await() }
    }

    /** Lets the web view of an HTML message go. Call once the message is off the screen. */
    fun destroy() { html?.destroy() }

    fun animateIn(reduceMotion: Boolean) {
        alpha = 0f
        animate().alpha(1f).setDuration(ANIMATION_MS)
        if (!reduceMotion && (sheet || isBanner)) {
            panel.translationY = style.dp(if (isBanner && !atBottom) -96f else 96f)
            panel.animate().translationY(0f).setDuration(ANIMATION_MS)
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (!isBanner && (event.keyCode == KeyEvent.KEYCODE_ESCAPE || event.keyCode == KeyEvent.KEYCODE_BACK)) {
            if (event.action == KeyEvent.ACTION_UP) actions.close(InAppDismissReason.BACK)
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    // ---- Layouts ------------------------------------------------------------------------------

    private fun modal(): View {
        val scrim = View(context).apply {
            tag = "tranthor.scrim"
            setBackgroundColor(0x99000000.toInt())
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            setOnClickListener { actions.close(InAppDismissReason.SCRIM) }
        }
        addView(scrim, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        val card = SwipeFrame(context, vertical = if (sheet) 1 else 0, horizontal = false) { actions.close(InAppDismissReason.SWIPE) }
        card.background = style.rounded(style.background, topOnly = sheet)
        card.clipToOutline = true
        card.outlineProvider = ViewOutlineProvider.BACKGROUND
        card.elevation = style.dp(8f)
        fill(card, WRAP_CONTENT)
        val screen = context.resources.displayMetrics
        val params = if (sheet) {
            LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM)
        } else {
            LayoutParams(minOf(screen.widthPixels - style.px(48), style.px(420)), WRAP_CONTENT, Gravity.CENTER)
        }
        params.topMargin = style.px(48)
        if (!sheet) params.bottomMargin = style.px(48)
        addView(card, params)
        return card
    }

    private fun fullScreen(): View {
        val page = FrameLayout(context)
        page.setBackgroundColor(style.background)
        fill(page, MATCH_PARENT)
        addView(page, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        return page
    }

    /** The image above or behind, the text in a scroll, the buttons below it, and the close button on top. */
    private fun fill(container: FrameLayout, height: Int) {
        if (behind) {
            container.addView(ImageView(context).apply {
                setImageBitmap(image)
                scaleType = ImageView.ScaleType.CENTER_CROP
                describe(this)
            }, LayoutParams(MATCH_PARENT, MATCH_PARENT))
            container.addView(View(context).apply {
                background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0x33000000, 0xCC000000.toInt()))
            }, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val words = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        if (!behind && image != null) {
            words.addView(ImageView(context).apply {
                setImageBitmap(image)
                adjustViewBounds = true
                maxHeight = style.px(240)
                scaleType = ImageView.ScaleType.CENTER_CROP
                describe(this)
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        val text = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            // Room for the close button above text that starts at the top.
            val top = if (!behind && image != null) 16 else 52
            setPadding(style.px(24), style.px(top), style.px(24), style.px(8))
        }
        item.content.title?.let { value ->
            text.addView(TextView(context).apply {
                style.text(this, value, 22f, bold = true)
                ViewCompat.setAccessibilityHeading(this, true)
                title = this
            })
        }
        item.content.body?.let { value ->
            text.addView(TextView(context).apply { style.text(this, value, 16f); bodyText = this },
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = style.px(8) })
        }
        words.addView(text)
        tappable(words)
        val scroll = ScrollView(context).apply {
            addView(words)
            isFillViewport = behind
            overScrollMode = OVER_SCROLL_IF_CONTENT_SCROLLS
        }
        if (behind) {
            words.gravity = Gravity.BOTTOM
            if (height == WRAP_CONTENT) column.minimumHeight = style.px(360)
        }
        // A weighted child shrinks, and scrolls, when the message is taller than the screen.
        column.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, if (height == MATCH_PARENT || behind) 0 else WRAP_CONTENT, 1f))
        buttons()?.let { column.addView(it) }
        container.addView(column, LayoutParams(MATCH_PARENT, height))
        container.addView(closeButton(if (image != null) Color.WHITE else style.text, shaded = image != null),
            LayoutParams(style.px(48), style.px(48), Gravity.TOP or Gravity.END).apply { setMargins(style.px(4), style.px(4), style.px(4), style.px(4)) })
    }

    private fun banner(): View {
        val card = SwipeFrame(context, vertical = if (atBottom) 1 else -1, horizontal = true) { actions.close(InAppDismissReason.SWIPE) }
        card.background = style.rounded(style.background)
        card.elevation = style.dp(6f)
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(style.px(12), style.px(4), style.px(4), style.px(8))
        }
        if (image != null) {
            row.addView(ImageView(context).apply {
                setImageBitmap(image)
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = style.rounded(Color.TRANSPARENT, corner = style.dp(8f))
                clipToOutline = true
                describe(this)
            }, LinearLayout.LayoutParams(style.px(56), style.px(56)).apply { topMargin = style.px(8); marginEnd = style.px(12) })
        }
        val words = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(0, style.px(8), 0, 0) }
        item.content.title?.let { value -> words.addView(TextView(context).apply { style.text(this, value, 16f, bold = true); title = this }) }
        item.content.body?.let { value -> words.addView(TextView(context).apply { style.text(this, value, 14f) }) }
        tappable(words)
        val scroll = BoundedScrollView(context, context.resources.displayMetrics.heightPixels / 4).apply { addView(words) }
        val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        column.addView(scroll)
        buttons(inRow = true)?.let { column.addView(it) }
        row.addView(column, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        row.addView(closeButton(style.text), LinearLayout.LayoutParams(style.px(48), style.px(48)))
        card.addView(row, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(card, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(style.px(8), style.px(8), style.px(8), style.px(8)) })
        return card
    }

    private fun buttons(inRow: Boolean = false): LinearLayout? {
        if (item.content.buttons.isEmpty()) return null
        val list = LinearLayout(context).apply {
            orientation = if (inRow) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            if (inRow) setPadding(0, style.px(8), 0, 0) else setPadding(style.px(24), style.px(8), style.px(24), style.px(16))
        }
        item.content.buttons.forEachIndexed { index, button ->
            val view = style.button(button.label, filled = index == 0)
            view.tag = "tranthor.button.${button.id}"
            view.setOnClickListener { actions.button(button) }
            val params = if (inRow) LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = style.px(8) }
            else LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = if (index == 0) 0 else style.px(4) }
            list.addView(view, params)
        }
        return list
    }

    /** The text sits in a scroll view, which keeps touches from the panel: it takes the body's tap itself. */
    private fun tappable(words: View) {
        if (item.content.tapAction != null) words.setOnClickListener { actions.body() }
    }

    private fun closeButton(color: Int, shaded: Boolean = false): View = TextView(context).apply {
        tag = "tranthor.close"
        text = "×"
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, style.dp(24f))
        setTextColor(color)
        gravity = Gravity.CENTER
        contentDescription = "Close"
        isFocusable = true
        if (shaded) background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x66000000) }
        setOnClickListener { actions.close(InAppDismissReason.CLOSE_BUTTON) }
    }

    private fun describe(view: ImageView) {
        view.tag = "tranthor.image"
        val alt = item.content.image?.alt.orEmpty()
        if (alt.isEmpty()) view.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO else view.contentDescription = alt
    }

    /** Keeps the panel clear of the system bars, the cutout and the keyboard; backgrounds still reach the edges. */
    private fun insets() {
        ViewCompat.setOnApplyWindowInsetsListener(this) { _, dispatched ->
            clearBars(dispatched)
            dispatched
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        clearBars(null)
    }

    /**
     * Read from the window, not from what was dispatched here: before Android 11 the decor view uses the insets up for
     * the app's content, and this view lies beside that content, under the bars.
     */
    private fun clearBars(dispatched: WindowInsetsCompat?) {
        val insets = windowInsets(this) ?: dispatched ?: return
        val bars = insets.getInsets(
            WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
        when {
            isBanner -> setPadding(bars.left, if (atBottom) 0 else bars.top, bars.right, if (atBottom) bars.bottom else 0)
            format == InAppFormat.FULLSCREEN || format == InAppFormat.HTML -> panel.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            sheet -> panel.setPadding(bars.left, 0, bars.right, bars.bottom)
        }
    }

    companion object {
        const val ANIMATION_MS = 220L
    }
}

private class BoundedScrollView(context: Context, private val maximum: Int) : ScrollView(context) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(maximum, MeasureSpec.AT_MOST))
    }
}

/** Closes on a swipe: toward [vertical] (1 down, -1 up, 0 neither), or sideways when [horizontal]. */
private class SwipeFrame(context: Context, private val vertical: Int, private val horizontal: Boolean, private val swiped: () -> Unit) :
    FrameLayout(context) {
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val distance = 56 * context.resources.displayMetrics.density
    private var startX = 0f
    private var startY = 0f

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> { startX = event.rawX; startY = event.rawY }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - startX
                val dy = event.rawY - startY
                if (horizontal && Math.abs(dx) > slop && Math.abs(dx) > Math.abs(dy)) return true
                // A scrolled body keeps the gesture; the sheet takes it only at the top.
                if (vertical != 0 && dy * vertical > slop && Math.abs(dy) > Math.abs(dx) && !canScroll(this, -vertical)) return true
            }
        }
        return false
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> { startX = event.rawX; startY = event.rawY }
            MotionEvent.ACTION_UP -> {
                val dx = event.rawX - startX
                val dy = event.rawY - startY
                if ((horizontal && Math.abs(dx) > distance) || (vertical != 0 && dy * vertical > distance)) {
                    swiped()
                    return true
                }
                if (Math.abs(dx) < slop && Math.abs(dy) < slop) performClick()
            }
        }
        return true
    }

    private fun canScroll(view: View, direction: Int): Boolean =
        view.canScrollVertically(direction) || (view is ViewGroup && (0 until view.childCount).any { canScroll(view.getChildAt(it), direction) })
}
