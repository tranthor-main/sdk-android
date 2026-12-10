package com.tranthor.sdk.conformance

import com.tranthor.sdk.JsonValue
import java.time.Instant

/** What the SDK serves now, by item id. */
internal class InAppLists(val messages: List<String>, val cards: List<String>, val unreadCount: Int)

internal class Displayed(val id: String, val atMs: Double)

/**
 * The in-app half of an adapter (suite 1.7.0): drives the SDK's own in-app client against the mock. It starts as the
 * SDK's own visitor and not in the foreground, so nothing is fetched or sent unless a step asks for it; a scenario with
 * `config.inApp.foreground` relies on the SDK's own fetching and report timers instead.
 */
internal interface InAppDriver {
    /** The links the SDK opened itself. */
    val opened: List<String>
    /** The messages the SDK drew, with the time each was drawn. */
    val displayed: List<Displayed>
    suspend fun refresh()
    suspend fun flush()
    suspend fun report(itemId: String, type: String, buttonId: String?, reason: String?)
    suspend fun tap(itemId: String, buttonId: String?)
    suspend fun lists(): InAppLists
    suspend fun close()
}

/** A report as the server hears it, keyed by item and type: sent again, it must be the same report. */
internal data class SentReport(val eventId: String, val at: String)

internal fun isIso8601(text: String): Boolean {
    if (!Regex("^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(\\.[0-9]+)?Z$").matches(text)) return false
    return runCatching { Instant.parse(text) }.isSuccess
}

/** Checks one recorded in-app request against the rules every scenario shares. */
internal fun checkInAppRequest(request: J, writeKey: String, platform: String, tokens: Map<String, String>, sent: MutableMap<String, SentReport>) {
    val label = "in-app request ${request["index"]?.numberValue?.toInt() ?: -1}"
    val route = request["route"]?.stringValue ?: ""
    require(request["method"]?.stringValue == "POST", "$label: method")
    require(request["path"]?.stringValue == "/api/public/apps/in-app/$route", "$label: path")
    require(request["headers"]?.get("authorization")?.stringValue == writeKey, "$label: authorization")
    val media = request["headers"]?.get("content-type")?.stringValue?.split(';')?.first()?.trim()?.lowercase()
    require(media == "application/json", "$label: content-type")
    val body = request["body"]
    require(body?.objectValue != null, "$label: body")
    require(body?.get("platform")?.stringValue == platform, "$label: platform ${body?.get("platform")}, expected $platform")
    val ids = listOf("userId", "anonymousId").filter { body?.get(it) != null }
    require(ids.size == 1 && !body?.get(ids[0])?.stringValue.isNullOrEmpty(), "$label: exactly one of userId and anonymousId")
    require((request["headers"]?.get("x-tranthor-identity-token") != null) == (ids.firstOrNull() == "userId"),
        "$label: a signed-in customer, and only one, needs a token")
    val text = body!!.toJson()
    for (token in tokens.values) require(!text.contains(token), "$label: an identity token is inside the body")
    require(!text.contains("pushPermission"), "$label: pushPermission is not sent")
    if (route != "events") return
    val events = body["events"]?.arrayValue
    require(events != null && events.isNotEmpty() && events.size <= 100, "$label: 1 to 100 events")
    for (event in events!!) {
        val eventId = event["eventId"]?.stringValue
        require(!eventId.isNullOrEmpty(), "$label: eventId")
        val at = event["at"]?.stringValue
        require(at != null && isIso8601(at), "$label: at")
        val itemId = event["itemId"]?.stringValue
        val type = event["type"]?.stringValue
        require(!itemId.isNullOrEmpty() && !type.isNullOrEmpty(), "$label: itemId/type")
        val key = "$itemId $type"
        val report = SentReport(eventId!!, at!!)
        val earlier = sent[key]
        if (earlier != null) require(earlier == report, "$label: $key sent again is the same report")
        else {
            require(sent.values.none { it.eventId == eventId }, "$label: distinct reports need distinct eventIds")
            sent[key] = report
        }
    }
}

private fun reportOf(event: J): J =
    JsonValue.ObjectValue(linkedMapOf<String, J>().also { map -> for (key in listOf("itemId", "type", "buttonId", "reason")) event[key]?.let { map[key] = it } })

private fun matchInApp(request: J, expected: J, tokens: Map<String, String>) {
    require(request["route"] == expected["route"], "route ${request["route"]}, expected ${expected["route"]}")
    for ((key, value) in expected["body"]?.objectValue ?: emptyMap()) {
        require(request["body"]?.get(key) == value, "body.$key: expected $value, got ${request["body"]?.get(key)}")
    }
    for ((name, value) in expected["headers"]?.objectValue ?: emptyMap()) {
        require(request["headers"]?.get(name) == value, "headers.$name")
    }
    expected["identityToken"]?.stringValue?.let { ref ->
        val token = tokens[ref] ?: throw CheckFailure("token $ref was never minted")
        require(request["headers"]?.get("x-tranthor-identity-token")?.stringValue == token, "identity token $ref")
    }
    expected["events"]?.arrayValue?.let { events ->
        val actual = (request["body"]?.get("events")?.arrayValue ?: emptyList()).map(::reportOf)
        require(actual == events.map(::reportOf), "events $actual, expected ${events.map(::reportOf)}")
    }
}

/** Checks one `assertInApp`: the recorded requests, then what the SDK serves, opened and drew. */
internal suspend fun verifyInApp(
    expect: J, requests: List<J>, driver: InAppDriver, writeKey: String, platform: String,
    tokens: Map<String, String>, providerCalls: List<String>,
) {
    val expectedRequests = expect["requests"]?.arrayValue ?: emptyList()
    val routes = requests.joinToString(",") { it["route"]?.stringValue ?: "?" }
    require(requests.size == expectedRequests.size, "in-app request count ${requests.size} (got $routes), expected ${expectedRequests.size}")
    val sent = HashMap<String, SentReport>()
    for (request in requests) checkInAppRequest(request, writeKey, platform, tokens, sent)
    if (expect["unordered"]?.booleanValue == true) {
        val left = requests.toMutableList()
        for (expected in expectedRequests) {
            val at = left.indexOfFirst { it["route"] == expected["route"] }
            require(at >= 0, "no ${expected["route"]?.stringValue} request")
            matchInApp(left.removeAt(at), expected, tokens)
        }
    } else {
        requests.zip(expectedRequests).forEach { (request, expected) -> matchInApp(request, expected, tokens) }
    }
    // Reading the lists may make a client read the feed if it is stale, so only a scenario that asks for them does.
    if (listOf("messages", "cards", "unreadCount").any { expect[it] != null }) {
        val lists = driver.lists()
        expect["messages"]?.arrayValue?.let { require(lists.messages.map(::str) == it, "messages ${lists.messages}") }
        expect["cards"]?.arrayValue?.let { require(lists.cards.map(::str) == it, "cards ${lists.cards}") }
        expect["unreadCount"]?.numberValue?.let { require(lists.unreadCount.toDouble() == it, "unreadCount ${lists.unreadCount}") }
    }
    expect["opened"]?.arrayValue?.let { require(driver.opened.map(::str) == it, "opened links ${driver.opened}") }
    expect["displayed"]?.arrayValue?.let { require(driver.displayed.map { entry -> str(entry.id) } == it, "displayed ${driver.displayed.map { entry -> entry.id }}") }
    expect["displayGapMinMs"]?.numberValue?.let { gap ->
        val shown = driver.displayed
        for (index in 1 until shown.size) {
            val delta = shown[index].atMs - shown[index - 1].atMs
            require(delta >= gap, "display gap ${delta}ms under ${gap}ms")
        }
    }
    expect["providerCalls"]?.arrayValue?.let { require(providerCalls.map(::str) == it, "identity provider calls $providerCalls") }
}
