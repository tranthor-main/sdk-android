package com.tranthor.inapp

import com.tranthor.sdk.JsonValue
import com.tranthor.sdk.jsonObjectOf
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** Whose feed and reports these are: a signed-in customer is their user ID, otherwise the anonymous ID. */
internal data class InAppCustomer(val userId: String?, val anonymousId: String?) {
    fun json(): Map<String, JsonValue> =
        if (userId != null) jsonObjectOf("userId" to userId) else jsonObjectOf("anonymousId" to (anonymousId ?: ""))

    override fun toString(): String = "InAppCustomer(signedIn=${userId != null})"

    companion object {
        fun of(userId: String?, anonymousId: String) = InAppCustomer(userId, anonymousId.takeIf { userId == null })

        fun read(value: JsonValue?): InAppCustomer? {
            val userId = value?.get("userId")?.stringValue
            val anonymousId = value?.get("anonymousId")?.stringValue
            return if (userId == null && anonymousId == null) null else InAppCustomer(userId, anonymousId)
        }
    }
}

/** What this device knows happened to an item, whether or not the server has heard it yet. */
internal class InAppMark(val types: Set<String>, val expiresAt: Long)

/** The last feed, kept so cards show offline, with what this device recorded about its items. */
internal class InAppCachedState(
    val customer: InAppCustomer,
    /** What the request asked for; an etag is only good for the same question. */
    var shape: String? = null,
    var etag: String? = null,
    var items: List<JsonValue> = emptyList(),
    val marks: LinkedHashMap<String, InAppMark> = LinkedHashMap(),
    /** The core's opt-out count when this was written. A different count now means an opt-out came since, so this goes. Null counts as none. */
    val optOuts: Long? = null,
)

internal class InAppReport(
    val customer: InAppCustomer,
    val eventId: String,
    val itemId: String,
    val type: String,
    val at: Long,
    val buttonId: String? = null,
    val reason: String? = null,
) {
    /** The event as the events route takes it. */
    fun wire(): JsonValue {
        val event = LinkedHashMap<String, JsonValue>()
        event["eventId"] = JsonValue.StringValue(eventId)
        event["itemId"] = JsonValue.StringValue(itemId)
        event["type"] = JsonValue.StringValue(type)
        event["at"] = JsonValue.StringValue(isoTimestamp(at))
        buttonId?.let { event["buttonId"] = JsonValue.StringValue(it) }
        reason?.let { event["reason"] = JsonValue.StringValue(it) }
        return JsonValue.ObjectValue(event)
    }
}

/** The in-app files, below the SDK's folder and apart from its queue. A write that fails leaves memory as the truth. */
internal class InAppFiles(root: File, host: String, writeKey: String) {
    // One folder for each host and write key; the key itself is not in the name.
    private val folder = File(root, "inapp-" + MessageDigest.getInstance("SHA-256")
        .digest("$host|$writeKey".toByteArray(Charsets.UTF_8)).take(8).joinToString("") { "%02x".format(it) })
    private val stateFile = File(folder, "state.json")
    private val reportsFile = File(folder, "reports.json")

    fun loadState(): InAppCachedState? {
        val root = read(stateFile) ?: return null
        val customer = InAppCustomer.read(root["customer"]) ?: return null
        val state = InAppCachedState(customer, root["shape"]?.stringValue, root["etag"]?.stringValue,
            root["items"]?.arrayValue.orEmpty(), optOuts = root["optOuts"]?.numberValue?.toLong())
        for ((id, mark) in root["marks"]?.objectValue.orEmpty()) {
            val expiresAt = mark["expiresAt"]?.numberValue ?: continue
            state.marks[id] = InAppMark(mark["types"]?.arrayValue.orEmpty().mapNotNull { it.stringValue }.toSet(), expiresAt.toLong())
        }
        return state
    }

    fun saveState(state: InAppCachedState?) {
        if (state == null) { delete(stateFile); return }
        val json = LinkedHashMap<String, JsonValue>()
        json["customer"] = JsonValue.ObjectValue(state.customer.json())
        state.shape?.let { json["shape"] = JsonValue.StringValue(it) }
        state.etag?.let { json["etag"] = JsonValue.StringValue(it) }
        state.optOuts?.let { json["optOuts"] = JsonValue.NumberValue(it.toDouble()) }
        json["items"] = JsonValue.ArrayValue(state.items)
        json["marks"] = JsonValue.of(state.marks.mapValues { (_, mark) ->
            mapOf("types" to mark.types.toList(), "expiresAt" to mark.expiresAt)
        })
        write(stateFile, JsonValue.ObjectValue(json))
    }

    /** Damaged content is dropped: it could never be sent. */
    fun loadReports(): List<InAppReport> {
        val text = readText(reportsFile) ?: return emptyList()
        val array = runCatching { JsonValue.parse(text).arrayValue }.getOrNull() ?: return emptyList()
        return array.mapNotNull { value ->
            InAppReport(
                customer = InAppCustomer.read(value["customer"]) ?: return@mapNotNull null,
                eventId = value["eventId"]?.stringValue ?: return@mapNotNull null,
                itemId = value["itemId"]?.stringValue ?: return@mapNotNull null,
                type = value["type"]?.stringValue ?: return@mapNotNull null,
                at = value["at"]?.numberValue?.toLong() ?: return@mapNotNull null,
                buttonId = value["buttonId"]?.stringValue,
                reason = value["reason"]?.stringValue,
            )
        }
    }

    fun saveReports(reports: List<InAppReport>) {
        if (reports.isEmpty()) { delete(reportsFile); return }
        write(reportsFile, JsonValue.ArrayValue(reports.map { report ->
            val json = LinkedHashMap<String, JsonValue>()
            json["customer"] = JsonValue.ObjectValue(report.customer.json())
            json["eventId"] = JsonValue.StringValue(report.eventId)
            json["itemId"] = JsonValue.StringValue(report.itemId)
            json["type"] = JsonValue.StringValue(report.type)
            json["at"] = JsonValue.NumberValue(report.at.toDouble())
            report.buttonId?.let { json["buttonId"] = JsonValue.StringValue(it) }
            report.reason?.let { json["reason"] = JsonValue.StringValue(it) }
            JsonValue.ObjectValue(json)
        }))
    }

    private fun read(file: File): JsonValue? = readText(file)?.let { runCatching { JsonValue.parse(it) }.getOrNull() }

    private fun readText(file: File): String? = try {
        if (file.isFile) file.readText() else null
    } catch (_: IOException) {
        null
    }

    /** Written beside and renamed over, so a killed process leaves the old file or the new one. */
    private fun write(file: File, value: JsonValue) {
        try {
            if (!folder.isDirectory) folder.mkdirs()
            val next = File(folder, file.name + ".tmp")
            next.writeText(value.toJson())
            if (!next.renameTo(file)) next.delete()
        } catch (_: IOException) {
        }
    }

    private fun delete(file: File) {
        file.delete()
    }
}
