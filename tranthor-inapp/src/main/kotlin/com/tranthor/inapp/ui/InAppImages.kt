package com.tranthor.inapp.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import com.tranthor.inapp.InAppImage
import com.tranthor.inapp.InAppLinks
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Images over `HttpURLConnection` with a small memory cache, so no image library is forced on the app. */
internal object HttpImageSource : InAppImageSource {
    private const val MAX_BYTES = 5 * 1024 * 1024
    private const val MAX_SIDE = 1600
    private const val MAX_REDIRECTS = 3

    private val cache = object : LruCache<String, Bitmap>(16 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    override suspend fun load(image: InAppImage): Bitmap? = withContext(Dispatchers.IO) {
        if (!InAppLinks.isImage(image.url, image.allowedHosts)) return@withContext null
        cache.get(image.url) ?: download(image.url, image.allowedHosts)?.let(::decode)?.also { cache.put(image.url, it) }
    }

    private fun download(start: String, allowedHosts: List<String>?): ByteArray? {
        var url = start
        val deadline = System.nanoTime() + 15_000_000_000L
        repeat(MAX_REDIRECTS + 1) {
            if (!InAppLinks.isImage(url, allowedHosts)) return null
            var connection: HttpURLConnection? = null
            try {
                connection = URL(url).openConnection() as HttpURLConnection
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 10_000
                connection.readTimeout = 10_000
                val status = connection.responseCode
                if (status in 300..399) {
                    url = URI(url).resolve(connection.getHeaderField("Location") ?: return null).toString()
                    return@repeat
                }
                if (status != 200 || connection.contentLength > MAX_BYTES) return null
                val out = ByteArrayOutputStream()
                connection.inputStream.use { input ->
                    val chunk = ByteArray(16 * 1024)
                    while (true) {
                        val count = input.read(chunk)
                        if (count < 0) break
                        if (out.size() + count > MAX_BYTES || System.nanoTime() > deadline) return null
                        out.write(chunk, 0, count)
                    }
                }
                return out.toByteArray()
            } catch (_: Exception) {
                return null
            } finally {
                connection?.disconnect()
            }
        }
        return null
    }

    private fun decode(bytes: ByteArray): Bitmap? = try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > MAX_SIDE) sample *= 2
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    } catch (_: OutOfMemoryError) {
        null
    }
}
