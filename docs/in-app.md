# In-app messages and content cards

`tranthor-inapp` shows the messages and content cards waiting for the person using your app. A **message** (modal, banner or full screen) appears by itself. **Content cards** sit in a list wherever you put it. `tranthor-inapp-compose` adds the cards as composables.

In-app messaging has to be turned on for your workspace.

## Set up

In-app ships in the 0.4.0 beta. If your app is written in Kotlin, it needs Kotlin 2.0 or newer. Add the one you need; each brings the matching `tranthor-sdk`:

```kotlin
implementation("com.tranthor:tranthor-inapp:0.4.0-beta.2")          // Views
implementation("com.tranthor:tranthor-inapp-compose:0.4.0-beta.2")  // Compose; includes tranthor-inapp
```

Create one instance after the SDK and keep it:

```kotlin
val sdk = TranthorSDK.configure(applicationContext, Configuration(
    writeKey = "<your write key>",
    identityTokenProvider = { userId -> myBackend.identityTokenFor(userId) },
))
val inApp = TranthorInApp.create(applicationContext, sdk, InAppConfiguration(
    allowedLinkPrefixes = listOf("myapp://", "https://shop.example.com/"),
))
```

It uses the SDK's host, write key, app ID and identity tokens, and follows whoever the SDK has signed in: `identify` and `reset` change the feed. The host is the Tranthor **API**, not the dashboard; a feed refused with a plain 404 usually means the wrong host, and is logged under `TranthorInApp`.

## Identity tokens

Reading a signed-in customer's feed always needs an **identity token**, whatever your workspace's verification mode: a JWT your server signs for that user ID. `TranthorInApp` uses the SDK's own tokens, from `identityTokenProvider` or `identify(userId, identityToken = …)` (see [Identity verification](../README.md#identity-verification)). Without either, nothing is requested for a signed-in customer; anonymous visitors are still served. Never put the identity secret in an app.

When the server says a token has expired, the provider is asked for a new one and the request is sent once more; reports wait on the device while the token stays expired. A request the server refuses for another reason (a 4xx other than 408, 425 and 429, such as a token it rejects as invalid or a wrong write key) is not sent again: those reports are dropped.

## Messages

Messages are shown one at a time, in the server's order, with `minimumIntervalSeconds` (30) between them. They wait while no Activity of yours is resumed and focused (so not over a permission dialog, a share sheet or your own dialog) and during a phone or VoIP call. Return `false` from `shouldShow` to hold one back, for example during checkout; it is offered again after the next fetch.

A message is drawn over the current Activity, without the `SYSTEM_ALERT_WINDOW` permission, with its own colors, corner radius and font (the font only if your app has a font resource of that name). It stays when the Activity changes or rotates.

| Format | Phone | Tablet (`sw600dp`) |
| --- | --- | --- |
| Modal | Bottom sheet, or a centered dialog when the message asks for one | Dialog |
| Banner | Top or bottom; touches elsewhere reach your app | Same |
| Full screen | Full screen with a close button | Same |
| HTML | Full screen, clear of the system bars | Same |

Images load only over `https` (from `allowedImageHosts` when set), up to 5 MB, before the message shows. If one fails, the message shows without it, or is skipped if it has no text.

### HTML messages

A message your team designed in HTML is drawn in a web view that fills the screen clear of the system bars. Only the SDK's own script runs in it, links, forms and refreshes never navigate, and it reaches no files or storage. Images and fonts load over `https` only, from `allowedImageHosts` when set. Stylesheets from other servers load only from those hosts, and not at all when it is not set.

A button or link in it that opens something goes through `onAction` and `allowedLinkPrefixes` like any other. A button that only closes does not ask `onAction`, and a link the SDK considers unsafe, such as `http:` or `javascript:`, does nothing. If the message has no close control a finger can reach, the SDK adds one; it also appears after any tap that leaves the message open. The message is loaded before it is shown, for up to 10 seconds. If its web page crashes or Android ends it, the message is taken down; after the app was paused, it is drawn again first, once each time. On a new screen, or after a rotation, the message appears once it is loaded there. Its text does not follow the font scale. HTML messages need Android 8 (API 26); older devices do not receive them.

### Manual mode

With `autoDisplay = false` nothing is shown for you, and HTML messages are not sent. An app that leaves automatic display on can still find HTML messages in `fetchMessages()`; skip them, because the SDK shows them and does not expose their markup. Read `inApp.fetchMessages()`, draw them yourself, and report what happened:

```kotlin
inApp.reportShown(item.id)
inApp.tap(item, button)                                        // reports, then handles the link
inApp.dismiss(item.id, InAppDismissReason.CLOSE_BUTTON)
```

## Content cards

Compose:

```kotlin
ContentCardList(inApp, empty = { Text("Nothing new") })
```

Views:

```kotlin
ContentCardListView(context).also { it.bind(inApp) }
```

The list shows pinned cards first, then newest. It reports a card shown after it has been half visible for a second, marks it read when tapped, and dismisses it on a swipe (or the "Dismiss" accessibility action).

To lay cards out yourself, follow `inApp.updates` (a `StateFlow`) and draw each with `ContentCard` or `ContentCardView`, or with your own views and `reportShown`, `tap` and `dismiss`. `updates.value.unreadCount` is for a badge.

## Taps and links

For a tap that goes somewhere (a button with a link, or an item with a tap link), your `onAction` is asked first. If it returns `HANDLED`, the SDK only records the tap. Otherwise the SDK opens a link only if it starts with one of `allowedLinkPrefixes`, which is **empty by default**. `javascript:`, `data:`, `file:`, `http:` and `intent:` links are never opened.

A button that only closes (such as "Not now") is recorded as **dismissed**, with the button's id, not as clicked, and `onAction` is not asked.

## When it talks to Tranthor

It fetches after `identify` and `reset`, when the app comes to the foreground, every 60 seconds while it stays there (longer if the server asks), a few seconds after a track event is delivered, and on `refresh()`. Never in the background. A `429` or server error backs off; the response that in-app messaging is off stops it for an hour.

Reports are queued on disk and sent in batches, so they survive being offline: at most 500, for 7 days.

While the SDK is opted out, nothing is requested or kept. After `reset()`, the previous customer's cached items and unsent reports are removed.

## Accessibility

Modals and full screens take TalkBack and keyboard focus, and nothing behind them can be reached; a banner is announced without taking focus. When a message closes, keyboard focus returns to the view that had it (a Compose screen gets none back, so that no field opens the keyboard by itself) and TalkBack picks the screen up again on its own. The close button is labelled and at least 48 dp, back and escape dismiss a modal or full screen, images use their alt text, text follows the font scale up to 1.4× and scrolls, and with animations turned off messages fade instead of sliding. A banner never closes by itself while TalkBack is running, and leaves back to your app.

## Screenshot tests

```sh
./gradlew :tranthor-inapp:testDebugUnitTest -Ptranthor.screenshots=verify   # or =record after an intended change
```

The images in `tranthor-inapp/src/test/screenshots` were recorded on macOS; text renders a little differently elsewhere, so they are not part of the ordinary test run.

## Try it with the example app

The example has an **In-app** section. To run it against a Tranthor API on your computer (port 3001), with an emulator or a USB device:

1. In your workspace, turn in-app messaging on, and copy the write key.
2. To receive messages sent to a customer, create an identity secret (Settings, Authentication), then make a token:

   ```sh
   read -rs TRANTHOR_IDENTITY_SECRET && export TRANTHOR_IDENTITY_SECRET   # paste the secret
   scripts/mint-identity-token.py <userId> | pbcopy
   ```

3. Install the app and let it reach your computer:

   ```sh
   ./gradlew :example:installDebug
   adb reverse tcp:3001 tcp:3001
   ```

4. In the app, enter the write key and the host `http://127.0.0.1:3001` and press **Configure**. Enter the user ID, paste the token and press **Identify**. Leave the token empty and the user ID unused to read as an anonymous visitor.
5. Send an in-app message to that customer from Tranthor. It appears within a minute, or at once with **Refresh**. Cards are behind **Cards**.

The example allows plain `http` to `127.0.0.1` and `10.0.2.2` only.
