package com.tranthor.inapp.ui

import android.app.Activity
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.util.Log
import java.lang.ref.WeakReference
import java.util.concurrent.CopyOnWriteArrayList

/** Which Activity is in front. Registered when the app starts, so it is known however late the client is created. */
internal object InAppActivityTracker : InAppActivities, Application.ActivityLifecycleCallbacks {
    private var front = WeakReference<Activity>(null)
    private val listeners = CopyOnWriteArrayList<(Activity?) -> Unit>()
    private var installed = false

    override val resumed: Activity? get() = front.get()

    @Synchronized
    fun install(application: Application) {
        if (installed) return
        installed = true
        application.registerActivityLifecycleCallbacks(this)
    }

    override fun observe(listener: (Activity?) -> Unit): AutoCloseable {
        listeners.add(listener)
        return AutoCloseable { listeners.remove(listener) }
    }

    private fun change(activity: Activity?) {
        front = WeakReference(activity)
        // Called inside the app's own onResume and onPause: a listener that fails must not fail those, or the others.
        for (listener in listeners) {
            try { listener(activity) } catch (error: Exception) { Log.w("TranthorInApp", "In-app screen change failed (${error.javaClass.simpleName})") }
        }
    }

    override fun onActivityResumed(activity: Activity) = change(activity)
    override fun onActivityPaused(activity: Activity) {
        if (front.get() === activity) change(null)
    }
    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
}

/** Runs before `Application.onCreate`; holds no data. */
internal class InAppInitProvider : ContentProvider() {
    override fun onCreate(): Boolean {
        (context?.applicationContext as? Application)?.let(InAppActivityTracker::install)
        return true
    }
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
