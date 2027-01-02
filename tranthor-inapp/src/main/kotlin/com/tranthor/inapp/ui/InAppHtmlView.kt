package com.tranthor.inapp.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.TextView
import com.tranthor.inapp.InAppDismissReason
import com.tranthor.inapp.InAppHtml
import com.tranthor.inapp.InAppHtmlEvent
import com.tranthor.inapp.InAppItem
import kotlinx.coroutines.CompletableDeferred

/**
 * An HTML message. The one script its page may run is the SDK's bridge, nothing in it can navigate, and it reaches no
 * files, content or storage. Padding keeps it clear of the system bars, and its colors carry on behind them.
 */
@SuppressLint("ViewConstructor")
internal class InAppHtmlView(
    context: Context,
    private val item: InAppItem,
    private val style: InAppStyle,
    allowedHosts: List<String>?,
    private val actions: InAppMessageView.Actions,
) : FrameLayout(context) {
    var webView: WebView? = null
        private set
    private val handler = Handler(Looper.getMainLooper())
    private val edges = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(style.background, style.background))
    private val closeButton = closeButton()
    private var hasClose = false
    /** A close control that is still fading in is not missing: the SDK's own appears only once the message has arrived. */
    private var arrived = false
    /** A tap that did nothing: whatever the page says about its close control, the person may be looking for a way out. */
    private var insists = false
    private val insist = Runnable { insists = true; offerClose() }
    private var downX = 0f
    private var downY = 0f
    private val arrive = Runnable { arrived = true; offerClose() }
    /** Done once the message and its pictures are in, so it is not shown as an empty page. */
    val loaded = CompletableDeferred<Unit>()

    init {
        background = edges
        webView = webView(InAppHtml.document(item.content.html.orEmpty(), allowedHosts))
            ?.also { addView(it, LayoutParams(MATCH_PARENT, MATCH_PARENT)) }
        addView(closeButton, LayoutParams(style.px(48), style.px(48), Gravity.TOP or Gravity.END).apply { setMargins(0, style.px(4), style.px(4), 0) })
        if (webView == null) gone()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!arrived) handler.postDelayed(arrive, 2_000)
    }

    private fun offerClose() { closeButton.visibility = if (!insists && (hasClose || !arrived)) View.GONE else View.VISIBLE }

    /** Seen here before the page can do anything about it. A tap that worked takes the message away first. */
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = event.x; downY = event.y }
            MotionEvent.ACTION_UP -> {
                val slop = ViewConfiguration.get(context).scaledTouchSlop
                if (Math.abs(event.x - downX) < slop && Math.abs(event.y - downY) < slop) handler.postDelayed(insist, 700)
            }
        }
        return super.dispatchTouchEvent(event)
    }

    /** Nothing of the message is left, nor its close control. */
    private fun gone() {
        hasClose = false
        arrived = true
        offerClose()
        loaded.complete(Unit)
    }

    fun destroy() {
        handler.removeCallbacksAndMessages(null)
        val view = webView ?: return
        webView = null
        removeView(view)
        view.destroy()
        // Nothing more will load: whoever waits for it need not.
        loaded.complete(Unit)
    }

    // The policy of the page runs the bridge and nothing else.
    @SuppressLint("SetJavaScriptEnabled")
    private fun webView(page: String): WebView? {
        // The device's WebView can be missing or in the middle of an update.
        val view = try { WebView(context) } catch (_: Exception) { return null }
        view.tag = "tranthor.html"
        // The edges' colors are for around the web view: see-through parts of the message show its own background.
        view.setBackgroundColor(style.background)
        view.overScrollMode = OVER_SCROLL_NEVER
        view.isVerticalScrollBarEnabled = false
        view.isHorizontalScrollBarEnabled = false
        view.isLongClickable = false
        view.setOnLongClickListener { true }
        view.settings.apply {
            javaScriptEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            setGeolocationEnabled(false)
            setSupportZoom(false)
            // Laid out as it was designed: scaled text would run out of a page that must not scroll.
            textZoom = 100
        }
        // The cookie jar is the app's own: images and fonts from elsewhere neither read it nor add to it.
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, false)
        view.webViewClient = Client()
        view.addJavascriptInterface(Bridge { message -> handler.post { received(message) } }, InAppHtml.BRIDGE_NAME)
        view.loadDataWithBaseURL(null, page, "text/html", "utf-8", null)
        return view
    }

    /** All the page can reach. Called off the main thread. */
    internal class Bridge(private val receive: (String) -> Unit) {
        @JavascriptInterface
        fun post(message: String) = receive(message)
    }

    private inner class Client : WebViewClient() {
        /** Links, forms and refreshes go nowhere. */
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = true

        @Deprecated("Called instead of the other before Android 7")
        override fun shouldOverrideUrlLoading(view: WebView, url: String?): Boolean = true

        override fun onPageFinished(view: WebView, url: String?) { loaded.complete(Unit) }

        /** Unhandled, this would end the app. */
        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            // Let go already, for one on the next screen: that one is not gone.
            if (view !== webView) return true
            destroy()
            gone()
            actions.gone()
            return true
        }
    }

    internal fun received(message: String) {
        if (webView == null) return
        when (val event = InAppHtml.event(message, item.content.buttons)) {
            InAppHtmlEvent.Close -> actions.close(InAppDismissReason.CLOSE_BUTTON)
            is InAppHtmlEvent.Tap -> {
                val button = item.content.buttons.firstOrNull { it.id == event.buttonId }
                if (event.link != null) actions.link(event.link, button) else button?.let(actions::button)
            }
            is InAppHtmlEvent.Layout -> {
                hasClose = event.hasClose
                offerClose()
                edges.colors = edgeColors(event.top ?: style.background, event.bottom ?: style.background)
            }
            null -> Unit
        }
    }

    /** One color to the middle, the other from there; the message covers where they meet. */
    private fun edgeColors(top: Int, bottom: Int) = intArrayOf(top, top, top, bottom, bottom, bottom)

    private fun closeButton(): View = TextView(context).apply {
        tag = "tranthor.close"
        text = "×"
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, style.dp(24f))
        // Readable on any message.
        setTextColor(Color.WHITE)
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x99000000.toInt()) }
        gravity = Gravity.CENTER
        contentDescription = "Close"
        isFocusable = true
        visibility = View.GONE
        setOnClickListener { actions.close(InAppDismissReason.CLOSE_BUTTON) }
    }
}
