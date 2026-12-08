package com.tranthor.inapp

import com.tranthor.sdk.CompanionSignal
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

internal class FeedTest : InAppTestBase() {
    @Test fun postsTheFeedRequestTheServerExpectsForAnAnonymousCustomer() = inApp {
        client()
        val request = transport.feedRequests.single()
        assertEquals("https://api.example.test/api/public/apps/in-app/feed", request.url)
        assertEquals("Basic write==", request.headers["Authorization"])
        assertEquals("com.example.shop", request.headers["x-tranthor-app-id"])
        assertEquals("application/json", request.headers["Content-Type"])
        assertNull(request.headers["x-tranthor-identity-token"])
        val body = request.json
        assertEquals("anon-1", body.string("anonymousId"))
        assertNull(body["userId"])
        assertEquals("android", body.string("platform"))
        assertEquals("android", body["sdk"]!!.string("name"))
        assertEquals(50.0, body["limit"]!!.numberValue)
        assertEquals(listOf("modal", "banner", "fullscreen"), body["formats"]!!.arrayValue!!.map { it.stringValue })
        assertEquals(listOf("url", "dismiss"), body["actions"]!!.arrayValue!!.map { it.stringValue })
        assertNull(body["etag"])
    }

    @Test fun returnsMessagesAndCardsPinnedFirstThenNewest() = inApp {
        transport.feed = {
            served(message("m1"), card("old", "2026-11-01T00:00:00Z"), card("new", "2026-11-20T00:00:00Z"),
                card("pinned", "2026-10-01T00:00:00Z", pinned = true), card("seen", "2026-11-02T00:00:00Z", read = true))
        }
        val client = client()
        assertEquals(listOf("m1"), client.fetchMessages().map { it.id })
        assertEquals(listOf("pinned", "new", "seen", "old"), client.fetchCards().map { it.id })
        assertEquals(3, client.updates.value.unreadCount)
        assertEquals(1, feeds)
    }

    @Test fun logsARefusedFeedSoAWrongHostCanBeFound() = inApp {
        transport.feed = { refusal(404) }
        client()
        assertTrue(warnings.toString(), warnings.any { "404" in it })
    }

    @Test fun aCancelledCallerDoesNotLeaveTheFeedStuck() = inApp {
        val client = client()
        val gate = CompletableDeferred<InAppResponse>()
        transport.feed = { gate.await() }
        advance(10.0)
        val caller = scope.launch { client.fetchCards() }
        settle()
        assertEquals(2, feeds)
        // The person leaves the screen while the feed is on its way.
        caller.cancel()
        settle()
        gate.complete(served(card("a")))
        settle()
        transport.feed = { served(card("a"), card("b")) }
        assertEquals(InAppRefreshResult.Updated, client.refresh())
        assertEquals(3, feeds)
    }

    @Test fun aCardThatExpiresLeavesTheListThoughNothingElseChanged() = inApp {
        transport.feed = { served(card("soon", expiresAt = isoTimestamp(BASE_MS + 30_000)), card("keeps"), etag = "e") }
        val client = client()
        assertEquals(2, client.updates.value.cards.size)
        transport.feed = { served(etag = "e", unchanged = true) }
        advance(61.0)
        assertEquals(listOf("keeps"), client.updates.value.cards.map { it.id })
    }

    @Test fun sendsTheEtagBackAndKeepsItsItemsWhenUnchanged() = inApp {
        transport.feed = { served(card("a"), etag = "W/\"abc\"") }
        val client = client()
        transport.feed = { served(etag = "W/\"abc\"", unchanged = true) }
        assertEquals(InAppRefreshResult.Unchanged, client.refresh())
        assertEquals("W/\"abc\"", transport.feedRequests.last().json.string("etag"))
        assertEquals(listOf("a"), client.updates.value.cards.map { it.id })
    }

    @Test fun showsTheCachedFeedAfterARestartOfflineDroppingWhatExpired() = inApp {
        transport.feed = { served(card("keeps"), card("soon", expiresAt = isoTimestamp(BASE_MS + 60_000))) }
        client().shutdown()
        transport.feed = { offline() }
        advance(120.0)
        val client = client()
        assertEquals(listOf("keeps"), client.updates.value.cards.map { it.id })
        assertEquals(InAppRefreshResult.Skipped(InAppSkipReason.BACKING_OFF), client.refresh())
    }

    @Test fun neverServesOneCustomersCacheOrEtagToAnother() = inApp {
        host.userId = "u1"
        transport.feed = { served(card("theirs"), etag = "W/\"u1\"") }
        client().shutdown()
        host.userId = "u2"
        transport.feed = { offline() }
        val client = client()
        assertTrue(client.updates.value.cards.isEmpty())
        assertNull(transport.feedRequests.last().json["etag"])
    }

    @Test fun readsADamagedCacheAsCarefullyAsAServedFeed() = inApp {
        transport.feed = { served(card("a")) }
        client().shutdown()
        folder.walkTopDown().filter { it.name == "state.json" }.single().writeText("{not json")
        transport.feed = { offline() }
        assertTrue(client().updates.value.cards.isEmpty())
    }

    @Test fun discardsAnAnswerThatArrivesAfterTheCustomerChanged() = inApp {
        val answer = CompletableDeferred<InAppResponse>()
        host.userId = "u1"
        transport.feed = { answer.await() }
        val client = client()
        transport.feed = { served(card("u2-card")) }
        host.identify("u2")
        settle()
        answer.complete(served(card("u1-card")))
        settle()
        assertEquals(listOf("u2-card"), client.updates.value.cards.map { it.id })
    }

    @Test fun fetchCardsReadsTheFeedUnlessItWasJustRead() = inApp {
        val client = client()
        client.fetchCards()
        assertEquals(1, feeds)
        advance(6.0)
        client.fetchCards()
        assertEquals(2, feeds)
    }

    @Test fun fetchesInTheForegroundEveryMinuteAndNeverInTheBackground() = inApp {
        val client = client()
        advance(59.0)
        assertEquals(1, feeds)
        advance(1.0)
        assertEquals(2, feeds)
        client.enterBackground(); settle()
        advance(600.0)
        assertEquals(2, feeds)
        client.enterForeground(); settle()
        assertEquals(3, feeds)
    }

    @Test fun startedInTheBackgroundItFetchesNothing() = inApp {
        client(foreground = false)
        advance(600.0)
        assertEquals(0, feeds)
    }

    @Test fun pollsPerPollAfterSecondsAndNeverFasterThan30() = inApp {
        transport.feed = { served(pollAfter = 300) }
        client(InAppConfiguration(pollIntervalSeconds = 45.0))
        advance(299.0)
        assertEquals(1, feeds)
        advance(1.0)
        assertEquals(2, feeds)
        transport.feed = { served(pollAfter = 1) }
        advance(300.0)
        assertEquals(3, feeds)
        advance(44.0)
        assertEquals(3, feeds)
        advance(1.0)
        assertEquals(4, feeds)
    }

    @Test fun aConfiguredIntervalBelow30IsRaised() = inApp {
        transport.feed = { served(pollAfter = 1) }
        client(InAppConfiguration(pollIntervalSeconds = 1.0))
        advance(29.0)
        assertEquals(1, feeds)
        advance(1.0)
        assertEquals(2, feeds)
    }

    @Test fun debouncesAReturnToTheForegroundBy5Seconds() = inApp {
        val client = client()
        client.enterBackground(); settle()
        advance(3.0)
        client.enterForeground(); settle()
        assertEquals(1, feeds)
        client.enterBackground(); settle()
        advance(3.0)
        client.enterForeground(); settle()
        assertEquals(2, feeds)
    }

    @Test fun fetchesAfterIdentifyWithTheUsersFeed() = inApp {
        client()
        host.identify("u1")
        settle()
        assertEquals(2, feeds)
        assertEquals("u1", transport.feedRequests.last().json.string("userId"))
        assertNull(transport.feedRequests.last().json["anonymousId"])
        host.anonymousId = "anon-2"
        host.identify(null)
        settle()
        assertEquals("anon-2", transport.feedRequests.last().json.string("anonymousId"))
    }

    @Test fun fetches3SecondsAfterATrackEventWasSentAtMostOnceIn15Seconds() = inApp {
        client()
        host.signal(CompanionSignal.TRACK_DELIVERED); settle()
        advance(2.0)
        assertEquals(1, feeds)
        advance(1.0)
        assertEquals(2, feeds)
        host.signal(CompanionSignal.TRACK_DELIVERED); settle()
        advance(14.0)
        assertEquals(2, feeds)
        advance(1.0)
        assertEquals(3, feeds)
    }

    @Test fun sharesOneRequestBetweenCallersThatAskAtTheSameTime() = inApp {
        val answer = CompletableDeferred<InAppResponse>()
        transport.feed = { answer.await() }
        val client = client()
        val one = scope.async { client.refresh() }
        val two = scope.async { client.refresh() }
        settle()
        answer.complete(served())
        settle()
        assertEquals(InAppRefreshResult.Updated, one.await())
        assertEquals(InAppRefreshResult.Updated, two.await())
        assertEquals(1, feeds)
    }

    @Test fun optingOutStopsFetchingAndForgetsWhatWasCached() = inApp {
        transport.feed = { served(card("a")) }
        val client = client()
        host.optedOut = true
        host.signal(CompanionSignal.IDENTITY_CHANGED); settle()
        assertTrue(client.updates.value.cards.isEmpty())
        advance(600.0)
        assertEquals(1, feeds)
        assertEquals(InAppRefreshResult.Skipped(InAppSkipReason.OPTED_OUT), client.refresh())
        assertTrue(folder.walkTopDown().none { it.isFile && it.readText().contains("Card a") })
    }

    @Test fun disabledDoesNothing() = inApp {
        val client = client(InAppConfiguration(enabled = false))
        advance(600.0)
        assertEquals(InAppRefreshResult.Skipped(InAppSkipReason.DISABLED), client.refresh())
        client.reportShown("x")
        assertTrue(transport.requests.isEmpty())
    }

    @Test fun stopsEverythingWhenShutDown() = inApp {
        val client = client()
        client.shutdown()
        advance(600.0)
        host.identify("u1")
        settle()
        assertEquals(1, feeds)
    }

    @Test fun honoursRetryAfterOn429EvenForARefreshAndAcrossCustomers() = inApp {
        transport.feed = { refusal(429, retryAfter = 120.0) }
        val client = client()
        host.identify("u1")
        settle()
        assertEquals(InAppRefreshResult.Skipped(InAppSkipReason.BACKING_OFF), client.refresh())
        advance(119.0)
        assertEquals(1, feeds)
        advance(1.0)
        assertEquals(2, feeds)
    }

    @Test fun only404InAppDisabledStopsForAnHourAndDropsTheCache() = inApp {
        transport.feed = { served(card("a")) }
        val client = client()
        transport.feed = { refusal(404, "in_app_disabled") }
        assertEquals(InAppRefreshResult.Failed(404, "in_app_disabled"), client.refresh())
        assertTrue(client.updates.value.cards.isEmpty())
        advance(3599.0)
        assertEquals(2, feeds)
        advance(1.0)
        assertEquals(3, feeds)
    }

    @Test fun anyOther404KeepsTheCacheAndTriesAgainIn5Minutes() = inApp {
        transport.feed = { served(card("a")) }
        val client = client()
        transport.feed = { refusal(404) }
        client.refresh()
        assertEquals(listOf("a"), client.updates.value.cards.map { it.id })
        advance(299.0)
        assertEquals(2, feeds)
        advance(1.0)
        assertEquals(3, feeds)
    }

    @Test fun doublesUpToTenMinutesOn5xxAndNetworkErrorsAndStartsOverAfterSuccess() = inApp {
        transport.feed = { refusal(503) }
        client()
        for ((wait, feedsAfter) in listOf(120.0 to 2, 240.0 to 3, 480.0 to 4, 600.0 to 5, 600.0 to 6)) {
            advance(wait - 1)
            assertEquals(feedsAfter - 1, feeds)
            if (feedsAfter == 5) transport.feed = { offline() }
            advance(1.0)
            assertEquals(feedsAfter, feeds)
        }
        transport.feed = { served() }
        advance(600.0)
        assertEquals(7, feeds)
        transport.feed = { refusal(500) }
        advance(60.0)
        advance(119.0)
        assertEquals(8, feeds)
        advance(1.0)
        assertEquals(9, feeds)
    }

    @Test fun sendsTheUsersTokenInAHeaderNeverInTheBodyOrInItsOwnFiles() = inApp {
        host.userId = "u1"
        transport.feed = { served(card("a")) }
        val client = client()
        client.markRead("a")
        advance(2.0)
        for (request in transport.requests) {
            assertEquals("token-u1", request.headers["x-tranthor-identity-token"])
            assertFalse(String(request.body).contains("token-u1"))
        }
        assertTrue(folder.walkTopDown().none { it.isFile && (it.readText().contains("token-u1") || it.readText().contains("Basic write")) })
        assertTrue(folder.walkTopDown().none { it.path.contains("write") })
    }

    @Test fun neverAsksForAKnownCustomersFeedWithoutAToken() = inApp {
        host.userId = "u1"
        host.tokens = { _, _ -> null }
        val client = client()
        assertEquals(InAppRefreshResult.Skipped(InAppSkipReason.IDENTITY_TOKEN_MISSING), client.refresh())
        assertTrue(transport.requests.isEmpty())
    }

    @Test fun asksForANewTokenOnceOnExpiryAndRetries() = inApp {
        host.userId = "u1"
        host.tokens = { _, refused -> if (refused == null) "old" else "new" }
        transport.feed = { if (it.headers["x-tranthor-identity-token"] == "old") refusal(401, "identity_token_expired") else served(card("a")) }
        val client = client()
        assertEquals(listOf("old", "new"), transport.feedRequests.map { it.headers["x-tranthor-identity-token"] })
        assertEquals(listOf("a"), client.updates.value.cards.map { it.id })
    }

    @Test fun doesNotLoopWhenTheNewTokenIsRefusedTooAndAsksAgainLater() = inApp {
        host.userId = "u1"
        var issued = 0
        host.tokens = { _, _ -> "t${++issued}" }
        transport.feed = { refusal(401, "identity_token_expired") }
        client()
        assertEquals(2, feeds)
        advance(300.0)
        assertEquals(4, feeds)
        // The refused one was named, so the provider is asked for another.
        assertTrue(host.asked.any { it.second == "t2" })
    }

    @Test fun aRefusalThatIsNotAboutTheTokenDoesNotRetireIt() = inApp {
        host.userId = "u1"
        transport.feed = { refusal(401, "invalid_write_key") }
        client()
        advance(300.0)
        assertTrue(host.asked.all { it.second == null })
    }

    @Test fun aNewTokenEndsTheWaitAfterARefusal() = inApp {
        host.userId = "u1"
        transport.feed = { refusal(403, "identity_mismatch") }
        client()
        advance(10.0)
        transport.feed = { served(card("a")) }
        host.tokenRevision++
        host.signal(CompanionSignal.IDENTITY_CHANGED)
        settle()
        assertEquals(2, feeds)
    }

    @Test fun aNewCustomerTriesAtOnceAfterThePreviousOneWasRefused() = inApp {
        host.userId = "u1"
        transport.feed = { refusal(401, "identity_token_invalid") }
        client()
        host.identify("u2")
        settle()
        assertEquals(2, feeds)
    }
}
