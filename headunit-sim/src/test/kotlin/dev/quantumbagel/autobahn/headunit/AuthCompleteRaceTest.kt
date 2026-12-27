// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.headunit

import dev.quantumbagel.autobahn.link.MonotonicClock
import dev.quantumbagel.autobahn.link.session.CarSession
import dev.quantumbagel.autobahn.link.session.SessionConfig
import dev.quantumbagel.autobahn.link.transport.LinkTransport
import dev.quantumbagel.autobahn.link.transport.MemoryLink
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertNotNull
import org.junit.Test

/**
 * The head unit may send its auth complete encrypted the moment it has the phone's last handshake flight. A phone
 * whose write of that flight takes a while (a loaded phone; here every write yields to the head unit before it
 * returns) must already be able to decrypt it.
 */
class AuthCompleteRaceTest {
    /** Each write is delivered, then the writer waits a millisecond: the peer reads, answers and is heard meanwhile. */
    private class YieldingWrites(private val inner: LinkTransport) : LinkTransport by inner {
        override suspend fun writeFrame(frame: ByteArray) {
            inner.writeFrame(frame)
            delay(1)
        }
    }

    private fun streams(encrypted: Boolean) = runTest {
        val link = MemoryLink.pair()
        val clock = MonotonicClock { testScheduler.currentTime }
        val profile = HeadUnitProfile.WIDE.copy(behavior = HeadUnitBehavior.BENCH_LIKE.copy(authCompleteEncrypted = encrypted))
        val sim = SimulatedHeadUnit(link.headUnit, profile, HeadUnitFaults(), clock, TestIds.headUnit)
        val session = CarSession(YieldingWrites(link.phone), TestIds.phone, SessionConfig(), clock)
        val log = EventLog(session, backgroundScope)
        sim.start(backgroundScope)
        session.start(backgroundScope)
        val ready = withTimeoutOrNull(30_000) { log.await { it is dev.quantumbagel.autobahn.link.session.CarEvent.VideoReady } }
        assertNotNull("auth complete ${if (encrypted) "encrypted" else "in the clear"}: ${session.state.value}", ready)
        session.stop()
    }

    @Test
    fun anEncryptedAuthCompleteRightAfterTheHandshakeIsRead() = streams(encrypted = true)

    @Test
    fun aClearAuthCompleteIsReadAsBefore() = streams(encrypted = false)
}
