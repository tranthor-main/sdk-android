package com.tranthor.inapp

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/** `HttpInAppTransport` against a real HTTP/1.1 server on the loopback interface. */
class HttpTransportTest {
    private class Seen(val path: String, val method: String, val headers: Map<String, String>, val body: String)
    private class Answer(val status: Int, val body: String? = null, val headers: Map<String, String> = emptyMap(), val cutShort: Boolean = false)

    private lateinit var server: ServerSocket
    private val seen = Collections.synchronizedList(ArrayList<Seen>())
    @Volatile private var answer = Answer(204)
    private val port get() = server.localPort

    @Before fun start() {
        server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            while (true) {
                val socket = try { server.accept() } catch (_: Exception) { break }
                thread(isDaemon = true) { socket.use { runCatching { serve(it) } } }
            }
        }
    }

    @After fun stop() = server.close()

    private fun serve(socket: Socket) {
        val input = socket.getInputStream()
        val (method, path) = line(input).split(' ')
        val headers = LinkedHashMap<String, String>()
        while (true) {
            val next = line(input)
            if (next.isEmpty()) break
            headers[next.substringBefore(':').trim().lowercase()] = next.substringAfter(':').trim()
        }
        val body = ByteArray(headers["content-length"]?.toInt() ?: 0)
        var read = 0
        while (read < body.size) read += input.read(body, read, body.size - read).also { if (it < 0) return }
        seen.add(Seen(path, method, headers, String(body, Charsets.UTF_8)))
        val reply = if (path == "/elsewhere") Answer(200, """{"followed":true}""") else answer
        val bytes = reply.body?.toByteArray(Charsets.UTF_8) ?: ByteArray(0)
        val head = StringBuilder("HTTP/1.1 ${reply.status} Status\r\nConnection: close\r\nContent-Length: ${bytes.size + if (reply.cutShort) 64 else 0}\r\n")
        if (reply.body != null) head.append("Content-Type: application/json\r\n")
        for ((name, value) in reply.headers) head.append("$name: $value\r\n")
        socket.getOutputStream().apply { write((head.toString() + "\r\n").toByteArray(Charsets.ISO_8859_1)); write(bytes); flush() }
    }

    private fun line(input: InputStream): String {
        val out = ByteArrayOutputStream()
        while (true) {
            val next = input.read()
            if (next < 0 || next == '\n'.code) break
            if (next != '\r'.code) out.write(next)
        }
        return String(out.toByteArray(), Charsets.ISO_8859_1)
    }

    private fun post(path: String = "/api/public/apps/in-app/feed"): InAppResponse = runBlocking {
        HttpInAppTransport().post(InAppRequest(
            "http://127.0.0.1:$port$path",
            mapOf("Authorization" to "Basic write==", "Content-Type" to "application/json", "x-tranthor-identity-token" to "token-1"),
            """{"userId":"u1"}""".toByteArray(Charsets.UTF_8)))
    }

    @Test fun postsTheBodyAndHeadersAndReadsAJsonAnswer() {
        answer = Answer(200, """{"items":[],"etag":"e1"}""")
        val response = post()
        assertEquals(200, response.status)
        assertEquals("e1", response.body?.get("etag")?.stringValue)
        val request = seen.single()
        assertEquals("POST", request.method)
        assertEquals("/api/public/apps/in-app/feed", request.path)
        assertEquals("Basic write==", request.headers["authorization"])
        assertEquals("token-1", request.headers["x-tranthor-identity-token"])
        assertEquals("""{"userId":"u1"}""", request.body)
    }

    @Test fun readsTheErrorCodeOfARefusal() {
        for (status in listOf(400, 403, 404, 500)) {
            answer = Answer(status, """{"code":"in_app_disabled"}""")
            val response = post()
            assertEquals(status, response.status)
            assertEquals("$status", "in_app_disabled", response.code)
        }
    }

    /** The feed and the reports both depend on this: the token is renewed only when the body says it expired. */
    @Test fun readsTheErrorCodeOfA401WithoutAChallenge() {
        answer = Answer(401, """{"code":"identity_token_expired"}""")
        val response = post()
        assertEquals(401, response.status)
        assertEquals("identity_token_expired", response.code)
    }

    @Test fun readsRetryAfterInSeconds() {
        answer = Answer(429, null, mapOf("Retry-After" to "7"))
        val response = post()
        assertEquals(429, response.status)
        assertEquals(7.0, response.retryAfter)
        assertNull(response.body)
    }

    @Test fun doesNotFollowARedirect() {
        answer = Answer(302, null, mapOf("Location" to "http://127.0.0.1:$port/elsewhere"))
        val response = post()
        assertEquals(302, response.status)
        assertEquals(listOf("/api/public/apps/in-app/feed"), seen.map { it.path })
    }

    @Test fun anAcceptedAnswerWhoseBodyIsCutShortKeepsItsStatus() {
        answer = Answer(200, """{"accepted":1,""", cutShort = true)
        val response = post("/api/public/apps/in-app/events")
        assertEquals(200, response.status)
        assertNull(response.body)
    }

    @Test fun anAnswerThatIsNotJsonHasNoBody() {
        answer = Answer(200, "<html>")
        val response = post()
        assertEquals(200, response.status)
        assertNull(response.body)
    }
}
