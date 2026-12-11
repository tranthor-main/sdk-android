package com.example.consumer

import android.content.Context
import androidx.compose.runtime.Composable
import com.tranthor.inapp.InAppConfiguration
import com.tranthor.inapp.TranthorInApp
import com.tranthor.inapp.compose.ContentCardList
import com.tranthor.push.PushNotification
import com.tranthor.sdk.Configuration
import com.tranthor.sdk.TranthorSDK

suspend fun start(context: Context): TranthorInApp {
    val sdk = TranthorSDK.configure(context, Configuration(writeKey = "wk"))
    sdk.track("Consumer Compiled")
    return TranthorInApp.create(context, sdk, InAppConfiguration(allowedLinkPrefixes = listOf("myapp://")))
}

@Composable
fun Cards(inApp: TranthorInApp) {
    ContentCardList(inApp, empty = {})
}

fun pushType(): Class<PushNotification> = PushNotification::class.java
