// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.integration

import dev.quantumbagel.autobahn.assistant.json.AssistantJson
import kotlinx.serialization.json.JsonObject
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Tests only: an HTTP/1.1 server on 127.0.0.1 with an ephemeral port, plain `java.net.ServerSocket`, scripted per
 * request. It never touches anything but loopback. Every wait is bounded; [close] closes every socket and joins every
 * thread. Synchronization is by latches and semaphores, never sleeps.
 */
class LoopbackServer : AutoCloseable {
    class Request(val method: String, val path: String, val headers: Map<String, String>, val body: String) {
        val json: JsonObject get() = AssistantJson.parseToJsonElement(body) as JsonObject
    }

    sealed interface Reply

    /** A whole body with `Content-Length`; the connection stays open for the next request (keep-alive). */
    class Full(val status: Int, val body: ByteArray, val headers: Map<String, String> = JSON) : Reply {
        constructor(status: Int, body: String, headers: Map<String, String> = JSON) : this(status, body.toByteArray(), headers)
    }

    /** One write of a streamed body, flushed on its own; it waits for [after] first when given. */
    class Part(val bytes: ByteArray, val after: CountDownLatch? = null) {
        constructor(text: String, after: CountDownLatch? = null) : this(text.toByteArray(), after)
    }

    /**
     * A streamed body in chunked transfer encoding. After the last part: [end] `CLEAN` writes the terminating chunk,
     * `CUT` closes the socket mid-body, `HOLD` keeps the connection open until the client closes it.
     */
    class Stream(val parts: List<Part>, val end: End = End.CLEAN, val status: Int = 200) : Reply

    enum class End { CLEAN, CUT, HOLD }

    /** Reads the request and never answers; ends when the client closes the connection. */
    data object Silent : Reply

    private val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    private val script = LinkedBlockingQueue<Reply>()
    private val sockets = CopyOnWriteArrayList<Socket>()
    private val threads = CopyOnWriteArrayList<Thread>()
    private val closedByClient = Semaphore(0)

    val requests = CopyOnWriteArrayList<Request>()
    val connections = AtomicInteger()

    /** Counted down when a request has been read (the client's bytes are all in). */
    val received = Semaphore(0)

    val port: Int get() = server.localPort

    fun url(path: String = "/v1/chat/completions"): String = "http://127.0.0.1:$port$path"

    fun enqueue(vararg replies: Reply) = replies.forEach { script.put(it) }

    /** True when the client closed a connection the server was holding (a Silent reply or a held stream) in time. */
    fun awaitClientClose(ms: Long = 3_000): Boolean = closedByClient.tryAcquire(ms, TimeUnit.MILLISECONDS)

    fun awaitRequest(ms: Long = 3_000): Boolean = received.tryAcquire(ms, TimeUnit.MILLISECONDS)

    init {
        threads += thread(isDaemon = true, name = "loopback-accept") {
            while (!server.isClosed) {
                val socket = try {
                    server.accept()
                } catch (e: IOException) {
                    break
                }
                connections.incrementAndGet()
                sockets += socket
                threads += thread(isDaemon = true, name = "loopback-conn") { serve(socket) }
            }
        }
    }

    private fun serve(socket: Socket) {
        socket.use { s ->
            s.soTimeout = SOCKET_TIMEOUT_MS
            val input = s.getInputStream()
            val output = s.getOutputStream()
            try {
                while (true) {
                    val request = read(input) ?: return
                    requests += request
                    received.release()
                    val reply = script.poll(SCRIPT_WAIT_S, TimeUnit.SECONDS) ?: Full(599, "no scripted reply")
                    if (!answer(reply, input, output)) return
                }
            } catch (e: IOException) {
                // The client went away mid-answer (it was cancelled): that is a close too.
                closedByClient.release()
            }
        }
    }

    /** Returns whether the connection may serve another request. */
    private fun answer(reply: Reply, input: InputStream, output: OutputStream): Boolean = when (reply) {
        is Full -> {
            val head = StringBuilder("HTTP/1.1 ${reply.status} ${reason(reply.status)}\r\n")
            reply.headers.forEach { (k, v) -> head.append("$k: $v\r\n") }
            head.append("Content-Length: ${reply.body.size}\r\nConnection: keep-alive\r\n\r\n")
            output.write(head.toString().toByteArray())
            output.write(reply.body)
            output.flush()
            true
        }

        is Stream -> {
            output.write(
                ("HTTP/1.1 ${reply.status} ${reason(reply.status)}\r\nContent-Type: text/event-stream\r\n" +
                    "Transfer-Encoding: chunked\r\nConnection: close\r\n\r\n").toByteArray(),
            )
            output.flush()
            for (part in reply.parts) {
                part.after?.let { check(it.await(SCRIPT_WAIT_S, TimeUnit.SECONDS)) { "a part's latch was never released" } }
                output.write("${Integer.toHexString(part.bytes.size)}\r\n".toByteArray())
                output.write(part.bytes)
                output.write("\r\n".toByteArray())
                output.flush()
            }
            when (reply.end) {
                End.CLEAN -> {
                    output.write("0\r\n\r\n".toByteArray())
                    output.flush()
                }

                End.CUT -> Unit
                End.HOLD -> holdUntilClientCloses(input)
            }
            false
        }

        Silent -> {
            holdUntilClientCloses(input)
            false
        }
    }

    private fun holdUntilClientCloses(input: InputStream) {
        try {
            while (input.read() >= 0) {
                // Drain until the client closes its side of the connection.
            }
            closedByClient.release()
        } catch (e: SocketTimeoutException) {
            // The client never closed within the socket timeout: not released, so awaitClientClose fails the test.
        } catch (e: IOException) {
            closedByClient.release()
        }
    }

    private fun read(input: InputStream): Request? {
        val head = StringBuilder()
        while (!head.endsWith("\r\n\r\n")) {
            val b = try {
                input.read()
            } catch (e: SocketTimeoutException) {
                return null
            }
            if (b < 0) return null
            head.append(b.toChar())
        }
        val lines = head.trim().split("\r\n")
        val headers = lines.drop(1).associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
        val length = headers["content-length"]?.toInt() ?: 0
        val body = ByteArray(length)
        var off = 0
        while (off < length) {
            val n = input.read(body, off, length - off)
            if (n < 0) break
            off += n
        }
        val (method, path) = lines[0].split(' ').let { it[0] to it[1] }
        return Request(method, path, headers, String(body, Charsets.UTF_8))
    }

    override fun close() {
        try {
            server.close()
        } finally {
            sockets.forEach { runCatching { it.close() } }
            threads.forEach { it.join(JOIN_MS) }
        }
    }

    companion object {
        val JSON = mapOf("Content-Type" to "application/json")
        private const val SOCKET_TIMEOUT_MS = 15_000
        private const val SCRIPT_WAIT_S = 10L
        private const val JOIN_MS = 2_000L

        private fun reason(status: Int) = when (status) {
            200 -> "OK"
            302 -> "Found"
            401 -> "Unauthorized"
            403 -> "Forbidden"
            404 -> "Not Found"
            429 -> "Too Many Requests"
            500 -> "Internal Server Error"
            503 -> "Service Unavailable"
            else -> "Status"
        }

        /** A chat-completions text answer. */
        fun text(content: String): String =
            """{"id":"cmpl-1","object":"chat.completion","choices":[{"index":0,"message":{"role":"assistant","content":${AssistantJson.encodeToString(kotlinx.serialization.json.JsonElement.serializer(), kotlinx.serialization.json.JsonPrimitive(content))}},"finish_reason":"stop"}]}"""

        /** A chat-completions answer with tool calls: (id, name, arguments JSON). */
        fun toolCalls(vararg calls: Triple<String, String, String>): String {
            val list = calls.joinToString(",") { (id, name, args) ->
                val a = AssistantJson.encodeToString(kotlinx.serialization.json.JsonElement.serializer(), kotlinx.serialization.json.JsonPrimitive(args))
                """{"id":"$id","type":"function","function":{"name":"$name","arguments":$a}}"""
            }
            return """{"choices":[{"index":0,"message":{"role":"assistant","content":null,"tool_calls":[$list]},"finish_reason":"tool_calls"}]}"""
        }

        fun sse(json: String): String = "data: $json\n\n"

        fun delta(content: String): String = sse(
            """{"choices":[{"index":0,"delta":{"content":${AssistantJson.encodeToString(kotlinx.serialization.json.JsonElement.serializer(), kotlinx.serialization.json.JsonPrimitive(content))}}}]}""",
        )

        fun finish(reason: String): String = sse("""{"choices":[{"index":0,"delta":{},"finish_reason":"$reason"}]}""")

        const val DONE: String = "data: [DONE]\n\n"
    }
}
