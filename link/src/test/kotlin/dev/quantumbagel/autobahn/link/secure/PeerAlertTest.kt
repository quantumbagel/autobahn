// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.link.secure

import dev.quantumbagel.autobahn.link.state.Cause
import dev.quantumbagel.autobahn.link.state.TlsAlert
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Who refused whom, whichever TLS library says it. Blaming the phone for the car's refusal sends people the wrong way. */
class PeerAlertTest {
    private fun records(vararg bytes: Int) = ByteBuffer.wrap(ByteArray(bytes.size) { bytes[it].toByte() })

    @Test
    fun theAlertIsReadFromTheRecordItself() {
        assertEquals(45, fatalAlertIn(records(21, 3, 3, 0, 2, 2, 45)))
        assertEquals("behind another record", 48, fatalAlertIn(records(20, 3, 3, 0, 1, 1, 21, 3, 3, 0, 2, 2, 48)))
        assertEquals("closing counts at any level", 0, fatalAlertIn(records(21, 3, 3, 0, 2, 1, 0)))
        assertNull("a warning refuses nothing", fatalAlertIn(records(21, 3, 3, 0, 2, 1, 41)))
        assertNull("encrypted", fatalAlertIn(records(21, 3, 3, 0, 3, 2, 45, 9)))
        assertNull("cut off", fatalAlertIn(records(21, 3, 3, 0, 2, 2)))
        assertNull("longer than it is", fatalAlertIn(records(22, 3, 3, 255, 255, 1)))
    }

    /** The names are BoringSSL's, as they stand in Conscrypt 2.5.2. */
    @Test
    fun anEncryptedAlertIsKnownByEitherLibrarysWords() {
        val said = mapOf(
            "error:10000415:SSL routines:OPENSSL_internal:SSLV3_ALERT_CERTIFICATE_EXPIRED" to TlsAlert.CERTIFICATE_EXPIRED,
            "error:10000418:SSL routines:OPENSSL_internal:TLSV1_ALERT_UNKNOWN_CA" to TlsAlert.UNKNOWN_CA,
            "Received fatal alert: bad_certificate" to TlsAlert.BAD_CERTIFICATE,
        )
        for ((message, alert) in said) {
            assertTrue(message, SecureChannelException.tellsOfAnAlert(message))
            assertEquals(alert, Cause.ofHandshake(SecureChannelException(message, peerAlert = true)).alert)
        }
        for (ours in listOf("error:100000b8:SSL routines:OPENSSL_internal:NO_SHARED_CIPHER", "no cipher suites in common", null)) {
            assertFalse("$ours", SecureChannelException.tellsOfAnAlert(ours))
        }
        assertEquals("TLS_ALERT_FROM_CAR 116", Cause.ofHandshake(SecureChannelException("", peerAlert = true, alert = 116)).toString())
    }
}
