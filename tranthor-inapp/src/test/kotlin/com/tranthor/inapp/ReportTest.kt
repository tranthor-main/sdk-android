package com.tranthor.inapp

import com.tranthor.sdk.CompanionSignal
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

internal class ReportTest : InAppTestBase() {
    @Test fun batchesReportsWithAnIdAndATimeAndSendsThemASecondLater() = inApp {
        transport.feed = { served(card("a")) }
        val client = client()
        client.reportShown("a")
        client.markRead("a")
        settle()
        assertTrue(transport.eventRequests.isEmpty())
        advance(1.0)
        val body = transport.eventRequests.single().json
        assertEquals("https://api.example.test/api/public/apps/in-app/events", transport.eventRequests.single().url)
        assertEquals("anon-1", body.string("anonymousId"))
        assertEquals("android", body.string("platform"))
        val events = body["events"]!!.arrayValue!!
        assertEquals(listOf("shown", "read"), events.map { it.string("type") })
        assertEquals("event-1", events[0].string("eventId"))
        assertEquals("a", events[0].string("itemId"))
        assertEquals(isoTimestamp(BASE_MS), events[0].string("at"))
    }

    @Test fun reportsEachThingOncePerItemAndIgnoresNoItem() = inApp {
        val client = client()
        client.reportShown("a")
        client.reportShown("a")
        client.reportShown("")
        advance(2.0)
        client.reportShown("a")
        advance(2.0)
        assertList(listOf("a shown"), reports)
    }

    @Test fun readAndDismissedCardsChangeTheSnapshotAtOnce() = inApp {
        transport.feed = { served(card("a"), card("b")) }
        val client = client()
        client.markRead("a")
        assertEquals(1, client.updates.value.unreadCount)
        client.dismiss("b")
        assertEquals(listOf("a"), client.updates.value.cards.map { it.id })
        advance(2.0)
        assertList(listOf("a read", "b dismissed app"), reports)
    }

    @Test fun doesNotShowAConsumedMessageAgainThoughTheServerStillSendsItEvenAfterARestart() = inApp {
        transport.feed = { served(message("m")) }
        transport.events = { refusal(404) }
        val first = client()
        first.reportShown("m")
        assertTrue(first.updates.value.messages.isEmpty())
        first.shutdown()
        val second = client()
        assertEquals(InAppRefreshResult.Updated, second.refresh())
        assertTrue(second.updates.value.messages.isEmpty())
    }

    /** A plain 404 is a 4xx like any other: the batch is dropped, not kept for a server that may take it later. */
    @Test fun removesTheBatchOnAPlain404AndSendsTheNextOneWithoutWaiting() = inApp {
        transport.events = { refusal(404) }
        val client = client()
        client.reportShown("a")
        advance(1.0)
        assertEquals(0, client.pendingReportCount())
        assertEquals(1, transport.eventRequests.size)
        transport.events = { InAppResponse(200) }
        client.reportShown("b")
        advance(1.0)
        assertEquals(0, client.pendingReportCount())
        assertEquals(2, transport.eventRequests.size)
        assertEquals(listOf("b"), transport.sent.drop(1).map { it.string("itemId") })
    }

    @Test fun removesTheBatchOn200AndOnA4xxThatWillNotChange() = inApp {
        val client = client()
        for ((index, answer) in listOf(InAppResponse(200), refusal(400), refusal(413), refusal(403, "identity_mismatch"), refusal(404, "in_app_disabled"), refusal(404), refusal(410)).withIndex()) {
            transport.events = { answer }
            client.reportShown("item-$index")
            advance(1.0)
            assertEquals("${answer.status}", 0, client.pendingReportCount())
        }
    }

    @Test fun keepsTheBatchOnARetryableAnswerAndSendsItAgain() = inApp {
        val client = client()
        var answers = listOf(408, 425, 429, 500, 503)
        transport.events = {
            val status = answers.firstOrNull()
            answers = answers.drop(1)
            if (status == null) InAppResponse(200) else refusal(status)
        }
        client.reportShown("a")
        advance(1.0)
        assertEquals(1, client.pendingReportCount())
        advance(3600.0)
        assertEquals(0, client.pendingReportCount())
        assertEquals(6, transport.eventRequests.size)
        assertEquals(1, transport.sent.map { it.string("eventId") }.distinct().size)
    }

    @Test fun honoursRetryAfterBeforeSendingAgain() = inApp {
        val client = client()
        transport.events = { refusal(429, retryAfter = 90.0) }
        client.reportShown("a")
        advance(1.0)
        client.reportShown("b")
        advance(89.0)
        assertEquals(1, transport.eventRequests.size)
        advance(1.0)
        assertEquals(2, transport.eventRequests.size)
    }

    @Test fun keepsReportsMadeOfflineAcrossARestart() = inApp {
        transport.events = { offline() }
        val first = client()
        first.reportShown("a")
        advance(2.0)
        first.shutdown()
        transport.events = { InAppResponse(200) }
        val second = client()
        advance(1.0)
        assertEquals(0, second.pendingReportCount())
        assertEquals("a", transport.sent.last().string("itemId"))
    }

    @Test fun keepsAtMost500ReportsAndNoneOlderThan7DaysAndSends100AtATime() = inApp {
        transport.events = { offline() }
        val client = client()
        client.reportShown("ancient")
        advance(8 * 86_400.0)
        client.reportShown("item-1")
        assertEquals("The report older than 7 days went, well under the 500", 1, client.pendingReportCount())
        for (index in 2..510) client.reportShown("item-$index")
        assertEquals(500, client.pendingReportCount())
        val sizes = ArrayList<Int>()
        transport.events = { sizes.add(it.json["events"]!!.arrayValue!!.size); InAppResponse(200) }
        advance(3600.0)
        assertList(listOf(100, 100, 100, 100, 100), sizes)
        assertEquals(0, client.pendingReportCount())
    }

    @Test fun holdsReportsWhileTheAppKeepsHandingBackAnExpiredToken() = inApp {
        host.userId = "u1"
        transport.events = { refusal(401, "identity_token_expired") }
        val client = client()
        client.reportShown("a")
        advance(1.0)
        assertEquals(1, client.pendingReportCount())
        assertEquals(2, transport.eventRequests.size)
        transport.events = { InAppResponse(200) }
        advance(60.0)
        assertEquals(0, client.pendingReportCount())
    }

    @Test fun keepsAKnownCustomersReportsWhileThereIsNoToken() = inApp {
        host.userId = "u1"
        host.tokens = { _, _ -> null }
        val client = client()
        client.reportShown("a")
        advance(5.0)
        assertEquals(1, client.pendingReportCount())
        assertTrue(transport.requests.isEmpty())
    }

    @Test fun clearsThePreviousUsersReportsAndMarksOnResetAndOnADifferentUser() = inApp {
        host.userId = "u1"
        transport.events = { offline() }
        transport.feed = { served(message("m")) }
        val client = client()
        client.reportShown("m")
        host.identify("u2")
        settle()
        assertEquals(0, client.pendingReportCount())
        assertEquals(listOf("m"), client.updates.value.messages.map { it.id })
        client.reportShown("m")
        host.anonymousId = "anon-2"
        host.identify(null)
        settle()
        assertEquals(0, client.pendingReportCount())
    }

    @Test fun dropsTheLoggedOutUsersReportsEvenWhenTheResetWasMissed() = inApp {
        host.userId = "u1"
        transport.events = { offline() }
        val first = client()
        first.reportShown("a")
        first.shutdown()
        host.userId = null
        host.anonymousId = "anon-2"
        assertEquals(0, client().pendingReportCount())
    }

    @Test fun stillSendsAnAnonymousVisitorsReportsAfterTheySignIn() = inApp {
        transport.events = { offline() }
        val client = client()
        client.reportShown("a")
        host.identify("u1")
        settle()
        assertEquals(1, client.pendingReportCount())
        transport.events = { InAppResponse(200) }
        advance(600.0)
        val body = transport.eventRequests.last().json
        assertEquals("anon-1", body.string("anonymousId"))
        assertNull(transport.eventRequests.last().headers["x-tranthor-identity-token"])
    }

    @Test fun aReportMadeRightAfterIdentifyBelongsToTheNewCustomer() = inApp {
        val client = client()
        host.userId = "u1" // no signal yet
        client.reportShown("a")
        advance(1.0)
        assertEquals("u1", transport.eventRequests.single().json.string("userId"))
    }

    @Test fun optingOutDiscardsWaitingReportsAndRecordsNone() = inApp {
        transport.events = { offline() }
        val client = client()
        client.reportShown("a")
        host.optedOut = true
        host.signal(CompanionSignal.IDENTITY_CHANGED); settle()
        client.reportShown("b")
        assertEquals(0, client.pendingReportCount())
    }

    @Test fun anOptOutFollowedAtOnceByAnOptInStillWipesTheFeedMarksAndReports() = inApp {
        transport.feed = { served(card("c1"), message("m1")) }
        transport.events = { offline() }
        val client = client()
        client.reportShown("m1")
        assertEquals(1, client.pendingReportCount())
        assertEquals(listOf("c1"), client.updates.value.cards.map { it.id })
        // The new feed request waits, so only what the wipe left can be seen.
        val held = CompletableDeferred<InAppResponse>()
        transport.feed = { held.await() }
        // Both signals are handled after both calls: the client never reads the identity while opted out.
        host.optOut()
        host.optIn()
        settle()
        assertEquals(0, client.pendingReportCount())
        assertTrue(client.updates.value.cards.isEmpty())
        assertTrue(client.updates.value.messages.isEmpty())
        val files = folder.walkTopDown().filter { it.isFile }.map { it.readText() }.toList()
        assertTrue("the held feed and the done-marks are gone from disk", files.none { it.contains("c1") || it.contains("m1") })
        held.complete(served())
        settle()
    }

    private fun World.diskHolds(vararg words: String) =
        folder.walkTopDown().filter { it.isFile }.any { file -> file.readText().let { text -> words.any { it in text } } }

    @Test fun anOptOutAndOptInBeforeTheClientStartsStillWipesWhatTheLastLaunchLeft() = inApp {
        transport.feed = { served(card("c1"), message("m1")) }
        transport.events = { offline() }
        val first = client()
        first.reportShown("m1")
        assertEquals(1, first.pendingReportCount())
        first.shutdown()
        // Nobody is listening for these.
        host.optOut()
        host.optIn()
        val held = CompletableDeferred<InAppResponse>()
        transport.feed = { held.await() }
        val second = client()
        assertEquals(0, second.pendingReportCount())
        assertTrue(second.updates.value.cards.isEmpty())
        assertTrue(second.updates.value.messages.isEmpty())
        assertTrue("the held feed and the done-marks are gone from disk", !diskHolds("c1", "m1"))
        held.complete(served())
        settle()
    }

    @Test fun aCountThatIsNotTheOneTheFilesWereWrittenUnderWipesThem() = inApp {
        transport.feed = { served(card("c1")) }
        val first = client()
        host.optOut()
        host.optIn()
        settle()
        assertEquals(listOf("c1"), first.updates.value.cards.map { it.id })
        first.shutdown()
        // The count file was lost: nothing can say whether an opt-out came since.
        host.optOutCount = 0
        val held = CompletableDeferred<InAppResponse>()
        transport.feed = { held.await() }
        val second = client()
        assertTrue(second.updates.value.cards.isEmpty())
        assertTrue(!diskHolds("c1"))
        held.complete(served())
        settle()
    }

    @Test fun filesFromBeforeTheCountExistedAreKeptWhileTheCountIsNone() = inApp {
        transport.feed = { served(card("c1")) }
        transport.events = { offline() }
        val first = client()
        first.reportShown("c1")
        first.shutdown()
        // What an earlier build wrote: the same file without the count.
        val file = folder.walkTopDown().first { it.isFile && it.name == "state.json" && it.parentFile.name.startsWith("inapp-") }
        val written = file.readText()
        assertTrue("the first client recorded the count", "\"optOuts\"" in written)
        file.writeText(com.tranthor.sdk.JsonValue.parse(written).let { value ->
            com.tranthor.sdk.JsonValue.ObjectValue(value.objectValue!!.filterKeys { it != "optOuts" }).toJson()
        })
        val held = CompletableDeferred<InAppResponse>()
        transport.feed = { held.await() }
        val second = client()
        assertEquals(listOf("c1"), second.updates.value.cards.map { it.id })
        assertEquals(1, second.pendingReportCount())
        held.complete(served(card("c1")))
        settle()
    }

    @Test fun aShutDownClientLeavesTheStoredQueueAlone() = inApp {
        transport.events = { offline() }
        val client = client()
        client.reportShown("a")
        client.shutdown()
        client.reportShown("b")
        transport.events = { InAppResponse(200) }
        val next = client()
        advance(2.0)
        assertList(listOf("a shown"), transport.sent.takeLast(1).map { "${it.string("itemId")} ${it.string("type")}" })
        assertEquals(0, next.pendingReportCount())
    }
}
