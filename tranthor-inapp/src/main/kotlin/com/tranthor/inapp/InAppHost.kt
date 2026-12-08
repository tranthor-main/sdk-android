package com.tranthor.inapp

import com.tranthor.sdk.CompanionIdentity
import com.tranthor.sdk.CompanionListener
import com.tranthor.sdk.CompanionSettings
import com.tranthor.sdk.TranthorSDK

/** What the in-app client needs from the core SDK, so JVM tests can stand in for it. */
internal interface InAppHost {
    val settings: CompanionSettings
    suspend fun identity(): CompanionIdentity
    suspend fun token(userId: String, refused: String?): String?
    fun addListener(listener: CompanionListener): AutoCloseable
}

internal class SdkInAppHost(private val sdk: TranthorSDK) : InAppHost {
    override val settings: CompanionSettings = sdk.companionSettings()
    override suspend fun identity(): CompanionIdentity = sdk.companionIdentity()
    override suspend fun token(userId: String, refused: String?): String? = sdk.companionToken(userId, refused)
    override fun addListener(listener: CompanionListener): AutoCloseable = sdk.addCompanionListener(listener)
}
