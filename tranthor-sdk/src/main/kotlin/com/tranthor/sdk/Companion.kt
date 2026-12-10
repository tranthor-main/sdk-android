package com.tranthor.sdk

import java.io.File

/** What tranthor-inapp needs to call the same API the same way. [writeKey] is never printed. */
@InternalTranthorApi
public class CompanionSettings internal constructor(
    /** The configured host, without trailing slashes. */
    public val host: String,
    public val writeKey: String,
    /** The `x-tranthor-app-id` the core sends, or null. */
    public val appId: String?,
    /** The folder this instance keeps its queue in; a companion module keeps its files below it. */
    public val directory: File,
) {
    override fun toString(): String = "CompanionSettings(host=$host, appId=$appId)"
}

/**
 * Who is signed in. [tokenRevision] rises each time `identify` is given an identity token. [optOutCount] rises each time
 * an opt-out takes effect, so one that an opt-in already followed is still seen as one.
 */
@InternalTranthorApi
public class CompanionIdentity internal constructor(
    public val userId: String?,
    public val anonymousId: String,
    public val optedOut: Boolean,
    public val tokenRevision: Long,
    public val optOutCount: Long,
) {
    override fun toString(): String =
        "CompanionIdentity(signedIn=${userId != null}, optedOut=$optedOut, tokenRevision=$tokenRevision, optOutCount=$optOutCount)"
}

@InternalTranthorApi
public enum class CompanionSignal {
    /** `identify`, `reset`, `optOut` or `optIn` ran: read the identity again. */
    IDENTITY_CHANGED,
    /** A batch holding a track event was delivered. */
    TRACK_DELIVERED,
}

/** Runs on the SDK's serial executor: return promptly. */
@InternalTranthorApi
public fun interface CompanionListener {
    public fun onSignal(signal: CompanionSignal)
}
