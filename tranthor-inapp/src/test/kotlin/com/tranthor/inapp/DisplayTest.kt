package com.tranthor.inapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

internal class DisplayTest : InAppTestBase() {
    private fun World.screen() = FakePresenter().also { presenter = it }

    @Test fun showsOneAtATimeWaitingTheMinimumIntervalAfterEachCloses() = inApp {
        val screen = screen()
        transport.feed = { served(message("a"), message("b")) }
        client()
        assertList(listOf("a"), screen.ids)
        advance(100.0)
        assertList(listOf("a"), screen.ids)
        screen.close(); settle()
        advance(29.0)
        assertList(listOf("a"), screen.ids)
        advance(1.0)
        assertList(listOf("a", "b"), screen.ids)
        advance(1.0)
        assertList(listOf("a shown", "a dismissed close_button", "b shown"), reports)
    }

    @Test fun offersADeclinedMessageAgainAfterTheNextFetch() = inApp {
        val screen = screen()
        var willing = false
        transport.feed = { served(message("a")) }
        client(InAppConfiguration(shouldShow = { willing }))
        assertTrue(screen.presented.isEmpty())
        willing = true
        advance(60.0)
        assertList(listOf("a"), screen.ids)
    }

    @Test fun neverShowsInManualModeInTheBackgroundOrForACard() = inApp {
        val screen = screen()
        transport.feed = { served(message("a"), card("c")) }
        client(InAppConfiguration(autoDisplay = false))
        client(foreground = false)
        advance(100.0)
        assertTrue(screen.presented.isEmpty())
        transport.feed = { served(card("c")) }
        client()
        assertTrue(screen.presented.isEmpty())
    }

    @Test fun waitsWhenTheScreenIsNotReady() = inApp {
        val screen = screen()
        var ready = false
        screen.answer = { if (ready) null else InAppPresentation.NOT_READY }
        transport.feed = { served(message("a")) }
        client()
        advance(0.5)
        assertEquals("One try, then a second's wait", 1, screen.presented.size)
        advance(0.5)
        ready = true
        advance(1.0)
        assertTrue(screen.presented.size >= 2)
        advance(2.0)
        assertList(listOf("a shown"), reports)
    }

    @Test fun skipsAMessageThatCannotBeDrawnAndShowsTheNext() = inApp {
        val screen = screen()
        screen.answer = { if (it.id == "bad") InAppPresentation.SKIPPED else null }
        transport.feed = { served(message("unknown", format = "hologram"), message("bad"), message("good")) }
        client()
        assertList(listOf("bad", "good"), screen.ids)
    }

    @Test fun showsACachedMessageOffline() = inApp {
        transport.feed = { served(message("a")) }
        client().shutdown()
        val screen = screen()
        transport.feed = { offline() }
        client()
        assertList(listOf("a"), screen.ids)
    }

    @Test fun takesDownAMessageOfThePreviousCustomerWithoutReporting() = inApp {
        val screen = screen()
        host.userId = "u1"
        transport.feed = { served(message("a")) }
        client()
        transport.feed = { served() }
        host.identify("u2")
        settle()
        assertEquals(1, screen.dismissals)
        screen.presented.last().events.dismissed(InAppDismissReason.BACK)
        advance(2.0)
        assertTrue(reports.none { it.contains("dismissed") })
    }

    @Test fun reportsShownThenAClickAtOnceAndOpensNothingByDefault() = inApp {
        val screen = screen()
        transport.feed = { served(message("a")) }
        client()
        screen.tap(screen.presented.last().item.content.buttons[0]); settle()
        assertList(listOf("a shown", "a clicked primary"), reports)
        assertTrue(opened.isEmpty())
        assertEquals(1, warnings.size)
    }

    @Test fun notNowIsADismissalThatKeepsTheButtonId() = inApp {
        val screen = screen()
        transport.feed = { served(message("a")) }
        client(InAppConfiguration(allowedLinkPrefixes = listOf("shop://")))
        screen.tap(screen.presented.last().item.content.buttons[1]); settle()
        advance(2.0)
        assertList(listOf("a shown", "a dismissed secondary close_button"), reports)
        assertTrue(opened.isEmpty())
    }

    @Test fun aButtonThatOnlyClosesIsNotPassedToOnAction() = inApp {
        val screen = screen()
        val asked = ArrayList<InAppAction>()
        transport.feed = { served(message("a")) }
        client(InAppConfiguration(onAction = { action, _ -> asked.add(action); InAppActionResult.NOT_HANDLED }))
        screen.tap(screen.presented.last().item.content.buttons[1]); settle()
        advance(2.0)
        assertTrue(asked.isEmpty())
        assertTrue(opened.isEmpty())
        assertList(listOf("a shown", "a dismissed secondary close_button"), reports)
    }

    @Test fun opensAnAllowedLink() = inApp {
        val screen = screen()
        transport.feed = { served(message("a")) }
        client(InAppConfiguration(allowedLinkPrefixes = listOf("shop://")))
        screen.tap(screen.presented.last().item.content.buttons[0]); settle()
        assertList(listOf("shop://sale"), opened)
    }

    @Test fun onActionIsAskedFirstAndAHandledLinkIsNotOpened() = inApp {
        val screen = screen()
        val asked = ArrayList<InAppAction>()
        transport.feed = { served(message("a", tapAction = SHOP)) }
        client(InAppConfiguration(allowedLinkPrefixes = listOf("shop://"),
            onAction = { action, _ -> asked.add(action); InAppActionResult.HANDLED }))
        screen.tap(null); settle()
        assertEquals(listOf<InAppAction>(InAppAction.Url("shop://sale")), asked)
        assertTrue(opened.isEmpty())
        assertList(listOf("a shown", "a clicked"), reports)
    }

    @Test fun aTapOnSomethingWithNoActionIsNotAClick() = inApp {
        transport.feed = { served(message("a"), card("c")) }
        val client = client()
        client.tap(client.updates.value.messages.single())
        client.tap(client.updates.value.cards.single())
        advance(2.0)
        assertList(listOf("c read"), reports)
    }

    @Test fun aTapOnACardWithALinkIsAClickAndARead() = inApp {
        transport.feed = { served(card("c", tapAction = SHOP)) }
        val client = client()
        client.tap(client.updates.value.cards.single())
        advance(2.0)
        assertList(listOf("c clicked", "c read"), reports)
    }

    @Test fun anUnsafeLinkIsNeverOpenedThoughTheTapIsReported() = inApp {
        transport.feed = { served(card("c", tapAction = """{"type":"url","url":"intent://x"}""")) }
        val client = client(InAppConfiguration(allowedLinkPrefixes = listOf("intent://")))
        client.tap(client.updates.value.cards.single())
        advance(2.0)
        assertTrue(opened.isEmpty())
        assertList(listOf("c clicked", "c read"), reports)
    }

    private val PAGE = ""","html":"<p>Hi</p>""""

    private fun World.formats() = transport.feedRequests.last().json["formats"]!!.arrayValue!!.map { it.stringValue }

    @Test fun asksForHtmlOnlyWhenTheSdkDrawsIt() = inApp {
        screen().drawsHtml = true
        client()
        assertEquals(listOf("modal", "banner", "fullscreen", "html"), formats())
        client(InAppConfiguration(autoDisplay = false))
        assertEquals(listOf("modal", "banner", "fullscreen"), formats())
    }

    @Test fun aStoredHtmlMessageIsNotHandedToAnAppThatDrawsItself() = inApp {
        screen().drawsHtml = true
        transport.feed = { served(message("a", format = "html", extra = PAGE), message("b")) }
        val drawing = client(foreground = false)
        drawing.refresh()
        assertEquals(listOf("a", "b"), drawing.updates.value.messages.map { it.id })
        drawing.shutdown()
        transport.feed = { offline() }
        assertEquals(listOf("b"), client(InAppConfiguration(autoDisplay = false)).fetchMessages().map { it.id })
    }

    @Test fun aLinkInTheHtmlIsAClickAndOpensUnderTheLinkRules() = inApp {
        val screen = screen().apply { drawsHtml = true }
        transport.feed = { served(message("a", format = "html", extra = PAGE), message("b", format = "html", extra = PAGE)) }
        client(InAppConfiguration(allowedLinkPrefixes = listOf("shop://"), minimumIntervalSeconds = 0.0))
        assertEquals(InAppFormat.HTML, screen.presented.last().item.format)
        screen.presented.last().events.tapped(null, "shop://coats")
        screen.presented.last().result.complete(InAppPresentation.CLOSED)
        settle()
        assertList(listOf("shop://coats"), opened)
        assertEquals(listOf("a", "b"), screen.ids)
        screen.presented.last().events.tapped(null, "https://elsewhere.example.com")
        settle()
        assertList(listOf("shop://coats"), opened)
        advance(1.0)
        assertTrue("b clicked" in reports)
    }
}
