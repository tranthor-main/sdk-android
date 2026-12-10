package com.tranthor.inapp

import com.tranthor.sdk.JsonValue
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class InAppRequest(val url: String, val headers: Map<String, String>, val body: ByteArray)

internal class InAppResponse(
    val status: Int,
    val body: JsonValue? = null,
    /** Seconds, from Retry-After. */
    val retryAfter: Double? = null,
) {
    /** The server's error code, such as `in_app_disabled`. */
    val code: String? get() = body?.get("code")?.stringValue
}

internal interface InAppTransport {
    /** Throws [IOException] only when no response arrived. */
    suspend fun post(request: InAppRequest): InAppResponse
}

/** Redirects are not followed: the write key and token go only to the host given. */
internal class HttpInAppTransport(private val io: CoroutineDispatcher = Dispatchers.IO) : InAppTransport {
    override suspend fun post(request: InAppRequest): InAppResponse = withContext(io) {
        var connection: HttpURLConnection? = null
        try {
            connection = URL(request.url).openConnection() as HttpURLConnection
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.doOutput = true
            connection.requestMethod = "POST"
            connection.connectTimeout = 30_000
            connection.readTimeout = 30_000
            // No streaming mode: the body is small, and with it the JDK throws away the body of a 401, which is where
            // `identity_token_expired` is read from.
            for ((name, value) in request.headers) connection.setRequestProperty(name, value)
            connection.outputStream.use { it.write(request.body) }
            val status = connection.responseCode
            if (status < 0) throw IOException("No HTTP response")
            val retryAfter = retryAfterSeconds(connection.getHeaderField("Retry-After"))
            // An accepted request whose body then fails to arrive was still accepted: answer its status, with no body,
            // so a report batch is not sent again. A refusal is different: its body says why, so that failure stands.
            val bytes = if (status in 200..299) {
                try { read(connection.inputStream) } catch (_: IOException) { null }
            } else read(connection.errorStream)
            val body = bytes?.let { runCatching { JsonValue.parse(String(it, Charsets.UTF_8)) }.getOrNull() }
            InAppResponse(status, body, retryAfter)
        } catch (error: RuntimeException) {
            // A bad header value or URL: nothing arrived.
            throw IOException("Request failed", error)
        } finally {
            connection?.disconnect()
        }
    }

    private fun read(stream: InputStream?): ByteArray? = stream?.use { input ->
        val out = ByteArrayOutputStream()
        val chunk = ByteArray(8192)
        while (true) {
            val count = input.read(chunk)
            if (count < 0) break
            if (out.size() + count > MAX_BODY_BYTES) return null
            out.write(chunk, 0, count)
        }
        out.toByteArray()
    }

    private companion object {
        // 50 items of at most 16 KB each, with room to spare.
        const val MAX_BODY_BYTES = 2 * 1024 * 1024
    }
}

/** Delay-seconds only, and at most an hour. */
internal fun retryAfterSeconds(value: String?): Double? {
    if (value.isNullOrEmpty() || !value.all { it in '0'..'9' }) return null
    val seconds = value.toDoubleOrNull() ?: return null
    return if (seconds > 0) minOf(seconds, 3600.0) else null
}
