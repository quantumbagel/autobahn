// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.link.secure

import java.io.ByteArrayOutputStream
import java.net.Socket
import java.nio.Buffer
import java.nio.ByteBuffer
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLEngineResult
import javax.net.ssl.SSLException
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509ExtendedTrustManager

/**
 * TLS carried inside protocol messages. Handshake records travel in clear `EncapsulatedSsl` messages; afterwards each
 * frame payload is sealed on its own with [encrypt] and opened with [decrypt]. There is no socket underneath.
 */
interface SecureChannel {
    val isEstablished: Boolean

    /** Begins the handshake. The client gets its first flight to send; the server gets nothing. */
    fun start(): ByteArray

    /** Feeds handshake bytes from the peer; returns bytes to send (possibly empty). */
    fun handshake(incoming: ByteArray): ByteArray

    fun encrypt(plain: ByteArray): ByteArray

    fun decrypt(record: ByteArray): ByteArray

    /**
     * SHA-256 fingerprint of the peer's leaf certificate, once established, if it sent one. The handshake proved that the
     * peer holds that certificate's private key: a copy of the certificate alone fails it. Who else holds the key, nobody knows.
     */
    val peerFingerprint: String?

    fun close()
}

/**
 * A handshake or record failure. [peerAlert] is true when the other side sent a fatal alert (it refused us); otherwise
 * this side failed. [alert] is that alert's number when it could be read. [alertToSend] holds the alert record this side
 * produced, to be passed on to the peer if possible.
 */
class SecureChannelException(
    message: String,
    val peerAlert: Boolean,
    val alertToSend: ByteArray = ByteArray(0),
    cause: Throwable? = null,
    val alert: Int? = null,
) : Exception(message, cause) {
    internal companion object {
        /**
         * Whether a TLS library's [message] says that the other side sent an alert, for one that came encrypted. Java names it after
         * "Received fatal alert", Android's library (Conscrypt) as BoringSSL does, such as `SSLV3_ALERT_CERTIFICATE_EXPIRED` or
         * `TLSV1_ALERT_UNKNOWN_CA`.
         */
        fun tellsOfAnAlert(message: String?): Boolean =
            message != null && (message.contains("Received fatal alert", ignoreCase = true) || BORING_ALERT.containsMatchIn(message))

        private val BORING_ALERT = Regex("(SSLV3|TLSV1)_ALERT_[A-Z]")
    }
}

/** How a side treats the other side's certificate. */
fun interface PeerCertificatePolicy {
    /** Throw [CertificateException] to refuse. */
    fun check(chain: List<X509Certificate>)

    companion object {
        /**
         * The phone's policy, following our notes: ask for the head unit's certificate as a phone does, accept
         * whatever it sends, and keep its fingerprint, by which `:app` tells a car it knows from a new one. No authority
         * vouches for it: the head unit is simply what the cable goes to.
         */
        val ACCEPT_ANY: PeerCertificatePolicy = PeerCertificatePolicy { }
    }
}

object SecureChannels {
    /** The phone side: TLS 1.2 server presenting [identity], requesting but not requiring a client certificate. */
    fun phoneServer(
        identity: ProjectionIdentity,
        peerPolicy: PeerCertificatePolicy = PeerCertificatePolicy.ACCEPT_ANY
    ): SecureChannel {
        val engine = context(identity.chain(), identity.privateKey(), peerPolicy).createSSLEngine()
        engine.useClientMode = false
        engine.wantClientAuth = true
        engine.enabledProtocols = arrayOf(TLS12)
        return SslEngineChannel(engine)
    }

    /** The head-unit side (the simulator): TLS 1.2 client presenting [identity] and judging the phone by [peerPolicy]. */
    fun headUnitClient(identity: ProjectionIdentity, peerPolicy: PeerCertificatePolicy): SecureChannel {
        val engine = context(identity.chain(), identity.privateKey(), peerPolicy).createSSLEngine("headunit", 0)
        engine.useClientMode = true
        engine.enabledProtocols = arrayOf(TLS12)
        return SslEngineChannel(engine)
    }

    private const val TLS12 = "TLSv1.2"

    private fun context(chain: List<X509Certificate>, key: PrivateKey, policy: PeerCertificatePolicy): SSLContext =
        SSLContext.getInstance("TLS").apply {
            init(arrayOf(FixedKeyManager(chain.toTypedArray(), key)), arrayOf(PolicyTrustManager(policy)), null)
        }
}

// Buffer's own flip() and clear(), never ByteBuffer's. Since Java 9 ByteBuffer overrides them with a ByteBuffer return
// type, and a call compiled against that signature (ByteBuffer.flip()Ljava/nio/ByteBuffer;) is not in the Android SDK:
// api-versions.xml lists them on java.nio.Buffer only, so older Android releases can fail it with NoSuchMethodError.
// tools/api-level-check.py reports any such call in the APK.
private fun Buffer.flipBuffer() {
    flip()
}

private fun Buffer.clearBuffer() {
    clear()
}

/**
 * The number of the fatal alert (or the closing one) among the whole TLS records in [records], which it leaves as they are. Null
 * when there is none, or when it is encrypted: then its record is longer than the two bytes of an alert.
 */
internal fun fatalAlertIn(records: ByteBuffer): Int? {
    val b = records.duplicate()
    while (b.remaining() >= RECORD_HEADER) {
        val type = b.get().toInt() and 0xFF
        b.short // version
        val length = b.short.toInt() and 0xFFFF
        if (b.remaining() < length) return null
        val body = ByteArray(length).also { b.get(it) }
        if (type != ALERT_RECORD || length != 2) continue
        val number = body[1].toInt() and 0xFF
        if (body[0].toInt() == FATAL || number == 0) return number
    }
    return null
}

private const val RECORD_HEADER = 5
private const val ALERT_RECORD = 21
private const val FATAL = 2

/** Always offers the one identity, and only for the key type it has. */
private class FixedKeyManager(private val chain: Array<X509Certificate>, private val key: PrivateKey) :
    X509ExtendedKeyManager() {
    private val alias = "projection"
    private fun fits(keyType: String?): Boolean =
        keyType != null && (keyType == key.algorithm || keyType.startsWith(key.algorithm + "_"))

    override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? =
        if (fits(keyType)) arrayOf(alias) else null

    override fun chooseClientAlias(
        keyType: Array<out String>?,
        issuers: Array<out Principal>?,
        socket: Socket?
    ): String? =
        if (keyType?.any(::fits) == true) alias else null

    override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? =
        if (fits(keyType)) arrayOf(alias) else null

    override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?): String? =
        if (fits(keyType)) alias else null

    override fun chooseEngineClientAlias(
        keyType: Array<out String>?,
        issuers: Array<out Principal>?,
        engine: SSLEngine?
    ): String? =
        if (keyType?.any(::fits) == true) alias else null

    override fun chooseEngineServerAlias(
        keyType: String?,
        issuers: Array<out Principal>?,
        engine: SSLEngine?
    ): String? = if (fits(keyType)) alias else null

    override fun getCertificateChain(alias: String?): Array<X509Certificate>? =
        if (alias == this.alias) chain.clone() else null

    override fun getPrivateKey(alias: String?): PrivateKey? = if (alias == this.alias) key else null
}

private class PolicyTrustManager(private val policy: PeerCertificatePolicy) : X509ExtendedTrustManager() {
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) =
        policy.check(chain?.toList().orEmpty())

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) =
        policy.check(chain?.toList().orEmpty())

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) =
        checkClientTrusted(chain, authType)

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) =
        checkServerTrusted(chain, authType)

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) =
        checkClientTrusted(chain, authType)

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) =
        checkServerTrusted(chain, authType)

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}

/**
 * [SecureChannel] over an [SSLEngine]. Delegated tasks run on the calling thread, so no thread is created here.
 * [encrypt] and [decrypt] may run concurrently with each other (SSLEngine allows wrap and unwrap to overlap) but each
 * is serialized with itself.
 */
private class SslEngineChannel(private val engine: SSLEngine) : SecureChannel {
    private var netIn: ByteBuffer = ByteBuffer.allocate(0)
    private var appScratch: ByteBuffer = ByteBuffer.allocate(engine.session.applicationBufferSize)
    private val wrapLock = Any()
    private val unwrapLock = Any()

    @Volatile
    private var started = false

    @Volatile
    override var isEstablished: Boolean = false
        private set

    override var peerFingerprint: String? = null
        private set

    override fun start(): ByteArray {
        check(!started) { "handshake already started" }
        started = true
        engine.beginHandshake()
        return pump(ByteArray(0))
    }

    override fun handshake(incoming: ByteArray): ByteArray {
        check(started) { "start() first" }
        if (isEstablished) throw SecureChannelException(
            "handshake bytes after the handshake finished",
            peerAlert = false
        )
        return pump(incoming)
    }

    private fun append(bytes: ByteArray) {
        if (bytes.isEmpty()) return
        val merged = ByteBuffer.allocate(netIn.remaining() + bytes.size)
        merged.put(netIn).put(bytes).flipBuffer()
        netIn = merged
    }

    private fun pump(incoming: ByteArray): ByteArray = synchronized(unwrapLock) {
        synchronized(wrapLock) {
            append(incoming)
            // Read from the bytes themselves: every TLS library words it in its own way. It only names a failure, and decides none.
            val told = fatalAlertIn(netIn)
            var closed = false
            val out = ByteArrayOutputStream()
            try {
                loop@ while (true) {
                    val status = engine.handshakeStatus
                    val result: SSLEngineResult? = when (status) {
                        SSLEngineResult.HandshakeStatus.NEED_TASK -> {
                            while (true) (engine.delegatedTask ?: break).run()
                            null
                        }

                        SSLEngineResult.HandshakeStatus.NEED_WRAP -> wrapInto(EMPTY, out)

                        // NEED_UNWRAP_AGAIN is DTLS only and is not in Android's SSLEngineResult; this is TLS 1.2.
                        SSLEngineResult.HandshakeStatus.NEED_UNWRAP -> {
                            if (!netIn.hasRemaining()) break@loop
                            appScratch.clearBuffer()
                            val r = unwrapInto(netIn)
                            if (r.status == SSLEngineResult.Status.BUFFER_UNDERFLOW) break@loop
                            r
                        }

                        else -> {
                            markEstablished()
                            break@loop
                        }
                    }
                    if (result?.handshakeStatus == SSLEngineResult.HandshakeStatus.FINISHED) {
                        markEstablished()
                        break@loop
                    }
                    if (result?.status == SSLEngineResult.Status.CLOSED) {
                        closed = true
                        throw SSLException("the peer closed the connection during the handshake")
                    }
                }
            } catch (e: SSLException) {
                val alert = drainAlert(out)
                val peer = told != null || closed && out.size() == 0 || SecureChannelException.tellsOfAnAlert(e.message)
                throw SecureChannelException(
                    e.message ?: "TLS handshake failed",
                    peerAlert = peer,
                    alertToSend = alert,
                    cause = e,
                    alert = told,
                )
            }
            out.toByteArray()
        }
    }

    private fun markEstablished() {
        isEstablished = true
        peerFingerprint = try {
            (engine.session.peerCertificates.firstOrNull() as? X509Certificate)?.let(IdentityImporter::fingerprint)
        } catch (_: Exception) {
            null
        }
    }

    /** After a failure the engine may hold an alert for the peer; collect it so the caller can deliver it. */
    private fun drainAlert(sofar: ByteArrayOutputStream): ByteArray {
        val alert = ByteArrayOutputStream()
        alert.write(sofar.toByteArray())
        repeat(4) {
            try {
                val buf = ByteBuffer.allocate(engine.session.packetBufferSize)
                val r = engine.wrap(EMPTY, buf)
                buf.flipBuffer()
                if (buf.remaining() == 0) return alert.toByteArray()
                alert.write(buf.array(), 0, buf.remaining())
                if (r.status == SSLEngineResult.Status.CLOSED) return alert.toByteArray()
            } catch (_: Exception) {
                return alert.toByteArray()
            }
        }
        return alert.toByteArray()
    }

    private fun wrapInto(src: ByteBuffer, out: ByteArrayOutputStream): SSLEngineResult {
        var buf = ByteBuffer.allocate(engine.session.packetBufferSize)
        while (true) {
            val r = engine.wrap(src, buf)
            if (r.status == SSLEngineResult.Status.BUFFER_OVERFLOW) {
                buf = ByteBuffer.allocate(buf.capacity() * 2)
                continue
            }
            buf.flipBuffer()
            out.write(buf.array(), 0, buf.remaining())
            return r
        }
    }

    private fun unwrapInto(src: ByteBuffer): SSLEngineResult {
        while (true) {
            val r = engine.unwrap(src, appScratch)
            if (r.status == SSLEngineResult.Status.BUFFER_OVERFLOW) {
                appScratch = ByteBuffer.allocate(appScratch.capacity() * 2)
                continue
            }
            return r
        }
    }

    override fun encrypt(plain: ByteArray): ByteArray = synchronized(wrapLock) {
        check(isEstablished) { "encrypt before the handshake finished" }
        val src = ByteBuffer.wrap(plain)
        val out = ByteArrayOutputStream(plain.size + 64)
        try {
            while (src.hasRemaining()) {
                val r = wrapInto(src, out)
                if (r.status == SSLEngineResult.Status.CLOSED) throw SecureChannelException(
                    "TLS closed",
                    peerAlert = false
                )
            }
        } catch (e: SSLException) {
            throw SecureChannelException(e.message ?: "encrypt failed", peerAlert = false, cause = e)
        }
        out.toByteArray()
    }

    override fun decrypt(record: ByteArray): ByteArray = synchronized(unwrapLock) {
        check(isEstablished) { "decrypt before the handshake finished" }
        val src = ByteBuffer.wrap(record)
        val out = ByteArrayOutputStream(record.size)
        try {
            while (src.hasRemaining()) {
                appScratch.clearBuffer()
                val r = unwrapInto(src)
                when (r.status) {
                    SSLEngineResult.Status.BUFFER_UNDERFLOW -> throw SecureChannelException(
                        "frame holds a partial TLS record",
                        peerAlert = false
                    )

                    SSLEngineResult.Status.CLOSED -> throw SecureChannelException(
                        "the peer closed TLS",
                        peerAlert = true
                    )

                    else -> Unit
                }
                appScratch.flipBuffer()
                out.write(appScratch.array(), 0, appScratch.remaining())
                if (r.bytesConsumed() == 0 && r.bytesProduced() == 0) break
            }
        } catch (e: SSLException) {
            throw SecureChannelException(
                e.message ?: "decrypt failed",
                peerAlert = SecureChannelException.tellsOfAnAlert(e.message),
                cause = e
            )
        }
        out.toByteArray()
    }

    override fun close() {
        runCatching { engine.closeOutbound() }
    }

    companion object {
        private val EMPTY: ByteBuffer = ByteBuffer.allocate(0)
    }
}
