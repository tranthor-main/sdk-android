package com.tranthor.inapp

import android.app.Activity
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.tranthor.inapp.ui.InAppActivities
import com.tranthor.sdk.JsonValue
import org.robolectric.Shadows.shadowOf

internal fun item(json: String): InAppItem = parseInAppItem(JsonValue.parse(json))!!

internal fun idle() = shadowOf(Looper.getMainLooper()).idle()

internal fun idleFor(millis: Long) = shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(millis))

internal fun View.all(): List<View> =
    listOf(this) + if (this is ViewGroup) (0 until childCount).flatMap { getChildAt(it).all() } else emptyList()

internal fun View.tagged(tag: String): View? = all().firstOrNull { it.tag == tag }

internal fun View.texts(): List<String> = all().filterIsInstance<TextView>().map { it.text.toString() }.filter { it.isNotEmpty() }

internal class FakeActivities : InAppActivities {
    override var resumed: Activity? = null
        private set
    private val listeners = ArrayList<(Activity?) -> Unit>()
    override fun observe(listener: (Activity?) -> Unit): AutoCloseable {
        listeners.add(listener)
        return AutoCloseable { listeners.remove(listener) }
    }
    fun resume(activity: Activity?) {
        resumed = activity
        listeners.toList().forEach { it(activity) }
    }
}

internal class RecordingEvents : InAppPresentationEvents {
    val log = ArrayList<String>()
    override fun shown() { log.add("shown") }
    override fun tapped(button: InAppButton?, link: String?) { log.add("tapped ${link ?: button?.id ?: "body"}") }
    override fun dismissed(reason: InAppDismissReason) { log.add("dismissed ${reason.wire}") }
}
