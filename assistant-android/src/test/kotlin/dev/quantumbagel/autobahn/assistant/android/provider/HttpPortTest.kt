// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.provider

import dev.quantumbagel.autobahn.assistant.android.TEST_KEY
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpRequest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.InputStream
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** A one-thread HTTP/1.1 server on 127.0.0.1 from the JDK's ServerSocket; each test supplies the answer. */
private class TestServer(private val answer: (Recorded, OutputStream, Socket) -> Unit) : AutoCloseable {
    class Recorded(val requestLine: String, val headers: Map<String, String>, val body: String)

    private val server = ServerSocket(0, 50, java.net.InetAddress.getLoopbackAddress())
    val requests = AtomicInteger()
    val recorded = ArrayList<Recorded>()
    val clientClosed = CountDownLatch(1)
    val url: String get() = "http://127.0.0.1:${server.localPort}/v1/chat"

    private val worker = thread(isDaemon = true) {
        while (!server.isClosed) {
            val socket = try {
                server.accept()
            } catch (e: Exception) {
                break
            }
            thread(isDaemon = true) {
                socket.use { s ->
                    val r = read(s.getInputStream()) ?: return@use
                    requests.incrementAndGet()
                    synchronized(recorded) { recorded += r }
                    try {
                        answer(r, s.getOutputStream(), s)
                    } catch (e: Exception) {
                        clientClosed.countDown()
                    }
                }
            }
        }
    }

    private fun read(input: InputStream): Recorded? {
        val head = StringBuilder()
        while (!head.endsWith("\r\n\r\n")) {
            val b = input.read()
            if (b < 0) return null
            head.append(b.toChar())
        }
        val lines = head.trim().split("\r\n")
        val headers =
            lines.drop(1).associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
        val length = headers["content-length"]?.toInt() ?: 0
        val body = ByteArray(length)
        var off = 0
        while (off < length) {
            val n = input.read(body, off, length - off)
            if (n < 0) break
            off += n
        }
        return Recorded(lines[0], headers, String(body, Charsets.UTF_8))
    }

    override fun close() {
        server.close()
        worker.join(1000)
    }
}

private fun OutputStream.head(status: String, extra: String = "", length: Int? = null) {
    val len = length?.let { "Content-Length: $it\r\n" } ?: ""
    write("HTTP/1.1 $status\r\n${len}Content-Type: application/json\r\n$extra\r\n".toByteArray())
    flush()
}

class HttpPortTest {
    private val servers = ArrayList<TestServer>()

    private fun server(answer: (TestServer.Recorded, OutputStream, Socket) -> Unit) =
        TestServer(answer).also { servers += it }

    private fun request(url: String) = HttpRequest(
        url,
        mapOf("Authorization" to "Bearer $TEST_KEY", "Content-Type" to "application/json"),
        """{"q":"x"}"""
    )

    @After
    fun close() = servers.forEach { it.close() }

    @Test
    fun `a post returns status and body and sends headers and body`() = runBlocking {
        val s = server { _, out, _ ->
            val body = """{"choices":[]}"""
            out.head("200 OK", length = body.length)
            out.write(body.toByteArray())
        }
        val r = UrlConnectionHttpPort().post(request(s.url))
        assertEquals(200, r.status)
        assertEquals("""{"choices":[]}""", r.body)
        val got = s.recorded.single()
        assertEquals("POST /v1/chat HTTP/1.1", got.requestLine)
        assertEquals("Bearer $TEST_KEY", got.headers["authorization"])
        assertEquals("""{"q":"x"}""", got.body)
    }

    @Test
    fun `an error status comes back with its body`() = runBlocking {
        val s = server { r, out, _ ->
            val code = if (r.body.contains("auth")) "401 Unauthorized" else "503 Service Unavailable"
            out.head(code, length = 2)
            out.write("{}".toByteArray())
        }
        val r = UrlConnectionHttpPort().post(request(s.url))
        assertEquals(503, r.status)
        assertEquals("{}", r.body)
        // The JDK's connection hides a 401 body in fixed-length streaming mode; the status is what callers map.
        val auth = UrlConnectionHttpPort().post(HttpRequest(s.url, emptyMap(), "auth"))
        assertEquals(401, auth.status)
    }

    @Test
    fun `streaming delivers lines as they arrive`() = runBlocking {
        val gate = CountDownLatch(1)
        val s = server { _, out, _ ->
            out.head("200 OK", "Connection: close\r\n")
            out.write("data: {\"a\":1}\r\n\r\n".toByteArray())
            out.flush()
            gate.await(5, TimeUnit.SECONDS)
            out.write("data: [DONE]\n".toByteArray())
            out.flush()
        }
        val lines = ArrayList<String>()
        val firstLine = CompletableDeferred<Unit>()
        val status = UrlConnectionHttpPort().postStreaming(request(s.url)) { line ->
            lines += line
            if (line.startsWith("data: {")) {
                firstLine.complete(Unit)
                gate.countDown() // the second line is only sent after the first was delivered
            }
        }
        assertEquals(200, status)
        assertTrue(firstLine.isCompleted)
        assertEquals(listOf("data: {\"a\":1}", "", "data: [DONE]"), lines)
    }

    @Test
    fun `a server that never answers times out`() = runBlocking {
        val s = server { _, _, _ -> Thread.sleep(5_000) }
        val started = System.nanoTime()
        try {
            UrlConnectionHttpPort(HttpLimits(readTimeoutMs = 300)).post(request(s.url))
            fail("expected a timeout")
        } catch (e: SocketTimeoutException) {
            assertFalse(e.toString().contains(TEST_KEY))
        }
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) < 3_000)
    }

    @Test
    fun `cancelling mid-stream disconnects at once`() = runBlocking {
        val s = server { _, out, socket ->
            out.head("200 OK", "Connection: close\r\n")
            out.write("data: {\"a\":1}\n".toByteArray())
            out.flush()
            // Hold the stream open until the client goes away.
            socket.soTimeout = 10_000
            val read = runCatching { socket.getInputStream().read() }.getOrDefault(-1)
            if (read < 0) s0Closed.countDown()
        }
        val gotLine = CompletableDeferred<Unit>()
        val call = async(Dispatchers.Default) {
            UrlConnectionHttpPort(HttpLimits(readTimeoutMs = 20_000)).postStreaming(request(s.url)) {
                gotLine.complete(
                    Unit
                )
            }
        }
        withTimeout(5_000) { gotLine.await() }
        val started = System.nanoTime()
        withTimeout(3_000) { call.cancelAndJoin() }
        assertTrue(call.isCancelled)
        assertTrue("the server saw the connection close", s0Closed.await(3, TimeUnit.SECONDS))
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) < 3_000)
    }

    @Test
    fun `an oversized body is refused`() = runBlocking {
        val s = server { _, out, _ ->
            val body = "x".repeat(10_000)
            out.head("200 OK", length = body.length)
            out.write(body.toByteArray())
        }
        try {
            UrlConnectionHttpPort(HttpLimits(maxBodyBytes = 1_000)).post(request(s.url))
            fail("expected the cap")
        } catch (e: ResponseTooLargeException) {
            assertFalse(e.toString().contains(TEST_KEY))
        }
    }

    @Test
    fun `an oversized streamed line is refused`() = runBlocking {
        val s = server { _, out, _ ->
            out.head("200 OK", "Connection: close\r\n")
            out.write(("data: " + "y".repeat(5_000) + "\n").toByteArray())
        }
        try {
            UrlConnectionHttpPort(HttpLimits(maxLineBytes = 1_000)).postStreaming(request(s.url)) { }
            fail("expected the cap")
        } catch (e: ResponseTooLargeException) {
            Unit
        }
    }

    @Test
    fun `a failed post is not retried and a redirect is not followed`() = runBlocking {
        val dropped = server { _, _, socket -> socket.close() }
        val e = runCatching { UrlConnectionHttpPort().post(request(dropped.url)) }.exceptionOrNull()
        assertTrue(e is java.io.IOException)
        assertFalse(e.toString().contains(TEST_KEY))
        Thread.sleep(200)
        assertEquals("sent once, never again", 1, dropped.requests.get())

        val target = server { _, out, _ -> out.head("200 OK", length = 0) }
        val redirect =
            server { _, out, _ -> out.head("307 Temporary Redirect", "Location: ${target.url}\r\n", length = 0) }
        val r = UrlConnectionHttpPort().post(request(redirect.url))
        assertEquals(307, r.status)
        assertEquals("the key never followed the redirect", 0, target.requests.get())
    }

    @Test
    fun `plain http to another host is refused before connecting`() = runBlocking {
        val e = runCatching { UrlConnectionHttpPort().post(request("http://llm.example.test/v1")) }.exceptionOrNull()
        assertTrue(e is EndpointRefusedException)
    }

    private companion object {
        val s0Closed = CountDownLatch(1)
    }
}
