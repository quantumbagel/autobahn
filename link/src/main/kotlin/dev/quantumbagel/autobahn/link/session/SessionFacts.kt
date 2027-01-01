// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.link.session

import dev.quantumbagel.autobahn.link.message.ServiceDiscoveryResponse
import java.nio.BufferUnderflowException
import java.nio.ByteBuffer

/** One message as a diagnosis needs it: when (ms since the session began), which way, where, which id, how long. */
data class TracedMessage(val atMs: Long, val sent: Boolean, val channel: Int, val id: Int, val bytes: Int)

/**
 * The first [FIRST] messages of a session (its negotiation) and the last [LAST], without their contents. A stream of
 * pictures passes through here, so it keeps a fixed number and allocates little. Thread-safe.
 */
class MessageTrace {
    private val first = ArrayList<TracedMessage>(FIRST)
    private val last = ArrayDeque<TracedMessage>(LAST)

    /** Messages between the two parts. */
    @get:Synchronized
    var skipped: Long = 0
        private set

    @Synchronized
    fun note(m: TracedMessage) {
        if (first.size < FIRST) {
            first += m
            return
        }
        if (last.size == LAST) {
            last.removeFirst()
            skipped++
        }
        last.addLast(m)
    }

    @Synchronized
    fun first(): List<TracedMessage> = first.toList()

    @Synchronized
    fun last(): List<TracedMessage> = last.toList()

    companion object {
        const val FIRST: Int = 40
        const val LAST: Int = 20
    }
}

/**
 * What the car's TLS client offered in its first message, as the protocol's own numbers. The random bytes, session id
 * and any name in it are never read out.
 */
data class TlsOffer(
    val version: Int,
    val cipherSuites: List<Int>,
    val extensions: List<Int>,
    val signatureAlgorithms: List<Int> = emptyList(),
) {
    companion object {
        /** A car may list anything; more than this of one kind says nothing more. */
        const val MAX_LISTED: Int = 48
        private const val HANDSHAKE_RECORD = 22
        private const val CLIENT_HELLO = 1
        private const val SIGNATURE_ALGORITHMS = 13

        /** The offer in the first TLS record of [records], or null when that is not a readable ClientHello. */
        fun parse(records: ByteArray): TlsOffer? = try {
            val b = ByteBuffer.wrap(records)
            if (b.u8() != HANDSHAKE_RECORD) null else {
                b.short // record version
                val hello = b.part(b.u16())
                if (hello.u8() != CLIENT_HELLO) null else {
                    hello.u8()
                    hello.u16() // handshake length
                    val version = hello.u16()
                    hello.part(32) // random
                    hello.part(hello.u8())
                    val suites = hello.part(hello.u16()).u16s()
                    hello.part(hello.u8())
                    val extensions = ArrayList<Int>()
                    var signatures = emptyList<Int>()
                    if (hello.hasRemaining()) {
                        val list = hello.part(hello.u16())
                        while (list.hasRemaining() && extensions.size < MAX_LISTED) {
                            val type = list.u16()
                            val body = list.part(list.u16())
                            extensions += type
                            if (type == SIGNATURE_ALGORITHMS) signatures = body.part(body.u16()).u16s()
                        }
                    }
                    TlsOffer(version, suites, extensions, signatures)
                }
            }
        } catch (_: BufferUnderflowException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }

        private fun ByteBuffer.u8(): Int = get().toInt() and 0xFF
        private fun ByteBuffer.u16(): Int = short.toInt() and 0xFFFF
        private fun ByteBuffer.part(length: Int): ByteBuffer =
            ByteBuffer.wrap(ByteArray(length).also { get(it) })

        private fun ByteBuffer.u16s(): List<Int> = List(minOf(remaining() / 2, MAX_LISTED)) { u16() }
    }
}

/** What became of the car's microphone in one session. Nothing that was said. */
data class MicrophoneUse(
    /** How often the phone asked for it, and how often the car then opened it. */
    val asked: Int = 0,
    val opened: Int = 0,
    /** The status in the car's last answer that wasn't a yes; -1 when it didn't know the request, -2 when it never answered. */
    val refusal: Int? = null,
    /** Pieces of sound that came while it was open. */
    val pieces: Long = 0,
)

/** What one session learned about the car and the connection, readable at any time and after the end. */
data class SessionFacts(
    /** The protocol version the car asked for. */
    val versionMajor: Int? = null,
    val versionMinor: Int? = null,
    /** The one it got as the answer; null when it was refused. */
    val answeredVersion: ProtocolVersion? = null,
    val tlsOffer: TlsOffer? = null,
    /** The car's whole service list, its texts included; [ServiceDiscoveryResponse.shape] is what may be stored. */
    val services: ServiceDiscoveryResponse? = null,
)
