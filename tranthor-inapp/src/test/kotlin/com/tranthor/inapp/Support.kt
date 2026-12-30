package com.tranthor.inapp

import com.tranthor.sdk.CompanionListener
import com.tranthor.sdk.CompanionSignal
import com.tranthor.sdk.JsonValue
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals

internal const val BASE_MS = 1_800_000_000_000L

internal class FakeHost(folder: File) : InAppHost {
    override val settings = InAppHostSettings("https://api.example.test", "Basic write==", "com.example.shop", folder)
    var userId: String? = null
    var anonymousId = "anon-1"
    var optedOut = false
    var tokenRevision = 0L
    /** Rises with each opt-out, as the core's does. */
    var optOutCount = 0L
    /** What the app's provider would answer next; the refused token comes first. */
    var tokens: (userId: String, refused: String?) -> String? = { user, _ -> "token-$user" }
    val asked = ArrayList<Pair<String, String?>>()
    private val listeners = ArrayList<CompanionListener>()

    override suspend fun identity() = InAppHostIdentity(userId, anonymousId, optedOut, tokenRevision, optOutCount)
    override suspend fun token(userId: String, refused: String?): String? {
        asked.add(userId to refused)
        return tokens(userId, refused)
    }
    override fun addListener(listener: CompanionListener): AutoCloseable {
        listeners.add(listener)
        return AutoCloseable { listeners.remove(listener) }
    }
    fun signal(signal: CompanionSignal) = listeners.toList().forEach { it.onSignal(signal) }
    fun optOut() {
        if (!optedOut) optOutCount++
        optedOut = true
        signal(CompanionSignal.IDENTITY_CHANGED)
    }
    fun optIn() {
        optedOut = false
        signal(CompanionSignal.IDENTITY_CHANGED)
    }
    fun identify(user: String?) {
        userId = user
        signal(CompanionSignal.IDENTITY_CHANGED)
    }
}

internal class FakeTransport : InAppTransport {
    val requests = ArrayList<InAppRequest>()
    var feed: suspend (InAppRequest) -> InAppResponse = { served() }
    var events: suspend (InAppRequest) -> InAppResponse = { InAppResponse(200, JsonValue.parse("""{"accepted":1,"ignored":0}""")) }

    override suspend fun post(request: InAppRequest): InAppResponse {
        requests.add(request)
        return if (request.url.endsWith("/feed")) feed(request) else events(request)
    }

    val feedRequests get() = requests.filter { it.url.endsWith("/feed") }
    val eventRequests get() = requests.filter { it.url.endsWith("/events") }
    /** Every report sent so far, oldest first. */
    val sent: List<JsonValue> get() = eventRequests.flatMap { it.json["events"]!!.arrayValue!! }
}

internal val InAppRequest.json: JsonValue get() = JsonValue.parse(String(body, Charsets.UTF_8))
internal fun JsonValue.string(key: String): String? = get(key)?.stringValue

internal fun served(vararg items: String, etag: String = "W/\"1\"", unchanged: Boolean = false, pollAfter: Int = 60) =
    InAppResponse(200, JsonValue.parse(
        """{"etag":${JsonValue.of(etag).toJson()},"unchanged":$unchanged,"pollAfterSeconds":$pollAfter,"items":[${items.joinToString(",")}]}"""))

internal fun refusal(status: Int, code: String? = null, retryAfter: Double? = null) =
    InAppResponse(status, JsonValue.parse(if (code == null) """{"message":"m"}""" else """{"message":"m","code":"$code"}"""), retryAfter)

internal fun offline(): Nothing = throw IOException("offline")

internal fun message(
    id: String, format: String = "modal", buttons: String = BUTTONS, tapAction: String = "null",
    expiresAt: String = "2099-01-01T00:00:00.000Z", extra: String = "",
) = """{"v":1,"id":"$id","kind":"message","format":"$format","priority":0,"pinned":false,"read":false,"state":"pending",
"createdAt":"2026-11-24T09:00:00.000Z","expiresAt":"$expiresAt",
"content":{"title":"Title $id","body":"Body","buttons":$buttons,"tapAction":$tapAction$extra},"theme":{}}"""

internal fun card(id: String, createdAt: String = "2026-11-24T09:00:00.000Z", pinned: Boolean = false, read: Boolean = false,
                  expiresAt: String = "2099-01-01T00:00:00.000Z", tapAction: String = "null") =
    """{"v":1,"id":"$id","kind":"card","format":null,"priority":0,"pinned":$pinned,"read":$read,"state":"pending",
"createdAt":"$createdAt","expiresAt":"$expiresAt","content":{"title":"Card $id","tapAction":$tapAction},"theme":{}}"""

internal const val SHOP = """{"type":"url","url":"shop://sale"}"""
internal const val BUTTONS = """[{"id":"primary","label":"Shop now","action":$SHOP},{"id":"secondary","label":"Not now","action":{"type":"dismiss"}}]"""

internal class FakePresenter : InAppPresenting {
    class Shown(val item: InAppItem, val events: InAppPresentationEvents) {
        val result = CompletableDeferred<InAppPresentation>()
    }
    val presented = ArrayList<Shown>()
    var dismissals = 0
    override var drawsHtml = false
    /** Answers at once instead of putting the message on screen. */
    var answer: (InAppItem) -> InAppPresentation? = { null }

    override suspend fun present(item: InAppItem, events: InAppPresentationEvents): InAppPresentation {
        val shown = Shown(item, events)
        presented.add(shown)
        answer(item)?.let { return it }
        events.shown()
        return shown.result.await()
    }
    override fun dismiss() {
        dismissals++
        presented.lastOrNull()?.result?.complete(InAppPresentation.CLOSED)
    }
    /** The person closes what is on screen. */
    fun close(reason: InAppDismissReason = InAppDismissReason.CLOSE_BUTTON) {
        val shown = presented.last()
        shown.events.dismissed(reason)
        shown.result.complete(InAppPresentation.CLOSED)
    }
    fun tap(button: InAppButton?) {
        val shown = presented.last()
        shown.events.tapped(button)
        shown.result.complete(InAppPresentation.CLOSED)
    }
    val ids get() = presented.map { it.item.id }
}

@OptIn(ExperimentalCoroutinesApi::class)
internal class World(val scope: TestScope, val folder: File) {
    val host = FakeHost(folder)
    val transport = FakeTransport()
    var presenter: FakePresenter? = null
    val opened = ArrayList<String>()
    val warnings = ArrayList<String>()
    private val clients = ArrayList<TranthorInApp>()
    private var ids = 0

    val now: Long get() = BASE_MS + scope.testScheduler.currentTime

    suspend fun client(configuration: InAppConfiguration = InAppConfiguration(), foreground: Boolean = true): TranthorInApp {
        val dispatcher = StandardTestDispatcher(scope.testScheduler)
        val client = TranthorInApp(configuration, host, transport, InAppClock({ now }, { delay(it) }), dispatcher, dispatcher,
            presenter, uuid = { "event-${++ids}" }, opener = { opened.add(it) }, log = { warnings.add(it) })
        clients.add(client)
        client.start(foreground)
        settle()
        return client
    }

    /** Runs everything due now. */
    fun settle() = scope.testScheduler.runCurrent()
    fun advance(seconds: Double) {
        scope.testScheduler.advanceTimeBy((seconds * 1000).toLong())
        scope.testScheduler.runCurrent()
    }
    suspend fun close() { clients.forEach { it.shutdown() } }
    val feeds get() = transport.feedRequests.size
    val reports get() = transport.sent.map { listOfNotNull(it.string("itemId"), it.string("type"), it.string("buttonId"), it.string("reason")).joinToString(" ") }
}

internal open class InAppTestBase {
    private val folder = File(System.getProperty("java.io.tmpdir"), "tranthor-inapp-${UUID.randomUUID()}")

    @After fun deleteFolder() { folder.deleteRecursively() }

    fun inApp(body: suspend World.() -> Unit) = runTest {
        val world = World(this, folder.apply { mkdirs() })
        try { world.body() } finally { world.close() }
    }
}

internal fun <T> assertList(expected: List<T>, actual: List<T>) = assertEquals(expected, actual)
