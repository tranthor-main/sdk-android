package com.tranthor.inapp.ui

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.util.Log
import android.view.accessibility.AccessibilityManager
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.tranthor.inapp.HttpInAppTransport
import com.tranthor.inapp.InAppClock
import com.tranthor.inapp.InAppConfiguration
import com.tranthor.inapp.SdkInAppHost
import com.tranthor.inapp.TranthorInApp
import com.tranthor.sdk.TranthorSDK
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private const val TAG = "TranthorInApp"

internal suspend fun createInApp(context: Context, sdk: TranthorSDK, configuration: InAppConfiguration): TranthorInApp {
    val application = context.applicationContext as Application
    InAppActivityTracker.install(application)
    val presenter = InAppOverlayPresenter(InAppActivityTracker, HttpImageSource,
        ready = { activity ->
            // A system dialog, a share sheet or the app's own dialog holds the window focus; a call changes the audio mode.
            val audio = activity.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            activity.window.decorView.isAttachedToWindow && activity.hasWindowFocus() &&
                (audio == null || audio.mode == AudioManager.MODE_NORMAL)
        },
        screenReader = { (it.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager)?.isTouchExplorationEnabled == true },
        allowedHosts = configuration.allowedImageHosts)
    val inApp = TranthorInApp(
        configuration, SdkInAppHost(sdk), HttpInAppTransport(),
        InAppClock(System::currentTimeMillis) { delay(it) },
        Dispatchers.IO.limitedParallelism(1), Dispatchers.Main, presenter,
        uuid = { UUID.randomUUID().toString() },
        opener = { url ->
            try {
                application.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: ActivityNotFoundException) {
                Log.w(TAG, "No app can open the link of an in-app item")
            }
        },
        log = { Log.w(TAG, it) },
    )
    val observer = object : DefaultLifecycleObserver {
        override fun onStart(owner: LifecycleOwner) = inApp.enterForeground()
        override fun onStop(owner: LifecycleOwner) = inApp.enterBackground()
    }
    val foreground = withContext(Dispatchers.Main) {
        ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
    }
    inApp.start(foreground)
    withContext(Dispatchers.Main) {
        val lifecycle = ProcessLifecycleOwner.get().lifecycle
        lifecycle.addObserver(observer)
        // Adding the observer replays onStart, never onStop: an app that left between the reading above and here is told now.
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) inApp.enterBackground()
        inApp.onShutdown {
            android.os.Handler(android.os.Looper.getMainLooper()).post { ProcessLifecycleOwner.get().lifecycle.removeObserver(observer) }
        }
    }
    return inApp
}
