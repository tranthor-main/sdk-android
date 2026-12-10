package com.tranthor.sdk.conformance

import com.tranthor.inapp.InAppAction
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
import com.tranthor.inapp.InAppTransport
import com.tranthor.inapp.SdkInAppHost
import com.tranthor.inapp.TranthorInApp
import com.tranthor.sdk.TranthorSDK
import java.util.Collections
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay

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
 * The in-app half of both adapters: the real `TranthorInApp` on the real core SDK, against the mock, with the transport
 * the adapter gives it. It is not tied to ProcessLifecycleOwner: it is started in the foreground only when the scenario
 * says so, so request counts do not depend on the platform's lifecycle.
 */
internal class RealInAppDriver private constructor(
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
        // What was served here can be tapped later, after it has left the snapshot.
        for (item in messages + cards) seen.putIfAbsent(item.id, item)
        return InAppLists(messages.map { it.id }, cards.map { it.id }, cards.count { !it.read })
    }

    override suspend fun close() = app.shutdown()

    private fun remember() {
        val snapshot = app.updates.value
        for (item in snapshot.messages + snapshot.cards) seen.putIfAbsent(item.id, item)
    }

    companion object {
        @OptIn(ExperimentalCoroutinesApi::class)
        suspend fun create(sdk: TranthorSDK, settings: J?, transport: InAppTransport): RealInAppDriver {
            val opened = Collections.synchronizedList(ArrayList<String>())
            val displayed = Collections.synchronizedList(ArrayList<Displayed>())
            val onAction = when (settings?.get("onAction")?.stringValue) {
                "handled" -> { _: InAppAction, _: InAppItem -> InAppActionResult.HANDLED }
                "notHandled" -> { _: InAppAction, _: InAppItem -> InAppActionResult.NOT_HANDLED }
                else -> null
            }
            val configuration = InAppConfiguration(
                minimumIntervalSeconds = settings?.get("display")?.get("minimumIntervalSeconds")?.numberValue ?: 30.0,
                onAction = onAction,
                allowedLinkPrefixes = (settings?.get("allowedLinkPrefixes")?.arrayValue ?: emptyList()).mapNotNull { it.stringValue },
            )
            val serial = Dispatchers.IO.limitedParallelism(1)
            val app = TranthorInApp(
                configuration, SdkInAppHost(sdk), transport, InAppClock(System::currentTimeMillis) { delay(it) },
                serial, serial, if (settings?.get("display") == null) null else ScriptedPresenter(displayed),
                uuid = { UUID.randomUUID().toString() }, opener = { opened.add(it) }, log = {},
            )
            app.start(settings?.get("foreground")?.booleanValue ?: false)
            return RealInAppDriver(app, opened, displayed)
        }
    }
}
