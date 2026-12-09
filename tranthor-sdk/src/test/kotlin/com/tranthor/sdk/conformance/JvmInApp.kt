package com.tranthor.sdk.conformance

import com.tranthor.inapp.InAppActionResult
import com.tranthor.inapp.InAppButton
import com.tranthor.inapp.InAppClock
import com.tranthor.inapp.InAppConfiguration
import com.tranthor.inapp.InAppDismissReason
import com.tranthor.inapp.InAppItem
import com.tranthor.inapp.InAppPresentation
import com.tranthor.inapp.InAppPresentationEvents
import com.tranthor.inapp.InAppPresenting
import com.tranthor.inapp.InAppReportType
import com.tranthor.inapp.InAppRequest
import com.tranthor.inapp.InAppResponse
import com.tranthor.inapp.InAppTransport
import com.tranthor.inapp.SdkInAppHost
import com.tranthor.inapp.TranthorInApp
import com.tranthor.sdk.JsonValue
import com.tranthor.sdk.TranthorSDK
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.util.Collections
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * The adapter's own transport, as the JavaScript adapter has its own `fetch`: the JDK's HttpURLConnection loses the body of a
 * 401 that has no challenge, so on a plain JVM it would hide `identity_token_expired`. Android's HttpURLConnection is OkHttp
 * and keeps it. A plain HTTP/1.1 exchange with the loopback mock; redirects are not followed.
 */
private class JvmInAppTransport : InAppTransport {
    override suspend fun post(request: InAppRequest): InAppResponse = withContext(Dispatchers.IO) {
        val url = URL(request.url)
        Socket().use { socket ->
            socket.connect(InetSocketAddress(url.host, url.port), 5_000)
            socket.soTimeout = 5_000
            val head = StringBuilder("POST ${url.file} HTTP/1.1\r\nHost: ${url.host}:${url.port}\r\nConnection: close\r\nContent-Length: ${request.body.size}\r\n")
            for ((name, value) in request.headers) head.append("$name: $value\r\n")
            socket.getOutputStream().apply { write((head.toString() + "\r\n").toByteArray(Charsets.ISO_8859_1)); write(request.body); flush() }
            val input = socket.getInputStream()
            val headers = LinkedHashMap<String, String>()
            val status = readLine(input).split(' ').getOrNull(1)?.toIntOrNull() ?: throw java.io.IOException("No HTTP response")
            while (true) {
                val line = readLine(input)
                if (line.isEmpty()) break
                headers[line.substringBefore(':').trim().lowercase()] = line.substringAfter(':').trim()
            }
            val bytes = when {
                headers["transfer-encoding"]?.contains("chunked") == true -> readChunked(input)
                headers["content-length"] != null -> input.readNBytes(headers.getValue("content-length").toInt())
                else -> input.readBytes()
            }
            val retryAfter = headers["retry-after"]?.takeIf { text -> text.isNotEmpty() && text.all { it in '0'..'9' } }?.toDoubleOrNull()?.takeIf { it > 0 }
            InAppResponse(status, runCatching { JsonValue.parse(String(bytes, Charsets.UTF_8)) }.getOrNull(), retryAfter?.coerceAtMost(3600.0))
        }
    }

    private fun readLine(input: InputStream): String {
        val line = ByteArrayOutputStream()
        while (true) {
            val next = input.read()
            if (next < 0 || next == '\n'.code) break
            if (next != '\r'.code) line.write(next)
        }
        return String(line.toByteArray(), Charsets.ISO_8859_1)
    }

    private fun readChunked(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        while (true) {
            val size = readLine(input).substringBefore(';').trim().toInt(16)
            if (size == 0) break
            out.write(input.readNBytes(size))
            readLine(input)
        }
        return out.toByteArray()
    }
}

/** Draws nothing: records what it was asked to show, reports it shown and closes it at once. */
private class ScriptedPresenter(val displayed: MutableList<Displayed>) : InAppPresenting {
    override suspend fun present(item: InAppItem, events: InAppPresentationEvents): InAppPresentation {
        displayed.add(Displayed(item.id, now()))
        events.shown()
        return InAppPresentation.CLOSED
    }
    override fun dismiss() {}
}

/**
 * The in-app half of the JVM host adapter: the real `TranthorInApp` on the real core SDK, against the mock. The JVM has
 * no ProcessLifecycleOwner, so it is started in the foreground only when the scenario says so.
 */
internal class JvmInAppDriver private constructor(
    private val app: TranthorInApp,
    override val opened: MutableList<String>,
    override val displayed: MutableList<Displayed>,
) : InAppDriver {
    /** Every item the SDK has served, so a tap can still name one it has since consumed. */
    private val seen = LinkedHashMap<String, InAppItem>()

    override suspend fun refresh() {
        app.refresh()
        remember()
    }

    override suspend fun flush() = app.flushNow()

    override suspend fun report(itemId: String, type: String, buttonId: String?, reason: String?) {
        val kind = InAppReportType.entries.firstOrNull { it.name.equals(type, ignoreCase = true) } ?: throw CheckFailure("Unknown report type $type")
        val why = reason?.let { text -> InAppDismissReason.entries.firstOrNull { it.name.equals(text, ignoreCase = true) } ?: throw CheckFailure("Unknown dismiss reason $text") }
        app.report(itemId, kind, buttonId, why)
    }

    override suspend fun tap(itemId: String, buttonId: String?) {
        remember()
        val item = seen[itemId] ?: throw CheckFailure("inAppTap: the SDK never served $itemId")
        // A button the item does not hold does nothing.
        val button: InAppButton? = if (buttonId == null) null else item.content.buttons.firstOrNull { it.id == buttonId } ?: return
        app.tap(item, button)
    }

    override suspend fun lists(): InAppLists {
        val messages = app.fetchMessages()
        val cards = app.fetchCards()
        return InAppLists(messages.map { it.id }, cards.map { it.id }, cards.count { !it.read })
    }

    override suspend fun close() = app.shutdown()

    private fun remember() {
        val snapshot = app.updates.value
        for (item in snapshot.messages + snapshot.cards) seen.putIfAbsent(item.id, item)
    }

    companion object {
        @OptIn(ExperimentalCoroutinesApi::class)
        suspend fun create(sdk: TranthorSDK, settings: J?): JvmInAppDriver {
            val opened = Collections.synchronizedList(ArrayList<String>())
            val displayed = Collections.synchronizedList(ArrayList<Displayed>())
            val onAction = when (settings?.get("onAction")?.stringValue) {
                "handled" -> { _: com.tranthor.inapp.InAppAction, _: InAppItem -> InAppActionResult.HANDLED }
                "notHandled" -> { _: com.tranthor.inapp.InAppAction, _: InAppItem -> InAppActionResult.NOT_HANDLED }
                else -> null
            }
            val configuration = InAppConfiguration(
                minimumIntervalSeconds = settings?.get("display")?.get("minimumIntervalSeconds")?.numberValue ?: 30.0,
                onAction = onAction,
                allowedLinkPrefixes = (settings?.get("allowedLinkPrefixes")?.arrayValue ?: emptyList()).mapNotNull { it.stringValue },
            )
            val serial = Dispatchers.IO.limitedParallelism(1)
            val app = TranthorInApp(
                configuration, SdkInAppHost(sdk), JvmInAppTransport(), InAppClock(System::currentTimeMillis) { delay(it) },
                serial, serial, if (settings?.get("display") == null) null else ScriptedPresenter(displayed),
                uuid = { UUID.randomUUID().toString() }, opener = { opened.add(it) }, log = {},
            )
            app.start(settings?.get("foreground")?.booleanValue ?: false)
            return JvmInAppDriver(app, opened, displayed)
        }
    }
}
