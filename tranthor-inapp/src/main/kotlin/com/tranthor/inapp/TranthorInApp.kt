package com.tranthor.inapp

import android.content.Context
import com.tranthor.inapp.ui.createInApp
import com.tranthor.sdk.CompanionSignal
import com.tranthor.sdk.JsonValue
import com.tranthor.sdk.TranthorSDK
import com.tranthor.sdk.TranthorSDKVersion
import java.io.IOException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class InAppClock(val now: () -> Long, val sleep: suspend (Long) -> Unit)

/**
 * In-app messages and content cards for an app that already uses `TranthorSDK`. It reads the feed of whoever the SDK has
 * signed in, keeps it on disk, shows messages one at a time and records what happened to each item.
 *
 * It fetches after `identify` and `reset`, when the app comes to the foreground, every minute while it stays there, a
 * few seconds after a track event is sent, and when you call [refresh]. Never in the background. While the SDK is opted
 * out it requests and keeps nothing. Create one with [create] and keep it.
 */
public class TranthorInApp internal constructor(
    private val configuration: InAppConfiguration,
    private val host: InAppHost,
    private val transport: InAppTransport,
    private val clock: InAppClock,
    /** Serial: every piece of state below is only touched on it. */
    private val dispatcher: CoroutineDispatcher,
    private val main: CoroutineDispatcher,
    private val presenter: InAppPresenting?,
    private val uuid: () -> String,
    private val opener: (String) -> Unit,
    private val log: (String) -> Unit,
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher +
        CoroutineExceptionHandler { _, error -> log("In-app task failed (${error.javaClass.simpleName})") })
    private val settings = host.settings
    private val base = settings.host.trimEnd('/') + "/api/public/apps/in-app/"
    private val files = InAppFiles(settings.directory, settings.host.trimEnd('/'), settings.writeKey)
    /** HTML only when the SDK itself will draw it. */
    private val formats = FORMATS + if (configuration.autoDisplay && presenter?.drawsHtml == true) listOf("html") else emptyList()
    private val shape = (formats + ACTIONS + "android").joinToString(",")
    private val queue by lazy { InAppReportQueue(files) }

    private var stopped = false
    private var foreground = false
    private var optedOut = false
    /**
     * The core's opt-out count when identity was last read, or when the stored files were written. A different count
     * means an opt-out happened since, even if an opt-in followed. A count that went down (its file was lost) is
     * treated the same: wiping is the safe way to be wrong.
     */
    private var optOutCount: Long? = null
    private var customer: InAppCustomer? = null
    /** Rises whenever the customer changes, so a late answer for the previous one is thrown away. */
    private var generation = 0
    private var cache: InAppCachedState? = null
    private var items: List<InAppItem> = emptyList()
    private val snapshot = MutableStateFlow(InAppSnapshot.EMPTY)
    private var listener: AutoCloseable? = null
    private var disposeLifecycle: (() -> Unit)? = null

    // Fetching.
    private var fetching: Pair<Int, Deferred<InAppRefreshResult>>? = null
    private var pollJob: Job? = null
    private var trackJob: Job? = null
    private var lastFetch: Long? = null
    private var lastTrackFetch: Long? = null
    private var serverPollSeconds = 0.0
    private var failures = 0
    // Two clocks: the server asking us to wait holds for any customer, a refusal only for the one refused.
    private var serverWait = 0L
    private var refusedWait = 0L

    // Identity.
    /** The token the last refused request carried, so the next one asks for another. */
    private var refusedToken: String? = null
    private var tokenRevision: Long? = null

    // Reports.
    private val flushing = Mutex()
    private var flushTimer: Job? = null
    private var flushTimerDue = Long.MAX_VALUE
    private var reportWait = 0L
    private var reportFailures = 0

    // Showing.
    private var presenting = false
    private var showSession = 0
    private var nextShow = 0L
    private var showTimer: Job? = null
    /** Closed or impossible to draw: not offered again while the app runs. */
    private val finished = HashSet<String>()
    /** Refused by `shouldShow`: offered again after the next fetch. */
    private val declined = HashSet<String>()
    private val warnedLinks = HashSet<String>()

    /** What is waiting now, and every change after: use `unreadCount` for a badge. */
    public val updates: StateFlow<InAppSnapshot> = snapshot.asStateFlow()

    internal suspend fun start(foreground: Boolean): Unit = withContext(dispatcher) {
        this@TranthorInApp.foreground = foreground
        if (!configuration.enabled) return@withContext
        cache = files.loadState()
        // What the files on disk were written under.
        optOutCount = cache?.optOuts ?: 0L
        listener = host.addListener { signal -> scope.launch { handle(signal) } }
        apply(host.identity())
        if (foreground) {
            startFetch()
            scheduleFlush(REPORT_DELAY_MS)
        }
    }

    internal fun onShutdown(dispose: () -> Unit) {
        disposeLifecycle = dispose
    }

    // ---- Reading ----------------------------------------------------------------------------

    /** Reads the feed from the server now. Calls made while one is running share its answer. A wait the server asked for still holds. */
    public suspend fun refresh(): InAppRefreshResult = withContext(dispatcher) {
        syncIdentity()
        fetch()
    }

    /** The messages not yet shown, after reading the feed if it has not been read in the last five seconds. */
    public suspend fun fetchMessages(): List<InAppItem> = withContext(dispatcher) {
        refreshIfStale()
        live(InAppKind.MESSAGE)
    }

    /** The open cards, pinned first then newest, after reading the feed likewise. */
    public suspend fun fetchCards(): List<InAppItem> = withContext(dispatcher) {
        refreshIfStale()
        live(InAppKind.CARD)
    }

    // ---- Reporting --------------------------------------------------------------------------

    /**
     * Records what happened to an item. It takes effect on [updates] at once and is queued on disk until the server has
     * it. Each type counts once per item.
     */
    internal suspend fun report(
        itemId: String,
        type: InAppReportType,
        buttonId: String? = null,
        reason: InAppDismissReason? = null,
    ): Unit = withContext(dispatcher) {
        syncIdentity()
        record(itemId, type, buttonId, reason)
    }

    /** A card was at least half visible for a second, or a message was fully on screen. */
    public suspend fun reportShown(itemId: String): Unit = report(itemId, InAppReportType.SHOWN)

    /** Marks a card read. */
    public suspend fun markRead(itemId: String): Unit = report(itemId, InAppReportType.READ)

    /** Removes an item for this customer. */
    public suspend fun dismiss(itemId: String, reason: InAppDismissReason = InAppDismissReason.APP): Unit =
        report(itemId, InAppReportType.DISMISSED, reason = reason)

    /**
     * A tap on an item, or on one of its buttons: reports it, then asks `onAction`, then opens the link if it is under
     * an allowed prefix. A button that only closes is reported dismissed, and `onAction` is not asked. The ready-made
     * views call this.
     */
    public suspend fun tap(item: InAppItem, button: InAppButton? = null): Unit = withContext(dispatcher) {
        syncIdentity()
        performTap(item, button)
    }

    /** Stops fetching and showing. Queued reports stay on disk. */
    public suspend fun shutdown(): Unit = withContext(dispatcher) {
        if (stopped) return@withContext
        stopped = true
        listener?.close()
        listener = null
        disposeLifecycle?.invoke()
        disposeLifecycle = null
        presenter?.dismiss()
        scope.cancel()
    }

    // The ready-made views act without waiting, and what they start outlives them.
    internal fun launchTap(item: InAppItem, button: InAppButton?) {
        scope.launch { tap(item, button) }
    }

    internal fun launchDismiss(itemId: String) {
        scope.launch { dismiss(itemId, InAppDismissReason.SWIPE) }
    }

    internal fun launchShown(itemId: String) {
        scope.launch { reportShown(itemId) }
    }

    internal fun launchRefreshIfStale() {
        scope.launch { fetchCards() }
    }

    internal suspend fun pendingReportCount(): Int = withContext(dispatcher) { queue.size }

    /** Sends the queued reports now, unless the server asked to wait. */
    internal suspend fun flushNow(): Unit = withContext(dispatcher) { flushReports() }

    // ---- Lifecycle and identity ---------------------------------------------------------------

    internal fun enterForeground() {
        scope.launch {
            if (stopped || !configuration.enabled || foreground) return@launch
            foreground = true
            val since = lastFetch?.let { clock.now() - it }
            if (since != null && since < FOREGROUND_DEBOUNCE_MS) {
                schedulePoll(pollMs() - since)
                pump()
            } else {
                startFetch()
            }
            scheduleFlush(REPORT_DELAY_MS)
        }
    }

    internal fun enterBackground() {
        scope.launch {
            foreground = false
            cancelFetchTimers()
            flushTimer?.cancel(); flushTimer = null
            showTimer?.cancel(); showTimer = null
        }
    }

    private fun cancelFetchTimers() {
        pollJob?.cancel(); pollJob = null
        trackJob?.cancel(); trackJob = null
    }

    private suspend fun handle(signal: CompanionSignal) {
        if (stopped) return
        when (signal) {
            CompanionSignal.IDENTITY_CHANGED -> {
                val before = generation
                syncIdentity()
                if (!foreground || optedOut) return
                // A new customer at once; the same one identified again only if the feed is not fresh.
                val last = lastFetch
                if (generation != before || last == null || clock.now() - last >= FOREGROUND_DEBOUNCE_MS) startFetch()
            }
            CompanionSignal.TRACK_DELIVERED -> scheduleTrackFetch()
        }
    }

    private suspend fun syncIdentity() {
        if (!configuration.enabled || stopped) return
        apply(host.identity())
    }

    private fun apply(identity: InAppHostIdentity) {
        // An opt-out always wipes this customer's data, even when an opt-in came before this read saw it.
        val optedOutSince = optOutCount?.let { identity.optOutCount != it } ?: false
        optOutCount = identity.optOutCount
        if (identity.optedOut || optedOutSince) {
            if (!optedOut || optedOutSince) wipeForOptOut()
            optedOut = identity.optedOut
            if (identity.optedOut) return
        }
        optedOut = false
        val next = InAppCustomer.of(identity.userId, identity.anonymousId)
        val newToken = tokenRevision != null && identity.tokenRevision != tokenRevision
        tokenRevision = identity.tokenRevision
        if (newToken) {
            // A new token is something new to try: no waiting out the last refusal, and held reports can go.
            refusedToken = null
            refusedWait = 0
            lastFetch = null
            scheduleFlush(REPORT_DELAY_MS)
        }
        if (next == customer) return
        val previous = customer ?: cache?.customer
        customer = next
        changeCustomer()
        // A signed-out customer's reports go with their feed. A visitor who signs in keeps theirs.
        if (previous != null && previous != next && (previous.userId != null || next.userId == null)) {
            queue.removeAll { it == previous }
        }
        if (next.userId != null) queue.removeAll { it.userId != null && it.userId != next.userId }
        if (cache?.customer != next) {
            cache = InAppCachedState(next, optOuts = optOutCount)
            files.saveState(cache)
        }
        items = parse(cache?.items.orEmpty())
        changed()
    }

    /** Opt-out: nothing is kept for the customer, in memory or on disk. */
    private fun wipeForOptOut() {
        customer = null
        changeCustomer()
        cache = null
        items = emptyList()
        files.saveState(null)
        queue.removeAll { true }
        cancelFetchTimers()
        changed()
    }

    /** Forgets everything held for the previous customer in memory, and takes their message off the screen. */
    private fun changeCustomer() {
        generation++
        refusedToken = null
        refusedWait = 0
        lastFetch = null
        finished.clear()
        declined.clear()
        nextShow = 0
        showTimer?.cancel(); showTimer = null
        if (presenting) {
            showSession++
            presenting = false
            presenter?.dismiss()
        }
    }

    // ---- Fetching -----------------------------------------------------------------------------

    private fun pollMs(): Long {
        val configured = configuration.pollIntervalSeconds.takeIf { it.isFinite() && it > 0 } ?: 60.0
        return (maxOf(MINIMUM_POLL_SECONDS, configured, serverPollSeconds) * 1000).toLong()
    }

    private fun startFetch() {
        scope.launch { fetch() }
    }

    private suspend fun refreshIfStale() {
        syncIdentity()
        val running = fetching
        if (running != null && running.first == generation) { running.second.await(); return }
        val last = lastFetch
        if (last != null && clock.now() - last < FOREGROUND_DEBOUNCE_MS) return
        fetch()
    }

    private suspend fun fetch(): InAppRefreshResult {
        if (!configuration.enabled || stopped) return InAppRefreshResult.Skipped(InAppSkipReason.DISABLED)
        fetching?.let { (asked, task) -> if (asked == generation) return task.await() }
        val asked = generation
        // Cleared by the request itself: a caller cancelled while waiting must not leave it behind.
        val task = scope.async(start = CoroutineStart.LAZY) {
            try {
                requestFeed().also(::afterFetch)
            } finally {
                if (fetching?.second === coroutineContext[Job]) fetching = null
            }
        }
        fetching = asked to task
        return task.await()
    }

    private suspend fun requestFeed(): InAppRefreshResult {
        val customer = customer
        if (optedOut || customer == null) return InAppRefreshResult.Skipped(InAppSkipReason.OPTED_OUT)
        if (clock.now() < maxOf(serverWait, refusedWait)) return InAppRefreshResult.Skipped(InAppSkipReason.BACKING_OFF)
        val asked = generation
        val body = linkedMapOf<String, Any?>(
            "limit" to FEED_LIMIT,
            "formats" to formats,
            "actions" to ACTIONS,
            "sdk" to mapOf("name" to "android", "version" to TranthorSDKVersion.CURRENT),
            "platform" to "android",
        )
        cache?.takeIf { it.shape == shape }?.etag?.let { body["etag"] = it }
        lastFetch = clock.now()
        val sent = try {
            send("feed", customer, JsonValue.objectOf(body))
        } catch (_: IOException) {
            if (asked != generation) return InAppRefreshResult.Skipped(InAppSkipReason.CUSTOMER_CHANGED)
            backOff(null)
            return InAppRefreshResult.Failed(null, null)
        }
        if (asked != generation || stopped) return InAppRefreshResult.Skipped(InAppSkipReason.CUSTOMER_CHANGED)
        val response = sent.response ?: return InAppRefreshResult.Skipped(InAppSkipReason.IDENTITY_TOKEN_MISSING)
        val served = response.body?.get("items")?.arrayValue
        if (response.status != 200 || served == null) return refused(response, sent.token)
        failures = 0
        serverWait = 0
        refusedWait = 0
        response.body["pollAfterSeconds"]?.numberValue?.takeIf { it > 0 && it.isFinite() }?.let { serverPollSeconds = minOf(it, 86_400.0) }
        if (response.body["unchanged"]?.booleanValue == true) return InAppRefreshResult.Unchanged
        val next = cache ?: InAppCachedState(customer, optOuts = optOutCount)
        next.shape = shape
        next.etag = response.body["etag"]?.stringValue
        next.items = served
        cache = next
        items = parse(served)
        files.saveState(next)
        changed()
        return InAppRefreshResult.Updated
    }

    private fun refused(response: InAppResponse, token: String?): InAppRefreshResult {
        val status = response.status
        if (status == 404 && response.code == "in_app_disabled") {
            // The workspace switched in-app off: nothing cached should be shown either.
            serverWait = clock.now() + DISABLED_WAIT_MS
            cache?.let { it.items = emptyList(); it.etag = null }
            items = emptyList()
            files.saveState(cache)
            changed()
        } else if (status == 429) {
            serverWait = clock.now() + ((response.retryAfter ?: 60.0) * 1000).toLong()
        } else if (status == 408 || status == 425 || status >= 500 || status < 400) {
            backOff(response.retryAfter)
        } else {
            // A refusal the SDK cannot fix: wait for the app to sort out its host, key or token signing.
            refusedWait = clock.now() + REFUSED_WAIT_MS
            log("In-app feed refused with $status ${response.code.orEmpty()}. Check the host (the API, not the dashboard), the write key and the identity token.")
            // Only a refusal of the token itself: a bad write key says nothing about it.
            if ((status == 401 || status == 403) && response.code?.startsWith("identity_") == true) refusedToken = token
        }
        return InAppRefreshResult.Failed(status, response.code)
    }

    private fun backOff(retryAfter: Double?) {
        failures = minOf(failures + 1, 16)
        // Doubles the minute between polls, so the first wait is two.
        val seconds = retryAfter ?: minOf(600.0, 60.0 * Math.pow(2.0, failures.toDouble()))
        serverWait = clock.now() + (seconds * 1000).toLong()
    }

    private fun afterFetch(result: InAppRefreshResult) {
        if (stopped || result == InAppRefreshResult.Skipped(InAppSkipReason.CUSTOMER_CHANGED)) return
        // The network is there, so anything still waiting can go.
        if (result == InAppRefreshResult.Updated || result == InAppRefreshResult.Unchanged) scheduleFlush(0)
        declined.clear()
        // Something may have expired while the answer was "nothing new", or while there was no answer.
        changed()
        pump()
        val wait = maxOf(serverWait, refusedWait) - clock.now()
        schedulePoll(if (wait > 0) wait else pollMs())
    }

    private fun schedulePoll(delayMs: Long) {
        pollJob?.cancel(); pollJob = null
        if (!foreground || stopped || optedOut) return
        pollJob = scope.launch {
            clock.sleep(maxOf(0, delayMs))
            pollJob = null
            startFetch()
        }
    }

    /** A track event may have started a journey: fetch 3 seconds after it was sent, at most once every 15 seconds. */
    private fun scheduleTrackFetch() {
        if (!foreground || stopped || optedOut || trackJob != null) return
        val now = clock.now()
        val due = maxOf(now + TRACK_DELAY_MS, lastTrackFetch?.plus(TRACK_SPACING_MS) ?: now)
        trackJob = scope.launch {
            clock.sleep(due - now)
            trackJob = null
            lastTrackFetch = clock.now()
            startFetch()
        }
    }

    // ---- Requests -----------------------------------------------------------------------------

    private class Sent(
        /** Null when a signed-in customer has no token: nothing was sent. */
        val response: InAppResponse?,
        /** The token had expired and no new one could be had. */
        val tokenUnavailable: Boolean = false,
        /** The identity token that went with the answer. */
        val token: String? = null,
    )

    /** One request for one customer, with their token. An expired token is renewed and the request sent once more. */
    private suspend fun send(route: String, customer: InAppCustomer, fields: Map<String, JsonValue>): Sent {
        val body = JsonValue.ObjectValue(LinkedHashMap(fields).also { it.putAll(customer.json()) }).toJson().toByteArray(Charsets.UTF_8)
        val headers = linkedMapOf("Authorization" to settings.writeKey, "Content-Type" to "application/json")
        settings.appId?.let { headers["x-tranthor-app-id"] = it }
        val userId = customer.userId ?: return Sent(post(route, headers, body))
        val token = host.token(userId, refusedToken) ?: return Sent(null)
        headers[TOKEN_HEADER] = token
        val response = post(route, headers, body)
        if (response.status != 401 || response.code != "identity_token_expired") return Sent(response, token = token)
        val renewed = host.token(userId, token) ?: return Sent(response, tokenUnavailable = true, token = token)
        headers[TOKEN_HEADER] = renewed
        val again = post(route, headers, body)
        // An app that keeps handing back an expired token says nothing about what was being sent: hold it.
        val stillExpired = again.status == 401 && again.code == "identity_token_expired"
        return Sent(again, tokenUnavailable = stillExpired, token = renewed)
    }

    private suspend fun post(route: String, headers: Map<String, String>, body: ByteArray): InAppResponse =
        transport.post(InAppRequest(base + route, LinkedHashMap(headers), body))

    // ---- Reports ------------------------------------------------------------------------------

    private fun record(itemId: String, type: InAppReportType, buttonId: String? = null, reason: InAppDismissReason? = null) {
        val customer = customer
        if (!configuration.enabled || stopped || optedOut || itemId.isEmpty() || customer == null) return
        val state = cache ?: InAppCachedState(customer, optOuts = optOutCount).also { cache = it }
        val now = clock.now()
        val mark = state.marks[itemId]
        if (mark != null && type.wire in mark.types) return
        val expiresAt = mark?.expiresAt ?: items.firstOrNull { it.id == itemId }?.expiresAt ?: (now + UNKNOWN_ITEM_LIFE_MS)
        state.marks[itemId] = InAppMark(mark?.types.orEmpty() + type.wire, expiresAt)
        state.marks.entries.removeAll { it.key != itemId && it.value.expiresAt <= now }
        while (state.marks.size > InAppReportQueue.MAXIMUM) {
            val oldest = state.marks.entries.filter { it.key != itemId }.minByOrNull { it.value.expiresAt } ?: break
            state.marks.remove(oldest.key)
        }
        // Queued before the item is marked done: a process killed between the two repeats a report, never loses one.
        queue.add(InAppReport(customer, uuid(), itemId, type.wire, now, buttonId, reason?.wire), now)
        files.saveState(state)
        changed()
        // A tap may open a link that leaves the app, so a click does not wait to be batched.
        scheduleFlush(if (type == InAppReportType.CLICKED) 0 else REPORT_DELAY_MS)
    }

    private fun scheduleFlush(delayMs: Long) {
        if (stopped || !foreground || queue.isEmpty) return
        val due = maxOf(clock.now() + delayMs, reportWait)
        if (flushTimer != null && flushTimerDue <= due) return
        flushTimer?.cancel()
        flushTimerDue = due
        flushTimer = scope.launch {
            clock.sleep(maxOf(0, due - clock.now()))
            flushTimer = null
            // Apart from the timer, so cancelling a timer never cancels a request on its way.
            scope.launch { flushReports() }
        }
    }

    /** Sends the queued reports now, unless the server asked to wait. One drain at a time. */
    private suspend fun flushReports(): Unit = flushing.withLock {
        val held = HashSet<InAppCustomer>()
        while (!stopped && !optedOut && clock.now() >= reportWait) {
            val batch = queue.batch(clock.now(), held)
            val customer = batch.firstOrNull()?.customer ?: break
            val sent = try {
                send("events", customer, mapOf(
                    "platform" to JsonValue.StringValue("android"),
                    "events" to JsonValue.ArrayValue(batch.map { it.wire() }),
                ))
            } catch (_: IOException) {
                reportBackOff(null)
                break
            }
            // Once shut down, a newer client may own the file: leave it alone. The server ignores a repeat.
            if (stopped) return@withLock
            val response = sent.response
            if (response == null || sent.tokenUnavailable) { held.add(customer); continue }
            when (InAppReportQueue.disposition(response.status)) {
                InAppReportQueue.Disposition.REMOVE -> {
                    reportFailures = 0
                    queue.remove(batch)
                    continue
                }
                InAppReportQueue.Disposition.RETRY -> reportBackOff(response.retryAfter)
            }
            break
        }
        if (!queue.isEmpty) {
            val wait = reportWait - clock.now()
            scheduleFlush(if (wait > 0) wait else HELD_REPORT_RETRY_MS)
        }
    }

    private fun reportBackOff(retryAfter: Double?) {
        reportFailures = minOf(reportFailures + 1, 16)
        val seconds = retryAfter ?: minOf(600.0, 60.0 * Math.pow(2.0, (reportFailures - 1).toDouble()))
        reportWait = clock.now() + (seconds * 1000).toLong()
    }

    // ---- Showing ------------------------------------------------------------------------------

    private fun pump() {
        if (!configuration.autoDisplay || presenter == null || !foreground || stopped || optedOut || presenting) return
        val wait = nextShow - clock.now()
        if (wait > 0) { schedulePump(wait); return }
        val candidates = live(InAppKind.MESSAGE).filter { it.format != null && it.id !in finished && it.id !in declined }
        if (candidates.isEmpty()) return
        presenting = true
        val session = ++showSession
        scope.launch { show(presenter, candidates, session) }
    }

    private fun schedulePump(delayMs: Long) {
        if (showTimer != null || !foreground || stopped) return
        showTimer = scope.launch {
            clock.sleep(delayMs)
            showTimer = null
            pump()
        }
    }

    private suspend fun show(presenter: InAppPresenting, candidates: List<InAppItem>, session: Int) {
        var next: InAppItem? = null
        for (item in candidates) {
            val shouldShow = configuration.shouldShow
            val willing = shouldShow == null || withContext(main) { runCatching { shouldShow(item) }.getOrDefault(false) }
            if (session != showSession) return
            if (willing) { next = item; break }
            declined.add(item.id)
        }
        val item = next
        if (item == null || !foreground) { presenting = false; return }
        // It may have expired or been dealt with while the app was deciding.
        if (live(InAppKind.MESSAGE).none { it.id == item.id }) {
            presenting = false
            pump()
            return
        }
        val result = try {
            presenter.present(item, eventsFor(item, generation))
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) {
            log("In-app item ${item.id} could not be drawn (${error.javaClass.simpleName})")
            InAppPresentation.SKIPPED
        }
        if (session != showSession) return
        presenting = false
        when (result) {
            InAppPresentation.CLOSED -> {
                finished.add(item.id)
                val seconds = configuration.minimumIntervalSeconds.takeIf { it.isFinite() && it >= 0 } ?: 30.0
                nextShow = clock.now() + (seconds * 1000).toLong()
            }
            InAppPresentation.SKIPPED -> finished.add(item.id)
            InAppPresentation.NOT_READY -> nextShow = clock.now() + NOT_READY_WAIT_MS
        }
        pump()
    }

    /** What the presenter calls. Nothing is recorded once the customer has changed. */
    private fun eventsFor(item: InAppItem, asked: Int): InAppPresentationEvents = object : InAppPresentationEvents {
        private fun whileCurrent(block: suspend () -> Unit) {
            scope.launch {
                syncIdentity()
                if (asked == generation) block()
            }
        }
        override fun shown() = whileCurrent { record(item.id, InAppReportType.SHOWN) }
        override fun tapped(button: InAppButton?, link: String?) = whileCurrent { performTap(item, button, link) }
        override fun dismissed(reason: InAppDismissReason) = whileCurrent { record(item.id, InAppReportType.DISMISSED, reason = reason) }
    }

    private suspend fun performTap(item: InAppItem, button: InAppButton?, link: String? = null) {
        if (stopped) return
        for (report in tapReports(item, button, link)) record(item.id, report.type, report.buttonId, report.reason)
        // A button that only closes has been reported dismissed: there is nothing for the app to do.
        val action = (link?.let(InAppAction::Url) ?: button?.action ?: item.content.tapAction?.let(InAppAction::Url)) as? InAppAction.Url ?: return
        val onAction = configuration.onAction
        if (onAction != null && withContext(main) { runCatching { onAction(action, item) }.getOrNull() } == InAppActionResult.HANDLED) return
        if (InAppLinks.canOpen(action.url, configuration.allowedLinkPrefixes)) {
            withContext(main) { opener(action.url) }
        } else if (warnedLinks.add(item.id)) {
            log("In-app item ${item.id}: link not opened. Handle it in onAction or add its prefix to allowedLinkPrefixes.")
        }
    }

    // ---- What is live -------------------------------------------------------------------------

    private fun parse(served: List<JsonValue>): List<InAppItem> =
        // What was stored may have been asked for when the SDK could draw HTML, and now it does not.
        served.mapNotNull { parseInAppItem(it, configuration.allowedImageHosts) }
            .filter { it.format == null || it.format.name.lowercase() in formats }

    private fun live(kind: InAppKind): List<InAppItem> {
        val now = clock.now()
        val marks = cache?.marks
        val found = items.mapNotNull { item ->
            if (item.kind != kind || item.expiresAt <= now) return@mapNotNull null
            val done = marks?.get(item.id)?.types.orEmpty()
            // A dismissed item is gone, and a message is consumed once shown.
            if (InAppReportType.DISMISSED.wire in done) return@mapNotNull null
            if (kind == InAppKind.MESSAGE && (InAppReportType.SHOWN.wire in done || InAppReportType.CLICKED.wire in done)) return@mapNotNull null
            if (InAppReportType.READ.wire in done && !item.read) item.markedRead() else item
        }
        if (kind != InAppKind.CARD) return found
        return found.sortedWith(compareByDescending<InAppItem> { it.pinned }.thenByDescending { it.createdAt })
    }

    private fun changed() {
        snapshot.value = InAppSnapshot(live(InAppKind.MESSAGE), live(InAppKind.CARD))
    }

    public companion object {
        /**
         * Reads and shows in-app items for whoever [sdk] has signed in, using the SDK's host and write key. Create one
         * after the SDK and keep it; [context] is only used for the application.
         */
        public suspend fun create(
            context: Context,
            sdk: TranthorSDK,
            configuration: InAppConfiguration = InAppConfiguration(),
        ): TranthorInApp = createInApp(context, sdk, configuration)

        private val FORMATS = listOf("modal", "banner", "fullscreen")
        private val ACTIONS = listOf("url", "dismiss")
        private const val TOKEN_HEADER = "x-tranthor-identity-token"
        private const val FEED_LIMIT = 50
        private const val MINIMUM_POLL_SECONDS = 30.0
        private const val FOREGROUND_DEBOUNCE_MS = 5_000L
        private const val TRACK_DELAY_MS = 3_000L
        private const val TRACK_SPACING_MS = 15_000L
        private const val REPORT_DELAY_MS = 1_000L
        private const val HELD_REPORT_RETRY_MS = 60_000L
        private const val REFUSED_WAIT_MS = 300_000L
        private const val DISABLED_WAIT_MS = 3_600_000L
        private const val NOT_READY_WAIT_MS = 1_000L
        /** The longest a message lives; the mark of an item the cache does not hold lasts this long. */
        private const val UNKNOWN_ITEM_LIFE_MS = 90L * 86_400_000
    }
}
