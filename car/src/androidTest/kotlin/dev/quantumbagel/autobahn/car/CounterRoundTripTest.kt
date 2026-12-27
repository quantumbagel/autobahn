// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car

import androidx.compose.ui.geometry.Offset
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.car.output.StreamCheck
import dev.quantumbagel.autobahn.headunit.FrameKind
import dev.quantumbagel.autobahn.headunit.HeadUnitProfile
import dev.quantumbagel.autobahn.headunit.Nal
import dev.quantumbagel.autobahn.link.timeline.Mark
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/**
 * Simulated receiver (bench-like, or real-shaped with `-e headUnit real`), in-memory link, real MediaCodec encoder and
 * real Presentation. Not a car.
 */
@RunWith(AndroidJUnit4::class)
class CounterRoundTripTest {
    @Test
    fun wideTapIncrementsTheCounterAndTheReceivedPictureChanges() = roundTrip(HeadUnitProfile.WIDE)

    @Test
    fun compactTapIncrementsTheCounterAndTheReceivedPictureChanges() = roundTrip(HeadUnitProfile.COMPACT)

    @Test
    fun wideCornersAndMargin() = cornersAndMargin(HeadUnitProfile.WIDE)

    @Test
    fun compactCornersAndOutside() = cornersAndMargin(HeadUnitProfile.COMPACT)

    @Test
    fun aStaticScreenKeepsSendingDecodableFramesAndANewReaderGetsConfigAndAKeyframe() = runBlocking {
        Harness(HeadUnitProfile.WIDE).use { h ->
            h.connectAndStream()
            delay(1_000)
            val idleStart = h.sim.record().frames.size
            delay(7_000)
            val idle = h.sim.record().frames.drop(idleStart)
            val desc = idle.joinToString { "${it.kind}@${it.receivedAtMillis - idle.first().receivedAtMillis}" }
            val encoder = DeviceGuard.encoderName()
            assertTrue("idle redraws reach the car (about one a second), encoder $encoder: $desc", idle.size >= 5)
            val keys = idle.filter { it.kind == FrameKind.KEYFRAME }.map { it.receivedAtMillis }
            assertTrue("periodic keyframes on a still screen, encoder $encoder: $desc", keys.size >= 2)
            assertTrue("keyframe gaps within 3.5 s, encoder $encoder: $desc", keys.zipWithNext { a, b -> b - a }.all { it <= 3_500 })

            h.sim.setVideoFocus(false)
            delay(500)
            val mark = h.sim.record().frames.size
            h.sim.setVideoFocus(true)
            val r = h.sim.awaitRecord { rec -> rec.frames.drop(mark).any { it.kind == FrameKind.KEYFRAME } }
            val after = r.frames.drop(mark)
            val firstKey = after.indexOfFirst { it.kind == FrameKind.KEYFRAME }
            assertTrue(
                "config resent before the keyframe: ${after.map { it.kind }}",
                after.take(firstKey).any { it.kind == FrameKind.CONFIG })
            assertTrue("no delta before the keyframe", after.take(firstKey).none { it.kind == FrameKind.DELTA })
        }
    }

    private fun roundTrip(asked: HeadUnitProfile) = runBlocking {
        Harness(asked).use { h ->
            val profile = h.bench.profile
            h.connectAndStream()
            val rec0 = h.sim.awaitRecord { r -> r.frames.any { it.kind == FrameKind.KEYFRAME } && r.acksSent > 0 }
            val config = rec0.frames.first()
            assertEquals(FrameKind.CONFIG, config.kind)
            assertTrue(
                "SPS and PPS in the config: ${config.nalTypes}",
                Nal.SPS in config.nalTypes && Nal.PPS in config.nalTypes
            )
            assertTrue(rec0.frames.first { it.kind == FrameKind.KEYFRAME }.nalTypes.contains(Nal.IDR))
            // The stream is what the car asked for: SPS profile_idc 66 (Baseline) at the frame size, checked before sending.
            val configUnit = h.sent.first { it.isConfig }
            val sps = StreamCheck.sps(configUnit.bytes)
            assertEquals("SPS profile_idc, encoder ${h.host.state.value.output?.encoder}", 66, sps?.profileIdc)
            assertEquals(profile.frame.width to profile.frame.height, sps?.width to sps?.height)
            // The host publishes the output's marks a few times a second: wait for the one that has the check in it.
            eventually(what = "the stream check in the published state") { h.host.state.value.output?.streamVerified == true }
            assertEquals(0, h.counter.count.intValue)
            delay(300)
            val beforeTap = h.sent.size
            val (cx, cy) = h.counterCentre
            h.sim.tapFrame(cx, cy)
            eventually(what = "counter == 1") { h.counter.count.intValue == 1 }
            // A frame drawn after the change has to reach the receiver and be acknowledged.
            eventually(what = "new frames after the tap") { h.sent.size >= beforeTap + 2 }
            delay(600)
            assertEquals("exactly one increment", 1, h.counter.count.intValue)
            assertEquals(1L, h.host.state.value.input.tapsConsumed)
            assertTrue(h.host.currentTimeline.at(Mark.FIRST_WORKING_TAP) != null)

            // What the receiver got is, frame for frame, what we decode (size and NAL types).
            val units = h.sent.toList()
            val rec = h.sim.awaitRecord { it.frames.size >= units.size && it.acksSent >= units.size }
            for (i in units.indices) {
                assertEquals("frame $i size", units[i].bytes.size, rec.frames[i].bytes)
                assertEquals("frame $i NAL types", Nal.split(units[i].bytes).map { it.type }, rec.frames[i].nalTypes)
            }

            val pic = profile.visible
            val bg = pic.x + 6 to pic.y + 6
            // Inside the counter but clear of the white digit drawn in its middle.
            val marker = h.frameOf(
                h.counter.left + (h.counter.right - h.counter.left) * 0.08f,
                h.counter.top + (h.counter.bottom - h.counter.top) * 0.12f
            )
            val points = buildList {
                add(marker)
                add(bg)
                if (profile.widthMargin > 0) add(8 to profile.frame.height / 2)
            }
            val decoded = H264Decode.decode(units, profile.frame.width, profile.frame.height, points)
            assertTrue("decoded frames: ${decoded.size}", decoded.size >= 2)
            val lastBeforeTap = units[beforeTap - 1].ptsMicros
            val before = decoded.last { it.ptsMicros <= lastBeforeTap }
            val after = decoded.last()
            assertTrue("counter blue before the tap: ${before.samples[0]}", before.samples[0].blue)
            assertTrue("counter red after the tap: ${after.samples[0]}", after.samples[0].red)
            assertTrue(
                "background unchanged and neutral: ${after.samples[1]}",
                after.samples[1].neutral && abs(after.samples[1].y - before.samples[1].y) < 10
            )
            if (profile.widthMargin > 0) {
                val m = after.samples[2]
                assertTrue(
                    "margin black and darker than the picture background: $m vs ${after.samples[1]}",
                    m.neutral && m.y < after.samples[1].y - 10
                )
            }
        }
    }

    private fun cornersAndMargin(asked: HeadUnitProfile) = runBlocking {
        Harness(asked, recordTouches = true).use { h ->
            val profile = h.bench.profile
            h.connectAndStream()
            val pic = profile.visible
            val corners = listOf(pic.x to pic.y, pic.right to pic.y, pic.x to pic.bottom, pic.right to pic.bottom)
            for ((fx, fy) in corners) h.sim.tapFrame(fx, fy)
            eventually(what = "four corner downs") { h.counter.downs.size == 4 }
            val w = pic.width - 1f
            val hh = pic.height - 1f
            val expected = listOf(Offset(0f, 0f), Offset(w, 0f), Offset(0f, hh), Offset(w, hh))
            for ((got, want) in h.counter.downs.zip(expected)) {
                assertTrue("corner $got vs $want", abs(got.x - want.x) <= 1.5f && abs(got.y - want.y) <= 1.5f)
            }
            assertEquals("corners are outside the counter", 0, h.counter.count.intValue)

            // Outside the picture: in the margin for the wide frame, beyond the touchscreen for the compact one.
            if (profile.widthMargin > 0) h.sim.tapFrame(10, 10) else h.sim.tapTouch(profile.touchscreen!!.width + 20, 10)
            eventually(what = "outside touch dropped") { h.host.state.value.input.droppedOutside >= 1 }
            delay(300)
            assertEquals(4, h.counter.downs.size)
            assertEquals(0, h.counter.count.intValue)

            // And the counter still works afterwards.
            val (cx, cy) = h.counterCentre
            h.sim.tapFrame(cx, cy)
            eventually(what = "counter == 1") { h.counter.count.intValue == 1 }
        }
    }
}
