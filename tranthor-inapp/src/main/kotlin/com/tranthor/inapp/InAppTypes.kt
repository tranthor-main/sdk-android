package com.tranthor.inapp

/** Whether the app dealt with a tap itself. */
public enum class InAppActionResult { HANDLED, NOT_HANDLED }

/**
 * Settings for [TranthorInApp]. Every option has a default. The host, write key, app ID and identity tokens are the
 * SDK's own: a signed-in customer's feed always needs a token, from `identityTokenProvider` or
 * `identify(identityToken = …)`.
 */
public class InAppConfiguration(
    /** False fetches and shows nothing. */
    public val enabled: Boolean = true,
    /** True shows messages by itself, one at a time. False is manual mode: your app draws and reports them. */
    public val autoDisplay: Boolean = true,
    /** The pause after a message closes before the next one is shown. */
    public val minimumIntervalSeconds: Double = 30.0,
    /** How often the feed is read in the foreground; at least 30, and the server's own interval wins when longer. */
    public val pollIntervalSeconds: Double = 60.0,
    /** Return false to leave a message pending; it is offered again after the next fetch. Main thread. */
    public val shouldShow: ((InAppItem) -> Boolean)? = null,
    /**
     * Called first for every tap that goes somewhere: a button with a link, or an item with a tap link. Return HANDLED
     * when your app did what it asks. A button that only closes is not passed here. Main thread.
     */
    public val onAction: ((InAppAction, InAppItem) -> InAppActionResult)? = null,
    /**
     * Links the SDK may open itself when [onAction] is absent or answers NOT_HANDLED, such as `shop://` or
     * `https://shop.example.com/`. Empty by default, so nothing opens until you list it.
     */
    public val allowedLinkPrefixes: List<String> = emptyList(),
    /** Hosts images may be loaded from; null allows any `https` host. */
    public val allowedImageHosts: List<String>? = null,
)

/** What happened to an item. */
public enum class InAppReportType(internal val wire: String) {
    SHOWN("shown"), CLICKED("clicked"), DISMISSED("dismissed"), READ("read")
}

/** How an item was closed without a click. */
public enum class InAppDismissReason(internal val wire: String) {
    CLOSE_BUTTON("close_button"), SWIPE("swipe"), BACK("back"), SCRIM("scrim"), AUTO("auto"), APP("app")
}

/** What is waiting for the current customer. */
public class InAppSnapshot internal constructor(
    /** Messages not yet shown, in the order the server wants them. */
    public val messages: List<InAppItem>,
    /** Open cards: pinned first, then newest. */
    public val cards: List<InAppItem>,
) {
    /** Cards not marked read, for a badge. */
    public val unreadCount: Int get() = cards.count { !it.read }

    override fun equals(other: Any?): Boolean = other is InAppSnapshot && other.messages == messages && other.cards == cards
    override fun hashCode(): Int = messages.hashCode() * 31 + cards.hashCode()
    override fun toString(): String = "InAppSnapshot(messages=${messages.size}, cards=${cards.size}, unread=$unreadCount)"

    internal companion object {
        val EMPTY = InAppSnapshot(emptyList(), emptyList())
    }
}

/** Why a feed request was not made, or why its answer was thrown away. */
public enum class InAppSkipReason { DISABLED, OPTED_OUT, IDENTITY_TOKEN_MISSING, BACKING_OFF, CUSTOMER_CHANGED }

/** How a request for the feed went. */
public sealed class InAppRefreshResult {
    /** New items arrived. */
    public object Updated : InAppRefreshResult() { override fun toString(): String = "Updated" }
    /** The server said nothing changed. */
    public object Unchanged : InAppRefreshResult() { override fun toString(): String = "Unchanged" }
    /** No request was made, or, for [InAppSkipReason.CUSTOMER_CHANGED], its answer was thrown away. */
    public class Skipped internal constructor(public val reason: InAppSkipReason) : InAppRefreshResult() {
        override fun equals(other: Any?): Boolean = other is Skipped && other.reason == reason
        override fun hashCode(): Int = reason.hashCode()
        override fun toString(): String = "Skipped(reason=$reason)"
    }
    /** The request failed. [status] is null when there was no response; [code] is the server's error code. */
    public class Failed internal constructor(public val status: Int?, public val code: String?) : InAppRefreshResult() {
        override fun equals(other: Any?): Boolean = other is Failed && other.status == status && other.code == code
        override fun hashCode(): Int = (status ?: 0) * 31 + (code?.hashCode() ?: 0)
        override fun toString(): String = "Failed(status=$status, code=$code)"
    }
}
