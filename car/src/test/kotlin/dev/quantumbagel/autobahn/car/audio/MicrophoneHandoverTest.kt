// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.audio

import dev.quantumbagel.autobahn.car.SimulatedUnit
import dev.quantumbagel.autobahn.car.throwawayPhone
import dev.quantumbagel.autobahn.headunit.SimulatedHeadUnit
import dev.quantumbagel.autobahn.link.MonotonicClock
import dev.quantumbagel.autobahn.link.session.CarEvent
import dev.quantumbagel.autobahn.link.session.CarSession
import dev.quantumbagel.autobahn.link.state.LinkState
import dev.quantumbagel.autobahn.link.transport.MemoryLink
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** The car's one microphone going from one listener to the next (Talk, a dictated reply), over a simulated head unit. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(Parameterized::class)
class MicrophoneHandoverTest(private val unit: SimulatedUnit) {
    companion object {
        @JvmStatic @Parameterized.Parameters(name = "{0}")
        fun units() = SimulatedUnit.parameters()
    }

    @Test
    fun theNextListenerIsNotEndedByTheClosingOfTheOneBefore() = runTest {
        val wire = MemoryLink.pair()
        val clock = MonotonicClock { testScheduler.currentTime }
        val phone = throwawayPhone("microphone handover")
        val session = CarSession(wire.phone, phone, clock = clock)
        val car = SimulatedHeadUnit(wire.headUnit, unit.profile, clock = clock)
        val microphone = CarMicrophone(session)
        backgroundScope.launch {
            session.events.collect { if (it is CarEvent.MicrophoneAudio || it is CarEvent.MicrophoneClosed) microphone.deliver(it) }
        }
        try {
            session.start(backgroundScope)
            car.start(backgroundScope)
            withTimeout(10_000) { session.state.first { it is LinkState.Streaming } }
            val before = backgroundScope.launch { microphone.open().collect {} }
            withTimeout(1_000) { car.awaitRecord { it.microphoneOpen } }
            runCurrent()

            before.cancel()
            var heard = 0
            val next = backgroundScope.launch { microphone.open().collect { heard += it.pcm.size } }
            testScheduler.advanceTimeBy(1_000)
            runCurrent()
            assertTrue("the next listener goes on", next.isActive)
            assertTrue(session.microphoneOpen.value)
            car.injectMicrophone(ByteArray(640))
            runCurrent()
            assertEquals(640, heard)

            // A newer one without the older one having ended: only the newer one hears.
            val newest = backgroundScope.launch { microphone.open().collect {} }
            runCurrent()
            assertFalse(next.isActive)
            assertTrue(newest.isActive)
            assertTrue(session.microphoneOpen.value)

            microphone.close()
            runCurrent()
            assertFalse(newest.isActive)
            assertFalse(microphone.isOpen)
        } finally {
            session.detached()
            runCurrent()
            phone.destroy()
        }
    }
}
