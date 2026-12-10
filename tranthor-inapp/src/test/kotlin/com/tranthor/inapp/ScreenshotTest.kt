package com.tranthor.inapp

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.activity.ComponentActivity
import com.tranthor.inapp.ui.ContentCardView
import com.tranthor.inapp.ui.InAppImageSource
import com.tranthor.inapp.ui.InAppOverlayPresenter
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * What each format looks like, compared with the images in `src/test/screenshots`. Run with
 * `-Ptranthor.screenshots=verify`, or `=record` after an intended change. Recorded on macOS.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class ScreenshotTest {
    private val mode: String? = System.getProperty("tranthor.screenshots")

    private val theme = """"theme":{"background":"#FFFDF7","text":"#1F2937","buttonBackground":"#0F766E","buttonText":"#FFFFFF","secondaryButtonText":"#0F766E","cornerRadius":16}"""
    private val dark = """"theme":{"background":"#111827","text":"#F9FAFB","buttonBackground":"#FBBF24","buttonText":"#111827","secondaryButtonText":"#FBBF24","cornerRadius":16}"""
    private var darkColors = false
    private fun themed(json: String) = json.replace("\"theme\":{}", if (darkColors) dark else theme)
        .replace(Regex("\"title\":\"[^\"]*\",\"body\":\"Body\""), "\"title\":\"Your first order ships free\",\"body\":\"This week only, on everything in the summer collection.\"")

    private fun screen(): ComponentActivity {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContentView(FrameLayout(activity).apply { setBackgroundColor(Color.rgb(226, 232, 240)) })
        idle()
        return activity
    }

    private fun message(json: String, name: String) {
        assumeTrue(mode != null)
        val activity = screen()
        val activities = FakeActivities().apply { resume(activity) }
        val presenter = InAppOverlayPresenter(activities, InAppImageSource { null }, { true }, { false })
        val job = CoroutineScope(Dispatchers.Main).launch { presenter.present(item(themed(json)), RecordingEvents()) }
        idle()
        idleFor(2_000)
        capture(activity.window.decorView, name)
        presenter.dismiss()
        job.cancel()
    }

    private fun capture(view: View, name: String) {
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        val golden = File("src/test/screenshots/$name.png")
        if (mode == "record") {
            golden.parentFile!!.mkdirs()
            golden.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            return
        }
        val expected = BitmapFactory.decodeFile(golden.path)
        assertTrue("no recorded image $golden", expected != null)
        var different = 0
        if (expected!!.width == bitmap.width && expected.height == bitmap.height) {
            val a = IntArray(bitmap.width * bitmap.height).also { bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height) }
            val b = IntArray(a.size).also { expected.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height) }
            for (i in a.indices) if (a[i] != b[i]) different++
        } else {
            different = Int.MAX_VALUE
        }
        if (different > bitmap.width * bitmap.height / 200) {
            File("build/screenshots").mkdirs()
            File("build/screenshots/$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        assertTrue("$name differs in $different pixels; see build/screenshots/$name.png", different <= bitmap.width * bitmap.height / 200)
    }

    @Test fun modalSheet() = message(message("a"), "modal-sheet")

    @Test fun modalDialogAtTheLargestTextSize() {
        RuntimeEnvironment.setFontScale(2f)
        message(message("a", extra = ""","modal":{"presentation":"dialog"}"""), "modal-dialog-large-text")
    }

    @Test fun bannerTop() = message(message("a", format = "banner"), "banner-top")

    @Test fun fullScreen() = message(message("a", format = "fullscreen"), "fullscreen")

    private fun darkAndLarge() {
        darkColors = true
        RuntimeEnvironment.setFontScale(1.4f)
    }

    @Test fun modalSheetDarkLargeText() { darkAndLarge(); message(message("a"), "modal-sheet-dark-large-text") }

    @Test fun bannerDarkLargeText() { darkAndLarge(); message(message("a", format = "banner"), "banner-dark-large-text") }

    @Test fun fullScreenDarkLargeText() { darkAndLarge(); message(message("a", format = "fullscreen"), "fullscreen-dark-large-text") }

    @Test fun contentCardsDarkLargeText() { darkAndLarge(); cards("content-cards-dark-large-text") }

    @Test fun contentCards() = cards("content-cards")

    private fun cards(name: String) {
        assumeTrue(mode != null)
        val activity = screen()
        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 32, 32, 32)
            setBackgroundColor(Color.rgb(226, 232, 240))
        }
        val first = themed(card("a")).replace("\"title\":\"Card a\"", "\"title\":\"20% off this weekend\",\"body\":\"Use the code at checkout.\",\"buttons\":$BUTTONS")
        val second = themed(card("b", read = true)).replace("\"title\":\"Card b\"", "\"title\":\"Your order has shipped\",\"body\":\"It arrives on Thursday.\"")
        for (json in listOf(first, second)) {
            column.addView(ContentCardView(activity).apply { setItem(item(json)) },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = 24 })
        }
        activity.setContentView(column)
        idle()
        capture(column, name)
    }
}
