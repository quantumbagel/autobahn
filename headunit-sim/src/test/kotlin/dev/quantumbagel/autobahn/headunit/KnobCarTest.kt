// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.headunit

import dev.quantumbagel.autobahn.link.message.InputSourceService
import dev.quantumbagel.autobahn.link.message.KeyCode
import dev.quantumbagel.autobahn.link.message.ServiceDescriptor
import dev.quantumbagel.autobahn.link.message.ServiceDiscoveryResponse
import dev.quantumbagel.autobahn.link.message.TouchScreenConfig
import dev.quantumbagel.autobahn.link.session.CarEvent
import dev.quantumbagel.autobahn.link.session.CarKey
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A head unit without a touchscreen, against both simulated behaviours. Simulated: no such car has been connected. */
@OptIn(ExperimentalCoroutinesApi::class)
class KnobCarTest {
    private val profiles = listOf(HeadUnitProfile.WIDE_NO_TOUCH, HeadUnitProfile.WIDE_NO_TOUCH.realShaped())

    @Test
    fun theInputChannelOpensAndItsKeysAndKnobAreBound() = runTest {
        for (profile in profiles) {
            val rig = Rig(this, profile)
            rig.start()
            val ready = withTimeout(30_000) { rig.awaitStreaming() }
            withTimeout(10_000) { rig.log.await { it is CarEvent.InputBound } }
            assertNull("no touchscreen is invented", ready.format.touchscreen)
            val bound = rig.sim.record().boundKeys!!
            assertTrue(
                "$bound",
                bound.containsAll(listOf(KeyCode.ROTARY_CONTROLLER, KeyCode.DPAD_CENTER, KeyCode.DPAD_LEFT, KeyCode.BACK)),
            )
            rig.session.stop()
        }
    }

    @Test
    fun turnsTiltsAndPressesArriveInTheOrderTheHandMadeThem() = runTest {
        for (profile in profiles) {
            val rig = Rig(this, profile)
            rig.start()
            withTimeout(30_000) { rig.log.await { it is CarEvent.InputBound } }
            rig.sim.turn(2)
            rig.sim.turn(-1)
            rig.sim.turn(0)
            rig.sim.key(KeyCode.DPAD_RIGHT)
            rig.sim.key(KeyCode.DPAD_CENTER)
            runCurrent()
            assertEquals(listOf(2, -1), rig.log.ofType<CarEvent.Turn>().map { it.steps })
            val keys = rig.log.ofType<CarEvent.Key>()
            assertTrue(keys.all { it.key == CarKey.OTHER })
            assertEquals(
                listOf(KeyCode.DPAD_RIGHT to true, KeyCode.DPAD_RIGHT to false, KeyCode.DPAD_CENTER to true, KeyCode.DPAD_CENTER to false),
                keys.map { it.keycode to it.down },
            )
            rig.session.stop()
        }
    }

    @Test
    fun aKnobNobodyHasTurnedIsNotReportedAsBrokenTouch() = runTest {
        val knob = Rig(this, HeadUnitProfile.WIDE_NO_TOUCH)
        knob.start()
        withTimeout(30_000) { knob.log.await { it is CarEvent.InputBound } }
        val touch = Rig(this, HeadUnitProfile.WIDE)
        touch.start()
        withTimeout(30_000) { touch.log.await { it is CarEvent.InputBound } }
        withTimeout(60_000) { touch.log.await { it is CarEvent.Hint } }
        testScheduler.advanceTimeBy(30_000)
        assertTrue("no hint about touch", knob.log.ofType<CarEvent.Hint>().isEmpty())
        knob.session.stop()
        touch.session.stop()
    }

    @Test
    fun aTouchscreenIsPreferredToAServiceWithKeysAlone() {
        val keys = ServiceDescriptor(3, inputSource = InputSourceService(listOf(KeyCode.BACK), emptyList()))
        val touch = ServiceDescriptor(9, inputSource = InputSourceService(emptyList(), listOf(TouchScreenConfig(800, 480))))
        val nothing = ServiceDescriptor(4, inputSource = InputSourceService(emptyList(), emptyList()))
        assertEquals(9, ServiceDiscoveryResponse(listOf(keys, touch)).input?.id)
        assertEquals(3, ServiceDiscoveryResponse(listOf(nothing, keys)).input?.id)
        assertNull(ServiceDiscoveryResponse(listOf(nothing)).input)
    }
}
