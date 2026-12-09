package com.tranthor.inapp

import com.tranthor.sdk.CompanionListener
import com.tranthor.sdk.TranthorSDK
import java.io.File

/** The core's settings as the in-app client uses them. [writeKey] is never printed. */
internal class InAppHostSettings(
    /** The configured host, without trailing slashes. */
    val host: String,
    val writeKey: String,
    /** The `x-tranthor-app-id` the core sends, or null. */
    val appId: String?,
    /** The folder the core keeps its queue in; in-app keeps its files below it. */
    val directory: File,
)

/** Who is signed in. [tokenRevision] rises each time `identify` is given an identity token. */
internal class InAppHostIdentity(
    val userId: String?,
    val anonymousId: String,
    val optedOut: Boolean,
    val tokenRevision: Long,
)

/** What the in-app client needs from the core SDK, so JVM tests can stand in for it. */
internal interface InAppHost {
    val settings: InAppHostSettings
    suspend fun identity(): InAppHostIdentity
    suspend fun token(userId: String, refused: String?): String?
    fun addListener(listener: CompanionListener): AutoCloseable
}

internal class SdkInAppHost(private val sdk: TranthorSDK) : InAppHost {
    override val settings: InAppHostSettings =
        sdk.companionSettings().let { InAppHostSettings(it.host, it.writeKey, it.appId, it.directory) }
    override suspend fun identity(): InAppHostIdentity =
        sdk.companionIdentity().let { InAppHostIdentity(it.userId, it.anonymousId, it.optedOut, it.tokenRevision) }
    override suspend fun token(userId: String, refused: String?): String? = sdk.companionToken(userId, refused)
    override fun addListener(listener: CompanionListener): AutoCloseable = sdk.addCompanionListener(listener)
}
