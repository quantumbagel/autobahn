// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.provider.chat

import dev.quantumbagel.autobahn.assistant.provider.FailureKind
import java.io.IOException

/** An HTTP POST. [toString] never prints header values, so a key cannot reach a log through it. */
class HttpRequest(val url: String, val headers: Map<String, String>, val body: String) {
    override fun toString(): String = "HttpRequest(url=$url, headers=${headers.keys}, body=${body.length} chars)"
}

/** [toString] never prints the body: it holds the reply and the provider's opaque tokens. */
data class HttpResponse(val status: Int, val body: String) {
    override fun toString(): String = "HttpResponse(status=$status, body=${body.length} chars)"
}

/** What [HttpPort.bytes] got. [body] is empty where [status] is no success. */
class HttpBytes(val status: Int, val body: ByteArray)

/**
 * A transport failure an [HttpPort] knows the kind of (a body over its size cap, an endpoint its policy refuses), so
 * the provider can report it typed. Any other `IOException` is a network failure; a `java.net.SocketTimeoutException`
 * a timeout. The message never holds a header value or a body.
 */
open class HttpPortException(val kind: FailureKind, message: String) : IOException(message)

/**
 * The minimal HTTP the real provider adapter needs. The app implements it with its HTTP stack (redirects off, so a
 * key never follows a redirect); this module has no HTTP dependency.
 */
interface HttpPort {
    suspend fun post(request: HttpRequest): HttpResponse

    /** Reads [url]. */
    suspend fun get(url: String, headers: Map<String, String> = emptyMap()): HttpResponse =
        throw HttpPortException(FailureKind.NOT_CONFIGURED, "this transport doesn't read addresses")

    /** Reads [url], which is no text. */
    suspend fun bytes(url: String, headers: Map<String, String> = emptyMap()): HttpBytes =
        throw HttpPortException(FailureKind.NOT_CONFIGURED, "this transport doesn't read files")

    /** Posts and hands the response body to [onLine] line by line as it arrives; returns the HTTP status. */
    suspend fun postStreaming(request: HttpRequest, onLine: suspend (String) -> Unit): Int
}
