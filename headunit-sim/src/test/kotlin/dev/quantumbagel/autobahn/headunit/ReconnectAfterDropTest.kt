// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.headunit

import dev.quantumbagel.autobahn.link.MonotonicClock
import dev.quantumbagel.autobahn.link.session.MicrophoneResult
import dev.quantumbagel.autobahn.link.session.SessionConfig
import dev.quantumbagel.autobahn.link.session.SessionTimeouts
import dev.quantumbagel.autobahn.link.state.AccessoryPort
import dev.quantumbagel.autobahn.link.state.DiagnosisCode
import dev.quantumbagel.autobahn.link.state.LinkController
import dev.quantumbagel.autobahn.link.state.LinkState
import dev.quantumbagel.autobahn.link.timeline.Mark
import dev.quantumbagel.autobahn.link.transport.LinkTransport
import dev.quantumbagel.autobahn.link.transport.MemoryLink
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** The default reconnect policy, through real sessions with simulated head units: each attempt is a whole new one. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(Parameterized::class)
class ReconnectAfterDropTest(private val flavor: SimFlavor) {
    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun flavors(): List<Array<Any>> = SimFlavor.parameters()
    }

    private inner class Car(private val test: TestScope) : AccessoryPort {
        val clock = MonotonicClock { test.testScheduler.currentTime }
        val sims = ArrayList<SimulatedHeadUnit>()
        var opens = 0
        val reopens = ArrayList<Long>()

        /** What the car does when the phone comes back: null is "not there". */
        var onReopen: suspend () -> HeadUnitFaults? = { HeadUnitFaults() }

        override suspend fun requestPermission() = true
        override suspend fun open(): LinkTransport = connect(HeadUnitFaults()).also { opens++ }
        override suspend fun reopen(): LinkTransport? {
            reopens += test.testScheduler.currentTime
            return onReopen()?.let(::connect)
        }

        private fun connect(faults: HeadUnitFaults): LinkTransport {
            val link = MemoryLink.pair()
            sims += SimulatedHeadUnit(link.headUnit, flavor.profile, faults, clock, TestIds.headUnit).also { it.start(test.backgroundScope) }
            return link.phone
        }
    }

    private suspend fun TestScope.streaming(car: Car): LinkController {
        val config = SessionConfig(timeouts = SessionTimeouts.withLivenessKeepalive())
        val link = LinkController(backgroundScope, car, { TestIds.phone }, config, car.clock)
        backgroundScope.launch { link.events.collect { } }
        link.accessoryAttached(permitted = true)
        link.awaitStreaming()
        delay(2_000)
        return link
    }

    private suspend fun LinkController.awaitStreaming() =
        withTimeout(30_000) { state.first { it is LinkState.Streaming && it.videoFocused } } as LinkState.Streaming

    private suspend fun LinkController.awaitEnd() =
        withTimeout(300_000) { state.first { it is LinkState.Ended } } as LinkState.Ended

    @Test
    fun everyKindOfDropIsFollowedByAFreshSessionThatNeverReopensTheMicrophone() = runTest {
        val drops = mapOf<String, suspend (SimulatedHeadUnit) -> Unit>(
            "stream ended" to { it.unplug() },
            "cut in a frame" to { it.cutMidFrame() },
            "silent" to { it.goSilent() },
            "garbage" to { it.sendMalformedFrame() },
        )
        for ((what, drop) in drops) {
            val car = Car(this)
            val link = streaming(car)
            val first = link.session.value!!
            assertTrue(what, first.openMicrophone() is MicrophoneResult.Opened)
            drop(car.sims.last())
            withTimeout(30_000) { link.state.first { it is LinkState.Reconnecting } }
            assertFalse(what, first.microphoneOpen.value)
            val back = link.awaitStreaming()
            assertEquals(what, 1, back.attempt)
            val session = link.session.value!!
            assertEquals("$what: a new session", first.generation + 1, session.generation)
            assertTrue("$what: timed on its own", link.timeline.at(Mark.ATTACH)!! >= car.reopens.single())
            delay(10_000)
            assertEquals("$what: microphone", emptyList<Boolean>(), car.sims.last().record().microphoneRequests)
            assertEquals(what, 1 to 1, car.opens to car.reopens.size)
            link.close()
        }
    }

    @Test
    fun goodbyeStopAndDetachAreNeverFollowedByAnAttempt() = runTest {
        val ends = mapOf<DiagnosisCode, suspend (LinkController, Car) -> Unit>(
            DiagnosisCode.HEAD_UNIT_ENDED to { _, car -> car.sims.last().run { shutdownPolitely(); unplug() } },
            DiagnosisCode.STOPPED_BY_USER to { link, car -> link.stop(); car.sims.last().unplug() },
            DiagnosisCode.DETACHED to { link, _ -> link.detached() },
        )
        for ((code, end) in ends) {
            val car = Car(this)
            val link = streaming(car)
            end(link, car)
            assertEquals(code, link.awaitEnd().diagnosis.code)
            delay(60_000)
            assertEquals(code.name, 0, car.reopens.size)
        }
    }

    @Test
    fun stopWhileWaitingOrInTheMiddleOfAnAttemptEndsIt() = runTest {
        for (inAttempt in listOf(false, true)) {
            val car = Car(this)
            val opening = CompletableDeferred<Unit>()
            car.onReopen = { opening.complete(Unit); awaitCancellation() }
            val link = streaming(car)
            car.sims.last().unplug()
            withTimeout(5_000) { if (inAttempt) opening.await() else link.state.first { it is LinkState.Reconnecting } }
            link.stop()
            assertEquals(DiagnosisCode.STOPPED_BY_USER, link.awaitEnd().diagnosis.code)
            delay(60_000)
            assertEquals(if (inAttempt) 1 else 0, car.reopens.size)
        }
    }

    @Test
    fun aCarThatStaysAwayGetsThreeAttemptsAndTheEndSaysWhatDropped() = runTest {
        val car = Car(this)
        val answers = ArrayDeque(listOf(null, HeadUnitFaults(silentFrom = SimStage.VERSION), HeadUnitFaults(silentFrom = SimStage.DISCOVERY)))
        car.onReopen = { answers.removeFirst() }
        val link = streaming(car)
        val droppedAt = testScheduler.currentTime
        car.sims.last().cutMidFrame()
        val end = link.awaitEnd()
        assertEquals(DiagnosisCode.TRANSPORT_FAILURE, end.diagnosis.code)
        assertEquals(3, end.attempts)
        assertEquals(3, car.reopens.size)
        assertEquals("a short wait first", 1_000L, car.reopens.first() - droppedAt)
        delay(120_000)
        assertEquals("and then it gives up", 3, car.reopens.size)
        // The person tries again by hand: everything starts over.
        link.accessoryAttached(permitted = true)
        assertEquals(0, link.awaitStreaming().attempt)
        link.close()
    }

    @Test
    fun aCarThatRefusesTheCertificateTheSecondTimeIsNotAskedAThirdTime() = runTest {
        val car = Car(this)
        car.onReopen = { HeadUnitFaults(rejectIdentity = IdentityRejection.TLS_ALERT) }
        val link = streaming(car)
        car.sims.last().unplug()
        assertEquals(DiagnosisCode.IDENTITY_REJECTED, link.awaitEnd().diagnosis.code)
        assertEquals(1, car.reopens.size)
    }

    @Test
    fun aConnectionThatHeldForAMinuteGetsAllItsAttemptsBackAndAFlappingOneDoesNot() = runTest {
        val car = Car(this)
        val link = streaming(car)
        repeat(5) {
            car.sims.last().unplug()
            withTimeout(30_000) { link.state.first { it is LinkState.Reconnecting } }
            assertEquals("after it settled", 1, link.awaitStreaming().attempt)
            delay(61_000)
        }
        repeat(3) {
            car.sims.last().unplug()
            withTimeout(30_000) { link.state.first { it is LinkState.Reconnecting } }
            assertEquals(it + 1, link.awaitStreaming().attempt)
            delay(5_000)
        }
        car.sims.last().unplug()
        assertEquals(3, link.awaitEnd().attempts)
    }

    @Test
    fun aCarThatComesBackByItselfIsTakenAtOnce() = runTest {
        val car = Car(this)
        val answers = ArrayDeque(listOf(null, null, HeadUnitFaults()))
        car.onReopen = { answers.removeFirst() }
        val link = streaming(car)
        car.sims.last().unplug()
        withTimeout(30_000) { link.state.first { it is LinkState.Reconnecting && it.attempt == 3 } }
        val from = testScheduler.currentTime
        link.accessoryAttached(permitted = true)
        link.awaitStreaming()
        assertEquals("without the six-second wait", from, car.reopens.last())
        delay(20_000)
        assertEquals("the old timer opens nothing", 3, car.reopens.size)
        link.close()
    }
}
