package com.tranthor.inapp

/** How showing a message ended. */
internal enum class InAppPresentation {
    /** It was on screen and has closed. */
    CLOSED,
    /** It cannot be drawn; not offered again while the app runs. */
    SKIPPED,
    /** Something else is in the way (a system dialog, a call, no screen yet); try again shortly. */
    NOT_READY,
}

/** What the presenter tells the client about the message it draws. Safe to call from the main thread. */
internal interface InAppPresentationEvents {
    fun shown()
    /** A button, a [link] inside the message's HTML, which goes before what the button does, or the message itself when both are null. */
    fun tapped(button: InAppButton?, link: String? = null)
    fun dismissed(reason: InAppDismissReason)
}

/** Draws one message at a time. */
internal interface InAppPresenting {
    /** Whether it can draw an HTML message; the server is asked for them only then. */
    val drawsHtml: Boolean get() = false
    suspend fun present(item: InAppItem, events: InAppPresentationEvents): InAppPresentation
    /** Takes down what is on screen without reporting: the customer changed. */
    fun dismiss()
}
