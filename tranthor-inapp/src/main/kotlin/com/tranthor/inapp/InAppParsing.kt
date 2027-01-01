package com.tranthor.inapp

import com.tranthor.sdk.JsonValue

private val COLOR = Regex("^#([0-9a-fA-F]{3}|[0-9a-fA-F]{6})$")
private val FONT = Regex("^[A-Za-z0-9_ .'-]{1,100}$")

/**
 * Reads one item of schema version 1. The server types `content` and `theme` as open objects, so everything the SDK
 * draws is narrowed here: a value of the wrong shape is left out, and an unreadable item is null.
 */
internal fun parseInAppItem(value: JsonValue, imageHosts: List<String>? = null): InAppItem? {
    if (value["v"]?.numberValue != 1.0) return null
    val id = text(value["id"]) ?: return null
    val kind = when (value["kind"]?.stringValue) {
        "message" -> InAppKind.MESSAGE
        "card" -> InAppKind.CARD
        else -> return null
    }
    val expiresAt = value["expiresAt"]?.stringValue?.let(::parseIsoMillis) ?: return null
    val priority = value["priority"]?.numberValue ?: 0.0
    val format = if (kind == InAppKind.MESSAGE) InAppFormat.entries.firstOrNull { it.name.lowercase() == value["format"]?.stringValue } else null
    return InAppItem(
        id = id,
        kind = kind,
        format = format,
        priority = if (Math.abs(priority) < 1_000_000) priority.toInt() else 0,
        pinned = value["pinned"]?.booleanValue == true,
        read = value["read"]?.booleanValue == true,
        createdAt = value["createdAt"]?.stringValue?.let(::parseIsoMillis) ?: 0L,
        expiresAt = expiresAt,
        content = parseContent(value["content"], format == InAppFormat.HTML, imageHosts),
        theme = parseTheme(value["theme"]),
    )
}

private fun text(value: JsonValue?): String? = value?.stringValue?.takeIf { it.isNotEmpty() }

/** The link of a `url` action. An unsafe one is kept so a tap on it is still reported; it is never opened. */
private fun link(action: JsonValue?): String? =
    if (action?.get("type")?.stringValue == "url") action["url"]?.stringValue else null

private fun parseContent(value: JsonValue?, isHtml: Boolean, imageHosts: List<String>?): InAppContent {
    val buttons = value?.get("buttons")?.arrayValue.orEmpty().mapNotNull { raw ->
        val id = text(raw["id"]) ?: return@mapNotNull null
        val label = text(raw["label"]) ?: return@mapNotNull null
        val action = if (raw["action"]?.get("type")?.stringValue == "dismiss") InAppAction.Dismiss
        else link(raw["action"])?.let(InAppAction::Url) ?: return@mapNotNull null
        InAppButton(id, label, action)
    }.take(2)
    val image = value?.get("image")?.let { raw ->
        val url = raw["url"]?.stringValue ?: return@let null
        if (!InAppLinks.isImage(url, null)) return@let null
        val placement = if (raw["placement"]?.stringValue == "behind") InAppImagePlacement.BEHIND else InAppImagePlacement.ABOVE
        InAppImage(url, text(raw["alt"]) ?: "", placement, imageHosts)
    }
    val banner = value?.get("banner")?.takeIf { it.objectValue != null }?.let { raw ->
        val seconds = raw["autoDismissSeconds"]?.numberValue
        InAppBanner(
            if (raw["position"]?.stringValue == "bottom") InAppBannerPosition.BOTTOM else InAppBannerPosition.TOP,
            seconds?.takeIf { it > 0 && it.isFinite() }?.coerceIn(5.0, 3600.0),
        )
    }
    val data = LinkedHashMap<String, String>()
    for ((key, entry) in value?.get("data")?.objectValue.orEmpty()) entry.stringValue?.let { data[key] = it }
    return InAppContent(
        title = text(value?.get("title")),
        body = text(value?.get("body")),
        image = image,
        buttons = buttons,
        tapAction = link(value?.get("tapAction")),
        data = data,
        modalStyle = InAppModalStyle.entries.firstOrNull { it.name.lowercase() == value?.get("modal")?.get("presentation")?.stringValue }
            ?: InAppModalStyle.AUTO,
        banner = banner,
        category = text(value?.get("card")?.get("category")),
        html = if (isHtml) text(value?.get("html")) else null,
    )
}

private fun parseTheme(value: JsonValue?): InAppTheme {
    fun color(token: String): String? = value?.get(token)?.stringValue?.takeIf { COLOR.matches(it) }
    return InAppTheme(
        background = color("background"),
        text = color("text"),
        buttonBackground = color("buttonBackground"),
        buttonText = color("buttonText"),
        secondaryButtonText = color("secondaryButtonText"),
        cornerRadius = value?.get("cornerRadius")?.numberValue?.takeIf { it.isFinite() && it >= 0 }?.coerceAtMost(48.0),
        fontFamily = value?.get("fontFamily")?.stringValue?.takeIf { FONT.matches(it) },
    )
}

private val ISO = Regex("^(\\d{4})-(\\d{2})-(\\d{2})T(\\d{2}):(\\d{2}):(\\d{2})(?:\\.(\\d{1,9}))?(Z|[+-]\\d{2}:?\\d{2})$")

/** ISO 8601 to epoch milliseconds; java.time is API 26 and minSdk is 23, so is `Math.floorDiv` (API 24): Kotlin's own are used. */
internal fun parseIsoMillis(value: String): Long? {
    val groups = ISO.matchEntire(value)?.groupValues ?: return null
    val month = groups[2].toLong()
    val day = groups[3].toLong()
    // A date or time that does not exist is refused, not carried over into the next month or day.
    val calendarYear = groups[1].toInt()
    val leap = calendarYear % 4 == 0 && (calendarYear % 100 != 0 || calendarYear % 400 == 0)
    val daysInMonth = when (month.toInt()) { 2 -> if (leap) 29 else 28; 4, 6, 9, 11 -> 30; else -> 31 }
    if (month !in 1..12 || day !in 1..daysInMonth) return null
    if (groups[4].toInt() > 23 || groups[5].toInt() > 59 || groups[6].toInt() > 59) return null
    if (groups[8] != "Z" && (groups[8].substring(1, 3).toInt() > 23 || groups[8].takeLast(2).toInt() > 59)) return null
    // Days-from-civil (Howard Hinnant).
    val year = groups[1].toLong() - if (month <= 2) 1 else 0
    val era = (year).floorDiv(400L)
    val yoe = year - era * 400
    val doy = (153 * (if (month > 2) month - 3 else month + 9) + 2) / 5 + day - 1
    val days = era * 146_097 + yoe * 365 + yoe / 4 - yoe / 100 + doy - 719_468
    val millis = groups[7].padEnd(3, '0').take(3).toLong()
    val zone = groups[8]
    val offsetMinutes = if (zone == "Z") 0 else {
        val sign = if (zone[0] == '-') -1 else 1
        sign * (zone.substring(1, 3).toInt() * 60 + zone.takeLast(2).toInt())
    }
    val seconds = days * 86_400 + groups[4].toLong() * 3600 + groups[5].toLong() * 60 + groups[6].toLong() - offsetMinutes * 60L
    return seconds * 1000 + millis
}

/** `yyyy-MM-ddTHH:mm:ss.SSSZ`. */
internal fun isoTimestamp(epochMillis: Long): String {
    val millis = (epochMillis).mod(1000L)
    val epochSeconds = (epochMillis).floorDiv(1000L)
    val secondOfDay = (epochSeconds).mod(86_400L)
    val z = (epochSeconds).floorDiv(86_400L) + 719_468
    val era = (z).floorDiv(146_097L)
    val doe = z - era * 146_097
    val yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365
    val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
    val mp = (5 * doy + 2) / 153
    val day = doy - (153 * mp + 2) / 5 + 1
    val month = if (mp < 10) mp + 3 else mp - 9
    val year = yoe + era * 400 + if (month <= 2) 1 else 0
    return String.format(java.util.Locale.ROOT, "%04d-%02d-%02dT%02d:%02d:%02d.%03dZ",
        year, month, day, secondOfDay / 3600, secondOfDay / 60 % 60, secondOfDay % 60, millis)
}
