// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.car.output.Load
import dev.quantumbagel.autobahn.car.output.LoadGovernor
import dev.quantumbagel.autobahn.car.output.LoadStep
import dev.quantumbagel.autobahn.car.service.LoadSignals
import dev.quantumbagel.autobahn.headunit.FrameKind
import dev.quantumbagel.autobahn.headunit.HeadUnitProfile
import dev.quantumbagel.autobahn.link.message.VideoFrameRate
import dev.quantumbagel.autobahn.link.state.LinkState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Heat reported by a fake, against this phone's real encoder and an in-memory receiver. */
@RunWith(AndroidJUnit4::class)
class LoadStepsTest {
    private class Heat : LoadSignals {
        override val thermal = MutableStateFlow(0)
        override fun lowMemory() = false
    }

    @Test
    fun aWarmPhoneMakesASlowerPictureWithoutEndingTheSession() = runBlocking {
        val heat = Heat()
        Harness(HeadUnitProfile.WIDE.copy(frameRate = VideoFrameRate.FPS_60), loadSignals = heat).use { h ->
            h.connectAndStream()
            // A confirmed picture can come before the host publishes what the encoder runs at.
            eventually(what = "the encoder's first rate") { h.host.state.value.output?.encoderFps != null }
            val before = h.host.state.value.output!!
            assumeTrue("this phone's encoder makes 60", before.encoderFps == 60)
            heat.thermal.value = LoadGovernor.MODERATE
            eventually(5_000, "the first step") { h.host.state.value.load == Load(LoadStep.APPS_SLOWER) }
            assertEquals("the picture is not touched yet", 60, h.host.state.value.output!!.encoderFps)
            eventually(40_000, "the picture at 30") { h.host.state.value.output!!.encoderFps == 30 }
            assertTrue(h.host.state.value.output!!.bitrate!! < before.bitrate!!)
            assertEquals("no failure", 0, h.host.state.value.video.encoderRebuilds)
            val (cx, cy) = h.counterCentre
            h.sim.tapFrame(cx, cy)
            eventually(what = "taps still work") { h.counter.count.intValue == 1 }
            assertTrue(h.host.state.value.link is LinkState.Streaming)
            val kinds = h.sim.record().frames.map { it.kind }
            assertEquals("the car's decoder starts over with a keyframe", FrameKind.KEYFRAME, kinds[kinds.lastIndexOf(FrameKind.CONFIG) + 1])
        }
    }

    @Test
    fun aStillScreenSendsAboutOnePictureASecond() = runBlocking {
        Harness(HeadUnitProfile.WIDE.copy(frameRate = VideoFrameRate.FPS_60)).use { h ->
            h.connectAndStream()
            delay(3_000)
            val from = h.sim.record().videoFrames.size
            delay(10_000)
            val sent = h.sim.record().videoFrames.size - from
            assertTrue("$sent pictures in 10 s of a still screen", sent in 5..20)
        }
    }
}
