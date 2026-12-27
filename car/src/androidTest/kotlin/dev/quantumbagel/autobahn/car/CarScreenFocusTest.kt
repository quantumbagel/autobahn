// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.car.output.CarResources
import dev.quantumbagel.autobahn.car.service.Phase
import dev.quantumbagel.autobahn.headunit.FrameKind
import dev.quantumbagel.autobahn.headunit.HeadUnitFaults
import dev.quantumbagel.autobahn.headunit.HeadUnitProfile
import dev.quantumbagel.autobahn.link.state.LinkState
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A car that shows its own screen (video focus withheld, or taken back mid-session): the session stays up, the state
 * says so, nothing is encoded or sent and car touches are ignored; when the car switches to the phone the first units
 * are the codec configuration and a sync frame. Simulated receiver, in-memory link, real encoder and presentation.
 */
@RunWith(AndroidJUnit4::class)
class CarScreenFocusTest {
    @Test
    fun noPictureIsBuiltBeforeTheCarFirstShowsThePhoneAndTheFirstUnitsAreConfigThenAKeyframe() = runBlocking {
        Harness(HeadUnitProfile.WIDE, faults = HeadUnitFaults(grantFocus = false)).use { h ->
            h.bench.connect()
            eventually(what = "waiting for the car's screen") { h.host.state.value.phase == Phase.WAITING_FOR_CAR_SCREEN }
            delay(3_000)
            val st = h.host.state.value
            assertTrue("still live: ${st.link}", st.link.isLive)
            assertTrue(st.waitingForCarScreen)
            assertEquals("no encoder started for a screen the car does not show", 0, CarResources.snapshot().encoders)
            assertEquals(0, h.sim.record().frames.size)

            h.sim.setVideoFocus(true)
            h.awaitStreaming()
            val frames = h.sim.awaitRecord { r -> r.frames.any { it.kind == FrameKind.KEYFRAME } }.frames
            val firstKey = frames.indexOfFirst { it.kind == FrameKind.KEYFRAME }
            assertEquals(
                "the first unit is the codec configuration: ${frames.map { it.kind }}",
                FrameKind.CONFIG,
                frames.first().kind
            )
            assertTrue("no delta before the keyframe", frames.take(firstKey).none { it.kind == FrameKind.DELTA })
            assertEquals(Phase.PROJECTING, h.host.state.value.phase)
        }
    }

    @Test
    fun whileTheCarShowsItsOwnScreenNothingIsSentAndTouchesAreIgnored() = runBlocking {
        Harness(HeadUnitProfile.WIDE).use { h ->
            h.connectAndStream()
            h.sim.setVideoFocus(false)
            eventually(what = "waiting for the car's screen") { h.host.state.value.phase == Phase.WAITING_FOR_CAR_SCREEN }
            delay(500)
            val framesAt = h.sim.record().frames.size
            val encodedAt = h.host.state.value.video.encoded
            val (cx, cy) = h.counterCentre
            h.sim.tapFrame(cx, cy)
            delay(4_000)
            assertEquals("nothing sent while the car shows its own screen", framesAt, h.sim.record().frames.size)
            val encoded = h.host.state.value.video.encoded - encodedAt
            assertTrue("encoding stopped (encoded $encoded in 4 s, idle redraw would be about 4)", encoded <= 1)
            assertEquals("a touch while unfocused is ignored", 0, h.counter.count.intValue)
            assertTrue((h.host.state.value.link as LinkState.Streaming).let { !it.videoFocused })

            h.sim.setVideoFocus(true)
            eventually(what = "projecting again") { h.host.state.value.phase == Phase.PROJECTING }
            val r = h.sim.awaitRecord { rec -> rec.frames.drop(framesAt).any { it.kind == FrameKind.KEYFRAME } }
            val after = r.frames.drop(framesAt)
            val firstKey = after.indexOfFirst { it.kind == FrameKind.KEYFRAME }
            assertEquals(
                "config first after the car switched back: ${after.map { it.kind }}",
                FrameKind.CONFIG,
                after.first().kind
            )
            assertTrue("no delta before the keyframe", after.take(firstKey).none { it.kind == FrameKind.DELTA })
            h.sim.tapFrame(cx, cy)
            eventually(what = "touches work again") { h.counter.count.intValue == 1 }
        }
    }
}
