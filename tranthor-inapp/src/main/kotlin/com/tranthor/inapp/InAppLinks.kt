package com.tranthor.inapp

/** Which links the SDK may open, and which images it may load. */
internal object InAppLinks {
    // Schemes that can run code, read local content, start arbitrary components or leave TLS.
    private val refused = setOf("javascript", "data", "file", "http", "intent", "android-app", "content", "vbscript", "blob", "about")
    private val scheme = Regex("^([A-Za-z][A-Za-z0-9+.-]*)://")
    private val hostOnly = Regex("^https://[^/?#]+$", RegexOption.IGNORE_CASE)

    /** `https://` or an app scheme such as `shop://`. */
    fun isSafe(url: String): Boolean {
        // A URL parser strips tabs and newlines, so "java\tscript:" would pass a naive check and still run.
        if (url.any { it.isWhitespace() || it.code <= 0x20 || it.code in 0x7F..0x9F }) return false
        val name = scheme.find(url)?.groupValues?.get(1) ?: return false
        return name.lowercase() !in refused
    }

    /**
     * Whether the SDK itself may open the link: safe, and starting with a prefix the app allowed. A prefix that is only
     * a host, such as `https://shop.example.com`, does not allow `https://shop.example.com.evil.com`.
     */
    fun canOpen(url: String, allowedPrefixes: List<String>): Boolean {
        if (!isSafe(url)) return false
        return allowedPrefixes.any { prefix ->
            when {
                prefix.isEmpty() || !url.startsWith(prefix) -> false
                !hostOnly.matches(prefix) -> true
                else -> url.length == prefix.length || url[prefix.length] in "/?#"
            }
        }
    }

    /**
     * The one rule for an image address: safe, `https`, with a host and no user name, and from a host the app allowed
     * (null allows any). Parsing, the loader and every redirect the loader follows ask here.
     */
    fun isImage(url: String, allowedHosts: List<String>?): Boolean {
        if (!isSafe(url)) return false
        val uri = try { java.net.URI(url) } catch (_: Exception) { return false }
        if (!"https".equals(uri.scheme, ignoreCase = true) || uri.rawUserInfo != null) return false
        val host = uri.host ?: return false
        return allowedHosts == null || allowedHosts.any { it.equals(host, ignoreCase = true) }
    }
}
