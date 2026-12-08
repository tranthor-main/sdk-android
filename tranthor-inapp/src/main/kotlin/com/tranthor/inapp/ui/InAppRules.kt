package com.tranthor.inapp.ui

import com.tranthor.inapp.InAppModalStyle
import java.net.URI

internal enum class ModalLayout { SHEET, DIALOG }

/** A tablet always gets a dialog; a phone gets a sheet unless a dialog was asked for. */
internal fun modalLayout(style: InAppModalStyle, smallestWidthDp: Int): ModalLayout =
    if (smallestWidthDp >= 600 || style == InAppModalStyle.DIALOG) ModalLayout.DIALOG else ModalLayout.SHEET

/** Text follows the font scale up to 1.4×; beyond that the body scrolls. */
internal fun textScale(fontScale: Float): Float = fontScale.coerceAtMost(1.4f)

/** Never while a screen reader runs. */
internal fun bannerAutoDismissMillis(seconds: Double?, screenReader: Boolean): Long? =
    if (seconds == null || screenReader) null else (seconds * 1000).toLong()

internal fun reducesMotion(animatorDurationScale: Float): Boolean = animatorDurationScale == 0f

internal fun imageUrlAllowed(url: String, allowedHosts: List<String>?): Boolean {
    val uri = try { URI(url) } catch (_: Exception) { return false }
    if (!"https".equals(uri.scheme, ignoreCase = true) || uri.rawUserInfo != null) return false
    val host = uri.host ?: return false
    return allowedHosts == null || allowedHosts.any { it.equals(host, ignoreCase = true) }
}

/** A card is seen once it has been at least half visible for a second without a break. */
internal class SeenTimer {
    private var since: Long? = null
    var isDone: Boolean = false
        private set

    /** The card left the screen: the second starts again. */
    fun interrupt() {
        since = null
    }

    /** True the one time the card becomes seen. */
    fun update(visibleFraction: Float, nowMs: Long): Boolean {
        if (isDone) return false
        if (visibleFraction < 0.5f) { since = null; return false }
        val start = since ?: nowMs.also { since = it }
        if (nowMs - start < 1_000) return false
        isDone = true
        return true
    }
}
