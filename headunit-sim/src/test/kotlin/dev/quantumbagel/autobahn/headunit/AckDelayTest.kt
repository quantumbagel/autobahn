// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.headunit

import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** How long a simulated car takes to confirm pictures, as the bitrate follows it, against both behaviours. */
@RunWith(Parameterized::class)
class AckDelayTest(private val flavor: SimFlavor) {
    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun flavors(): List<Array<Any>> = SimFlavor.parameters()
    }

    @Test
    fun aCarThatStopsConfirmingIsSeenBeforeItConfirmsAgain() = runTest {
        val rig = Rig(this, flavor.of(HeadUnitProfile.WIDE))
        rig.start(react = DashboardPhone(rig.session, rig.timeline)::onEvent)
        rig.awaitStreaming()
        rig.sim.awaitRecord { it.acksSent > 0 }
        delay(100)
        val quick = rig.session.takeVideoAckDelay()
        assertTrue("$quick", quick != null && quick < 100)
        delay(3_000)
        assertNull("a still picture has no delay", rig.session.takeVideoAckDelay())

        rig.sim.stopAcknowledging()
        val sending = backgroundScope.launch {
            rig.session.offerVideo(SyntheticEncoder.frame("late", true), false, true, 9_000_000)
        }
        delay(900)
        val waiting = rig.session.takeVideoAckDelay()
        assertTrue("$waiting", waiting != null && waiting in 800..1_000)
        sending.join()
        rig.session.stop()
    }
}
