// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.service

import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Fakes with the platform's real dependencies, so a wrong order shows up as a violation. */
private class Rig {
    val violations = ArrayList<String>()
    val log = ArrayList<String>()
    var inputOpen = true
    var micOpen = true
    var replyOpen = true
    var pumpRunning = true
    var presentationShowing = true
    var displayAlive = true
    var encoderAlive = true
    var wakeHeld = true
    var identityAlive = true

    fun check(cond: Boolean, what: String) {
        if (!cond) violations += what
    }

    fun register(t: Teardown, order: List<TeardownStep>) {
        for (s in order) t.add(s) {
            log += s.name
            when (s) {
                TeardownStep.STARTUP -> Unit
                TeardownStep.INPUT -> inputOpen = false
                TeardownStep.MICROPHONE -> micOpen = false
                TeardownStep.REPLY_AUDIO -> replyOpen = false
                TeardownStep.VIDEO_PUMP -> {
                    check(encoderAlive, "pump stopped after the encoder")
                    pumpRunning = false
                }

                TeardownStep.PRESENTATION -> {
                    check(!inputOpen, "presentation dismissed while input could still reach it")
                    check(displayAlive, "presentation outlived its display")
                    presentationShowing = false
                }

                TeardownStep.VIRTUAL_DISPLAY -> {
                    check(!presentationShowing, "display released under a showing presentation")
                    check(encoderAlive, "display released after its surface's encoder")
                    displayAlive = false
                }

                TeardownStep.ENCODER -> {
                    check(!pumpRunning, "encoder released while the pump still dequeues")
                    check(!displayAlive, "encoder released while the display renders into it")
                    encoderAlive = false
                }

                TeardownStep.WAKE_LOCK -> {
                    check(!encoderAlive && !micOpen && !replyOpen, "wake lock released while work remained")
                    wakeHeld = false
                }

                TeardownStep.IDENTITY -> identityAlive = false
            }
        }
    }

    val allReleased: Boolean
        get() = !inputOpen && !micOpen && !replyOpen && !pumpRunning && !presentationShowing && !displayAlive &&
                !encoderAlive && !wakeHeld && !identityAlive
}

class TeardownTest {
    @Test
    fun stepsRunInTheDefinedOrderWhateverTheRegistrationOrder() = runTest {
        val rig = Rig()
        val t = Teardown()
        rig.register(t, TeardownStep.entries.shuffled(java.util.Random(7)))
        val report = t.run()
        assertEquals(emptyList<String>(), rig.violations)
        assertEquals(TeardownStep.entries.map { it.name }, rig.log)
        assertTrue(rig.allReleased)
        assertTrue(report.clean)
    }

    @Test
    fun aFailingStepIsRecordedAndTheRestStillRun() = runTest {
        val t = Teardown()
        val ran = ArrayList<TeardownStep>()
        t.add(TeardownStep.ENCODER) { ran += TeardownStep.ENCODER }
        t.add(TeardownStep.PRESENTATION) { error("window already gone") }
        t.add(TeardownStep.INPUT) { ran += TeardownStep.INPUT }
        val report = t.run()
        assertEquals(listOf(TeardownStep.INPUT, TeardownStep.ENCODER), ran)
        assertFalse(report.clean)
        assertTrue(report.failed.getValue(TeardownStep.PRESENTATION).contains("window already gone"))
    }

    @Test
    fun runningTwiceRunsOnceAndACancelledCallerStillFinishes() = runTest {
        val t = Teardown()
        var count = 0
        t.add(TeardownStep.ENCODER) { count++ }
        coroutineScope {
            launch {
                cancel()
                runCatching { t.run() }
            }
        }
        assertEquals(1, count)
        val again = t.run()
        assertSame(again, t.run())
        assertEquals(listOf(TeardownStep.ENCODER), again.ran)
        assertEquals(1, count)
    }
}

class AttachThrottleTest {
    @Test
    fun atMostFiveAutomaticStartsPerMinuteThenTheUserDecides() {
        val th = AttachThrottle(maxStarts = 5, windowMillis = 60_000)
        repeat(5) { assertTrue(th.admit(it * 1_000L)) }
        assertFalse(th.admit(6_000))
        assertFalse(th.admit(59_999))
        assertTrue(th.admit(60_000))
        assertFalse(th.admit(60_001))
        th.reset()
        assertTrue(th.admit(60_002))
    }
}
