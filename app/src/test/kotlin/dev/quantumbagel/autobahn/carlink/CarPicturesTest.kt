// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.carlink

import dev.quantumbagel.autobahn.car.service.CarPictureOffer
import dev.quantumbagel.autobahn.headunit.HeadUnitBehavior
import dev.quantumbagel.autobahn.headunit.HeadUnitFaults
import dev.quantumbagel.autobahn.headunit.HeadUnitProfile
import dev.quantumbagel.autobahn.headunit.SimIdentity
import dev.quantumbagel.autobahn.headunit.SimulatedHeadUnit
import dev.quantumbagel.autobahn.link.MonotonicClock
import dev.quantumbagel.autobahn.link.geometry.MarginSplit
import dev.quantumbagel.autobahn.link.geometry.Size
import dev.quantumbagel.autobahn.link.geometry.TouchConvention
import dev.quantumbagel.autobahn.link.geometry.UiPoint
import dev.quantumbagel.autobahn.link.message.HeadUnitIdentity
import dev.quantumbagel.autobahn.link.message.TouchAction
import dev.quantumbagel.autobahn.link.session.CarEvent
import dev.quantumbagel.autobahn.link.session.CarSession
import dev.quantumbagel.autobahn.link.session.PictureCorrection
import dev.quantumbagel.autobahn.link.session.SessionConfig
import dev.quantumbagel.autobahn.link.session.TouchPoint
import dev.quantumbagel.autobahn.link.transport.MemoryLink
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt

class CarPicturesTest {
    private class MapStore : CarPictures.Store {
        val values = HashMap<String, String>()

        override fun read(key: String): String? = values[key]

        override fun write(key: String, value: String?) {
            if (value == null) values.remove(key) else values[key] = value
        }
    }

    private val store = MapStore()
    private val pictures = CarPictures(store)
    private val fullFrame = HeadUnitProfile.WIDE.copy(touchscreen = Size(1920, 1080), touchConvention = TouchConvention.FULL_FRAME)

    @Test
    fun aCorrectionIsKeptPerCarAndResetRemovesIt() {
        val all = PictureCorrection(TouchConvention.FULL_FRAME, MarginSplit.CEIL_FIRST, Size(1280, 720))
        pictures.change("a") { all }
        pictures.change("b") { it.copy(preferredFrame = Size(800, 480)) }
        val later = CarPictures(store)
        assertEquals(all, later.get("a"))
        assertEquals(PictureCorrection(preferredFrame = Size(800, 480)), later.get("b"))
        assertEquals(PictureCorrection(), later.get("c"))
        val before = later.changes.value
        later.reset("a")
        assertTrue(later.get("a").isEmpty)
        assertNotEquals(before, later.changes.value)
        assertEquals("nothing is left of a car that was reset", setOf("b"), store.values.keys)
    }

    @Test
    fun aStoredValueFromAnotherBuildOrDamageIsLeftOut() {
        store.values["a"] = "SOMETHING_NEW|CEIL_FIRST|12x"
        assertEquals(PictureCorrection(marginSplit = MarginSplit.CEIL_FIRST), pictures.get("a"))
        store.values["a"] = ""
        assertTrue(pictures.get("a").isEmpty)
    }

    @Test
    fun aNamedCarHasItsOwnKeyAndAnUnnamedOneIsKnownByItsScreen() {
        fun key(p: HeadUnitProfile) = p.services().let { CarPictures.key(it.identity, CarPictureOffer.of(it)) }
        assertEquals(CarKeysFor.of(HeadUnitProfile.WIDE.identity), key(HeadUnitProfile.WIDE))
        val unnamed = HeadUnitProfile.WIDE.copy(identity = HeadUnitIdentity())
        assertEquals("screen:1920x1080-176x360@240;1744x720", key(unnamed))
        assertNotEquals(key(unnamed), key(HeadUnitProfile.COMPACT.copy(identity = HeadUnitIdentity())))
        // The key must not move with the picture that is accepted or chosen, or the correction would lose itself.
        val several = unnamed.copy(behavior = HeadUnitBehavior.BENCH_LIKE.copy(smallerFormats = true)).services()
        val offer = CarPictureOffer.of(several)
        assertEquals(CarPictures.key(null, offer), CarPictures.key(null, offer.copy(accepted = offer.pictures.drop(1))))
        assertNull(CarPictures.key(null, null))
        assertNull(CarPictures.key(HeadUnitIdentity(), CarPictureOffer(emptyList(), null)))
    }

    /** The phone's side of the four-corner check over a real session with a simulated car. */
    private inner class Checked(val test: TestScope, val profile: HeadUnitProfile) {
        private val link = MemoryLink.pair()
        private val clock = MonotonicClock { test.testScheduler.currentTime }
        val sim = SimulatedHeadUnit(link.headUnit, profile, HeadUnitFaults(), clock)
        val session = CarSession(link.phone, SimIdentity.create("phone (not for cars)"), SessionConfig(correctionFor = pictures::forCar), clock)
        val key = CarPictures.key(profile.identity, CarPictureOffer.of(profile.services()))!!
        private val downs = Channel<TouchPoint>(Channel.UNLIMITED)
        private val ready = Channel<CarEvent.VideoReady>(1)

        suspend fun start(): Checked {
            test.backgroundScope.launch {
                session.events.collect { e ->
                    if (e is CarEvent.Touch && e.action == TouchAction.DOWN) downs.send(e.pointers.single())
                    if (e is CarEvent.VideoReady) ready.send(e)
                }
            }
            sim.start(test.backgroundScope)
            session.start(test.backgroundScope)
            withTimeout(30_000) { ready.receive() }
            return this
        }

        suspend fun tap(at: UiPoint): UiPoint {
            val (fx, fy) = session.videoFormat!!.placement.uiToFrame(at.x.roundToInt(), at.y.roundToInt())
            sim.tapFrame(fx, fy)
            return withTimeout(5_000) { downs.receive() }.let { UiPoint(it.uiX.toDouble(), it.uiY.toDouble()) }
        }

        suspend fun check(aim: (UiPoint) -> UiPoint = { it }): CornerCheck {
            val stored = pictures.get(key).touchConvention ?: TouchConvention.SHOWN_AREA
            val format = session.videoFormat!!
            session.useTouch(TouchConvention.SHOWN_AREA)
            var check = CornerCheck(format.placement, format.densityDpi, stored)
            while (true) check = check.tapped(tap(aim(check.marks[check.next ?: break])))
            check.fitting?.let { fits ->
                if (check.outcome == CheckOutcome.CORRECTED) pictures.change(key) { it.copy(touchConvention = fits) }
            }
            session.useTouch(pictures.get(key).touchConvention ?: TouchConvention.SHOWN_AREA)
            return check
        }
    }

    @Test
    fun theCheckCorrectsACarWhoseTouchscreenSpansTheWholeFrameAndTheNextConnectionStartsRight() = runTest {
        val first = Checked(this, fullFrame).start()
        val corner = UiPoint(20.0, 20.0)
        assertTrue("off before the check", first.tap(corner).let { it.x > 80 && it.y > 110 })
        assertEquals(CheckOutcome.CORRECTED, first.check().outcome)
        assertNear(corner, first.tap(corner))
        assertEquals("a second look finds nothing to do", CheckOutcome.FITS, first.check().outcome)
        first.session.stop()

        val second = Checked(this, fullFrame).start()
        assertNear(corner, second.tap(corner))
        pictures.reset(second.key)
        second.session.stop()
        val third = Checked(this, fullFrame).start()
        assertTrue("reset means the car's own reading again", third.tap(corner).x > 80)
        third.session.stop()
    }

    @Test
    fun theCheckUndoesACorrectionThatDoesNotFitThisCar() = runTest {
        val car = Checked(this, HeadUnitProfile.WIDE)
        pictures.change(car.key) { it.copy(touchConvention = TouchConvention.FULL_FRAME) }
        car.start()
        assertEquals(CheckOutcome.CORRECTED, car.check().outcome)
        assertNear(UiPoint(20.0, 20.0), car.tap(UiPoint(20.0, 20.0)))
        car.session.stop()
    }

    @Test
    fun tapsFarFromTheMarksChangeNothing() = runTest {
        val car = Checked(this, HeadUnitProfile.WIDE).start()
        assertEquals(CheckOutcome.OFF, car.check { UiPoint(870.0, 360.0) }.outcome)
        assertTrue(pictures.get(car.key).isEmpty)
        car.session.stop()
    }

    @Test
    fun aCarWithoutMarginsLinesUpAndItsMarksStayInsideThePicture() = runTest {
        val car = Checked(this, HeadUnitProfile.COMPACT).start()
        val check = car.check()
        assertEquals(CheckOutcome.FITS, check.outcome)
        assertTrue(check.marks.all { it.x in 0.0..799.0 && it.y in 0.0..479.0 })
        assertNull(check.next)
        assertEquals(check, check.tapped(UiPoint(1.0, 1.0)))
        assertNull(check.again(TouchConvention.FULL_FRAME).outcome)
        assertFalse(car.session.videoChoices.isEmpty())
        car.session.stop()
    }

    private fun assertNear(want: UiPoint, got: UiPoint) {
        assertEquals(want.x, got.x, 1.0)
        assertEquals(want.y, got.y, 1.0)
    }
}
