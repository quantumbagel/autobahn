// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.headunit

import dev.quantumbagel.autobahn.link.message.KeyCode
import dev.quantumbagel.autobahn.link.session.CarEvent
import dev.quantumbagel.autobahn.link.session.CarKey
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The earlier project's car sent its steering-wheel Talk key as a press with no release (six times in one drive). The
 * session hands each press on as it arrives and never waits for a release; turning a lone press into one Talk action
 * is `:car`'s key routing's job.
 */
class PressOnlyKeyTest {
    @Test
    fun aPressWithoutReleaseIsDeliveredAtOnceEveryTime() = runTest {
        val profile = HeadUnitProfile.WIDE.copy(
            behavior = HeadUnitBehavior.BENCH_LIKE.copy(keysWithoutRelease = setOf(KeyCode.SEARCH)),
        )
        val rig = Rig(this, profile)
        rig.start()
        withTimeout(30_000) { rig.log.await { it is CarEvent.InputBound } }
        rig.sim.key(KeyCode.SEARCH) // the profile's way: down only
        val first = withTimeout(10) { rig.log.await { it is CarEvent.Key } } as CarEvent.Key
        assertEquals(CarKey.VOICE, first.key)
        assertTrue(first.down)
        testScheduler.advanceTimeBy(2_000)
        rig.sim.keyDownOnly(KeyCode.SEARCH, longPress = true) // and the explicit way, flagged long as some cars do
        testScheduler.advanceTimeBy(10)
        val keys = rig.log.ofType<CarEvent.Key>()
        assertEquals("two presses, no release invented", listOf(true, true), keys.map { it.down })
        assertEquals(listOf(false, true), keys.map { it.longPress })
        assertEquals("the head unit never sent a release", 2, rig.sim.record().messages.count { it.outgoing && it.name == "Start/InputReport" })
        // Other keys keep their release.
        rig.sim.key(KeyCode.BACK)
        testScheduler.advanceTimeBy(200)
        assertEquals(listOf(true, true, true, false), rig.log.ofType<CarEvent.Key>().map { it.down })
        rig.session.stop()
    }
}
