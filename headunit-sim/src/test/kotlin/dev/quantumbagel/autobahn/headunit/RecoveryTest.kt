// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.headunit

import dev.quantumbagel.autobahn.link.message.SensorType
import dev.quantumbagel.autobahn.link.session.CarEvent
import dev.quantumbagel.autobahn.link.session.MicrophoneResult
import dev.quantumbagel.autobahn.link.session.VideoResult
import dev.quantumbagel.autobahn.link.state.DiagnosisCode
import dev.quantumbagel.autobahn.link.state.LinkState
import dev.quantumbagel.autobahn.link.state.SessionStage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** The brief's Recovery row for the link: unplug during startup, late results, stop under backpressure. */
@RunWith(Parameterized::class)
class RecoveryTest(private val flavor: SimFlavor) {
    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun flavors(): List<Array<Any>> = SimFlavor.parameters()
    }

    private val stages = mapOf(
        SimStage.VERSION to SessionStage.AWAITING_VERSION,
        SimStage.HANDSHAKE to SessionStage.HANDSHAKE,
        SimStage.AUTH to SessionStage.AUTH,
        SimStage.DISCOVERY to SessionStage.DISCOVERY,
        SimStage.CHANNELS to SessionStage.CHANNELS,
        SimStage.DISPLAY to SessionStage.DISPLAY,
        SimStage.STREAMING to SessionStage.STREAMING,
    )

    private fun reached(state: LinkState, stage: SessionStage): Boolean = when (state) {
        is LinkState.Connecting -> state.stage == stage
        is LinkState.Streaming -> stage == SessionStage.STREAMING
        else -> false
    }

    @Test
    fun unplugDuringEveryStartupStageIsADetachAndLeavesNothingBehind() = runTest {
        for ((simStage, phoneStage) in stages) {
            for (byApp in listOf(false, true)) {
                val parent = Job()
                val scope = CoroutineScope(coroutineContext + parent)
                val rig = Rig(this, flavor.profile, faults = HeadUnitFaults(silentFrom = simStage))
                rig.start(scope, react = DashboardPhone(rig.session, rig.timeline)::onEvent)
                withTimeout(5_000) { rig.session.state.first { reached(it, phoneStage) } }
                if (byApp) rig.session.detached() else rig.sim.unplug()
                val d = withTimeout(5_000) { rig.session.result.await() }
                val label = "$simStage by ${if (byApp) "app" else "cable"}"
                assertEquals(label, DiagnosisCode.DETACHED, d.code)
                assertEquals(label, phoneStage, d.stage)
                assertTrue(label, rig.link.phone.isClosed)
                assertFalse(label, rig.session.microphoneOpen.value)
                rig.sessionJob.join()
                rig.log.job.join()
                withTimeout(5_000) { rig.simJob.join() }
                assertEquals(label, 0, parent.children.count { it.isActive })
                parent.cancel()
            }
        }
    }

    @Test
    fun aMicrophoneAnswerThatArrivesAfterStopOpensNothing() = runTest {
        val rig = Rig(this, flavor.profile).start()
        rig.awaitStreaming()
        withTimeout(5_000) { rig.sim.awaitRecord { it.sensorRequests.size == SensorType.REQUEST_ORDER.size } }
        testScheduler.advanceTimeBy(10)
        // Everything the car sends from now on waits in the cable (in order: TLS records cannot be reordered).
        rig.link.toPhone.pause()
        val open = async { rig.session.openMicrophone() }
        withTimeout(5_000) { rig.sim.awaitRecord { it.microphoneRequests == listOf(true) } }
        val stopped = async { rig.session.stop() }
        assertEquals(MicrophoneResult.Refused(-1), withTimeout(5_000) { open.await() })
        rig.link.toPhone.resume() // the late microphone answer, then the goodbye answer
        assertEquals(DiagnosisCode.STOPPED_BY_USER, withTimeout(5_000) { stopped.await() }.code)
        assertFalse(rig.session.microphoneOpen.value)
        // The pending open was cancelled on the wire too.
        assertEquals(listOf(true, false), rig.sim.record().microphoneRequests)
        assertTrue(rig.log.ofType<CarEvent.Ended>().size == 1)
        // Calls after the end answer at once and change nothing.
        assertEquals(MicrophoneResult.SessionEnded, rig.session.openMicrophone())
        assertEquals(
            VideoResult.SessionEnded,
            rig.session.offerVideo(ByteArray(4), isConfig = false, isKeyframe = true, timestampMicros = 0)
        )
        assertFalse(rig.session.startAudio())
    }

    @Test
    fun stopWhileAVideoWriteWaitsForTheAckWindow() = runTest {
        val rig = Rig(this, flavor.of(HeadUnitProfile.WIDE).copy(ackWindow = 2)).start()
        rig.awaitStreaming()
        rig.sim.stopAcknowledging()
        assertEquals(
            VideoResult.Sent,
            rig.session.offerVideo(SyntheticEncoder.config(), isConfig = true, isKeyframe = false, timestampMicros = 0)
        )
        assertEquals(
            VideoResult.Sent,
            rig.session.offerVideo(
                SyntheticEncoder.frame("x", true),
                isConfig = false,
                isKeyframe = true,
                timestampMicros = 1
            )
        )
        // The configuration takes no place in the window: two pictures fill it.
        assertEquals(
            VideoResult.Sent,
            rig.session.offerVideo(
                SyntheticEncoder.frame("y", false),
                isConfig = false,
                isKeyframe = false,
                timestampMicros = 2
            )
        )
        val blocked = async {
            rig.session.offerVideo(
                SyntheticEncoder.frame("z", false),
                isConfig = false,
                isKeyframe = false,
                timestampMicros = 3
            )
        }
        testScheduler.advanceTimeBy(1_000)
        assertFalse("the third picture waits for an acknowledgement", blocked.isCompleted)
        val d = withTimeout(5_000) { rig.session.stop() }
        assertEquals(DiagnosisCode.STOPPED_BY_USER, d.code)
        assertEquals(VideoResult.SessionEnded, withTimeout(1_000) { blocked.await() })
        assertEquals(3, rig.sim.record().frames.size)
    }

    @Test
    fun backpressureReleasesWhenTheAcknowledgementArrives() = runTest {
        val rig = Rig(this, flavor.of(HeadUnitProfile.WIDE).copy(ackWindow = 1)).start()
        rig.awaitStreaming()
        rig.link.toPhone.pause() // acknowledgements wait in the cable
        assertEquals(VideoResult.Sent, rig.session.offerVideo(SyntheticEncoder.frame("k", true), false, true, 0))
        val second = async { rig.session.offerVideo(SyntheticEncoder.frame("d", false), false, false, 1) }
        testScheduler.advanceTimeBy(2_000)
        assertFalse(second.isCompleted)
        rig.link.toPhone.resume()
        assertEquals(VideoResult.Sent, withTimeout(1_000) { second.await() })
        rig.session.stop()
    }

    @Test
    fun cancellingTheScopeEndsTheSessionAndClosesEverything() = runTest {
        val parent = Job()
        val scope = CoroutineScope(coroutineContext + parent)
        val rig = Rig(this, flavor.profile).start(scope)
        rig.awaitStreaming()
        assertTrue(rig.session.openMicrophone() is MicrophoneResult.Opened)
        assertTrue(rig.session.microphoneOpen.value)
        rig.sessionJob.cancelAndJoin()
        assertFalse(rig.session.microphoneOpen.value)
        assertTrue(rig.link.phone.isClosed)
        assertEquals(DiagnosisCode.STOPPED_BY_USER, rig.session.result.await().code)
        withTimeout(5_000) { rig.simJob.join() }
        parent.cancel()
    }

    @Test
    fun theMicrophoneClosesOnStopDetachAndFailureAndIsNeverReopenedByTheSession() = runTest {
        for (ending in listOf("stop", "detach", "cut", "car goodbye")) {
            val rig = Rig(this, flavor.profile).start()
            rig.awaitStreaming()
            assertTrue(ending, rig.session.openMicrophone() is MicrophoneResult.Opened)
            val pcm = ByteArray(3_200) { (it % 251).toByte() }
            launch { runCatching { rig.sim.injectMicrophone(pcm) } } // the cable may be gone mid-injection
            withTimeout(5_000) { rig.log.await { it is CarEvent.MicrophoneAudio } }
            when (ending) {
                "stop" -> rig.session.stop()
                "detach" -> rig.session.detached()
                "cut" -> rig.sim.cutMidFrame()
                else -> rig.sim.shutdownPolitely()
            }
            withTimeout(5_000) { rig.session.result.await() }
            assertFalse(ending, rig.session.microphoneOpen.value)
            assertTrue(ending, rig.log.ofType<CarEvent.MicrophoneClosed>().isNotEmpty())
            if (ending == "stop") assertEquals(listOf(true, false), rig.sim.record().microphoneRequests)
        }
        // A new connection afterwards: the session itself never asks for the microphone.
        val next = Rig(this, flavor.profile, generation = 2).start()
        next.awaitStreaming()
        testScheduler.advanceTimeBy(30_000)
        assertEquals(emptyList<Boolean>(), next.sim.record().microphoneRequests)
        assertFalse(next.session.microphoneOpen.value)
        next.session.stop()
    }
}
