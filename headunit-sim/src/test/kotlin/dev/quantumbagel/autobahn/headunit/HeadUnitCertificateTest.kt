// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.headunit

import dev.quantumbagel.autobahn.link.secure.PeerCertificatePolicy
import dev.quantumbagel.autobahn.link.secure.SecureChannel
import dev.quantumbagel.autobahn.link.secure.SecureChannelException
import dev.quantumbagel.autobahn.link.secure.SecureChannels
import dev.quantumbagel.autobahn.link.testing.TestingOnly
import dev.quantumbagel.autobahn.link.testing.ThrowawayIdentity
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.KeyStore
import java.security.cert.X509Certificate
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLEngineResult.HandshakeStatus
import javax.net.ssl.X509TrustManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a head unit's fingerprint is worth: `:app` knows a car by it while the phone is locked. */
@OptIn(TestingOnly::class)
class HeadUnitCertificateTest {
    private val phoneIdentity = SimIdentity.create("phone")

    @Test
    fun theFingerprintIsOfACertificateWhoseKeyTheHeadUnitHolds() {
        val car = SimIdentity.create("car")
        repeat(2) {
            val phone = SecureChannels.phoneServer(phoneIdentity)
            val unit = SecureChannels.headUnitClient(car, PeerCertificatePolicy.ACCEPT_ANY)
            phone.start()
            var toPhone = unit.start()
            while (!unit.isEstablished) toPhone = unit.handshake(phone.handshake(toPhone))
            assertTrue(phone.isEstablished)
            assertEquals(car.metadata.sha256Fingerprint, phone.peerFingerprint)
        }
    }

    /** Whoever met the car once has its certificate. Shown without its key, it opens nothing. */
    @Test
    fun aCopiedCertificateIsNotEnough() {
        val real = ThrowawayIdentity.generate(commonName = "car")
        val thief = ThrowawayIdentity.generate(commonName = "car")
        fun phone(keys: ThrowawayIdentity.Generated): SecureChannel = SecureChannels.phoneServer(phoneIdentity).also { it.start(); meet(it, real, keys) }
        assertTrue("with its own key", phone(real).isEstablished)
        val refused = SecureChannels.phoneServer(phoneIdentity)
        refused.start()
        val failure = runCatching { meet(refused, real, thief) }.exceptionOrNull()
        assertTrue("$failure", failure is SecureChannelException && !failure.peerAlert)
        assertTrue(!refused.isEstablished)
        assertNull(refused.peerFingerprint)
    }

    /** A head unit that shows [shown]'s certificate and signs with [signs]'s key, which `:link` itself would not import. */
    private fun meet(phone: SecureChannel, shown: ThrowawayIdentity.Generated, signs: ThrowawayIdentity.Generated) {
        val store = KeyStore.getInstance("PKCS12").apply {
            load(null, null)
            setKeyEntry("car", signs.privateKey, CharArray(0), arrayOf(shown.certificate))
        }
        val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, CharArray(0)) }
        val trustsAny = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = Unit
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) = Unit
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val engine = SSLContext.getInstance("TLS").apply { init(keys.keyManagers, arrayOf(trustsAny), null) }.createSSLEngine("headunit", 0)
        engine.useClientMode = true
        engine.enabledProtocols = arrayOf("TLSv1.2")
        engine.beginHandshake()
        repeat(4) { if (!phone.isEstablished) engine.take(phone.handshake(engine.flight())) }
    }

    private fun SSLEngine.flight(): ByteArray {
        val out = ByteArrayOutputStream()
        while (true) {
            work()
            if (handshakeStatus != HandshakeStatus.NEED_WRAP) return out.toByteArray()
            val buffer = ByteBuffer.allocate(session.packetBufferSize)
            wrap(ByteBuffer.allocate(0), buffer)
            out.write(buffer.array(), 0, buffer.position())
        }
    }

    private fun SSLEngine.take(bytes: ByteArray) {
        val from = ByteBuffer.wrap(bytes)
        while (from.hasRemaining()) {
            unwrap(from, ByteBuffer.allocate(session.applicationBufferSize))
            work()
        }
    }

    private fun SSLEngine.work() {
        while (handshakeStatus == HandshakeStatus.NEED_TASK) (delegatedTask ?: return).run()
    }
}
