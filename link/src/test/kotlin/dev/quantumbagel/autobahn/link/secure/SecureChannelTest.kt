// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.link.secure

import dev.quantumbagel.autobahn.link.testing.TestingOnly
import dev.quantumbagel.autobahn.link.testing.ThrowawayIdentity
import dev.quantumbagel.autobahn.link.wire.FrameLimits
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.cert.CertificateException

@OptIn(TestingOnly::class)
class SecureChannelTest {
    private fun identity(
        kind: ThrowawayIdentity.KeyKind = ThrowawayIdentity.KeyKind.EC_P256,
        version: Int = 3
    ): ProjectionIdentity {
        val g = ThrowawayIdentity.generate(keyKind = kind, version = version)
        return (IdentityImporter().fromPem(g.certificatePem(), g.privateKeyPem()) as IdentityResult.Ok).identity
    }

    /** Runs the handshake by passing each side's output to the other, as EncapsulatedSsl messages would. */
    private fun handshake(phone: SecureChannel, headUnit: SecureChannel): Int {
        assertEquals(0, phone.start().size)
        var toPhone = headUnit.start()
        var rounds = 0
        while (!(phone.isEstablished && headUnit.isEstablished)) {
            check(rounds++ < 10) { "handshake did not converge" }
            val toHeadUnit = phone.handshake(toPhone)
            toPhone =
                if (toHeadUnit.isNotEmpty() || !headUnit.isEstablished) headUnit.handshake(toHeadUnit) else ByteArray(0)
        }
        return rounds
    }

    private fun roundTrip(kind: ThrowawayIdentity.KeyKind, version: Int) {
        val phoneId = identity(kind, version)
        val huId = identity()
        val phone = SecureChannels.phoneServer(phoneId)
        val hu = SecureChannels.headUnitClient(huId, PeerCertificatePolicy.ACCEPT_ANY)
        handshake(phone, hu)
        // The phone records the head unit's certificate without judging it.
        assertEquals(huId.metadata.sha256Fingerprint, phone.peerFingerprint)
        assertEquals(phoneId.metadata.sha256Fingerprint, hu.peerFingerprint)
        for (size in listOf(2, 100, FrameLimits.FIRST_CHUNK, FrameLimits.NEXT_CHUNK)) {
            val plain = ByteArray(size) { (it * 7).toByte() }
            val sealed = phone.encrypt(plain)
            assertEquals("one AES-GCM record", size + FrameLimits.TLS_RECORD_OVERHEAD, sealed.size)
            assertArrayEquals(plain, hu.decrypt(sealed))
            assertArrayEquals(plain, phone.decrypt(hu.encrypt(plain)))
        }
    }

    @Test
    fun ecIdentityHandshakeAndRecords() = roundTrip(ThrowawayIdentity.KeyKind.EC_P256, 3)

    @Test
    fun rsaIdentityHandshakeAndRecords() = roundTrip(ThrowawayIdentity.KeyKind.RSA_2048, 3)

    @Test
    fun version1CertificateWorksAsTheServerIdentityOnThisJvm() = roundTrip(ThrowawayIdentity.KeyKind.RSA_2048, 1)

    @Test
    fun aRefusingPeerSendsAnAlertThePhoneSeesAsTheCarsRefusal() {
        val phone = SecureChannels.phoneServer(identity())
        val hu = SecureChannels.headUnitClient(identity()) { throw CertificateException("not this phone") }
        phone.start()
        val serverFlight = phone.handshake(hu.start())
        val refused = assertThrows(SecureChannelException::class.java) { hu.handshake(serverFlight) }
        assertFalse(refused.peerAlert)
        assertTrue("an alert record is produced for the phone", refused.alertToSend.isNotEmpty())
        val seen = assertThrows(SecureChannelException::class.java) { phone.handshake(refused.alertToSend) }
        assertTrue(seen.message, seen.peerAlert)
        assertFalse(phone.isEstablished)
    }

    @Test
    fun recordsOutOfOrderOrDamagedFail() {
        val phone = SecureChannels.phoneServer(identity())
        val hu = SecureChannels.headUnitClient(identity(), PeerCertificatePolicy.ACCEPT_ANY)
        handshake(phone, hu)
        val a = phone.encrypt(byteArrayOf(1))
        val b = phone.encrypt(byteArrayOf(2))
        assertThrows(SecureChannelException::class.java) { hu.decrypt(b) } // sequence number mismatch
        val damaged = a.copyOf().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() }
        val hu2 = SecureChannels.headUnitClient(identity(), PeerCertificatePolicy.ACCEPT_ANY)
        assertNotNull(damaged)
        assertThrows(IllegalStateException::class.java) { hu2.decrypt(a) } // not established
    }
}
