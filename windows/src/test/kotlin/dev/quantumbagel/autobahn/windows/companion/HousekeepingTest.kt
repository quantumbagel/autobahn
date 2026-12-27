// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.companion

import dev.quantumbagel.autobahn.windows.lane.SerialLane
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.Executor

/** Eviction retries (#14), release that always frees the display (API gap 2), hidden-call mismatches (API gap 1). */
class HousekeepingTest {
    @Test
    fun item14_aFailedEvictionIsRetriedAndReportedOnce() {
        val e = Evictions(maxAttempts = 3)
        val tasks = listOf(5 to "com.example.music", 9 to "com.intruder")
        val intended = setOf("com.example.music")
        assertEquals(listOf(9 to "com.intruder"), e.candidates(tasks, intended) { false })
        assertEquals(Evictions.Outcome.RETRY, e.result(9, removed = false))
        assertEquals(
            "tried again at the next poll",
            listOf(9 to "com.intruder"),
            e.candidates(tasks, intended) { false })
        assertEquals(Evictions.Outcome.EVICTED, e.result(9, removed = true))
        assertTrue("evicted once, not again", e.candidates(tasks, intended) { false }.isEmpty())
        // One that never goes is given up after the cap, reported once, not tried forever.
        val stuck = listOf(11 to "com.stuck")
        e.result(11, false)
        e.result(11, false)
        assertEquals(Evictions.Outcome.GAVE_UP, e.result(11, false))
        assertTrue(e.candidates(stuck, intended) { false }.isEmpty())
        assertTrue(
            "denied surfaces are never evicted",
            e.candidates(listOf(3 to "com.android.settings"), intended) { it == "com.android.settings" }.isEmpty()
        )
    }

    @Test
    fun item14_trackedTaskIdsAreTrimmedToLiveTasks() {
        val e = Evictions()
        e.result(1, true)
        e.result(2, false)
        assertEquals(2, e.tracked)
        e.retain(emptySet())
        assertEquals(0, e.tracked)
    }

    @Test
    fun theDisplayIsReleasedEvenWhenRemovingATaskThrows() {
        var released = 0
        val log = ArrayList<String>()
        val removed = ArrayList<Int>()
        PaneRelease.release("pane 1", listOf(4, 5, 6), { t ->
            if (t == 5) throw PlatformMismatch("removeTask differs", NoSuchMethodError("removeTask")) else removed += t
            true
        }, { released++ }, { log += it })
        assertEquals(1, released)
        assertEquals("the other tasks still go", listOf(4, 6), removed)
        assertTrue(log.single().startsWith("pane 1: task 5 not removed"))
    }

    /** The app's process ended (CompanionServer.hostLost → releaseAll): every display goes, with its tasks. */
    @Test
    fun theAppDyingReleasesEveryDisplayAndTask() {
        val displays = mutableMapOf(1 to listOf(10, 11), 2 to listOf(20), 3 to emptyList())
        val removed = ArrayList<Int>()
        val released = ArrayList<Int>()
        for ((display, tasks) in displays) {
            PaneRelease.release("pane $display", tasks, { removed += it; it != 20 }, { released += display }, {})
        }
        assertEquals(listOf(1, 2, 3), released)
        assertEquals(listOf(10, 11, 20), removed)
    }

    @Test
    fun aSignatureMismatchIsATypedFailureNotACrash() {
        class Api {
            fun two(a: Int, b: Int) = a + b
            fun broken(): Int = throw NoSuchMethodError("IWindowManager.thing")
            fun refuses(): Int = throw SecurityException("no")
        }

        val api = Api()
        try {
            HiddenCalls.unwrap {
                Api::class.java.getMethod(
                    "two",
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType
                ).invoke(api, "x", 1)
            }
            fail("no mismatch")
        } catch (e: PlatformMismatch) {
            assertTrue(e.cause is IllegalArgumentException)
        }
        try {
            HiddenCalls.unwrap { Api::class.java.getMethod("broken").invoke(api) }
            fail("no mismatch")
        } catch (e: PlatformMismatch) {
            assertTrue(e.cause is NoSuchMethodError)
        }
        try {
            HiddenCalls.unwrap { Api::class.java.getMethod("refuses").invoke(api) }
            fail("no exception")
        } catch (e: SecurityException) {
            assertEquals("no", e.message) // the platform's own answer is kept as it is
        }
    }

    @Test
    fun aLaneKeepsOrderBoundsTouchesAndSurvivesAFailingTask() {
        val errors = ArrayList<Throwable>()
        val ran = ArrayList<Int>()
        val pending = ArrayDeque<Runnable>()
        val lane = SerialLane(Executor { pending.addLast(it) }, 2) { errors += it }
        assertTrue(lane.offer { ran += 1 })
        assertTrue(lane.offer { throw LinkageError("differs") })
        assertTrue("full", !lane.offer { ran += 99 })
        assertTrue("control tasks pass the bound", lane.force { ran += 3 })
        while (pending.isNotEmpty()) pending.removeFirst().run()
        assertEquals(listOf(1, 3), ran)
        assertEquals(1, errors.size)
        lane.close()
        assertTrue(!lane.force { ran += 4 })
    }
}
