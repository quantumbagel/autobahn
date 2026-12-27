// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.banners

import android.app.Notification
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PhoneCallsTest {
    private fun call(key: String = "1", caller: String? = "Sam", answer: (() -> Boolean)? = { true }) =
        IncomingCall(key, "dialer", caller, answer, answer)

    @Test
    fun onlyAPhoneThatRingsIsACall() {
        val call = Notification.CATEGORY_CALL
        val unknown = NotificationCompat.CallStyle.CALL_TYPE_UNKNOWN
        assertTrue(rings(call, NotificationCompat.CallStyle.CALL_TYPE_INCOMING, fullScreen = false))
        assertFalse("answered", rings(call, NotificationCompat.CallStyle.CALL_TYPE_ONGOING, fullScreen = true))
        assertFalse(rings(call, NotificationCompat.CallStyle.CALL_TYPE_SCREENING, fullScreen = true))
        assertTrue("a dialer without the call style", rings(call, unknown, fullScreen = true))
        assertFalse(rings(call, unknown, fullScreen = false))
        assertFalse(rings(Notification.CATEGORY_ALARM, unknown, fullScreen = true))
        assertFalse(rings(null, unknown, fullScreen = true))
    }

    @Test
    fun repeatedPostsWhileItRingsKeepTheSameCard() {
        val calls = PhoneCalls()
        val first = call()
        calls.ring(first)
        calls.ring(call())
        assertSame(first, calls.ringing.value)
        // The name can be looked up a moment later, and buttons can come and go.
        calls.ring(call(caller = "Sam Example"))
        assertEquals("Sam Example", calls.ringing.value?.caller)
        calls.ring(call(caller = "Sam Example", answer = null))
        assertNull(calls.ringing.value?.answer)
    }

    @Test
    fun aHiddenCallStaysHiddenAndTheNextOneShows() {
        val calls = PhoneCalls()
        calls.ring(call())
        calls.hide()
        calls.ring(call())
        assertNull(calls.ringing.value)
        calls.ring(call(key = "2"))
        assertEquals("2", calls.ringing.value?.key)
        // The dialer uses one key for every call: once this one ended, the next is new.
        calls.end("1")
        calls.ring(call())
        assertEquals("1", calls.ringing.value?.key)
    }

    @Test
    fun endingAnotherCallOrLosingTheGrantLeavesNoCard() {
        val calls = PhoneCalls()
        calls.ring(call())
        calls.end("2")
        assertNotNull(calls.ringing.value)
        calls.end("1")
        assertNull(calls.ringing.value)
        calls.ring(call())
        calls.clear()
        assertNull(calls.ringing.value)
    }

    @Test
    fun aRingingPhoneSilencesWhoeverHasTheTurn() = runTest {
        val turn = VoiceTurn(MutableStateFlow(TalkActivity.NONE)) {}
        turn.yield()
        val reading = async { turn.take("busy") { awaitCancellation() } }
        runCurrent()
        turn.yield()
        assertNull(reading.await())
        assertEquals("the turn is free again", "next", turn.take("busy") { "next" })
    }
}
