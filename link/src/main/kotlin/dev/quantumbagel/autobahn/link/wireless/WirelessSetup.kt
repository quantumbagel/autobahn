// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.link.wireless

import dev.quantumbagel.autobahn.link.wire.ProtoWriter
import kotlinx.coroutines.delay
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.ProtocolException
import java.nio.ByteBuffer

/** Ephemeral, untrusted join parameters. Never log, persist or include the individual fields in diagnostics. */
class WirelessOffer internal constructor(
    val address: String,
    val port: Int,
    val ssid: String,
    val bssid: String?,
    val passphrase: String,
) {
    override fun toString(): String = "WirelessOffer(redacted)"
}

/** What a car knows this phone by. Some hang up on a phone that doesn't say. Made up by us, never the phone's own serial. */
class PhoneIdentity(val serial: String, val id: String) {
    override fun toString(): String = "PhoneIdentity(redacted)"
}

/** One phone-side WPP exchange on a caller-owned RFCOMM stream. One reader; writes may race with ping replies.
 * The caller bounds blocking I/O, closes both streams on cancellation and opens projection TCP separately. */
class WirelessSetup(input: InputStream, private val output: OutputStream, private val phone: PhoneIdentity? = null) {
    private val source = DataInputStream(input)
    private val writeLock = Any()
    private enum class Phase { NEW, NEGOTIATING, OFFERED, CONNECTED, FAILED }
    private var phase = Phase.NEW // guarded by writeLock; never hold this lock across a read

    /** The car said version 4 or later: it wants to know the phone, and hear from it. */
    @Volatile private var modern = false
    @Volatile private var target: Endpoint? = null
    @Volatile private var asked = false
    @Volatile private var carStarted = false

    /** Blocks until both the endpoint and a WPA2-Personal network are known. No success is sent here. */
    fun negotiate(): WirelessOffer {
        synchronized(writeLock) {
            check(phase == Phase.NEW)
            phase = Phase.NEGOTIATING
        }
        var network: NetworkInfo? = null
        var frames = 0
        fun aim(next: Endpoint) {
            if (target != null && target != next) throw ProtocolException("Wireless endpoint changed")
            target = next
            if (network == null) send(INFO_REQUEST, byteArrayOf())
        }
        while (frames++ < MAX_SETUP_FRAMES) {
            val received = readFrame { id, body ->
                when (id) {
                    VERSION_REQUEST -> answerVersion(WppFields(body, 3))
                    START_REQUEST -> {
                        aim(endpoint(WppFields(body, 2)))
                        carStarted = true
                    }
                    START_RESPONSE -> if (asked) {
                        val fields = WppFields(body, 3)
                        when (fields.number(3) ?: SUCCESS.toLong()) {
                            SUCCESS.toLong() -> aim(endpoint(fields))
                            // Not ready, or the person hasn't said yes in the car: [keepAlive] asks again.
                            NOT_YET_STARTED, ALREADY_STARTED -> Unit
                            else -> throw ProtocolException("The car refused to start wireless")
                        }
                    }
                    // One a second while the person decides in the car: no flood.
                    PING_RESPONSE -> if (modern) frames--
                    INFO_RESPONSE -> {
                        if (network != null) throw ProtocolException("Repeated wireless network offer")
                        network = networkInfo(WppFields(body, 4))
                    }
                }
            }
            if (!received) throw EOFException("Wireless setup ended before offer")
            val host = target
            val ap = network
            if (host != null && ap != null) {
                synchronized(writeLock) {
                    check(phase == Phase.NEGOTIATING)
                    phase = Phase.OFFERED
                }
                return WirelessOffer(host.address, host.port, ap.ssid, ap.bssid, ap.passphrase)
            }
        }
        throw ProtocolException("Too many wireless setup frames")
    }

    /**
     * Beside the reader, from the first byte until the link ends. A car on version 4 or later can hang up after ten
     * seconds without a ping, and may wait for the phone to ask before it starts. Others hear nothing from this.
     */
    suspend fun keepAlive(everyMillis: Long = PING_MILLIS) {
        var pings = 0
        while (true) {
            delay(everyMillis)
            val now = synchronized(writeLock) { phase }
            if (now == Phase.FAILED) return
            if (!modern) continue
            send(PING_REQUEST, ProtoWriter.encode { varint(1, System.currentTimeMillis()) })
            if (++pings % ASK_EVERY == 0 && target == null && now == Phase.NEGOTIATING) {
                asked = true
                send(START_REQUEST, byteArrayOf())
            }
        }
    }

    /** After negotiate, run on the sole reader thread, including during Wi-Fi approval. Clean EOF returns normally. */
    fun servePings() {
        synchronized(writeLock) { check(phase == Phase.OFFERED || phase == Phase.CONNECTED) }
        try {
            while (true) {
                val received = readFrame { id, body ->
                    // Its own start can cross ours on the way.
                    val sameStart = id == START_REQUEST && asked && endpoint(WppFields(body, 2)) == target
                    if (!sameStart && (id == VERSION_REQUEST || id == START_REQUEST || id == INFO_RESPONSE)) {
                        throw ProtocolException("Wireless setup restarted")
                    }
                }
                if (!received) return
            }
        } catch (failure: IOException) {
            synchronized(writeLock) { phase = Phase.FAILED }
            throw failure
        }
    }

    /** Call once, after the Wi-Fi join, before dialing TCP. Both frames form one uninterrupted write sequence. */
    fun connected() {
        synchronized(writeLock) {
            check(phase == Phase.OFFERED)
            phase = Phase.CONNECTED
            if (carStarted) send(START_RESPONSE, ProtoWriter.encode { int32(3, SUCCESS) })
            send(CONNECTION_STATUS, ProtoWriter.encode { int32(1, SUCCESS) })
        }
    }

    /** Best effort only: no contradictory report after success, rejection or a partially written success. */
    fun failed() {
        synchronized(writeLock) {
            if (phase != Phase.OFFERED && phase != Phase.NEGOTIATING) return
            phase = Phase.FAILED
            try {
                send(CONNECTION_STATUS, ProtoWriter.encode { int32(1, NETWORK_UNAVAILABLE) })
            } catch (_: IOException) {
                // The RFCOMM peer may already have disconnected.
            }
        }
    }

    private fun answerVersion(fields: WppFields) {
        val major = fields.number(1) ?: 1L
        val minor = fields.number(2) ?: 0L
        val channel = fields.number(3)
        val compatible = (major == 1L || major in 4L..6L) && minor in 0L..65535L
        if (channel != null && channel !in 0L..Int.MAX_VALUE.toLong()) throw ProtocolException("Invalid channel type")
        synchronized(writeLock) {
            if (!compatible) phase = Phase.FAILED
            send(VERSION_RESPONSE, ProtoWriter.encode {
                varint(1, major)
                varint(2, minor)
                // Version 1 knows none of this.
                val known = phone.takeIf { compatible && major >= 4 }
                if (known != null) string(3, known.serial)
                int32(4, if (compatible) SUCCESS else NO_COMPATIBLE_VERSION)
                if (compatible && channel != null) varint(5, channel)
                if (known != null) bytes(6, ProtoWriter.encode { string(1, known.id) })
            })
        }
        if (!compatible) throw ProtocolException("Unsupported wireless setup version")
        modern = major >= 4
    }

    private fun readFrame(handle: (Int, ByteArray) -> Unit): Boolean {
        val high = source.read()
        if (high == -1) return false
        val length = (high shl 8) or source.readUnsignedByte()
        val id = source.readUnsignedShort()
        if (length > MAX_PAYLOAD) throw ProtocolException("Wireless frame too large")
        val body = ByteArray(length)
        try {
            source.readFully(body)
            when (id) {
                PING_REQUEST -> {
                    val timestamp = WppFields(body, 1).number(1)
                    send(PING_RESPONSE, ProtoWriter.encode { if (timestamp != null) varint(1, timestamp) })
                }
                REJECTION -> {
                    synchronized(writeLock) { phase = Phase.FAILED }
                    throw ProtocolException("Wireless setup rejected")
                }
                else -> handle(id, body)
            }
        } finally {
            body.fill(0)
        }
        return true
    }

    private fun send(id: Int, body: ByteArray) {
        val frame = ByteBuffer.allocate(4 + body.size)
            .putShort(body.size.toShort()).putShort(id.toShort()).put(body)
        synchronized(writeLock) {
            output.write(frame.array())
            output.flush()
        }
    }

    private companion object {
        const val MAX_PAYLOAD = 4096
        const val MAX_SETUP_FRAMES = 64
        const val START_REQUEST = 1
        const val INFO_REQUEST = 2
        const val INFO_RESPONSE = 3
        const val VERSION_REQUEST = 4
        const val VERSION_RESPONSE = 5
        const val CONNECTION_STATUS = 6
        const val START_RESPONSE = 7
        const val PING_REQUEST = 8
        const val PING_RESPONSE = 9
        const val REJECTION = 10
        const val SUCCESS = 0
        const val NO_COMPATIBLE_VERSION = -1
        const val NETWORK_UNAVAILABLE = -11
        const val ALREADY_STARTED = -4L
        const val NOT_YET_STARTED = -6L
        const val PING_MILLIS = 1_000L
        const val ASK_EVERY = 2
    }
}

private data class Endpoint(val address: String, val port: Int) {
    override fun toString(): String = "Endpoint(redacted)"
}

private fun endpoint(fields: WppFields): Endpoint {
    val host = fields.text(1, 7..15)
    val port = fields.number(2)
    if (host == null || !privateUnicast(host) || port == null || port !in 1L..65535L) {
        throw ProtocolException("Invalid wireless endpoint")
    }
    return Endpoint(host, port.toInt())
}

private fun privateUnicast(host: String): Boolean {
    val octets = host.split('.')
    if (octets.size != 4) return false
    val ip = octets.map {
        if (it.length !in 1..3 || (it.length > 1 && it[0] == '0') || it.any { c -> c !in '0'..'9' }) return false
        val value = it.toInt()
        if (value > 255) return false
        value
    }
    // No subnet mask in WPP. Conservatively exclude usual network and broadcast suffixes.
    if (ip[3] !in 1..254) return false
    return ip[0] == 10 || (ip[0] == 172 && ip[1] in 16..31) || (ip[0] == 192 && ip[1] == 168)
}

private class NetworkInfo(val ssid: String, val bssid: String?, val passphrase: String)

private val macFormat = Regex("[0-9a-fA-F]{2}(:[0-9a-fA-F]{2}){5}")

private fun networkInfo(fields: WppFields): NetworkInfo {
    // WPP's own bits, not the in-session Wi-Fi service enum: WPA2-Personal, or WPA2 and WPA3 together. Both take WPA2.
    if (fields.number(4) != 8L && fields.number(4) != 40L) throw ProtocolException("Unsupported wireless security")
    val ssid = fields.text(1, 1..32)
    val bssid = fields.text(3, 17..17)
    if (ssid == null || ssid.any { it.isISOControl() }) throw ProtocolException("Invalid wireless name")
    if (bssid != null && (!macFormat.matches(bssid) || bssid == "00:00:00:00:00:00" || bssid[1].digitToInt(16) % 2 != 0)) {
        throw ProtocolException("Invalid access point address")
    }
    val passphrase = fields.text(2, 8..63)
    if (passphrase == null || passphrase.any { it !in ' '..'~' }) throw ProtocolException("Invalid wireless passphrase")
    return NetworkInfo(ssid, bssid, passphrase)
}
