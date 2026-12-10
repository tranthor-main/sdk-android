package com.tranthor.sdk

import java.io.File
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** What a companion module (in-app) reads from the core: who is signed in, their token, and when to look again. */
class CompanionTest {
    private val root: File = tempRoot("tranthor-companion")
    private val opened = CopyOnWriteArrayList<TranthorSDK>()
    private var namespaces = 0

    @After fun stop() {
        runBlocking { opened.forEach { it.shutdown() } }
        root.deleteRecursively()
    }

    private fun b64(text: String) = Base64.getUrlEncoder().withoutPadding().encodeToString(text.toByteArray())
    private fun jwt(user: String, nonce: String = "n") =
        "${b64("""{"alg":"HS256"}""")}.${b64("""{"sub":"$user","exp":${System.currentTimeMillis() / 1000 + 3600},"jti":"$nonce"}""")}.sig"

    private suspend fun sdk(
        provider: (suspend (String) -> String?)? = null,
        appId: String? = null,
        transport: SdkTransport = NoopTransport,
        namespace: String = "companion-${namespaces++}",
    ): TranthorSDK = configureJvm(
        Configuration("Basic companion==", host = "https://api.example.test/", batchSize = 100, flushIntervalMs = 61_000,
            storageDirectory = root, storageNamespace = namespace, identityTokenProvider = provider, appId = appId),
        transport = transport, platform = JvmPlatform(packageName = "com.example.shop"),
    ).also { opened.add(it) }

    @Test fun settingsAreTheOnesTheCoreSendsWith() = runBlocking {
        val settings = sdk().companionSettings()
        assertEquals("https://api.example.test", settings.host)
        assertEquals("Basic companion==", settings.writeKey)
        assertEquals("com.example.shop", settings.appId)
        assertNotNull(settings.directory.takeIf { it.isDirectory })
        assertEquals("com.example.other", sdk(appId = "com.example.other").companionSettings().appId)
    }

    @Test fun identityFollowsIdentifyResetAndConsent() = runBlocking {
        val sdk = sdk()
        val first = sdk.companionIdentity()
        assertNull(first.userId)
        assertEquals(sdk.anonymousId, first.anonymousId)
        assertEquals(false, first.optedOut)

        sdk.identify("u_1")
        val signedIn = sdk.companionIdentity()
        assertEquals("u_1", signedIn.userId)
        assertEquals(first.tokenRevision, signedIn.tokenRevision)

        sdk.identify("u_1", identityToken = jwt("u_1"))
        assertEquals(first.tokenRevision + 1, sdk.companionIdentity().tokenRevision)

        sdk.reset()
        assertNull(sdk.companionIdentity().userId)

        sdk.optOut()
        assertEquals(true, sdk.companionIdentity().optedOut)
    }

    @Test fun optOutsAreCountedOnceEachAndTheCountSurvivesARestart() = runBlocking {
        val first = sdk(namespace = "counted")
        assertEquals(0L, first.companionIdentity().optOutCount)
        first.optOut()
        first.optOut()
        assertEquals(1L, first.companionIdentity().optOutCount)
        first.optIn()
        assertEquals(1L, first.companionIdentity().optOutCount)
        first.optOut()
        first.optIn()
        assertEquals(2L, first.companionIdentity().optOutCount)
        first.shutdown()
        assertEquals(2L, sdk(namespace = "counted").companionIdentity().optOutCount)
    }

    @Test fun aDamagedOrMissingCountFileCountsAsNoneAndNeverStopsTheSdk() = runBlocking {
        val first = sdk(namespace = "damaged")
        first.optOut()
        first.optIn()
        first.shutdown()
        val file = root.walkTopDown().first { it.name == "optouts.json" }
        file.writeText("not json")
        val damaged = sdk(namespace = "damaged")
        assertEquals(0L, damaged.companionIdentity().optOutCount)
        damaged.shutdown()
        file.delete()
        assertEquals(0L, sdk(namespace = "damaged").companionIdentity().optOutCount)
    }

    @Test fun tokenIsTheCachedOneForTheSignedInUserOnly() = runBlocking {
        val sdk = sdk()
        val token = jwt("u_1")
        assertNull(sdk.companionToken("u_1"))
        sdk.identify("u_1", identityToken = token)
        assertEquals(token, sdk.companionToken("u_1"))
        assertNull(sdk.companionToken("u_2"))
        // Nothing can replace a refused token without a provider.
        assertNull(sdk.companionToken("u_1", refused = token))
        // The cache keeps it: delivery owns it.
        assertEquals(token, sdk.companionToken("u_1"))
    }

    @Test fun providerSuppliesAMissingOrRefusedToken() = runBlocking {
        val asked = AtomicInteger()
        val sdk = sdk(provider = { jwt(it, "n${asked.incrementAndGet()}") })
        sdk.identify("u_1")
        val first = sdk.companionToken("u_1")
        assertNotNull(first)
        assertEquals(first, sdk.companionToken("u_1"))
        assertEquals(1, asked.get())
        val second = sdk.companionToken("u_1", refused = first)
        assertNotNull(second)
        assertEquals(2, asked.get())
    }

    @Test fun noTokenForACustomerWhoOptedOutWhileTheProviderWasAsked() = runBlocking {
        val answer = CompletableDeferred<String>()
        val sdk = sdk(provider = { answer.await() })
        sdk.identify("u_1")
        val call = async { sdk.companionToken("u_1") }
        delay(100)
        sdk.optOut()
        answer.complete(jwt("u_1"))
        assertNull(call.await())
    }

    @Test fun twoCallersShareOneProviderCall() = runBlocking {
        val asked = AtomicInteger()
        val answer = CompletableDeferred<String>()
        val sdk = sdk(provider = { asked.incrementAndGet(); answer.await() })
        sdk.identify("u_1")
        val calls = listOf(async { sdk.companionToken("u_1") }, async { sdk.companionToken("u_1") })
        delay(100)
        val token = jwt("u_1")
        answer.complete(token)
        assertEquals(listOf(token, token), calls.awaitAll())
        assertEquals(1, asked.get())
    }

    @Test fun listenersHearIdentityChangesAndDeliveredTrackEventsUntilClosed() = runBlocking {
        val sdk = sdk()
        val signals = CopyOnWriteArrayList<CompanionSignal>()
        val registration = sdk.addCompanionListener { signals.add(it) }

        sdk.identify("u_1")
        sdk.flush()
        assertEquals(listOf(CompanionSignal.IDENTITY_CHANGED), signals.toList())

        sdk.track("Added to Cart")
        sdk.flush()
        assertEquals(listOf(CompanionSignal.IDENTITY_CHANGED, CompanionSignal.TRACK_DELIVERED), signals.toList())

        signals.clear()
        sdk.reset()
        sdk.optOut()
        sdk.optIn()
        assertEquals(List(3) { CompanionSignal.IDENTITY_CHANGED }, signals.toList())

        signals.clear()
        registration.close()
        sdk.identify("u_2")
        assertEquals(emptyList<CompanionSignal>(), signals.toList())
    }

    @Test fun aListenerThatThrowsDoesNotBreakTheCall() = runBlocking {
        val sdk = sdk()
        val later = CopyOnWriteArrayList<CompanionSignal>()
        sdk.addCompanionListener { error("companion bug") }
        sdk.addCompanionListener { throw NotImplementedError("companion error") }
        sdk.addCompanionListener { later.add(it) }
        sdk.identify("u_1")
        assertEquals("u_1", sdk.userId)
        assertEquals("The listeners after a failing one still hear it", listOf(CompanionSignal.IDENTITY_CHANGED), later.toList())
    }
}
