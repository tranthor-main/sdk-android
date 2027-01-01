package com.tranthor.inapp

import java.security.MessageDigest
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HtmlTest {
    private val buttons = listOf(
        InAppButton("primary", "Shop", InAppAction.Url("shop://sale")), InAppButton("secondary", "Not now", InAppAction.Dismiss))

    @Test fun thePolicyNamesTheBridgeByItsHashAndNothingElseRuns() {
        val hash = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(InAppHtml.BRIDGE.toByteArray()))
        assertEquals(hash, InAppHtml.BRIDGE_HASH)
        val page = InAppHtml.document("<p>Hi</p>", null)
        for (rule in listOf("default-src 'none'", "script-src 'sha256-$hash';", "connect-src 'none'", "frame-src 'none'", "form-action 'none'",
            "base-uri 'none'", "img-src https:;", "font-src https:;", "style-src 'unsafe-inline';")) assertTrue(rule, rule in page)
        assertTrue("<script>${InAppHtml.BRIDGE}</script>" in page)
        assertTrue("<body><p>Hi</p></body>" in page)
    }

    @Test fun imagesAndFontsLoadOnlyFromTheHostsTheAppNames() {
        val page = InAppHtml.document("", listOf("cdn.example.com", "x.com; script-src *", "a b", "y.com\n"))
        assertTrue("img-src https://cdn.example.com;" in page)
        assertTrue("font-src https://cdn.example.com;" in page)
        assertFalse("x.com" in page)
        assertFalse("y.com" in page)
        assertTrue("img-src 'none'" in InAppHtml.document("", emptyList()))
    }

    @Test fun onlyAnHtmlMessageHasHtml() {
        val html = ""","html":"<p>Hi</p>""""
        assertEquals("<p>Hi</p>", item(message("a", format = "html", extra = html)).content.html)
        assertNull(item(message("b", extra = html)).content.html)
    }

    @Test fun drawsOnlyHtmlOfASensibleSize() {
        assertFalse(InAppHtml.canDraw(null))
        assertFalse(InAppHtml.canDraw(""))
        assertTrue(InAppHtml.canDraw("a".repeat(InAppHtml.MAXIMUM_LENGTH)))
        assertFalse(InAppHtml.canDraw("a".repeat(InAppHtml.MAXIMUM_LENGTH + 1)))
    }

    @Test fun aMarkedButtonDoesWhatThatButtonDoes() {
        assertEquals(InAppHtmlEvent.Tap("primary", null), InAppHtml.event("""{"action":"tap","button":"primary"}""", buttons))
        assertEquals(InAppHtmlEvent.Tap("secondary", null), InAppHtml.event("""{"action":"tap","button":"secondary"}""", buttons))
        assertNull(InAppHtml.event("""{"action":"tap","button":"third"}""", buttons))
    }

    @Test fun aLinkGoesFirstAndCountsForAButtonThatGoesSomewhere() {
        val link = "https://shop.example.com/x"
        assertEquals(InAppHtmlEvent.Tap(null, link), InAppHtml.event("""{"action":"tap","link":"$link"}""", buttons))
        assertEquals(InAppHtmlEvent.Tap("primary", link), InAppHtml.event("""{"action":"tap","button":"primary","link":"$link"}""", buttons))
        assertEquals(InAppHtmlEvent.Tap(null, link), InAppHtml.event("""{"action":"tap","button":"secondary","link":"$link"}""", buttons))
    }

    @Test fun anUnsafeLinkIsNothing() {
        for (link in listOf("javascript:alert(1)", "data:text/html,x", "file:///etc/hosts", "http://example.com", "intent://x", "#top", "")) {
            assertNull(link, InAppHtml.event("""{"action":"tap","link":"$link"}""", buttons))
        }
    }

    @Test fun readsCloseAndLayoutAndIgnoresTheRest() {
        assertEquals(InAppHtmlEvent.Close, InAppHtml.event("""{"action":"close"}""", buttons))
        assertEquals(InAppHtmlEvent.Layout(true, 0xFFFF0033.toInt(), null),
            InAppHtml.event("""{"action":"layout","hasClose":true,"top":"rgb(255, 0, 51)","bottom":"url(x)"}""", buttons))
        assertEquals(InAppHtmlEvent.Layout(false, null, null), InAppHtml.event("""{"action":"layout","top":"rgb(1, 2, 999)"}""", buttons))
        for (bad in listOf("", "not json", "[]", "{}", """{"action":"open"}""")) assertNull(bad, InAppHtml.event(bad, buttons))
    }
}
