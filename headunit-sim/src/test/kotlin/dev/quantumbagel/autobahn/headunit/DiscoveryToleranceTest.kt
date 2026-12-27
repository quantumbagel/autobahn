// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.headunit

import dev.quantumbagel.autobahn.link.state.DiagnosisCode
import dev.quantumbagel.autobahn.link.state.SessionStage
import dev.quantumbagel.autobahn.link.wire.ProtoWriter
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the session does with a service list that is odd (goes on) or unreadable (says so at once). */
class DiscoveryToleranceTest {
    @Test
    fun anOptionalFieldOfAnotherWireTypeDoesNotStallTheSession() = runTest {
        val odd = ProtoWriter.encode { varint(14, 1); fixed64(9, 2) } // display name and software build, as numbers
        val rig = Rig(this, faults = HeadUnitFaults(serviceListAppend = odd))
        rig.start(react = DashboardPhone(rig.session, rig.timeline)::onEvent)
        val ready = withTimeoutOrNull(30_000) { rig.awaitStreaming() }
        assertNotNull("did not stream: ${rig.session.state.value}", ready)
        rig.session.stop()
    }

    @Test
    fun anUnreadableServiceListEndsAtOnceAndSaysSo() = runTest {
        val rig = Rig(this, faults = HeadUnitFaults(serviceListReplace = byteArrayOf(0x0A, 0x7F, 0x01)))
        rig.start()
        val d = withTimeout(30_000) { rig.session.result.await() }
        assertEquals(DiagnosisCode.PROTOCOL_ERROR, d.code)
        assertEquals(SessionStage.DISCOVERY, d.stage)
        assertTrue(d.detail.orEmpty(), d.detail.orEmpty().startsWith("service list"))
        val askedAt = rig.sim.record().messages.first { !it.outgoing && it.name == "ServiceDiscoveryRequest" }.atMillis
        assertTrue("not after the 10 s stage wait: $d", testScheduler.currentTime - askedAt < 1_000)
    }
}
