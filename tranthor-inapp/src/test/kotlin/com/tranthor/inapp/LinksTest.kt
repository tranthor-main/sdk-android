package com.tranthor.inapp

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LinksTest {
    @Test fun allowsHttpsAndAppSchemes() {
        for (url in listOf("https://shop.example.com/a?b=1", "shop://sale", "my.app+x-1://y")) assertTrue(url, InAppLinks.isSafe(url))
    }

    @Test fun neverAllowsDangerousSchemes() {
        for (url in listOf("javascript://x", "JavaScript:alert(1)", "data://text", "file:///etc/hosts", "http://example.com", "HTTP://example.com",
            "intent://scan/#Intent;end", "content://com.example/1", "android-app://com.example", "vbscript://x", "blob://x", "about://blank",
            "java\tscript://x", "shop://a b", " shop://a", "mailto:a@b.c", "/relative", "")) {
            assertFalse(url, InAppLinks.isSafe(url))
            assertFalse(url, InAppLinks.canOpen(url, listOf(url, "")))
        }
    }

    @Test fun opensNothingByDefaultAndOnlyUnderAnAllowedPrefix() {
        assertFalse(InAppLinks.canOpen("shop://sale", emptyList()))
        assertTrue(InAppLinks.canOpen("shop://sale", listOf("shop://")))
        assertTrue(InAppLinks.canOpen("https://shop.example.com/sale", listOf("https://shop.example.com/")))
        assertFalse(InAppLinks.canOpen("https://other.example.com/sale", listOf("https://shop.example.com/")))
    }

    @Test fun aHostOnlyPrefixDoesNotAllowALookalikeHost() {
        val prefix = listOf("https://shop.example.com")
        assertTrue(InAppLinks.canOpen("https://shop.example.com", prefix))
        assertTrue(InAppLinks.canOpen("https://shop.example.com/x", prefix))
        assertFalse(InAppLinks.canOpen("https://shop.example.com.evil.com", prefix))
        assertFalse(InAppLinks.canOpen("https://shop.example.com@evil.com", prefix))
    }
}
