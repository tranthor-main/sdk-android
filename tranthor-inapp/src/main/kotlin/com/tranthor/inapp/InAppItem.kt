package com.tranthor.inapp

/** A message interrupts and is drawn over the app; a card lives in a list the app owns. */
public enum class InAppKind { MESSAGE, CARD }

/**
 * How a message is drawn. [HTML] is the workspace's own HTML, over the whole screen: only the SDK's ready-made display
 * draws it, so in manual mode the server is not asked for it.
 */
public enum class InAppFormat { MODAL, BANNER, FULLSCREEN, HTML }

/** How a modal is presented on a phone; on a tablet it is always a dialog. */
public enum class InAppModalStyle { AUTO, SHEET, DIALOG }

public enum class InAppBannerPosition { TOP, BOTTOM }

public enum class InAppImagePlacement { ABOVE, BEHIND }

/** What a button or a tap does. */
public sealed class InAppAction {
    /** Open a link, if the app handles it or allows its prefix. */
    public class Url internal constructor(public val url: String) : InAppAction() {
        override fun equals(other: Any?): Boolean = other is Url && other.url == url
        override fun hashCode(): Int = url.hashCode()
        /** Never includes the link. */
        override fun toString(): String = "Url"
    }

    /** Close the item. */
    public object Dismiss : InAppAction() {
        override fun toString(): String = "Dismiss"
    }
}

/** A button of a message or card; [id] is what the server sent, `primary` or `secondary` today. */
public class InAppButton internal constructor(
    public val id: String,
    public val label: String,
    public val action: InAppAction,
)

/** The image of an item. [url] is always `https`; an empty [alt] hides the image from assistive technology. */
public class InAppImage internal constructor(
    public val url: String,
    public val alt: String,
    public val placement: InAppImagePlacement,
    /** The app's `allowedImageHosts`, which every view drawing this image keeps to. */
    internal val allowedHosts: List<String>?,
)

public class InAppBanner internal constructor(
    public val position: InAppBannerPosition,
    /** Seconds until it closes itself (5 at least), or null to stay. */
    public val autoDismissSeconds: Double?,
)

/** The text, image and actions of an item. Text is plain text: draw it as text, never as markup. */
public class InAppContent internal constructor(
    public val title: String?,
    public val body: String?,
    public val image: InAppImage?,
    /** Up to two buttons; the first is filled. */
    public val buttons: List<InAppButton>,
    /**
     * The link of a tap on the item itself, as the server sent it and not checked. The SDK opens it only if it is safe
     * and under one of the app's allowed prefixes; an app that opens it itself checks it likewise.
     */
    public val tapAction: String?,
    /** The template's data entries, handed to the app untouched. */
    public val data: Map<String, String>,
    public val modalStyle: InAppModalStyle,
    public val banner: InAppBanner?,
    /** A card's category. */
    public val category: String?,
    /** The HTML of an [InAppFormat.HTML] message, cleaned by the server; null for every other item. */
    internal val html: String?,
)

/** The brand tokens of an item. A token the server did not send, or sent unreadably, is null. Colors are `#RGB` or `#RRGGBB`. */
public class InAppTheme internal constructor(
    public val background: String?,
    public val text: String?,
    public val buttonBackground: String?,
    public val buttonText: String?,
    public val secondaryButtonText: String?,
    /** In dp, 0 to 48. */
    public val cornerRadius: Double?,
    /** Used only when the app has a font resource of this name. */
    public val fontFamily: String?,
)

/** One in-app message or content card, as the feed serves it. */
public class InAppItem internal constructor(
    public val id: String,
    public val kind: InAppKind,
    /** The message format; null for a card, and for a format this SDK does not know. */
    public val format: InAppFormat?,
    public val priority: Int,
    /** A pinned card comes first in the card list. */
    public val pinned: Boolean,
    /** Whether the card was marked read, here or on the server. */
    public val read: Boolean,
    /** Epoch milliseconds. */
    public val createdAt: Long,
    /** Epoch milliseconds; after this it is not shown, even from the cache. */
    public val expiresAt: Long,
    public val content: InAppContent,
    public val theme: InAppTheme,
) {
    private var readCopy: InAppItem? = null

    /** The same copy every time, so an unchanged list stays equal to itself. */
    internal fun markedRead(): InAppItem = readCopy
        ?: InAppItem(id, kind, format, priority, pinned, true, createdAt, expiresAt, content, theme).also { readCopy = it }

    /** Never includes the text of the item. */
    override fun toString(): String = "InAppItem(id=$id, kind=$kind, format=$format)"

    internal companion object
}
