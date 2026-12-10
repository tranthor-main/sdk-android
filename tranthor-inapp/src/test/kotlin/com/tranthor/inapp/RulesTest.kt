package com.tranthor.inapp

import com.tranthor.inapp.ui.ModalLayout
import com.tranthor.inapp.ui.SeenTimer
import com.tranthor.inapp.ui.bannerAutoDismissMillis
import com.tranthor.inapp.ui.modalLayout
import com.tranthor.inapp.ui.reducesMotion
import com.tranthor.inapp.ui.textScale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RulesTest {
    @Test fun aModalIsASheetOnAPhoneUnlessADialogIsAskedForAndAlwaysADialogOnATablet() {
        assertEquals(ModalLayout.SHEET, modalLayout(InAppModalStyle.AUTO, smallestWidthDp = 411))
        assertEquals(ModalLayout.SHEET, modalLayout(InAppModalStyle.SHEET, smallestWidthDp = 411))
        assertEquals(ModalLayout.DIALOG, modalLayout(InAppModalStyle.DIALOG, smallestWidthDp = 411))
        assertEquals(ModalLayout.DIALOG, modalLayout(InAppModalStyle.SHEET, smallestWidthDp = 600))
    }

    @Test fun textGrowsWithTheFontScaleUpTo14Times() {
        assertEquals(1f, textScale(1f), 0f)
        assertEquals(1.3f, textScale(1.3f), 0f)
        assertEquals(1.4f, textScale(2f), 0f)
    }

    @Test fun aBannerClosesItselfOnlyWhenAskedToAndNeverWhileAScreenReaderRuns() {
        assertEquals(8_000L, bannerAutoDismissMillis(8.0, screenReader = false))
        assertNull(bannerAutoDismissMillis(8.0, screenReader = true))
        assertNull(bannerAutoDismissMillis(null, screenReader = false))
    }

    @Test fun motionIsReducedWhenAnimationsAreOff() {
        assertTrue(reducesMotion(0f))
        assertFalse(reducesMotion(1f))
    }

    @Test fun aCardIsSeenAfterBeingHalfVisibleForOneSecondWithoutABreak() {
        val timer = SeenTimer()
        assertFalse(timer.update(visibleFraction = 0.6f, nowMs = 0))
        assertFalse(timer.update(0.6f, 999))
        assertFalse(timer.update(0.4f, 1_000))
        assertFalse(timer.update(1f, 1_100))
        assertFalse(timer.update(1f, 2_099))
        assertTrue(timer.update(0.5f, 2_100))
        // Once only.
        assertFalse(timer.update(1f, 9_000))
    }

    @Test fun imagesLoadOverHttpsFromAllowedHostsOnly() {
        assertTrue(InAppLinks.isImage("https://cdn.example.com/a.png", null))
        assertFalse(InAppLinks.isImage("http://cdn.example.com/a.png", null))
        assertFalse(InAppLinks.isImage("file:///a.png", null))
        assertTrue(InAppLinks.isImage("https://CDN.example.com/a.png", listOf("cdn.example.com")))
        assertFalse(InAppLinks.isImage("https://evil.com/a.png", listOf("cdn.example.com")))
        assertFalse(InAppLinks.isImage("https://cdn.example.com@evil.com/a.png", listOf("cdn.example.com")))
        assertFalse(InAppLinks.isImage("https://evil.com/a.png", emptyList()))
        assertFalse(InAppLinks.isImage("https://user@cdn.example.com/a.png", null))
        assertFalse(InAppLinks.isImage("https://cdn.example.com/a b.png", null))
        assertFalse(InAppLinks.isImage("https:///a.png", null))
    }
}
