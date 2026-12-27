// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.prefs

import kotlinx.coroutines.async
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The first screen needs one preference: whether the first-launch question was answered. It is read once, on a worker
 * started first thing in `Application.onCreate`; until then the main thread reads nothing and shows the background
 * frame ([Route.Starting]), never a guessed route.
 */
class StartChoicePreloadTest {
    /** Counts every open of the preferences file and every read of the answer. */
    private class Counting(var stored: StartChoice?) {
        var opens = 0
        var reads = 0
        val prefs = PreloadedAppPrefs {
            opens++
            object : AppPrefs by InMemoryAppPrefs() {
                override var startChoice: StartChoice?
                    get() = stored.also { reads++ }
                    set(value) {
                        stored = value
                    }
            }
        }
    }

    @Test
    fun beforeThePreloadTheMainThreadReadsNothingAndShowsNoGuessedRoute() {
        val c = Counting(StartChoice.THIS_DEVICE)
        val nav = Navigator(c.prefs)
        assertEquals(Route.Starting, nav.start())
        assertEquals(Route.Starting, nav.start())
        assertEquals("opened on the main path", 0, c.opens)
        assertEquals("read on the main path", 0, c.reads)
    }

    @Test
    fun thePreloadReadsOnceAndTheRouteFollowsTheStoredAnswer() {
        val c = Counting(StartChoice.THIS_DEVICE)
        c.prefs.preload() // on the worker
        assertEquals(1, c.opens)
        assertEquals(1, c.reads)
        val nav = Navigator(c.prefs)
        assertEquals(Route.Home, nav.start())
        // Back inside setup depends only on the step, never on a read of the stored answer.
        assertEquals(Route.CarSetup, nav.back(Route.PickLayout(car = true)))
        assertEquals(Route.Settings(), nav.back(Route.Settings(SettingsPage.ABOUT)))
        c.prefs.preload()
        assertEquals("nothing is read twice", 1, c.reads)

        val fresh = Counting(null)
        fresh.prefs.preload()
        assertEquals(Route.Choose, Navigator(fresh.prefs).start())
    }

    @Test
    fun anAnswerIsKeptAtOnceAndWrittenThrough() {
        val c = Counting(null)
        c.prefs.preload()
        val nav = Navigator(c.prefs)
        assertEquals(Route.PickLayout(car = false), nav.choose(StartChoice.THIS_DEVICE))
        assertEquals(StartChoice.THIS_DEVICE, c.stored)
        assertEquals(Route.Home, nav.start())
        assertEquals("the answer is not read back", 1, c.reads)
    }

    @Test
    fun theStartingFrameWaitsForThePreloadAndThenShowsTheRealRoute() = kotlinx.coroutines.test.runTest {
        val c = Counting(StartChoice.CAR_SCREEN)
        val nav = Navigator(c.prefs)
        val route = async { nav.awaitStart() }
        testScheduler.runCurrent()
        assertEquals(false, route.isCompleted)
        c.prefs.preload()
        assertEquals(Route.Home, route.await())
    }
}
