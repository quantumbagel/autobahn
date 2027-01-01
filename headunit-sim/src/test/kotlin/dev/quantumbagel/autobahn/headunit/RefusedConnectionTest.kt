// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.headunit

import dev.quantumbagel.autobahn.link.session.CarEvent
import dev.quantumbagel.autobahn.link.state.Cause
import dev.quantumbagel.autobahn.link.state.Diagnosis
import dev.quantumbagel.autobahn.link.state.DiagnosisCode
import dev.quantumbagel.autobahn.link.state.SessionStage
import dev.quantumbagel.autobahn.link.state.TlsAlert
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A car that doesn't want us. What ended it, and at which step, is all there is to learn from such a try. */
class RefusedConnectionTest {
    private suspend fun TestScope.endOf(faults: HeadUnitFaults): Diagnosis =
        withTimeout(120_000) { Rig(this@endOf, faults = faults).start().session.result.await() }

    @Test
    fun aCarThatHangsUpIsToldWithTheStepItCameTo() = runTest {
        val steps = mapOf(
            SimStage.VERSION to SessionStage.AWAITING_VERSION,
            SimStage.HANDSHAKE to SessionStage.HANDSHAKE,
            SimStage.AUTH to SessionStage.AUTH,
            SimStage.CHANNELS to SessionStage.CHANNELS,
        )
        for ((at, stage) in steps) {
            val end = endOf(HeadUnitFaults(hangUpAt = at))
            assertEquals("$at", DiagnosisCode.DETACHED, end.code)
            assertEquals("$at", stage, end.stage)
            assertEquals("$at", Cause(Cause.What.STREAM_ENDED), end.cause)
        }
    }

    @Test
    fun theCarsOwnReasonForRefusingTheCertificateIsKept() = runTest {
        val expired = endOf(HeadUnitFaults(rejectIdentity = IdentityRejection.EXPIRED))
        assertEquals(DiagnosisCode.IDENTITY_REJECTED, expired.code)
        assertEquals(TlsAlert.CERTIFICATE_EXPIRED, expired.cause?.alert)
        val unknown = endOf(HeadUnitFaults(rejectIdentity = IdentityRejection.TLS_ALERT))
        assertEquals(TlsAlert.CERTIFICATE_UNKNOWN, unknown.cause?.alert)
        assertEquals(Cause(Cause.What.AUTH_REFUSED, -3), endOf(HeadUnitFaults(rejectIdentity = IdentityRejection.AUTH_STATUS)).cause)
    }

    @Test
    fun aCarThatAsksForANewerVersionGetsTheOneWeKnow() = runTest {
        fun asking(major: Int, minor: Int) = Rig(this, HeadUnitProfile.WIDE.copy(protocolMajor = major, protocolMinor = minor)).start()
        val newer = asking(6, 1)
        newer.awaitStreaming()
        assertEquals("4.1" to 0, newer.sim.record().let { it.phoneVersion to it.phoneVersionStatus })
        assertEquals(1, newer.log.ofType<CarEvent.ServicesDiscovered>().size)
        newer.session.stop()

        // What a stale read leaves behind is no version.
        for ((major, minor) in listOf(0 to 0, 0x4865 to 0x6c6c)) {
            val none = asking(major, minor)
            assertEquals(DiagnosisCode.VERSION_MISMATCH, withTimeout(60_000) { none.session.result.await() }.code)
            assertNull(none.session.facts.answeredVersion)
        }
    }
}
