// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.headunit

import dev.quantumbagel.autobahn.core.screen.RailItem
import dev.quantumbagel.autobahn.link.message.KeyCode
import dev.quantumbagel.autobahn.link.session.CarEvent
import dev.quantumbagel.autobahn.link.session.CarKey
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

@RunWith(Parameterized::class)
class KeysTest(private val flavor: SimFlavor) {
    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun flavors(): List<Array<Any>> = SimFlavor.parameters()
    }

    @Test
    fun backHomeAndVoiceArriveAsTypedEvents() = runTest {
        val rig = Rig(this, flavor.of(HeadUnitProfile.WIDE))
        val phone = DashboardPhone(rig.session, rig.timeline)
        rig.start(react = phone::onEvent)
        withTimeout(30_000) { rig.log.await { it is CarEvent.InputBound } }
        val bound = rig.sim.record().boundKeys!!
        assertTrue(bound.containsAll(listOf(KeyCode.BACK, KeyCode.HOME, KeyCode.SEARCH)))
        for (code in listOf(KeyCode.BACK, KeyCode.HOME, KeyCode.SEARCH)) rig.sim.key(code)
        rig.sim.key(KeyCode.SEARCH, holdMillis = 900, longPress = true)
        testScheduler.advanceTimeBy(100)
        val keys = rig.log.ofType<CarEvent.Key>()
        // What the head unit sent is what arrives: a real-shaped unit sends Talk as a press alone.
        val talkUp = KeyCode.SEARCH !in rig.profile.behavior.keysWithoutRelease
        val talk = if (talkUp) listOf(true, false) else listOf(true)
        val expected = listOf(CarKey.BACK to listOf(true, false), CarKey.HOME to listOf(true, false),
            CarKey.VOICE to talk, CarKey.VOICE to talk)
        assertEquals(expected.flatMap { (k, edges) -> edges.map { k } }, keys.map { it.key })
        assertEquals(expected.flatMap { it.second }, keys.map { it.down })
        assertTrue(keys.last().longPress)
        assertTrue(
            "timestamps are the head unit's, increasing",
            keys.zipWithNext().all { (a, b) -> a.timestamp <= b.timestamp })
        assertEquals(
            listOf(CarKey.BACK, CarKey.HOME) + if (talkUp) listOf(CarKey.VOICE, CarKey.VOICE) else emptyList(),
            phone.keys
        )
        assertEquals(1, phone.homeRequests)
        rig.session.stop()
    }

    @Test
    fun aCarWithoutHomeStillGetsHomeThroughTheRail() = runTest {
        val rig = Rig(this, flavor.of(HeadUnitProfile.WIDE_NO_HOME))
        val phone = DashboardPhone(rig.session, rig.timeline)
        rig.start(react = phone::onEvent)
        val ready = withTimeout(30_000) { rig.awaitStreaming() }
        withTimeout(10_000) { rig.log.await { it is CarEvent.InputBound } }
        val bound = rig.sim.record().boundKeys!!
        assertFalse("HOME is not bound when the car does not offer it", KeyCode.HOME in bound)
        assertTrue(bound.containsAll(listOf(KeyCode.BACK, KeyCode.SEARCH, KeyCode.MEDIA, KeyCode.NAVIGATION)))
        assertFalse("keys the car keeps (TEL) are not taken", KeyCode.TEL in bound)

        val home = phone.dashboard!!.layout().rail.items.first { it.item == RailItem.Home }.boundsPx
        val (fx, fy) = ready.format.placement.uiToFrame((home.left + home.right) / 2, (home.top + home.bottom) / 2)
        rig.sim.tapFrame(fx, fy)
        testScheduler.advanceTimeBy(200)
        assertEquals(1, phone.homeRequests)
        rig.sim.key(KeyCode.BACK)
        testScheduler.advanceTimeBy(200)
        assertEquals(listOf(CarKey.BACK), phone.keys)
        rig.session.stop()
    }
}
