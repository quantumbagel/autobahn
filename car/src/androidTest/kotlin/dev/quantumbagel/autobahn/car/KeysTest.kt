// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.car.input.TalkEvent
import dev.quantumbagel.autobahn.headunit.HeadUnitProfile
import dev.quantumbagel.autobahn.link.message.KeyCode
import dev.quantumbagel.autobahn.link.session.CarKey
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Simulated receiver (bench-like: every key a press and a release; real-shaped with `-e headUnit real`: Talk a press
 * with no release), in-memory link. Talk, Back and Home act once per press either way.
 */
@RunWith(AndroidJUnit4::class)
class KeysTest {
    private fun pressOnly(h: Harness) = KeyCode.SEARCH in h.bench.profile.behavior.keysWithoutRelease

    @Test
    fun backHomeAndTalkReachTheirHandlers() = runBlocking {
        Harness(HeadUnits.wideWithHome()).use { h ->
            h.connectAndStream()
            assertTrue(KeyCode.HOME in h.sim.record().boundKeys.orEmpty())

            h.sim.key(KeyCode.BACK)
            eventually(what = "BackHandler in the car UI") { h.counter.backs.intValue == 1 }
            assertEquals(0, h.keys.unhandledBacks.get())

            h.sim.key(KeyCode.HOME)
            eventually(what = "onHome") { h.keys.homes.get() == 1 }

            h.sim.key(KeyCode.SEARCH, holdMillis = 150)
            eventually(what = "onTalk pressed") { h.keys.talks.isNotEmpty() }
            assertEquals(TalkEvent.Pressed, h.keys.talks[0])
            if (pressOnly(h)) {
                delay(500)
                assertEquals("a press with no release: Pressed only", 1, h.keys.talks.size)
            } else {
                eventually(what = "onTalk released") { h.keys.talks.size == 2 }
                val released = h.keys.talks[1] as TalkEvent.Released
                assertTrue("held ${released.heldMillis}", released.heldMillis in 100..2_000)
                assertFalse(released.longPress)
            }

            // A second press later acts again (nothing stays latched without a release).
            delay(2_000)
            h.sim.key(KeyCode.SEARCH)
            eventually(what = "second Talk press") { h.keys.talks.count { it == TalkEvent.Pressed } == 2 }

            h.sim.key(KeyCode.MEDIA)
            eventually(what = "other key") { CarKey.MEDIA in h.keys.others }
            delay(200)
            assertEquals("Home never reached Back", 1, h.counter.backs.intValue)
        }
    }

    @Test
    fun aCarWithoutATouchscreenIsDrivenByItsKnob() = runBlocking {
        Harness(HeadUnitProfile.WIDE_NO_TOUCH).use { h ->
            h.connectAndStream()
            assertTrue(KeyCode.ROTARY_CONTROLLER in h.sim.record().boundKeys.orEmpty())
            h.sim.key(KeyCode.DPAD_CENTER)
            delay(500)
            assertEquals("the first key only shows where the focus is", 0, h.counter.count.intValue)
            h.sim.key(KeyCode.DPAD_CENTER)
            eventually(what = "a press of the knob") { h.counter.count.intValue == 1 }
            h.sim.turn(1)
            h.sim.key(KeyCode.DPAD_CENTER)
            eventually(what = "a press after a turn") { h.counter.count.intValue == 2 }
            h.sim.key(KeyCode.BACK)
            eventually(what = "Back") { h.counter.backs.intValue == 1 }
        }
    }

    @Test
    fun aHeadUnitWithoutHomeStillHasBackAndTalk() = runBlocking {
        Harness(HeadUnitProfile.WIDE_NO_HOME).use { h ->
            h.connectAndStream()
            assertFalse(KeyCode.HOME in h.sim.record().boundKeys.orEmpty())
            h.sim.key(KeyCode.BACK)
            eventually(what = "Back") { h.counter.backs.intValue == 1 }
            h.sim.key(KeyCode.SEARCH)
            eventually(what = "Talk") { h.keys.talks.size == if (pressOnly(h)) 1 else 2 }
            assertEquals(TalkEvent.Pressed, h.keys.talks[0])
            val (cx, cy) = h.counterCentre
            h.sim.tapFrame(cx, cy)
            eventually(what = "tap") { h.counter.count.intValue == 1 }
            assertEquals(0, h.keys.homes.get())
        }
    }
}
