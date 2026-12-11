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
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Images over `HttpURLConnection` with a small memory cache, so no image library is forced on the app. */
internal object HttpImageSource : InAppImageSource {
    private const val MAX_BYTES = 5 * 1024 * 1024
    private const val MAX_SIDE = 1600
    private const val MAX_REDIRECTS = 3
    /** As for push images: more pixels than any screen draws, and a small file that claims more is refused. */
    private const val MAX_PIXELS = 16_000_000L
    private const val DEADLINE_NANOS = 15_000_000_000L

    private val cache = object : LruCache<String, Bitmap>(16 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    override suspend fun load(image: InAppImage): Bitmap? = withContext(Dispatchers.IO) {
        if (!InAppLinks.isImage(image.url, image.allowedHosts)) return@withContext null
        cache.get(image.url)?.let { return@withContext it }
        val current = AtomicReference<HttpURLConnection?>()
        coroutineScope {
            // The read below blocks and cannot be cancelled: a caller that gave up closes the connection under it.
            val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
                try { awaitCancellation() } finally { current.get()?.disconnect() }
            }
            val bytes = download(image.url, image.allowedHosts, current)
            watcher.cancel()
            ensureActive()
            bytes?.let(::decode)?.also { cache.put(image.url, it) }
        }
    }

    private fun download(start: String, allowedHosts: List<String>?, current: AtomicReference<HttpURLConnection?>): ByteArray? {
        var url = start
        val deadline = System.nanoTime() + DEADLINE_NANOS
        repeat(MAX_REDIRECTS + 1) {
            if (!InAppLinks.isImage(url, allowedHosts)) return null
            // One budget for the whole download, redirects included.
            val left = ((deadline - System.nanoTime()) / 1_000_000).toInt()
            if (left <= 0) return null
            var connection: HttpURLConnection? = null
            try {
                connection = URL(url).openConnection() as HttpURLConnection
                current.set(connection)
                connection.instanceFollowRedirects = false
                connection.connectTimeout = minOf(10_000, left)
                connection.readTimeout = minOf(10_000, left)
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
                current.set(null)
                connection?.disconnect()
            }
        }
        return null
    }

    private fun decode(bytes: ByteArray): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || bounds.outWidth.toLong() * bounds.outHeight > MAX_PIXELS) return null
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / sample > MAX_SIDE) sample *= 2
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
        } catch (_: OutOfMemoryError) {
            null
        }
    }
}
