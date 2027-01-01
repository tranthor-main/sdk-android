package com.tranthor.inapp.ui

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.InputMethodManager
import android.webkit.WebView
import android.widget.FrameLayout
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.activity.OnBackPressedCallback
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.core.view.ViewCompat
import com.tranthor.inapp.InAppBannerPosition
import com.tranthor.inapp.InAppButton
import com.tranthor.inapp.InAppDismissReason
import com.tranthor.inapp.InAppFormat
import com.tranthor.inapp.InAppHtml
import com.tranthor.inapp.InAppImage
import com.tranthor.inapp.InAppItem
import com.tranthor.inapp.InAppPresentation
import com.tranthor.inapp.InAppPresentationEvents
import com.tranthor.inapp.InAppPresenting
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal interface InAppActivities {
    /** The screen in front, or null. */
    val resumed: Activity?
    fun observe(listener: (Activity?) -> Unit): AutoCloseable
}

internal fun interface InAppImageSource {
    suspend fun load(image: InAppImage): Bitmap?
}

/**
 * Draws a message in an overlay on the resumed Activity's decor view, so it needs no `SYSTEM_ALERT_WINDOW` permission.
 * It follows the person to the next screen until it is closed. Everything here runs on the main thread.
 */
internal class InAppOverlayPresenter(
    private val activities: InAppActivities,
    private val images: InAppImageSource,
    private val ready: (Activity) -> Boolean,
    private val screenReader: (Context) -> Boolean,
    private val allowedHosts: List<String>? = null,
    /** The longest an HTML message is loaded before it is shown as it is. */
    private val htmlWaitMillis: Long = 10_000,
) : InAppPresenting {
    // Before Android 8 a web view that fails takes the app down with it, and nothing can be done about it.
    override val drawsHtml: Boolean = Build.VERSION.SDK_INT >= 26
    private val handler = Handler(Looper.getMainLooper())
    private var current: Session? = null
    /** Rises on [dismiss], so a message still loading its image is not shown afterwards. */
    private var epoch = 0

    override suspend fun present(item: InAppItem, events: InAppPresentationEvents): InAppPresentation =
        withContext(Dispatchers.Main.immediate) {
            if (item.format == null) return@withContext InAppPresentation.SKIPPED
            // Nothing else of an HTML message is drawn: without its HTML there is nothing to show.
            if (item.format == InAppFormat.HTML && !InAppHtml.canDraw(item.content.html)) return@withContext InAppPresentation.SKIPPED
            if (current != null || screen() == null) return@withContext InAppPresentation.NOT_READY
            val asked = epoch
            val image = item.content.image?.takeIf { item.format != InAppFormat.HTML }?.let { images.load(it) }
            if (asked != epoch) return@withContext InAppPresentation.NOT_READY
            if (item.format != InAppFormat.HTML && item.content.image != null && image == null && item.content.title == null && item.content.body == null) {
                return@withContext InAppPresentation.SKIPPED
            }
            val activity = screen()
            if (current != null || activity == null) return@withContext InAppPresentation.NOT_READY
            val session = Session(item, image, events)
            current = session
            try {
                if (item.format == InAppFormat.HTML) {
                    val drawn = session.prepare(activity)
                    // The customer may have changed, or the screen it was loaded for gone, in the meantime.
                    if (session.done.isCompleted || screen() !== activity) return@withContext InAppPresentation.NOT_READY
                    if (!drawn) return@withContext InAppPresentation.SKIPPED
                }
                session.attach(activity)
                session.observer = activities.observe(session::moveTo)
                session.done.await()
                InAppPresentation.CLOSED
            } finally {
                session.end()
            }
        }

    override fun dismiss() {
        val take = {
            epoch++
            current?.end()
            Unit
        }
        if (Looper.myLooper() == Looper.getMainLooper()) take() else handler.post(take)
    }

    /** The screen a new message may go on. */
    private fun screen(): Activity? = activities.resumed?.takeIf { !it.isFinishing && !it.isDestroyed && ready(it) }

    /** A view behind a modal: TalkBack and the keyboard reach only the message until it is uncovered. */
    private class Covered(private val view: View) {
        private val importance = view.importantForAccessibility
        private val focusability = (view as? ViewGroup)?.descendantFocusability

        init {
            view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            (view as? ViewGroup)?.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        }

        fun uncover() {
            view.importantForAccessibility = importance
            focusability?.let { (view as ViewGroup).descendantFocusability = it }
        }
    }

    private inner class Session(
        private val item: InAppItem,
        private val image: Bitmap?,
        private val events: InAppPresentationEvents,
    ) : InAppMessageView.Actions {
        val done = CompletableDeferred<Unit>()
        var observer: AutoCloseable? = null
        private var activity: Activity? = null
        private var view: InAppMessageView? = null
        private var prepared: InAppMessageView? = null
        private var undoBack: (() -> Unit)? = null
        private val covered = ArrayList<Covered>()
        private var previousFocus: View? = null
        private var shown = false
        private val reportShown = Runnable { shown() }
        private val autoClose = Runnable { close(InAppDismissReason.AUTO) }
        /** When the banner closes itself, in uptime milliseconds: set once, so moving to another screen does not start its time again. */
        private var autoCloseAt = 0L

        fun moveTo(next: Activity?) {
            if (next === activity) return
            detach()
            if (next != null && !done.isCompleted && !next.isFinishing) attach(next)
        }

        /** Loads an HTML message before it is on screen, so nobody is shown an empty page. False when it cannot be drawn. */
        suspend fun prepare(next: Activity): Boolean {
            val message = InAppMessageView(next, item, image, this, allowedHosts)
            prepared = message
            val decor = next.window.decorView
            message.load(decor.width, decor.height, htmlWaitMillis)
            return message.canDraw
        }

        private fun takePrepared(next: Activity): InAppMessageView? {
            val message = prepared
            prepared = null
            if (message?.context === next) return message
            message?.destroy()
            return null
        }

        fun attach(next: Activity) {
            val decor = next.window.decorView as ViewGroup
            val message = takePrepared(next) ?: InAppMessageView(next, item, image, this, allowedHosts)
            if (!message.canDraw) return end()
            activity = next
            view = message
            if (!message.isBanner) {
                previousFocus = next.window.currentFocus
                previousFocus?.let {
                    (next.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.hideSoftInputFromWindow(it.windowToken, 0)
                }
                for (index in 0 until decor.childCount) covered.add(Covered(decor.getChildAt(index)))
                undoBack = takeBack(next)
            }
            val bottom = item.content.banner?.position == InAppBannerPosition.BOTTOM
            val params = if (message.isBanner) {
                FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, if (bottom) android.view.Gravity.BOTTOM else android.view.Gravity.TOP)
            } else {
                FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)
            }
            decor.addView(message, params)
            ViewCompat.requestApplyInsets(message)
            val still = reducesMotion(Settings.Global.getFloat(next.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f))
            message.animateIn(still)
            message.announce()
            if (shown) startClock() else handler.postDelayed(reportShown, InAppMessageView.ANIMATION_MS)
        }

        /** Shown is recorded once, when the message has finished arriving. */
        private fun shown() {
            if (shown) return
            shown = true
            handler.removeCallbacks(reportShown)
            events.shown()
            startClock()
        }

        private fun startClock() {
            val context = activity ?: return
            val millis = bannerAutoDismissMillis(item.content.banner?.autoDismissSeconds, screenReader(context))
            if (view?.isBanner != true || millis == null) return
            val now = android.os.SystemClock.uptimeMillis()
            if (autoCloseAt == 0L) autoCloseAt = now + millis
            handler.postDelayed(autoClose, maxOf(0L, autoCloseAt - now))
        }

        private fun detach() {
            handler.removeCallbacks(reportShown)
            handler.removeCallbacks(autoClose)
            val message = view ?: return
            undoBack?.invoke()
            undoBack = null
            covered.forEach(Covered::uncover)
            covered.clear()
            (message.parent as? ViewGroup)?.let { remove(message, from = it) }
            message.destroy()
            // Only a view that holds focus itself gets it back: a container such as a Compose root would pick one of
            // its fields and open the keyboard.
            previousFocus?.takeIf { it.isAttachedToWindow && (it !is ViewGroup || it is WebView) }?.requestFocus()
            previousFocus = null
            view = null
            activity = null
        }

        /** Removing a focused view makes Android focus another of the app's views; block that for the removal. */
        private fun remove(message: View, from: ViewGroup) {
            val focusability = from.descendantFocusability
            from.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            from.removeView(message)
            from.descendantFocusability = focusability
        }

        /** Takes the message down without recording anything. */
        fun end() {
            observer?.close()
            observer = null
            detach()
            val loading = prepared
            prepared = null
            if (current === this) current = null
            done.complete(Unit)
            // Last: it wakes [prepare], which must find the session over.
            loading?.destroy()
        }

        override fun button(button: InAppButton) = finish { events.tapped(button) }
        override fun link(link: String, button: InAppButton?) = finish { events.tapped(button, link) }
        override fun body() = finish { events.tapped(null) }
        override fun close(reason: InAppDismissReason) = finish { events.dismissed(reason) }
        /** An empty screen is no message: it goes without a report, since nobody closed it. Before it is shown, [prepare] tells. */
        override fun gone() { if (view != null) end() }

        private fun finish(record: () -> Unit) {
            if (done.isCompleted) return
            shown()
            record()
            end()
        }

        /** System back closes a modal or full screen. A banner leaves back to the app. */
        private fun takeBack(next: Activity): (() -> Unit)? {
            if (next is OnBackPressedDispatcherOwner) {
                val callback = object : OnBackPressedCallback(true) {
                    override fun handleOnBackPressed() = close(InAppDismissReason.BACK)
                }
                next.onBackPressedDispatcher.addCallback(callback)
                return callback::remove
            }
            if (Build.VERSION.SDK_INT >= 33) {
                val callback = OnBackInvokedCallback { close(InAppDismissReason.BACK) }
                next.onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_OVERLAY, callback)
                return { next.onBackInvokedDispatcher.unregisterOnBackInvokedCallback(callback) }
            }
            // Older plain Activities send back to the focused view, which is the message.
            return null
        }
    }
}
