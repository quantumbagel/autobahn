// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.usb

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The USB permission prompt is on the phone's screen, not the car's: nobody may ever answer it (phone in a pocket),
 * and the car may be unplugged while it shows. The wait ends on the answer, on detach, on the time limit, or when the
 * link stops waiting, each with its own outcome, and the receivers are unregistered on every path. Virtual time.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PermissionWaitTest {
    private class FakeRequester(private val failRequest: Boolean = false, private val failRegister: Boolean = false) :
        PermissionRequester {
        var answer: ((Boolean) -> Unit)? = null
        var detach: (() -> Unit)? = null
        var registered = 0
        var unregistered = 0
        var requests = 0

        override fun register(onAnswer: (Boolean) -> Unit, onDetached: () -> Unit): AutoCloseable {
            if (failRegister) throw IllegalStateException("receiver refused")
            answer = onAnswer
            detach = onDetached
            registered++
            return AutoCloseable { unregistered++ }
        }

        override fun request() {
            requests++
            if (failRequest) throw SecurityException("no permission to ask")
        }

        val clean get() = registered == unregistered
    }

    @Test
    fun anAnswerEndsTheWaitGrantedOrDenied() = runTest {
        for (granted in listOf(true, false)) {
            val r = FakeRequester()
            val wait = PermissionWait(timeoutMillis = 60_000)
            val outcome = async { wait.await(r) }
            runCurrent()
            assertEquals(1, r.requests)
            r.answer!!(granted)
            runCurrent()
            assertEquals(if (granted) PermissionOutcome.GRANTED else PermissionOutcome.DENIED, outcome.await())
            assertTrue("unregistered", r.clean)
        }
    }

    @Test
    fun nobodyAnsweringEndsAtTheTimeLimit() = runTest {
        val r = FakeRequester()
        val wait = PermissionWait(timeoutMillis = 60_000)
        val outcome = async { wait.await(r) }
        advanceTimeBy(59_999)
        runCurrent()
        assertFalse("still waiting before the limit", outcome.isCompleted)
        advanceTimeBy(2)
        runCurrent()
        assertEquals(PermissionOutcome.TIMED_OUT, outcome.await())
        assertTrue("unregistered", r.clean)
        r.answer!!(true) // a late answer changes nothing and does not throw
    }

    @Test
    fun unpluggingWhileThePromptShowsEndsTheWaitAsDetached() = runTest {
        val r = FakeRequester()
        val wait = PermissionWait(timeoutMillis = 60_000)
        val outcome = async { wait.await(r) }
        advanceTimeBy(5_000)
        r.detach!!()
        runCurrent()
        assertEquals(PermissionOutcome.DETACHED, outcome.await())
        assertTrue("unregistered", r.clean)
    }

    @Test
    fun theLinkGivingUpEndsTheWaitAsAbandoned() = runTest {
        val r = FakeRequester()
        val wait = PermissionWait(timeoutMillis = 60_000)
        val outcome = async { wait.await(r) }
        runCurrent()
        wait.abandon()
        runCurrent()
        assertEquals(PermissionOutcome.ABANDONED, outcome.await())
        assertTrue("unregistered", r.clean)
        wait.abandon() // nothing waits: no effect
    }

    @Test
    fun aPromptAndroidRefusesToShowIsATypedFailure() = runTest {
        val refused = FakeRequester(failRequest = true)
        assertEquals(PermissionOutcome.REQUEST_FAILED, PermissionWait().await(refused))
        assertTrue("unregistered", refused.clean)
        val noReceiver = FakeRequester(failRegister = true)
        assertEquals(PermissionOutcome.REQUEST_FAILED, PermissionWait().await(noReceiver))
        assertEquals("nothing asked without a receiver for the answer", 0, noReceiver.requests)
    }

    @Test
    fun stopDuringRegistrationDoesNotLaunchALatePrompt() = runTest {
        val wait = PermissionWait()
        val fake = FakeRequester()
        val race = object : PermissionRequester by fake {
            override fun register(onAnswer: (Boolean) -> Unit, onDetached: () -> Unit): AutoCloseable {
                val handle = fake.register(onAnswer, onDetached)
                wait.abandon()
                return handle
            }
        }
        assertEquals(PermissionOutcome.ABANDONED, wait.await(race))
        assertEquals(0, fake.requests)
        assertTrue(fake.clean)
    }

    @Test
    fun cancellingTheCallerUnregisters() = runTest {
        val r = FakeRequester()
        val outcome = async { PermissionWait().await(r) }
        runCurrent()
        outcome.cancel()
        runCurrent()
        assertTrue("unregistered", r.clean)
    }
}
