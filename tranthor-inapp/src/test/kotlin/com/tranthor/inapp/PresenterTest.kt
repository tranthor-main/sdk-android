package com.tranthor.inapp

import android.app.Activity
import android.content.Context
import android.graphics.Rect
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.tranthor.inapp.ui.InAppActivityTracker
import com.tranthor.inapp.ui.InAppImageSource
import com.tranthor.inapp.ui.InAppMessageView
import com.tranthor.inapp.ui.InAppOverlayPresenter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class PresenterTest {
    private val activities = FakeActivities()
    private val events = RecordingEvents()
    private var image: Bitmap? = Bitmap.createBitmap(4, 2, Bitmap.Config.ARGB_8888)
    private var ready = true
    private var screenReader = false
    private val presenter = InAppOverlayPresenter(activities, InAppImageSource { image }, { ready }, { screenReader }, htmlWaitMillis = 0)
    private lateinit var controller: ActivityController<ComponentActivity>
    private lateinit var field: EditText
    private val activity: Activity get() = controller.get()
    private val decor get() = activity.window.decorView as ViewGroup

    @Before fun launch() {
        controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        field = EditText(activity)
        activity.setContentView(FrameLayout(activity).apply { addView(field) })
        field.requestFocus()
        idle()
        activities.resume(activity)
    }

    private fun present(json: String): Deferred<InAppPresentation> {
        val result = CoroutineScope(Dispatchers.Main).async { presenter.present(item(json), events) }
        idle()
        idleFor(1_000)
        return result
    }

    private fun overlay(): View? = decor.tagged("tranthor.message")
    private fun tap(tag: String) {
        assertNotNull(tag, overlay()?.tagged(tag))
        overlay()!!.tagged(tag)!!.performClick()
        idleFor(1_000)
    }
    private fun content(): View = decor.getChildAt(0)

    @Test fun aModalIsShownTakesFocusAndHidesTheScreenBehindItFromTalkBack() {
        val before = content().importantForAccessibility
        assertSame(field, activity.window.currentFocus)
        val result = present(message("a"))
        assertEquals(listOf("shown"), events.log)
        assertTrue(overlay()!!.hasFocus())
        assertFalse(field.isFocused)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, content().importantForAccessibility)
        assertFalse(result.isCompleted)

        tap("tranthor.close")
        assertEquals(listOf("shown", "dismissed close_button"), events.log)
        assertNull(overlay())
        assertEquals(before, content().importantForAccessibility)
        assertTrue(field.isFocused)
        assertEquals(InAppPresentation.CLOSED, result.getCompleted())
    }

    /** Stands for a Compose root: given focus, it hands it to its first field, which opens the keyboard. */
    private class FocusHost(context: Context, val first: EditText) : FrameLayout(context) {
        init {
            isFocusable = true
            isFocusableInTouchMode = true
            descendantFocusability = FOCUS_BEFORE_DESCENDANTS
            addView(first)
        }
        override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
            super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
            if (gainFocus) post { first.requestFocus() }
        }
    }

    @Test fun closingAModalGivesNothingFocusWhenNothingHadIt() {
        val host = FocusHost(activity, EditText(activity))
        host.isFocusableInTouchMode = false
        host.first.isFocusableInTouchMode = false
        activity.setContentView(host)
        idle()
        assertNull(activity.window.currentFocus)
        host.isFocusableInTouchMode = true
        host.first.isFocusableInTouchMode = true

        present(message("a"))
        tap("tranthor.close")

        assertFalse(host.first.isFocused)
        assertNull(activity.window.currentFocus)
    }

    @Test fun closingAModalDoesNotHandFocusBackToAContainerThatPicksItsOwn() {
        val host = FocusHost(activity, EditText(activity))
        host.first.isFocusable = false
        activity.setContentView(host)
        host.requestFocus()
        idle()
        assertTrue(host.isFocused)
        host.first.isFocusableInTouchMode = true

        present(message("a"))
        tap("tranthor.close")

        assertFalse(host.first.isFocused)
    }

    /** A finger on the title, through the views as they are laid out (`performClick` would skip them). */
    private fun touchTheTitle() {
        val title = overlay()!!.all().filterIsInstance<TextView>().first { it.text.toString().startsWith("Title") }
        val at = IntArray(2).also { title.getLocationInWindow(it) }
        val x = at[0] + 10f
        val y = at[1] + title.height / 2f
        val down = SystemClock.uptimeMillis()
        decor.dispatchTouchEvent(MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN, x, y, 0))
        decor.dispatchTouchEvent(MotionEvent.obtain(down, down + 20, MotionEvent.ACTION_UP, x, y, 0))
        idleFor(1_000)
    }

    @Test fun touchingTheTextOfAModalIsATapOnItsBody() {
        present(message("a", tapAction = SHOP))
        touchTheTitle()
        assertEquals(listOf("shown", "tapped body"), events.log)
    }

    @Test fun touchingTheTextOfABannerIsATapOnItsBody() {
        present(message("b", format = "banner", tapAction = SHOP))
        touchTheTitle()
        assertEquals(listOf("shown", "tapped body"), events.log)
    }

    @Test fun keyboardFocusCannotReachTheScreenBehindAModal() {
        present(message("a"))
        field.requestFocus()
        assertFalse(field.isFocused)
        tap("tranthor.close")
        assertTrue(field.isFocused)
    }

    @Test fun talkBackStartsOnTheBodyOfAModalWithNoTitle() {
        present(message("a").replace(""""title":"Title a",""", ""))
        val body = overlay()!!.all().filterIsInstance<TextView>().first { it.text.toString() == "Body" }
        assertSame(body, (overlay() as InAppMessageView).accessibilityTarget)
    }

    /** Before Android 11, a screen that is not edge to edge uses the insets up before the message hears of them. */
    @Test fun aSheetClearsTheNavigationBarWhenTheScreenUsedUpTheInsets() {
        present(message("a"))
        val view = overlay() as InAppMessageView
        view.windowInsets = {
            WindowInsetsCompat.Builder().setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, 96)).build()
        }
        ViewCompat.dispatchApplyWindowInsets(view, WindowInsetsCompat.CONSUMED)
        assertEquals(96, view.tagged("tranthor.panel")!!.paddingBottom)
    }

    @Test fun aBannerTakesNoFocusAndLeavesTheScreenUsable() {
        val before = content().importantForAccessibility
        present(message("b", format = "banner"))
        assertEquals(listOf("shown"), events.log)
        assertTrue(field.isFocused)
        assertFalse(overlay()!!.hasFocus())
        assertEquals(before, content().importantForAccessibility)
        // Only as tall as the banner, so touches elsewhere reach the app.
        assertTrue(overlay()!!.layoutParams.height == ViewGroup.LayoutParams.WRAP_CONTENT)
        assertNull(overlay()!!.tagged("tranthor.scrim"))
    }

    @Test fun backDismissesAModal() {
        val result = present(message("a"))
        controller.get().onBackPressedDispatcher.onBackPressed()
        idleFor(1_000)
        assertEquals(listOf("shown", "dismissed back"), events.log)
        assertEquals(InAppPresentation.CLOSED, result.getCompleted())
        assertFalse(controller.get().onBackPressedDispatcher.hasEnabledCallbacks())
    }

    @Test fun backIsLeftToTheAppUnderABanner() {
        present(message("b", format = "banner"))
        assertFalse(controller.get().onBackPressedDispatcher.hasEnabledCallbacks())
    }

    @Test fun escapeDismissesAFullScreenMessage() {
        present(message("f", format = "fullscreen"))
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ESCAPE))
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ESCAPE))
        idleFor(1_000)
        assertEquals(listOf("shown", "dismissed back"), events.log)
    }

    @Test fun theScrimDismissesAModal() {
        present(message("a"))
        tap("tranthor.scrim")
        assertEquals(listOf("shown", "dismissed scrim"), events.log)
    }

    @Test fun aButtonReportsThatButtonAndCloses() {
        val result = present(message("a"))
        tap("tranthor.button.secondary")
        assertEquals(listOf("shown", "tapped secondary"), events.log)
        assertNull(overlay())
        assertEquals(InAppPresentation.CLOSED, result.getCompleted())
    }

    @Test fun aTapOnTheMessageItselfWorksOnlyWithATapAction() {
        present(message("a", format = "banner", tapAction = SHOP))
        tap("tranthor.panel")
        assertEquals(listOf("shown", "tapped body"), events.log)
        present(message("b", format = "banner"))
        assertFalse(overlay()!!.tagged("tranthor.panel")!!.isClickable && overlay()!!.tagged("tranthor.panel")!!.hasOnClickListeners())
    }

    @Test fun aBannerClosesByItselfAfterItsTimeButNotUnderAScreenReader() {
        val banner = ""","banner":{"position":"top","autoDismissSeconds":8}"""
        present(message("a", format = "banner", extra = banner))
        idleFor(8_000)
        assertEquals(listOf("shown", "dismissed auto"), events.log)
        events.log.clear()
        screenReader = true
        present(message("b", format = "banner", extra = banner))
        idleFor(60_000)
        assertEquals(listOf("shown"), events.log)
    }

    @Test fun nothingIsShownWithoutAScreenOrWhileTheScreenIsNotReady() {
        ready = false
        assertEquals(InAppPresentation.NOT_READY, present(message("a")).getCompleted())
        ready = true
        activities.resume(null)
        assertEquals(InAppPresentation.NOT_READY, present(message("a")).getCompleted())
        assertTrue(events.log.isEmpty())
    }

    @Test fun aScreenChangeListenerThatFailsDoesNotFailTheActivityOrTheOtherListeners() {
        val heard = ArrayList<Activity?>()
        val failing = InAppActivityTracker.observe { error("listener bug") }
        val later = InAppActivityTracker.observe { heard.add(it) }
        try {
            InAppActivityTracker.onActivityResumed(activity)
            InAppActivityTracker.onActivityPaused(activity)
            assertEquals(listOf(activity, null), heard)
        } finally {
            failing.close()
            later.close()
        }
    }

    @Test fun aBannerThatMovesToTheNextScreenKeepsItsTimeAndDoesNotStartAgain() {
        present(message("a", format = "banner", extra = ""","banner":{"position":"top","autoDismissSeconds":8}"""))
        idleFor(4_000)
        activities.resume(null)
        idle()
        activities.resume(Robolectric.buildActivity(ComponentActivity::class.java).setup().get())
        idleFor(2_000)
        assertEquals(listOf("shown"), events.log)
        idleFor(1_500)
        assertEquals(listOf("shown", "dismissed auto"), events.log)
    }

    @Test fun theMessageMovesToTheNextScreenWithoutBeingReportedAgain() {
        present(message("a"))
        activities.resume(null)
        idle()
        assertNull(overlay())
        val next = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activities.resume(next)
        idleFor(1_000)
        assertNotNull((next.window.decorView as ViewGroup).tagged("tranthor.message"))
        assertEquals(listOf("shown"), events.log)
    }

    @Test fun dismissTakesTheMessageDownWithoutReporting() {
        val result = present(message("a"))
        presenter.dismiss()
        idleFor(1_000)
        assertNull(overlay())
        assertEquals(listOf("shown"), events.log)
        assertEquals(InAppPresentation.CLOSED, result.getCompleted())
    }

    private val withImage = ""","image":{"url":"https://cdn.example.com/a.png","alt":"","placement":"above"}"""

    @Test fun aMessageWhoseImageFailsIsShownWithItsTextAndSkippedWithout() {
        image = null
        present(message("a", extra = withImage))
        assertEquals(listOf("shown"), events.log)
        assertNull(overlay()!!.tagged("tranthor.image"))
        presenter.dismiss()
        idleFor(1_000)
        val imageOnly = message("b", extra = withImage).replace("\"title\":\"Title b\",\"body\":\"Body\",", "")
        assertEquals(InAppPresentation.SKIPPED, present(imageOnly).getCompleted())
    }

    @Test fun closesAreAtLeast48dpAndLabelled() {
        present(message("a"))
        val close = overlay()!!.tagged("tranthor.close")!!
        val density = activity.resources.displayMetrics.density
        assertEquals("Close", close.contentDescription)
        assertTrue(close.width >= 48 * density && close.height >= 48 * density)
        for (id in listOf("primary", "secondary")) {
            assertTrue(id, overlay()!!.tagged("tranthor.button.$id")!!.height >= 48 * density)
        }
        assertEquals(listOf("Title a", "Body", "Shop now", "Not now"), overlay()!!.texts().filter { it != "×" })
    }

    @Test fun anImageUsesItsAltTextOrIsHiddenFromTalkBack() {
        present(message("a", extra = withImage))
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, overlay()!!.tagged("tranthor.image")!!.importantForAccessibility)
        presenter.dismiss()
        idleFor(1_000)
        present(message("b", extra = withImage.replace("\"alt\":\"\"", "\"alt\":\"Summer\"")))
        assertEquals("Summer", overlay()!!.tagged("tranthor.image")!!.contentDescription)
    }

    private val html = """{"v":1,"id":"h","kind":"message","format":"html","createdAt":"2026-12-07T09:00:00Z","expiresAt":"2099-01-01T00:00:00Z",
        "content":{"html":"<p>Hi</p>","buttons":[{"id":"primary","label":"Shop","action":{"type":"url","url":"shop://sale"}}]},"theme":{}}"""
    private fun htmlView() = overlay()!!.all().filterIsInstance<com.tranthor.inapp.ui.InAppHtmlView>().single()

    @Test fun anHtmlMessageIsDrawnInALockedWebViewAndLetsItGo() {
        val result = present(html)
        val web = htmlView().webView!!
        assertFalse(web.settings.allowFileAccess)
        assertFalse(web.settings.allowContentAccess)
        assertEquals(100, web.settings.textZoom)
        assertTrue(org.robolectric.Shadows.shadowOf(web).webViewClient.shouldOverrideUrlLoading(web, "https://example.com"))
        htmlView().received("""{"action":"close"}""")
        idleFor(1_000)
        assertEquals(listOf("shown", "dismissed close_button"), events.log)
        assertNull(overlay())
        assertTrue(org.robolectric.Shadows.shadowOf(web).wasDestroyCalled())
        assertEquals(InAppPresentation.CLOSED, result.getCompleted())
    }

    @Test fun anHtmlMessageGetsTheSdksCloseButtonOnlyWithoutItsOwn() {
        present(html)
        val close = htmlView().tagged("tranthor.close")!!
        assertEquals(View.GONE, close.visibility)
        htmlView().received("""{"action":"layout","hasClose":true}""")
        idleFor(5_000)
        assertEquals(View.GONE, close.visibility)
        // It went away, or something covers it.
        htmlView().received("""{"action":"layout","hasClose":false}""")
        assertEquals(View.VISIBLE, close.visibility)
        tap("tranthor.close")
        assertEquals(listOf("shown", "dismissed close_button"), events.log)
    }

    @Test fun aSilentHtmlMessageCanStillBeClosed() {
        present(html)
        idleFor(3_000)
        assertEquals(View.VISIBLE, htmlView().tagged("tranthor.close")!!.visibility)
    }

    @Test fun aTapInAnHtmlMessageIsReportedOnce() {
        present(html)
        val view = htmlView()
        view.received("""{"action":"tap","button":"primary","link":"shop://coats"}""")
        view.received("""{"action":"tap","button":"primary"}""")
        idleFor(1_000)
        assertEquals(listOf("shown", "tapped shop://coats"), events.log)
    }

    @Test fun aTapBesideAnHtmlMessageIsNotAClick() {
        present(html.replace(""""buttons":""", """"tapAction":{"type":"url","url":"shop://sale"},"buttons":"""))
        overlay()!!.tagged("tranthor.panel")!!.performClick()
        idleFor(1_000)
        assertNotNull(overlay())
        assertEquals(listOf("shown"), events.log)
    }

    @Test fun anHtmlMessageKeepsItsPageWhileTheAppIsPaused() {
        present(html)
        val web = htmlView().webView!!
        activities.resume(null)
        idleFor(1_000)
        activities.resume(activity)
        idle()
        assertSame(web, htmlView().webView)
        assertFalse(org.robolectric.Shadows.shadowOf(web).wasDestroyCalled())
        htmlView().received("""{"action":"close"}""")
        idleFor(1_000)
        assertEquals(listOf("shown", "dismissed close_button"), events.log)
        assertNull(overlay())
    }

    @Test fun anHtmlMessageIsNotReportedAsShownWhileTheAppIsPaused() {
        CoroutineScope(Dispatchers.Main).async { presenter.present(item(html), events) }
        // Step by step: idling would also play the whole arrival.
        while (overlay() == null) org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).runOneTask()
        activities.resume(null)
        idleFor(1_000)
        assertEquals(emptyList<String>(), events.log)
        activities.resume(activity)
        idleFor(1_000)
        assertEquals(listOf("shown"), events.log)
    }

    @Test fun anHtmlMessageLetsGoOfAScreenThatIsDestroyed() {
        val result = present(html)
        val web = htmlView().webView!!
        activities.resume(null)
        controller.pause().stop().destroy()
        idleFor(1_000)
        assertTrue(org.robolectric.Shadows.shadowOf(web).wasDestroyCalled())
        assertFalse("It waits for the next screen", result.isCompleted)
    }

    @Test fun anHtmlMessageReachesTheNextScreenOnlyOnceItIsLoaded() {
        presentSlowly(slowPresenter())
        idleFor(11_000)
        assertNotNull(overlay())
        val next = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        fun there() = (next.window.decorView as ViewGroup).tagged("tranthor.message")
        activities.resume(null)
        activities.resume(next)
        idleFor(9_000)
        assertNull(overlay())
        assertNull(there())
        idleFor(2_000)
        assertNotNull(there())
        assertEquals(listOf("shown"), events.log)
    }

    @Test fun anHtmlMessageStillLoadingStartsAgainWhenTheAppReturns() {
        presentSlowly(slowPresenter())
        idleFor(11_000)
        val next = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        fun there() = (next.window.decorView as ViewGroup).tagged("tranthor.message")
        activities.resume(next)
        idleFor(8_000)
        activities.resume(null)
        activities.resume(next)
        idleFor(8_000)
        assertNull("Loading, from the start", there())
        idleFor(3_000)
        assertNotNull(there())
        assertEquals(listOf("shown"), events.log)
    }

    private fun presentSlowly(presenter: InAppOverlayPresenter): Deferred<InAppPresentation> {
        val result = CoroutineScope(Dispatchers.Main).async { presenter.present(item(html), events) }
        idle()
        return result
    }
    private fun slowPresenter() = InAppOverlayPresenter(activities, InAppImageSource { image }, { ready }, { screenReader })

    @Test fun anHtmlMessageStaysOffTheScreenUntilItIsLoadedOrTimeIsUp() {
        presentSlowly(slowPresenter())
        idleFor(9_000)
        assertNull(overlay())
        idleFor(2_000)
        assertNotNull(overlay())
        assertEquals(listOf("shown"), events.log)
    }

    @Test fun takingAnHtmlMessageDownWhileItLoadsEndsItAtOnce() {
        val presenter = slowPresenter()
        val result = presentSlowly(presenter)
        presenter.dismiss()
        idle()
        assertEquals(InAppPresentation.NOT_READY, result.getCompleted())
        assertNull(overlay())
    }

    @Test fun anHtmlMessageLoadedForAnotherScreenIsTriedAgain() {
        val result = presentSlowly(slowPresenter())
        val next = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activities.resume(next)
        idleFor(11_000)
        assertEquals(InAppPresentation.NOT_READY, result.getCompleted())
        assertNull((next.window.decorView as ViewGroup).tagged("tranthor.message"))
        assertEquals(emptyList<String>(), events.log)
    }

    private val crashed = object : android.webkit.RenderProcessGoneDetail() {
        override fun didCrash() = true
        override fun rendererPriorityAtExit() = 0
    }

    @Test fun thePageOfTheScreenBeforeDoesNotTakeTheMessageDown() {
        val result = present(html)
        val before = htmlView().webView!!
        val client = org.robolectric.Shadows.shadowOf(before).webViewClient
        val next = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activities.resume(next)
        idleFor(1_000)
        assertTrue(client.onRenderProcessGone(before, crashed))
        idleFor(1_000)
        assertNotNull((next.window.decorView as ViewGroup).tagged("tranthor.message"))
        assertFalse(result.isCompleted)
    }

    @Test fun anHtmlMessageWhosePageIsGoneIsTakenDown() {
        val result = present(html)
        val web = htmlView().webView!!
        assertTrue(org.robolectric.Shadows.shadowOf(web).webViewClient.onRenderProcessGone(web, crashed))
        idleFor(1_000)
        assertNull(overlay())
        assertEquals(InAppPresentation.CLOSED, result.getCompleted())
        assertEquals("Nobody closed it", listOf("shown"), events.log)
    }

    private fun endPage(): android.webkit.WebView {
        val web = htmlView().webView!!
        assertTrue(org.robolectric.Shadows.shadowOf(web).webViewClient.onRenderProcessGone(web, crashed))
        return web
    }

    @Test fun anHtmlMessageWhosePageEndsInTheBackgroundIsThereAgainOnReturn() {
        present(html)
        activities.resume(null)
        idle()
        val before = endPage()
        idleFor(1_000)
        activities.resume(activity)
        idleFor(1_000)
        assertNotSame(before, htmlView().webView!!)
        htmlView().received("""{"action":"tap","button":"primary"}""")
        idleFor(1_000)
        assertEquals(listOf("shown", "tapped primary"), events.log)
    }

    @Test fun aFrozenAppThatHearsOfItsLostPageOnReturnDrawsItAgainOnce() {
        val result = present(html)
        activities.resume(null)
        idle()
        activities.resume(activity)
        idle()
        endPage()
        idleFor(1_000)
        assertNotNull(overlay())
        assertFalse(result.isCompleted)
        endPage()
        idleFor(1_000)
        assertNull(overlay())
        assertEquals(InAppPresentation.CLOSED, result.getCompleted())
        assertEquals(listOf("shown"), events.log)
    }

    @Test fun anHtmlMessageWithoutHtmlIsSkipped() {
        assertEquals(InAppPresentation.SKIPPED, present(html.replace("<p>Hi</p>", "")).getCompleted())
        assertEquals(emptyList<String>(), events.log)
    }
}
