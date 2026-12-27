// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.headunit

import dev.quantumbagel.autobahn.link.session.CarEvent
import dev.quantumbagel.autobahn.link.session.MicrophoneResult
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A microphone whose head unit names its own session number (5 here) and, with the window of one the phone asks
 * for, sends the next piece only after an acknowledgement carrying that number.
 */
class MicrophoneSessionTest {
    @Test
    fun theMicrophoneFlowsForFiveSecondsWhenAcknowledgedUnderTheCarsNumber() = runTest {
        val profile = HeadUnitProfile.WIDE.copy(
            behavior = HeadUnitBehavior.BENCH_LIKE.copy(microphoneSessionId = 5, microphoneMatchesAcks = true),
        )
        val rig = Rig(this, profile)
        rig.start()
        rig.awaitStreaming()
        val opened = rig.session.openMicrophone()
        assertTrue("$opened", opened is MicrophoneResult.Opened)
        withTimeout(1_000) { rig.sim.awaitRecord { it.microphoneOpen } }

        val chunks = 250 // 5 s of 20 ms pieces
        val sent = rig.sim.injectMicrophone(ByteArray(640 * chunks), chunkBytes = 640, chunkMillis = 20)
        assertEquals("every piece went out, none waited in vain for an acknowledgement", chunks, sent)
        val heard = rig.log.ofType<CarEvent.MicrophoneAudio>().size
        assertEquals(chunks, heard)
        assertEquals(chunks, rig.sim.record().microphoneAcksMatching)
        assertEquals(5, (opened as MicrophoneResult.Opened).sessionId)
        rig.session.stop()
    }
}
