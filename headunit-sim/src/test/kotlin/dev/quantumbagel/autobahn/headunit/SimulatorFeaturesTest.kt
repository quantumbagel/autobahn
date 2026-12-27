// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.headunit

import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.link.message.AudioConfig
import dev.quantumbagel.autobahn.link.message.SensorBatch
import dev.quantumbagel.autobahn.link.message.SensorType
import dev.quantumbagel.autobahn.link.message.TouchAction
import dev.quantumbagel.autobahn.link.session.AudioResult
import dev.quantumbagel.autobahn.link.session.CarEvent
import dev.quantumbagel.autobahn.link.session.MicrophoneResult
import dev.quantumbagel.autobahn.link.session.VideoResult
import dev.quantumbagel.autobahn.link.state.LinkState
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

@RunWith(Parameterized::class)
class SimulatorFeaturesTest(private val flavor: SimFlavor) {
    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun flavors(): List<Array<Any>> = SimFlavor.parameters()
    }

    @Test
    fun theWireSequenceMatchesTheDocumentedOrder() = runTest {
        val rig = Rig(this, flavor.profile)
        rig.start(react = DashboardPhone(rig.session, rig.timeline)::onEvent)
        withTimeout(30_000) { rig.sim.awaitRecord { it.videoFrames.isNotEmpty() && it.sensorRequests.size == SensorType.REQUEST_ORDER.size } }
        val log = rig.sim.record().messages
        val d = rig.profile.displayService
        // (sent by the head unit, name, channel or null for any): ids 0x8001/0x8003 mean different things per channel.
        val sequence = listOf(
            Triple(true, "VersionRequest", 0),
            Triple(false, "VersionResponse", 0),
            Triple(true, "EncapsulatedSsl", 0),
            Triple(false, "EncapsulatedSsl", 0),
            Triple(true, "AuthComplete", 0),
            Triple(false, "ServiceDiscoveryRequest", 0),
            Triple(true, "ServiceDiscoveryResponse", 0),
            Triple(false, "ChannelOpenRequest", d),
            Triple(false, "Setup", d),
            Triple(true, "Config/KeyBindingResponse/SensorBatch", d),
            Triple(false, "Start/InputReport", d),
            Triple(true, "VideoFocusNotification", d),
            Triple(false, "CodecConfig", d),
            Triple(false, "Data", d),
        )
        val at = sequence.map { (out, name, ch) ->
            log.indexOfFirst { it.outgoing == out && it.name == name && it.channel == ch }
                .also { assertTrue("missing $name on $ch: $log", it >= 0) }
        }
        assertEquals(at.sorted(), at)
        // Channels open in the documented order: display, input, media audio, microphone, sensors.
        val opens = log.filter { !it.outgoing && it.name == "ChannelOpenRequest" }.map { it.channel }
        val p = rig.profile
        assertEquals(
            listOf(p.displayService, p.inputService, p.audioService, p.microphoneService, p.sensorService),
            opens
        )
        assertEquals("Autobahn", rig.sim.record().deviceName)
        // The phone recorded the head unit's certificate fingerprint without judging it.
        assertEquals(TestIds.headUnit.metadata.sha256Fingerprint, rig.session.peerFingerprint)
        rig.session.stop()
    }

    @Test
    fun sensorsAreAskedOneAtATimeAndADriveReplaysThroughTheLink() = runTest {
        val rig = Rig(this, flavor.profile).start()
        withTimeout(30_000) { rig.sim.awaitRecord { it.sensorRequests.size == SensorType.REQUEST_ORDER.size } }
        assertEquals(
            listOf(
                SensorType.DRIVING_STATUS,
                SensorType.SPEED,
                SensorType.GEAR,
                SensorType.PARKING_BRAKE,
                SensorType.NIGHT_MODE,
                SensorType.FUEL,
                SensorType.ODOMETER,
                SensorType.ENVIRONMENT,
            ), rig.sim.record().sensorRequests
        )
        rig.sim.replay(SensorTimeline.SHORT_DRIVE)
        testScheduler.advanceTimeBy(10)
        val batches = rig.log.ofType<CarEvent.Sensors>().map { it.batch }
        assertEquals(SensorTimeline.SHORT_DRIVE.entries.map { it.batch }, batches)
        assertEquals(
            listOf(SensorBatch.GEAR_PARK, SensorBatch.GEAR_DRIVE, SensorBatch.GEAR_PARK),
            batches.flatMap { it.gear })
        assertEquals(13_889, batches[3].speedE3.single()) // 50 km/h in m/s × 1000
        assertEquals(listOf(true, false, true), batches.flatMap { it.parkingBrake })
        rig.session.stop()
    }

    @Test
    fun microphoneOpenInjectAcknowledgeAndClose() = runTest {
        val rig = Rig(this, flavor.profile).start()
        rig.awaitStreaming()
        val opened = rig.session.openMicrophone() as MicrophoneResult.Opened
        assertEquals(AudioConfig(16_000, 16, 1), opened.format)
        val pcm = ByteArray(3_200) { (it * 3).toByte() }
        assertEquals(5, rig.sim.injectMicrophone(pcm, chunkBytes = 640))
        testScheduler.advanceTimeBy(10)
        val audio = rig.log.ofType<CarEvent.MicrophoneAudio>()
        assertArrayEquals(pcm, audio.map { it.pcm }.reduce(ByteArray::plus))
        assertTrue(audio.zipWithNext().all { (a, b) -> a.timestampMicros < b.timestampMicros })
        assertEquals(5, rig.sim.record().microphoneAcks)
        rig.session.closeMicrophone()
        testScheduler.advanceTimeBy(10)
        assertEquals(listOf(true, false), rig.sim.record().microphoneRequests)
        assertFalse(rig.session.microphoneOpen.value)
        assertEquals("nothing is sent once the phone closed it", 0, rig.sim.injectMicrophone(pcm))
        rig.session.stop()
    }

    @Test
    fun audioOutputHonoursTheWindowAndStops() = runTest {
        val rig = Rig(this, flavor.profile).start()
        rig.awaitStreaming()
        assertTrue(rig.session.startAudio())
        testScheduler.advanceTimeBy(10)
        assertTrue(rig.sim.record().audioStarted)
        repeat(12) { i -> assertEquals(AudioResult.Sent, rig.session.offerAudio(ByteArray(3_840), i * 20_000L)) }
        testScheduler.advanceTimeBy(10)
        val r = rig.sim.record()
        assertEquals(12, r.audioMessages)
        assertEquals(12L * 3_840, r.audioBytes)
        rig.session.stopAudio()
        testScheduler.advanceTimeBy(10)
        assertFalse(rig.sim.record().audioStarted)
        assertEquals(AudioResult.NotStarted, rig.session.offerAudio(ByteArray(10), 0))
        // The answers to the phone's request and release (a real-shaped unit also says unasked that it has the speakers).
        assertEquals(listOf(true, false), rig.log.ofType<CarEvent.AudioFocus>().map { it.gained }.takeLast(2))
        rig.session.stop()
    }

    @Test
    fun multiTouchDragKeepsPointerIdsAndIsNotATap() = runTest {
        val rig = Rig(this, flavor.profile)
        val phone = DashboardPhone(rig.session, rig.timeline)
        rig.start(react = phone::onEvent)
        rig.awaitStreaming()
        rig.sim.drag(listOf(300 to 300, 600 to 300), listOf(400 to 350, 700 to 350), steps = 4)
        testScheduler.advanceTimeBy(10)
        val touches = rig.log.ofType<CarEvent.Touch>()
        assertEquals(
            listOf(
                TouchAction.DOWN,
                TouchAction.POINTER_DOWN,
                TouchAction.MOVED,
                TouchAction.MOVED,
                TouchAction.MOVED,
                TouchAction.MOVED,
                TouchAction.POINTER_UP,
                TouchAction.UP
            ),
            touches.map { it.action },
        )
        assertEquals(1, touches[1].actionIndex)
        assertEquals(listOf(0, 1), touches[3].pointers.map { it.pointerId })
        assertEquals(400 to 350, touches[5].pointers[0].uiX to touches[5].pointers[0].uiY)
        assertEquals(0L, phone.counters.count(PaneId("a")) + phone.counters.count(PaneId("b")))
        rig.session.stop()
    }

    @Test
    fun focusLossDropsVideoAndRegainDemandsAKeyframe() = runTest {
        val rig = Rig(this, flavor.profile).start()
        rig.awaitStreaming()
        assertEquals(
            VideoResult.Dropped(VideoResult.DropReason.AWAITING_KEYFRAME),
            rig.session.offerVideo(SyntheticEncoder.frame("d", false), false, false, 0)
        )
        assertEquals(VideoResult.Sent, rig.session.offerVideo(SyntheticEncoder.config(), true, false, 0))
        assertEquals(VideoResult.Sent, rig.session.offerVideo(SyntheticEncoder.frame("k", true), false, true, 1))
        assertEquals(VideoResult.Sent, rig.session.offerVideo(SyntheticEncoder.frame("d", false), false, false, 2))
        rig.sim.setVideoFocus(false)
        withTimeout(1_000) { rig.log.await { it == CarEvent.VideoFocusLost } }
        assertEquals(LinkState.Streaming(videoFocused = false), rig.session.state.value)
        assertEquals(
            VideoResult.Dropped(VideoResult.DropReason.NO_FOCUS),
            rig.session.offerVideo(SyntheticEncoder.frame("d", false), false, false, 3)
        )
        rig.sim.setVideoFocus(true)
        withTimeout(1_000) { rig.log.await { it == CarEvent.VideoFocusGained } }
        assertEquals(2, rig.log.ofType<CarEvent.KeyframeRequested>().size)
        assertEquals(
            VideoResult.Dropped(VideoResult.DropReason.AWAITING_KEYFRAME),
            rig.session.offerVideo(SyntheticEncoder.frame("d", false), false, false, 4)
        )
        assertEquals(VideoResult.Sent, rig.session.offerVideo(SyntheticEncoder.frame("k2", true), false, true, 5))
        testScheduler.advanceTimeBy(10)
        val kinds = rig.sim.record().frames.map { it.kind }
        assertEquals(listOf(FrameKind.CONFIG, FrameKind.KEYFRAME, FrameKind.DELTA, FrameKind.KEYFRAME), kinds)
        assertEquals(listOf(6, 5), rig.sim.record().frames[1].nalTypes)
        rig.session.stop()
    }

    @Test
    fun lateAndDuplicateMessagesAreCountedAndIgnored() = runTest {
        val rig = Rig(this, flavor.profile)
        rig.start(react = DashboardPhone(rig.session, rig.timeline)::onEvent)
        rig.awaitStreaming()
        withTimeout(5_000) { rig.sim.awaitRecord { it.acksSent >= rig.profile.videoAcksFor(1, 1) } }
        testScheduler.advanceTimeBy(10)
        val before = rig.session.ignored.value
        for (kind in LateMessage.entries) rig.sim.sendLate(kind)
        testScheduler.advanceTimeBy(10)
        val after = rig.session.ignored.value
        // Acknowledgements carry a count only: on a unit that never acknowledged the configuration, the first surplus
        // one is taken for that configuration, not counted stale.
        val surplusTakenForConfig = if (rig.profile.behavior.ackCodecConfig) 0 else 1
        assertEquals(before.staleAck + 1 - surplusTakenForConfig, after.staleAck)
        assertEquals(before.closedChannel + 1, after.closedChannel)
        assertEquals(before.duplicate + 2, after.duplicate)
        assertTrue("still streaming", rig.session.state.value is LinkState.Streaming)
        assertFalse(rig.session.result.isCompleted)
        rig.session.stop()
    }

    @Test
    fun navigationFocusAndVoiceSessionNotices() = runTest {
        val rig = Rig(this, flavor.profile).start()
        rig.awaitStreaming()
        rig.session.requestNavigationFocus()
        withTimeout(1_000) { rig.log.await { it == CarEvent.NavigationFocus(projected = true) } }
        rig.session.voiceSession(true)
        rig.session.voiceSession(false)
        testScheduler.advanceTimeBy(10)
        assertEquals(listOf(1, 2), rig.sim.record().voiceSessions)
        rig.session.stop()
    }

    @Test
    fun keepalivePingsAreAnsweredAndAQuietCarIsNotDropped() = runTest {
        val rig = Rig(this, flavor.profile, faults = HeadUnitFaults(answerPings = false)).start()
        rig.awaitStreaming()
        testScheduler.advanceTimeBy(65_000)
        val pings = rig.sim.record().messages.count { !it.outgoing && it.name == "PingRequest" }
        assertTrue("the phone pinged a silent car several times: $pings", pings >= 3)
        assertFalse("a car that never answers pings is not dropped for silence", rig.session.result.isCompleted)
        rig.session.stop()
    }
}
