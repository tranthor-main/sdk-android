package com.tranthor.inapp.ui

import android.app.Activity
import android.graphics.drawable.GradientDrawable
import android.view.MotionEvent
import android.view.View
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tranthor.inapp.InAppButton
import com.tranthor.inapp.InAppDismissReason
import com.tranthor.inapp.InAppPresentationEvents
import com.tranthor.inapp.parseInAppItem
import com.tranthor.sdk.JsonValue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The device's real web view: what the bridge reports, and what a message cannot do. */
@RunWith(AndroidJUnit4::class)
class InAppHtmlViewDeviceTest {
    private lateinit var scenario: ActivityScenario<ComponentActivity>
    private lateinit var view: InAppHtmlView
    private val log = CopyOnWriteArrayList<String>()
    private val actions = object : InAppMessageView.Actions {
        override fun button(button: InAppButton) { log.add("button ${button.id}") }
        override fun body() { log.add("body") }
        override fun link(link: String, button: InAppButton?) { log.add("link $link ${button?.id}") }
        override fun close(reason: InAppDismissReason) { log.add("close") }
    }

    @Before fun launch() { scenario = ActivityScenario.launch(ComponentActivity::class.java) }
    @After fun finish() {
        onMain { view.destroy() }
        scenario.close()
    }

    private fun onMain(block: () -> Unit) = InstrumentationRegistry.getInstrumentation().runOnMainSync(block)

    private fun draw(html: String) {
        val item = parseInAppItem(JsonValue.parse("""{"v":1,"id":"h","kind":"message","format":"html","expiresAt":"2099-01-01T00:00:00Z",
            "content":{"html":${JsonValue.of(html).toJson()},"buttons":[
            {"id":"primary","label":"Shop","action":{"type":"url","url":"shop://sale"}},
            {"id":"secondary","label":"No","action":{"type":"dismiss"}}]},"theme":{}}"""))!!
        scenario.onActivity { activity: Activity ->
            view = InAppHtmlView(activity, item, InAppStyle(activity, item.theme, overImage = false), null, actions)
            activity.setContentView(view)
        }
        eventually("drawn") { js("document.readyState") == "\"complete\"" && js("innerHeight > 0") == "true" }
        Thread.sleep(300)
    }

    /** Runs in the page, whatever its policy says: the policy is for what the message brings. */
    private fun js(script: String): String {
        val done = CountDownLatch(1)
        var result = ""
        onMain { (view.webView as WebView).evaluateJavascript(script) { result = it; done.countDown() } }
        assertTrue("script answered", done.await(10, TimeUnit.SECONDS))
        return result
    }

    private fun eventually(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 15_000
        while (!condition()) {
            assertTrue("Timed out: $what", System.currentTimeMillis() < deadline)
            Thread.sleep(50)
        }
    }

    private fun closeButton(): Int {
        var visibility = View.INVISIBLE
        onMain { visibility = view.findViewWithTag<View>("tranthor.close").visibility }
        return visibility
    }

    @Test fun reportsTapsOnWhatIsMarkedAndNavigatesNowhere() {
        draw("""<button id="p" data-tr-button="primary"><span id="inner">Shop</span></button>
            <a id="l" href="https://shop.example.com/x">Link</a><a id="s" data-tr-button="secondary" href="javascript:alert(1)">No</a>
            <p id="t">Text</p><button id="c" data-tr-action="close">x</button>""")
        for (id in listOf("inner", "l", "s", "t", "c")) js("document.getElementById('$id').click()")
        eventually("the taps arrive") { log.size >= 4 }
        assertEquals(listOf("button primary", "link https://shop.example.com/x null", "button secondary", "close"), log.toList())
        assertEquals("\"about:blank\"", js("location.href"))
    }

    @Test fun theMessagesOwnScriptsNeverRun() {
        draw("""<p id="t">before</p><script>document.getElementById('t').textContent = 'script'</script>
            <img src="x" onerror="document.getElementById('t').textContent = 'handler'">
            <button id="b" onclick="document.getElementById('t').textContent = 'click'">b</button>
            <a id="j" href="javascript:void(document.getElementById('t').textContent = 'link')">j</a>""")
        js("document.getElementById('b').click()")
        js("document.getElementById('j').click()")
        Thread.sleep(500)
        assertEquals("\"before\"", js("document.getElementById('t').textContent"))
    }

    @Test fun aRefreshAFormAFrameAndAFileGoNowhere() {
        draw("""<meta http-equiv="refresh" content="0;url=https://example.com/away"><iframe src="https://example.com/frame"></iframe>
            <form id="f" action="https://example.com/form" method="post"><input name="a" value="b"></form>
            <img id="i" src="file:///android_asset/x.png"><p id="t">here</p>""")
        js("document.getElementById('f').submit()")
        js("setTimeout(function () { location.href = 'https://example.com/moved' }, 0)")
        Thread.sleep(1_000)
        assertEquals("\"here\"", js("document.getElementById('t').textContent"))
        assertEquals("\"about:blank\"", js("location.href"))
        assertEquals("0", js("document.getElementById('i').naturalWidth"))
    }

    @Test fun fillsTheScreenWithoutScrollingAndCarriesItsColorToTheEdges() {
        draw("""<div style="height:100vh;background:#0b3d2e"><button data-tr-action="close" style="width:44px;height:44px">x</button></div>""")
        Thread.sleep(2_500)
        assertEquals("true", js("document.documentElement.scrollHeight <= innerHeight && document.documentElement.scrollWidth <= innerWidth"))
        assertEquals(View.GONE, closeButton())
        var colors: IntArray? = null
        onMain { colors = (view.background as GradientDrawable).colors }
        assertEquals(setOf(0xFF0B3D2E.toInt()), colors!!.toSet())
    }

    @Test fun aSeeThroughEdgeLeavesTheBackgroundAlone() {
        for (html in listOf("""<div style="opacity:.5"><div style="height:100vh;background:#0b3d2e"></div></div>""",
            """<div style="background:#0b3d2e"><div style="height:100vh;background:rgba(0,0,0,.5)"></div></div>""")) {
            draw(html)
            var colors: IntArray? = null
            var background = 0
            onMain {
                colors = (view.background as GradientDrawable).colors
                background = InAppStyle(view.context, parseInAppItem(JsonValue.parse(EMPTY))!!.theme, overImage = false).background
            }
            assertEquals(html, setOf(background), colors!!.toSet())
            onMain { view.destroy() }
        }
    }

    @Test fun anInvisibleLayerLetsTheColorBehindItThrough() {
        draw("""<div style="background:#0b3d2e"><div style="height:100vh;background:rgba(255,0,0,0)"></div></div>""")
        var colors: IntArray? = null
        onMain { colors = (view.background as GradientDrawable).colors }
        assertEquals(setOf(0xFF0B3D2E.toInt()), colors!!.toSet())
    }

    @Test fun aHeadersColorStaysOutOfTheTextBelowIt() {
        draw("""<div style="height:80px;background:#0b3d2e"></div><p style="margin:60px 20px">Text on the message's own background</p>""")
        val at = IntArray(2)
        var px = 0f
        onMain { view.getLocationOnScreen(at); px = view.resources.displayMetrics.density }
        fun pixel(y: Int): String {
            val screen = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
            val readable = screen.copy(android.graphics.Bitmap.Config.ARGB_8888, false)
            val color = readable.getPixel(at[0] + 5, at[1] + (view.paddingTop + y * px).toInt())
            readable.recycle()
            screen.recycle()
            return "%06x".format(color and 0xFFFFFF)
        }
        eventually("the header") { pixel(40) == "0b3d2e" }
        assertEquals("below the header", "ffffff", pixel(120))
    }

    @Test fun refusesThirdPartyCookies() {
        draw("<p>Hi</p>")
        onMain { assertEquals(false, android.webkit.CookieManager.getInstance().acceptThirdPartyCookies(view.webView)) }
    }

    @Test fun addsACloseButtonWhenTheMessageHasNone() {
        draw("""<p>Hi</p><button data-tr-action="close" style="opacity:0">x</button>""")
        assertNotEquals(View.VISIBLE, closeButton())
        eventually("the close button") { closeButton() == View.VISIBLE }
    }

    @Test fun missesACloseControlThatGoesAway() {
        draw("""<button id="c" data-tr-action="close" style="width:44px;height:44px">x</button>""")
        Thread.sleep(2_500)
        assertEquals(View.GONE, closeButton())
        js("document.getElementById('c').style.display = 'none'")
        eventually("the close button") { closeButton() == View.VISIBLE }
    }

    @Test fun aTapThatDoesNothingBringsTheCloseButton() {
        draw("""<button data-tr-action="close" style="width:44px;height:44px;opacity:.12">x</button>""")
        Thread.sleep(2_500)
        assertEquals(View.GONE, closeButton())
        val at = android.os.SystemClock.uptimeMillis()
        for ((action, time) in listOf(MotionEvent.ACTION_DOWN to at, MotionEvent.ACTION_UP to at + 50)) {
            onMain { MotionEvent.obtain(at, time, action, view.width / 2f, view.height / 2f, 0).also(view::dispatchTouchEvent).recycle() }
        }
        eventually("the close button") { closeButton() == View.VISIBLE }
    }

    @Test fun aDisabledCloseControlDoesNotCount() {
        draw("""<button disabled data-tr-action="close" style="width:44px;height:44px">x</button>""")
        eventually("the close button") { closeButton() == View.VISIBLE }
    }

    @Test fun isLoadedBeforeItIsShown() {
        draw("<p>placeholder</p>")
        lateinit var activity: ComponentActivity
        scenario.onActivity { activity = it }
        val activities = object : InAppActivities {
            override val resumed: Activity get() = activity
            override fun observe(listener: (Activity?) -> Unit) = AutoCloseable { }
        }
        var atShown = "never shown"
        val events = object : InAppPresentationEvents {
            override fun shown() {
                val web = activity.window.decorView.findViewWithTag<WebView>("tranthor.html")
                atShown = "progress ${web.progress}"
            }
            override fun tapped(button: InAppButton?, link: String?) = Unit
            override fun dismissed(reason: InAppDismissReason) = Unit
        }
        val item = parseInAppItem(JsonValue.parse("""{"v":1,"id":"h","kind":"message","format":"html","expiresAt":"2099-01-01T00:00:00Z",
            "content":{"html":"<h1>Hi</h1>"},"theme":{}}"""))!!
        onMain { activity.setContentView(View(activity)) }
        val presenter = InAppOverlayPresenter(activities, { null }, { true }, { false })
        val job = CoroutineScope(Dispatchers.Main).launch { presenter.present(item, events) }
        eventually("shown") { atShown != "never shown" }
        assertEquals("progress 100", atShown)
        presenter.dismiss()
        eventually("gone") { job.isCompleted }
    }

    private companion object {
        /** A message with no theme of its own. */
        const val EMPTY = """{"v":1,"id":"e","kind":"message","format":"html","expiresAt":"2099-01-01T00:00:00Z","content":{},"theme":{}}"""
    }
}
