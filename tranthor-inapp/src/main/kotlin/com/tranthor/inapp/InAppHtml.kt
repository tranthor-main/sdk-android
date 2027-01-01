package com.tranthor.inapp

import com.tranthor.sdk.JsonValue

/** What the bridge says happened. */
internal sealed class InAppHtmlEvent {
    object Close : InAppHtmlEvent()

    /** A marked button, a link, or a link on a button. */
    data class Tap(val buttonId: String?, val link: String?) : InAppHtmlEvent()

    /**
     * What the bridge measured. [hasClose] says whether the message has a close control a finger can reach now, so
     * the SDK's own is not needed. [top] and [bottom] are the colors at its
     * edges, to carry on behind the system bars.
     */
    data class Layout(val hasClose: Boolean, val top: Int?, val bottom: Int?) : InAppHtmlEvent()
}

/**
 * An HTML message: the document it is drawn in, and what a tap in it means. The server has already cleaned the HTML.
 * The page's policy runs one script only, the SDK's bridge, by its hash: nothing the message brings can run.
 */
internal object InAppHtml {
    /** HTML longer than this is not drawn: the server caps a message far below it. */
    const val MAXIMUM_LENGTH = 256 * 1024
    const val BRIDGE_NAME = "tranthorBridge"
    private val host = Regex("[A-Za-z0-9]([A-Za-z0-9.-]*[A-Za-z0-9])?(:[0-9]{1,5})?")
    private val rgb = Regex("rgb\\((\\d{1,3}), ?(\\d{1,3}), ?(\\d{1,3})\\)")

    fun canDraw(html: String?): Boolean = !html.isNullOrEmpty() && html.length <= MAXIMUM_LENGTH

    /**
     * The whole document. It connects nowhere; images and fonts load only from [allowedHosts], or from any `https` host
     * when that is null, and a stylesheet only from a host the app named.
     */
    fun document(html: String, allowedHosts: List<String>?): String {
        val listed = allowedHosts.orEmpty().filter { host.matches(it) }.joinToString(" ") { "https://$it" }
        val sources = if (allowedHosts == null) "https:" else listed.ifEmpty { "'none'" }
        val policy = listOf("default-src 'none'", "script-src 'sha256-$BRIDGE_HASH'",
            "style-src 'unsafe-inline'" + if (listed.isEmpty()) "" else " $listed", "img-src $sources", "font-src $sources",
            "connect-src 'none'", "frame-src 'none'", "form-action 'none'", "base-uri 'none'").joinToString("; ")
        return "<!DOCTYPE html><html><head><meta charset=\"utf-8\">" +
            "<meta http-equiv=\"Content-Security-Policy\" content=\"$policy\">" +
            "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1, maximum-scale=1\">" +
            "<style>html,body{margin:0;min-height:100%;font-family:-apple-system,system-ui,sans-serif}</style>" +
            "<script>$BRIDGE</script></head><body>$html</body></html>"
    }

    /**
     * Reads what the bridge posted; null when it means nothing. A link the message names goes first, and is counted for
     * its button only when that button goes somewhere too: one that just closes would count the tap as a dismissal. A
     * marked button without a link does what that button does.
     */
    fun event(message: String, buttons: List<InAppButton>): InAppHtmlEvent? {
        val value = try { JsonValue.parse(message) } catch (_: Exception) { return null }
        return when (value["action"]?.stringValue) {
            "close" -> InAppHtmlEvent.Close
            "layout" -> InAppHtmlEvent.Layout(value["hasClose"]?.booleanValue == true, color(value["top"]?.stringValue), color(value["bottom"]?.stringValue))
            "tap" -> {
                val button = value["button"]?.stringValue?.let { id -> buttons.firstOrNull { it.id == id } }
                val link = value["link"]?.stringValue?.takeIf(InAppLinks::isSafe)
                when {
                    link != null -> InAppHtmlEvent.Tap(button?.takeIf { it.action is InAppAction.Url }?.id, link)
                    button != null -> InAppHtmlEvent.Tap(button.id, null)
                    else -> null
                }
            }
            else -> null
        }
    }

    /** `rgb(1, 2, 3)`, as a computed style writes an opaque color. */
    fun color(value: String?): Int? {
        val parts = value?.let(rgb::matchEntire)?.groupValues?.drop(1)?.map(String::toInt) ?: return null
        if (parts.any { it > 255 }) return null
        return (0xFF shl 24) or (parts[0] shl 16) or (parts[1] shl 8) or parts[2]
    }

    /**
     * Listens for taps on what the server marked, and on links, which never navigate by themselves. It keeps
     * measuring the message while it is open, and tells what changed: a close control can come, go or be covered.
     */
    val BRIDGE = """
(function () {
  var post = function (message) { window.tranthorBridge.post(JSON.stringify(message)); };
  document.addEventListener("click", function (event) {
    var start = event.target && event.target.closest ? event.target : null;
    if (!start) return;
    var closer = start.closest('[data-tr-action="close"]');
    var button = start.closest("[data-tr-button]");
    var link = start.closest("[href]");
    if (!closer && !button && !link) return;
    event.preventDefault();
    event.stopPropagation();
    if (closer) return post({ action: "close" });
    var message = { action: "tap" };
    if (button) message.button = button.getAttribute("data-tr-button");
    if (link) message.link = link.getAttribute("href");
    post(message);
  }, true);
  function colorAt(x, y) {
    var color = null;
    for (var el = document.elementFromPoint(x, y); el; el = el.parentElement) {
      var style = getComputedStyle(el);
      if (Number(style.opacity) < 1) return null;
      if (color || style.backgroundColor === "rgba(0, 0, 0, 0)" && style.backgroundImage === "none") continue;
      if (style.backgroundImage !== "none" || !/^rgb\(/.test(style.backgroundColor)) return null;
      color = style.backgroundColor;
    }
    return color;
  }
  function reachable(el) {
    var box = el.getBoundingClientRect();
    if (el.disabled || box.width < 16 || box.height < 16) return false;
    var x = box.left + box.width / 2, y = box.top + box.height / 2;
    if (x < 0 || y < 0 || x > innerWidth || y > innerHeight) return false;
    for (var up = el; up; up = up.parentElement) if (Number(getComputedStyle(up).opacity) < 0.1) return false;
    var hit = document.elementFromPoint(x, y);
    return Boolean(hit) && el.contains(hit);
  }
  var last = "";
  function measure() {
    var middle = innerWidth / 2;
    var message = {
      action: "layout",
      hasClose: Array.prototype.some.call(document.querySelectorAll('[data-tr-action="close"]'), reachable),
      top: colorAt(middle, 1),
      bottom: colorAt(middle, innerHeight - 2)
    };
    var now = JSON.stringify(message);
    if (now !== last) post(message);
    last = now;
  }
  document.addEventListener("DOMContentLoaded", measure);
  window.addEventListener("load", measure);
  window.addEventListener("resize", measure);
  setInterval(measure, 400);
})();
"""

    /** SHA-256 of [BRIDGE] in base64, as the policy names it. A test keeps the two together. */
    const val BRIDGE_HASH = "27xbfRbvxvY+XuapWkr8cjeZ2b7xY3L7ScPQJUDRoEE="
}
