// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.service

import dev.quantumbagel.autobahn.car.CarProjectionConfig
import dev.quantumbagel.autobahn.car.SimulatedUnit
import dev.quantumbagel.autobahn.car.throwawayPhone
import dev.quantumbagel.autobahn.headunit.HeadUnitFaults
import dev.quantumbagel.autobahn.headunit.SimulatedHeadUnit
import dev.quantumbagel.autobahn.link.MonotonicClock
import dev.quantumbagel.autobahn.link.message.KeyCode
import dev.quantumbagel.autobahn.link.session.CarEvent
import dev.quantumbagel.autobahn.link.session.CarKey
import dev.quantumbagel.autobahn.link.session.CarSession
import dev.quantumbagel.autobahn.link.state.Diagnosis
import dev.quantumbagel.autobahn.link.state.DiagnosisCode
import dev.quantumbagel.autobahn.link.state.LinkState
import dev.quantumbagel.autobahn.link.transport.MemoryLink
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** One failing handler must not end the process, the collector or the session ([EventGuard]). */
@OptIn(ExperimentalCoroutinesApi::class)
class EventGuardTest {
    @Test
    fun aThrowingKeyHandlerCostsThatKeyOnlyAndTheSessionGoesOn() = runTest {
        val clock = MonotonicClock { testScheduler.currentTime }
        val link = MemoryLink.pair()
        val sim = SimulatedHeadUnit(link.headUnit, SimulatedUnit.BENCH_LIKE.profile, HeadUnitFaults(), clock)
        val session = CarSession(link.phone, throwawayPhone("guard test"), CarProjectionConfig.DEFAULT_SESSION, clock)
        val reported = ArrayList<String>()
        val guard = EventGuard { what, e -> reported += "$what: ${e.message}" }
        val handled = ArrayList<Int>()
        val collector = backgroundScope.launch {
            session.events.collect { e ->
                guard.run("event") {
                    if (e is CarEvent.Key && e.down) {
                        if (e.key == CarKey.HOME) throw IllegalStateException("the app's handler broke")
                        handled += e.keycode
                    }
                }
            }
        }
        sim.start(backgroundScope)
        session.start(backgroundScope)
        withTimeout(30_000) { session.state.first { it is LinkState.Streaming } }
        for (k in listOf(KeyCode.BACK, KeyCode.HOME, KeyCode.BACK)) sim.key(k)
        delay(500)
        assertEquals(listOf(KeyCode.BACK, KeyCode.BACK), handled)
        assertEquals(listOf("event: the app's handler broke"), reported)
        assertEquals(1, guard.failures)
        assertTrue(collector.isActive && session.state.value is LinkState.Streaming)
        session.stop()
    }

    @Test
    fun aFailingRecoveryIsReportedAndNothingEscapes() = runTest {
        val reported = ArrayList<String>()
        val guard = EventGuard { what, e -> reported += "$what: ${e.message}" }
        guard.run("touch", { throw IllegalStateException("second") }) { throw IllegalStateException("first") }
        assertEquals(listOf("touch: first", "touch recovery: second"), reported)
    }

    @Test
    fun aHandlersOwnTimeoutIsAFailureButTheCallersCancellationIsNot() = runTest {
        val guard = EventGuard { _, _ -> }
        guard.run("slow") { withTimeout(10) { awaitCancellation() } }
        assertEquals(1, guard.failures)

        val job = launch { guard.run("cancelled") { awaitCancellation() } }
        runCurrent()
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
        assertEquals("no failure recorded for a teardown", 1, guard.failures)
    }

    @Test
    fun everyEventThatCarriesThePictureEndsItInsteadOfFreezingIt() {
        assertEquals(EventRecovery.END_PICTURE, recoveryFor(CarEvent.KeyframeRequested))
        assertEquals(EventRecovery.END_PICTURE, recoveryFor(CarEvent.VideoFocusGained))
        assertEquals(EventRecovery.CANCEL_GESTURE, recoveryFor(CarEvent.VideoFocusLost))
        assertEquals(EventRecovery.CANCEL_GESTURE, recoveryFor(CarEvent.Touch(0, 0, emptyList(), 0)))
        assertEquals(EventRecovery.CONTINUE, recoveryFor(CarEvent.Key(CarKey.HOME, 3, true, false, 0)))
        assertEquals(EventRecovery.RELEASE, recoveryFor(CarEvent.Ended(Diagnosis(DiagnosisCode.DETACHED))))
    }
}
