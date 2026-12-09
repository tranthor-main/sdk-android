package com.tranthor.inapp

import android.app.Activity
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import com.tranthor.inapp.ui.ContentCardView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class CardViewTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val taps = ArrayList<String>()
    private var dismissals = 0

    private fun view(json: String) = ContentCardView(activity).apply {
        onTap = { taps.add(it?.id ?: "body") }
        onDismiss = { dismissals++ }
        setItem(item(json))
        activity.setContentView(this)
        idle()
    }

    private val withButton = card("c").replace(""""tapAction":null""", """"tapAction":$SHOP,"body":"Body","buttons":[{"id":"primary","label":"Open","action":$SHOP}]""")

    @Test fun drawsTheCardAndReportsTaps() {
        val view = view(withButton)
        assertEquals(listOf("Card c", "Body", "Open"), view.texts())
        view.performClick()
        view.tagged("tranthor.button.primary")!!.performClick()
        assertEquals(listOf("body", "primary"), taps)
    }

    @Test fun saysAnUnreadCardIsUnread() {
        assertTrue(view(card("c")).contentDescription.toString().startsWith("Unread"))
        assertTrue(view(card("d", read = true)).contentDescription.toString().startsWith("Card d"))
    }

    @Test fun talkBackCanDismissACard() {
        val view = view(card("c"))
        val node = AccessibilityNodeInfo.obtain()
        view.onInitializeAccessibilityNodeInfo(node)
        val dismiss = node.actionList.single { it.label == "Dismiss" }
        view.performAccessibilityAction(dismiss.id, null)
        assertEquals(1, dismissals)
    }

    @Test fun aCardIsSeenOnlyAfterASecondOnScreenWithoutABreak() {
        var seen = 0
        val view = view(card("c"))
        view.onSeen = { seen++ }
        view.windowShown = { true } // Robolectric reports every window as gone.
        idleFor(300)
        activity.setContentView(View(activity))
        idleFor(2_000)
        activity.setContentView(view)
        idleFor(500)
        assertEquals(0, seen)
        idleFor(1_000)
        assertEquals(1, seen)
    }

    @Test fun reusingTheViewForAnotherCardShowsOnlyThatCard() {
        val view = view(withButton)
        view.translationX = 40f
        view.alpha = 0.4f
        view.setItem(item(card("next")))
        assertEquals(listOf("Card next"), view.texts())
        assertEquals(0f, view.translationX, 0f)
        assertEquals(1f, view.alpha, 0f)
    }

    @Test fun aBoundCardGivenAnotherItemActsOnTheItemItShows() {
        val acted = ArrayList<String>()
        val view = ContentCardView(activity)
        view.bind(item(card("first", tapAction = SHOP)), { shown, _ -> acted.add("tap ${shown.id}") }, { acted.add("dismiss ${it.id}") }, { acted.add("seen ${it.id}") })
        view.setItem(item(card("second", tapAction = SHOP)))
        activity.setContentView(view)
        idle()
        view.performClick()
        val node = AccessibilityNodeInfo.obtain()
        view.onInitializeAccessibilityNodeInfo(node)
        view.performAccessibilityAction(node.actionList.single { it.label == "Dismiss" }.id, null)
        assertEquals(listOf("tap second", "dismiss second"), acted)
    }

    @Test fun aCardSwipedAwayAndGivenAnotherItemAtOnceDismissesTheOneThatWasSwiped() {
        val acted = ArrayList<String>()
        val view = ContentCardView(activity)
        view.bind(item(card("first")), { _, _ -> }, { acted.add("dismiss ${it.id}") }, { })
        activity.setContentView(view)
        idle()
        fun touch(action: Int, x: Float) = MotionEvent.obtain(0, 0, action, x, 10f, 0).also { view.onTouchEvent(it); it.recycle() }
        touch(MotionEvent.ACTION_DOWN, 700f)
        touch(MotionEvent.ACTION_MOVE, 100f)
        touch(MotionEvent.ACTION_UP, 100f)
        view.setItem(item(card("second")))
        idleFor(1_000)
        assertEquals(listOf("dismiss first"), acted)
        assertEquals(0f, view.translationX, 0f)
        assertEquals(1f, view.alpha, 0f)
    }

    @Test fun settingTheSameItemAgainLeavesTheCardAndASwipeInProgressAlone() {
        val shown = item(withButton)
        val view = ContentCardView(activity).apply { setItem(shown) }
        val button = view.tagged("tranthor.button.primary")
        view.translationX = 40f
        view.setItem(shown)
        assertEquals(40f, view.translationX, 0f)
        assertTrue(button === view.tagged("tranthor.button.primary"))
    }
}
