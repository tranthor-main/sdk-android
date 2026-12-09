package com.tranthor.inapp

import com.tranthor.sdk.JsonValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ParsingTest {
    private fun parse(json: String, hosts: List<String>? = null) = parseInAppItem(JsonValue.parse(json), hosts)

    @Test fun readsAnItemAsTheServerServesIt() {
        val item = parse("""{"v":1,"id":"7c1d","kind":"message","format":"modal","priority":3,"pinned":false,"read":false,"state":"pending",
            "createdAt":"2026-11-24T09:00:00.000Z","expiresAt":"2026-12-08T09:00:00.000Z",
            "content":{"title":"Welcome, Sam","body":"Your first order ships free.","image":{"url":"https://cdn.example.com/h.jpg","alt":"Summer","placement":"above"},
              "buttons":$BUTTONS,"tapAction":null,"data":{"campaign":"welcome"},"modal":{"presentation":"dialog"},"card":null},
            "theme":{"background":"#FFFFFF","text":"#111","buttonBackground":"#C8A24B","buttonText":"#FFFFFF","secondaryButtonText":"#C8A24B","cornerRadius":12,"fontFamily":"Inter"}}""")!!
        assertEquals("7c1d", item.id)
        assertEquals(InAppKind.MESSAGE, item.kind)
        assertEquals(InAppFormat.MODAL, item.format)
        assertEquals(3, item.priority)
        assertEquals(1_795_510_800_000L, item.createdAt)
        assertEquals(1_796_720_400_000L, item.expiresAt)
        assertEquals("Welcome, Sam", item.content.title)
        assertEquals("https://cdn.example.com/h.jpg", item.content.image?.url)
        assertEquals(InAppImagePlacement.ABOVE, item.content.image?.placement)
        assertEquals(listOf("primary", "secondary"), item.content.buttons.map { it.id })
        assertEquals(InAppAction.Url("shop://sale"), item.content.buttons[0].action)
        assertEquals(InAppAction.Dismiss, item.content.buttons[1].action)
        assertEquals(mapOf("campaign" to "welcome"), item.content.data)
        assertEquals(InAppModalStyle.DIALOG, item.content.modalStyle)
        assertEquals("#111", item.theme.text)
        assertEquals(12.0, item.theme.cornerRadius)
        assertEquals("Inter", item.theme.fontFamily)
    }

    @Test fun readsBannerCardAndTapAction() {
        val banner = parse(message("b", format = "banner", tapAction = SHOP, extra = ""","banner":{"position":"bottom","autoDismissSeconds":2}"""))!!
        assertEquals(InAppBannerPosition.BOTTOM, banner.content.banner?.position)
        assertEquals(5.0, banner.content.banner?.autoDismissSeconds)
        assertEquals("shop://sale", banner.content.tapAction)
        val card = parse("""{"v":1,"id":"c","kind":"card","expiresAt":"2099-01-01T00:00:00Z","content":{"card":{"category":"offers"}},"theme":{}}""")!!
        assertEquals("offers", card.content.category)
        assertNull(card.format)
        assertEquals(4_070_908_800_000L, card.expiresAt)
    }

    @Test fun aCardHasNoFormatWhateverTheServerSent() {
        assertEquals(null, parse(card("c").replace(""""format":null""", """"format":"modal""""))!!.format)
    }

    @Test fun narrowsWhatItCannotTrust() {
        val item = parse("""{"v":1,"id":"x","kind":"message","format":"hologram","expiresAt":"2099-01-01T00:00:00.000Z",
            "content":{"title":7,"body":"","image":{"url":"http://cdn.example.com/h.jpg"},
              "buttons":[{"id":"a","label":"A","action":{"type":"launch_rocket"}},{"id":"b","action":$SHOP},{"id":"c","label":"C","action":$SHOP},
                {"id":"d","label":"D","action":$SHOP},{"id":"e","label":"E","action":$SHOP}],
              "data":{"a":1,"b":"two"}},
            "theme":{"background":"red","text":"#12345","buttonText":"#abc","cornerRadius":900,"fontFamily":"a;b"}}""")!!
        assertNull(item.format)
        assertNull(item.content.title)
        assertNull(item.content.body)
        assertNull(item.content.image)
        assertEquals(listOf("c", "d"), item.content.buttons.map { it.id })
        assertEquals(mapOf("b" to "two"), item.content.data)
        assertNull(item.theme.background)
        assertNull(item.theme.text)
        assertEquals("#abc", item.theme.buttonText)
        assertEquals(48.0, item.theme.cornerRadius)
        assertNull(item.theme.fontFamily)
    }

    @Test fun skipsAnUnreadableItem() {
        assertNotNull(parse(message("ok")))
        assertNull(parse(message("v2").replace("\"v\":1", "\"v\":2")))
        assertNull(parse(message("").replace("\"id\":\"\"", "\"id\":\"\"")))
        assertNull(parse(message("k").replace("\"kind\":\"message\"", "\"kind\":\"placement\"")))
        assertNull(parse(message("d", expiresAt = "soon")))
        assertNull(parse("\"nonsense\""))
    }

    @Test fun readsDatesWithAnOffsetAndWritesUtcWithMilliseconds() {
        assertEquals(parseIsoMillis("2026-11-24T09:00:00Z"), parseIsoMillis("2026-11-24T13:00:00.000+04:00"))
        assertEquals("2026-11-24T09:00:00.007Z", isoTimestamp(parseIsoMillis("2026-11-24T09:00:00.007Z")!!))
        assertEquals(parseIsoMillis("2028-03-01T00:00:00Z")!! - 86_400_000, parseIsoMillis("2028-02-29T00:00:00Z"))
        for (impossible in listOf("2026-02-31T09:00:00Z", "2027-02-29T09:00:00Z", "2026-04-31T09:00:00Z", "2026-11-24T24:00:00Z",
            "2026-11-24T09:60:00Z", "2026-11-24T09:00:60Z", "2026-11-24T09:00:00+24:00", "2026-11-24T09:00:00+04:60")) {
            assertEquals(impossible, null, parseIsoMillis(impossible))
        }
    }
}
