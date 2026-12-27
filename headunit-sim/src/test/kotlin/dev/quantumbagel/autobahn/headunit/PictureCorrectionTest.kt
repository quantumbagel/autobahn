// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.headunit

import dev.quantumbagel.autobahn.link.geometry.MarginSplit
import dev.quantumbagel.autobahn.link.geometry.Rect
import dev.quantumbagel.autobahn.link.geometry.Size
import dev.quantumbagel.autobahn.link.geometry.TouchConvention
import dev.quantumbagel.autobahn.link.message.ServiceDiscoveryResponse
import dev.quantumbagel.autobahn.link.message.TouchAction
import dev.quantumbagel.autobahn.link.session.CarEvent
import dev.quantumbagel.autobahn.link.session.PictureCorrection
import dev.quantumbagel.autobahn.link.session.SessionConfig
import dev.quantumbagel.autobahn.link.session.TouchPoint
import dev.quantumbagel.autobahn.link.session.VideoFormat
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A correction stored for one car, asked for once its service list is in and used from its first picture on. */
class PictureCorrectionTest {
    private val several = HeadUnitProfile.WIDE.copy(
        behavior = HeadUnitBehavior.BENCH_LIKE.copy(smallerFormats = true, acceptsEveryFormat = true),
    )
    private val fullFrame = HeadUnitProfile.WIDE.copy(touchscreen = Size(1920, 1080), touchConvention = TouchConvention.FULL_FRAME)

    private fun TestScope.rig(profile: HeadUnitProfile, correctionFor: (ServiceDiscoveryResponse) -> PictureCorrection?) =
        Rig(this, profile, config = SessionConfig(correctionFor = correctionFor)).start()

    private suspend fun Rig.tapAt(u: Int, v: Int, format: VideoFormat): TouchPoint {
        val before = log.ofType<CarEvent.Touch>().size
        val (fx, fy) = format.placement.uiToFrame(u, v)
        sim.tapFrame(fx, fy)
        log.await { log.ofType<CarEvent.Touch>().size >= before + 2 }
        return log.ofType<CarEvent.Touch>()[before].also { assertEquals(TouchAction.DOWN, it.action) }.pointers.single()
    }

    @Test
    fun eachCarGetsItsOwnTouchCorrection() = runTest {
        val asked = ArrayList<String?>()
        val lookup = { services: ServiceDiscoveryResponse ->
            asked += services.identity.model
            PictureCorrection(touchConvention = TouchConvention.FULL_FRAME)
        }
        val rig = rig(fullFrame, lookup)
        val ready = withTimeout(30_000) { rig.awaitStreaming() }
        for ((u, v) in listOf(0 to 0, 1743 to 0, 1743 to 719, 0 to 719, 700 to 300)) {
            val p = rig.tapAt(u, v, ready.format)
            assertEquals(u.toDouble(), p.uiX.toDouble(), 1.0)
            assertEquals(v.toDouble(), p.uiY.toDouble(), 1.0)
        }
        assertEquals("asked once, about this car", listOf("Wide Sedan"), asked)
        rig.session.stop()
    }

    @Test
    fun withoutTheCorrectionTheSameCarsTapsLandInwardsAndChangingItAppliesAtOnce() = runTest {
        val rig = rig(fullFrame) { null }
        val ready = withTimeout(30_000) { rig.awaitStreaming() }
        val off = rig.tapAt(0, 0, ready.format)
        assertTrue("landed at ${off.uiX},${off.uiY}", off.uiX > 70 && off.uiY > 110)
        rig.session.useTouch(TouchConvention.FULL_FRAME)
        val right = rig.tapAt(0, 0, ready.format)
        assertEquals(0 to 0, right.uiX to right.uiY)
        rig.session.useTouch(TouchConvention.SHOWN_AREA)
        assertEquals(off.uiX to off.uiY, rig.tapAt(0, 0, ready.format).let { it.uiX to it.uiY })
        rig.session.stop()
    }

    @Test
    fun aChosenPictureSizeIsStartedWhenTheCarAcceptsIt() = runTest {
        val rig = rig(several) { PictureCorrection(preferredFrame = Size(1280, 720)) }
        val ready = withTimeout(30_000) { rig.awaitStreaming() }
        assertEquals(Size(1280, 720), ready.format.frame)
        assertEquals(1, rig.sim.awaitRecord { it.startedFormat != null }.startedFormat)
        assertEquals(listOf(Size(1920, 1080), Size(1280, 720), Size(800, 480)), rig.session.videoChoices.map { it.frame })
        rig.session.stop()
    }

    @Test
    fun aSizeTheCarDoesNotAcceptFallsBackToItsFirst() = runTest {
        // It offers three and accepts the first only.
        val profile = several.copy(behavior = several.behavior.copy(acceptsEveryFormat = false))
        val rig = rig(profile) { PictureCorrection(preferredFrame = Size(1280, 720)) }
        val ready = withTimeout(30_000) { rig.awaitStreaming() }
        assertEquals(Size(1920, 1080), ready.format.frame)
        assertEquals(listOf(Size(1920, 1080)), rig.session.videoChoices.map { it.frame })
        rig.session.stop()
    }

    @Test
    fun anOddMarginCanPutItsExtraPixelOnTheOtherSide() = runTest {
        val odd = HeadUnitProfile.WIDE.copy(widthMargin = 177, heightMargin = 361, touchscreen = Size(1743, 719))
        val plain = rig(odd) { null }
        assertEquals(Rect(88, 180, 1743, 719), withTimeout(30_000) { plain.awaitStreaming() }.format.picture)
        plain.session.stop()
        val shifted = rig(odd) { PictureCorrection(marginSplit = MarginSplit.CEIL_FIRST) }
        assertEquals(Rect(89, 181, 1743, 719), withTimeout(30_000) { shifted.awaitStreaming() }.format.picture)
        shifted.session.stop()
    }

    @Test
    fun aLookupThatFailsCostsTheCorrectionAndNotTheConnection() = runTest {
        val rig = rig(HeadUnitProfile.WIDE) { throw IllegalStateException("the settings file is damaged") }
        val ready = withTimeout(30_000) { rig.awaitStreaming() }
        val p = rig.tapAt(1743, 719, ready.format)
        assertEquals(1743 to 719, p.uiX to p.uiY)
        rig.session.stop()
    }
}
