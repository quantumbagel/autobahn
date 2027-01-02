// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.banners

import android.app.Notification
import android.media.AudioManager
import dev.quantumbagel.autobahn.display.DisplayPreferences
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Only calls for this drive." A message somebody waits for must be in the list all the same. */
class OnlyCallsTest {
    @Test
    fun mutingMessagesLeavesDirectionsAloneAndRespectsOlderChoices() {
        val stored = mutableMapOf("profile:com.example.old" to """{"muted":true}""")
        fun prefs() = DisplayPreferences(stored.toMap()) { key, value -> if (value == null) stored.remove(key) else stored[key] = value }
        val map = "com.example.map"
        prefs().pin(map, true)
        prefs().mute(map)
        assertTrue(prefs().profile(map).muted)
        assertTrue(prefs().profile(map).showsOngoing)
        assertEquals(1, prefs().profile(map).pin)
        assertFalse(prefs().profile("com.example.old").showsOngoing)
        prefs().mute(map, false)
        prefs().pin(map, false)
        assertFalse("no choices left", "profile:$map" in stored)
    }

    @Test
    fun messagesAreListedAndDontPopUpWhileAlarmsStillDo() = runTest {
        val slot = BannerSlot(backgroundScope) { testScheduler.currentTime }
        slot.attach()
        fun post(key: String, category: String) =
            slot.post(key, "com.example.$key", BannerDetail.TEXT, category = category) { "Hello from $key" }

        post("chat", Notification.CATEGORY_MESSAGE)
        assertEquals("com.example.chat", slot.visible.value?.packageName)
        slot.onlyCalls = true
        assertNull("what is up goes too", slot.visible.value)
        post("mail", Notification.CATEGORY_EMAIL)
        assertNull(slot.visible.value)
        assertEquals(setOf("com.example.chat", "com.example.mail"), slot.history.value.map { it.packageName }.toSet())
        post("clock", Notification.CATEGORY_ALARM)
        assertEquals("com.example.clock", slot.visible.value?.packageName)

        slot.onlyCalls = false
        post("again", Notification.CATEGORY_MESSAGE)
        assertEquals("com.example.again", slot.visible.value?.packageName)
    }

    /** "No more banners from this chat" is for this drive, whatever the phone's lock does in it. */
    @Test
    fun aHushedChatIsSilentUntilTheCarIsGoneAndNoLonger() = runTest {
        val slot = BannerSlot(backgroundScope) { testScheduler.currentTime }
        slot.attach()
        fun chat(text: String) {
            testScheduler.advanceTimeBy(3_600_000)
            slot.post("chat", "com.example.chat", BannerDetail.TEXT, category = Notification.CATEGORY_MESSAGE) { text }
        }
        slot.carSession = true
        slot.carGoesOn = true
        chat("one")
        slot.hush("chat")
        slot.carGoesOn = false
        chat("two, after Lockdown")
        assertNull(slot.visible.value)
        slot.carSession = false
        chat("three, the next day")
        assertEquals("com.example.chat", slot.visible.value?.packageName)
    }

    /** As Android 17's own phone app posts them: a call that lasts has no kind, and over the lock not even a ringing one asks for the screen. */
    @Test
    fun callsOfAndroidsOwnPhoneAppCountThoughItHardlySaysWhatTheyAre() {
        assertFalse("an activity needs the phone", callButtonAllowed(activity = true, broadcast = false, service = false))
        assertTrue(callButtonAllowed(activity = false, broadcast = true, service = false))
        assertTrue(callButtonAllowed(activity = false, broadcast = false, service = true))
        val plain = NotificationCompat.CallStyle.CALL_TYPE_UNKNOWN
        fun lasting(mode: Int, dialer: Boolean = true) = callState(null, plain, fullScreen = false, lasting = true, dialer, mode)
        assertEquals("over the lock", CallState.RINGS, lasting(AudioManager.MODE_RINGTONE))
        assertEquals(CallState.GOES_ON, lasting(AudioManager.MODE_IN_CALL))
        assertNull("without a call it is about something else", lasting(AudioManager.MODE_NORMAL))
        assertNull("another app's, while the phone rings", lasting(AudioManager.MODE_RINGTONE, dialer = false))
        assertEquals(CallState.GOES_ON, callState(Notification.CATEGORY_CALL, plain, fullScreen = false, lasting = true, fromDialer = false, AudioManager.MODE_RINGTONE))

        assertTrue(missedCall(null, "phone_missed_call", fromDialer = true))
        assertFalse(missedCall(null, "phone_missed_call", fromDialer = false))
        assertFalse(missedCall(null, "phone_voicemail", fromDialer = true))
    }
}
