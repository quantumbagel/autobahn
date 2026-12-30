// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.provider

import dev.quantumbagel.autobahn.assistant.provider.FailureKind
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpBytes
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpPort
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpPortException
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpRequest
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/** Bounds of one exchange. */
data class HttpLimits(
    val connectTimeoutMs: Int = 10_000,
    /** Silence between bytes. Shorter than the session's 60 s round bound, so a server that never answers is a typed timeout. */
    val readTimeoutMs: Int = 45_000,
    /** A whole non-streamed body (success or error). */
    val maxBodyBytes: Int = 4 * 1024 * 1024,
    /** One line of a streamed body. */
    val maxLineBytes: Int = 256 * 1024,
    /** All lines of one streamed body together. */
    val maxStreamBytes: Int = 16 * 1024 * 1024,
)

/** The body was larger than [HttpLimits] allow; reading stopped and the connection was closed. */
class ResponseTooLargeException(limit: Int) :
    HttpPortException(FailureKind.TOO_LARGE, "response larger than $limit bytes")

/** The URL is not allowed by [EndpointPolicy] (plain http to another host, credentials in the URL). */
class EndpointRefusedException(val problem: EndpointProblem) :
    HttpPortException(FailureKind.NOT_CONFIGURED, "endpoint refused: ${problem.name.lowercase()}")

/** What a web server answered to one GET. */
class FetchedPage(val status: Int, val type: String?, val location: String?, val body: ByteArray)

/** Opens a connection; replaced in tests. */
fun interface ConnectionOpener {
    fun open(url: URL): HttpURLConnection
}

/**
 * [HttpPort] on the platform's `HttpsURLConnection` (plain `HttpURLConnection` only for loopback development
 * endpoints, see [EndpointPolicy]).
 *
 * - Redirects are never followed, so a key cannot follow one to another host; a 3xx is returned as a status.
 * - Connect and read timeouts from [limits]; bodies and lines are size-capped.
 * - Cancelling the calling coroutine disconnects the connection at once, which unblocks a read in progress; so does a
 *   failure. A completed exchange leaves the connection to `HttpURLConnection`'s keep-alive pool.
 * - Bodies are sent in fixed-length streaming mode, which the platform cannot replay, and nothing here retries:
 *   a POST that failed is reported as failed, never silently sent twice.
 * - Streamed lines are delivered to `onLine` on the caller's dispatcher, not the I/O thread.
 * - Nothing is logged; exception messages carry no header values.
 */
class UrlConnectionHttpPort(
    private val limits: HttpLimits = HttpLimits(),
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val opener: ConnectionOpener = ConnectionOpener { it.openConnection() as HttpURLConnection },
) : HttpPort {
    /**
     * One GET. [prepare] sees the connection before anything is sent. The body is read only of a successful answer and up to [most] bytes; what is
     * beyond that is left out. The connection isn't kept.
     */
    internal suspend fun get(url: String, headers: Map<String, String>, most: Int, prepare: (HttpURLConnection) -> Unit): FetchedPage = exchange(url) { conn ->
        withContext(io) {
            try {
                cancellable {
                    conn.requestMethod = "GET"
                    configure(conn, headers)
                    prepare(conn)
                    val status = conn.responseCode
                    val body = if (status in 200..299) conn.inputStream.use { readUpTo(it, most) } else ByteArray(0)
                    FetchedPage(status, conn.contentType, conn.getHeaderField("Location"), body)
                }
            } finally {
                conn.disconnect()
            }
        }
    }

    private fun readUpTo(stream: InputStream, most: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (out.size() < most) {
            val n = stream.read(buf, 0, minOf(buf.size, most - out.size()))
            if (n < 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    override suspend fun post(request: HttpRequest): HttpResponse = exchange(request.url) { conn ->
        withContext(io) {
            cancellable {
                val status = send(conn, request)
                val stream = if (status >= 400) conn.errorStream else conn.inputStream
                HttpResponse(status, stream?.use { readCapped(it, limits.maxBodyBytes) } ?: "")
            }
        }
    }

    override suspend fun get(url: String, headers: Map<String, String>): HttpResponse = exchange(url) { conn ->
        withContext(io) {
            cancellable {
                conn.requestMethod = "GET"
                configure(conn, headers)
                val status = conn.responseCode
                val stream = if (status >= 400) conn.errorStream else conn.inputStream
                HttpResponse(status, stream?.use { readCapped(it, limits.maxBodyBytes) } ?: "")
            }
        }
    }

    override suspend fun bytes(url: String, headers: Map<String, String>): HttpBytes = exchange(url) { conn ->
        withContext(io) {
            cancellable {
                conn.requestMethod = "GET"
                configure(conn, headers)
                val status = conn.responseCode
                // Read to its end either way, so that the connection can be used for the next one.
                val body = (if (status >= 400) conn.errorStream else conn.inputStream)?.use { readAll(it, limits.maxBodyBytes) }
                HttpBytes(status, body?.takeIf { status in 200..299 } ?: ByteArray(0))
            }
        }
    }

    override suspend fun postStreaming(request: HttpRequest, onLine: suspend (String) -> Unit): Int =
        exchange(request.url) { conn ->
            coroutineScope {
                val lines = Channel<String>(LINE_BUFFER)
                val status = CompletableDeferred<Int>()
                launch(io) {
                    // A read that fails (the server cut the stream) closes the channel with that failure, so every line
                    // read before it is still handed over first: the caller decides with all of them, then sees the error.
                    var failure: Throwable? = null
                    try {
                        cancellable {
                            val code = send(conn, request)
                            status.complete(code)
                            val stream = if (code >= 400) conn.errorStream else conn.inputStream
                            stream?.use { readLines(it) { line -> lines.send(line) } }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: IOException) {
                        failure = e
                    } finally {
                        lines.close(failure)
                    }
                }
                for (line in lines) onLine(line)
                status.await()
            }
        }

    private suspend fun <T> exchange(url: String, block: suspend (HttpURLConnection) -> T): T {
        val check = EndpointPolicy.check(url)
        if (check is EndpointCheck.Invalid) throw EndpointRefusedException(check.problem)
        val conn = withContext(io) { opener.open(URL(url)) }
        if (!(check as EndpointCheck.Ok).loopback && conn !is HttpsURLConnection) {
            conn.disconnect()
            throw EndpointRefusedException(EndpointProblem.NOT_HTTPS)
        }
        return coroutineScope {
            // Disconnecting is the only way to unblock a socket read; this child does it when the call is cancelled or
            // fails. An exchange that completed (its body read and closed) keeps the connection, so the platform's
            // keep-alive pool can reuse it for the next round instead of a new TLS handshake (F-27).
            val completed = java.util.concurrent.atomic.AtomicBoolean(false)
            val watcher = launch {
                try {
                    awaitCancellation()
                } finally {
                    if (!completed.get()) conn.disconnect()
                }
            }
            try {
                block(conn).also { completed.set(true) }
            } finally {
                watcher.cancel()
            }
        }
    }

    /** A read that fails because the call was cancelled (and so disconnected) is a cancellation, not an I/O error. */
    private suspend inline fun <T> cancellable(block: () -> T): T = try {
        block()
    } catch (e: IOException) {
        currentCoroutineContext().ensureActive()
        throw e
    }

    private fun send(conn: HttpURLConnection, request: HttpRequest): Int {
        val body = request.body.toByteArray(Charsets.UTF_8)
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.setFixedLengthStreamingMode(body.size)
        configure(conn, request.headers)
        conn.outputStream.use { it.write(body) }
        return conn.responseCode
    }

    private fun configure(conn: HttpURLConnection, headers: Map<String, String>) {
        conn.instanceFollowRedirects = false
        conn.useCaches = false
        conn.connectTimeout = limits.connectTimeoutMs
        conn.readTimeout = limits.readTimeoutMs
        for ((name, value) in headers) conn.setRequestProperty(name, value)
    }

    private fun readCapped(stream: InputStream, max: Int): String = readAll(stream, max).toString(Charsets.UTF_8)

    private fun readAll(stream: InputStream, max: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (true) {
            val n = stream.read(buf)
            if (n < 0) break
            if (out.size() + n > max) throw ResponseTooLargeException(max)
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private suspend fun readLines(stream: InputStream, emit: suspend (String) -> Unit) {
        val line = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0L
        while (true) {
            val n = stream.read(buf)
            if (n < 0) break
            total += n
            if (total > limits.maxStreamBytes) throw ResponseTooLargeException(limits.maxStreamBytes)
            for (i in 0 until n) {
                val b = buf[i]
                if (b == '\n'.code.toByte()) {
                    emit(decodeLine(line))
                    line.reset()
                } else {
                    if (line.size() >= limits.maxLineBytes) throw ResponseTooLargeException(limits.maxLineBytes)
                    line.write(b.toInt())
                }
            }
        }
        if (line.size() > 0) emit(decodeLine(line))
    }

    private fun decodeLine(bytes: ByteArrayOutputStream): String =
        bytes.toString(Charsets.UTF_8.name()).removeSuffix("\r")

    private companion object {
        const val LINE_BUFFER = 64
    }
}
