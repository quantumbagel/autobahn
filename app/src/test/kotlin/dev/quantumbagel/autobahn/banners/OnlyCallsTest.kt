// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.banners

import android.app.Notification
import dev.quantumbagel.autobahn.display.AppAlerts
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** "Only calls for this drive." A message somebody waits for must be in the list all the same. */
class OnlyCallsTest {
    @Test
    fun messagesAreListedAndDontPopUpWhileAlarmsStillDo() = runTest {
        val slot = BannerSlot(backgroundScope) { testScheduler.currentTime }
        slot.attach(restricted = false)
        fun post(key: String, category: String, alerts: AppAlerts = AppAlerts.BANNER) =
            slot.post(key, "com.example.$key", previews = true, category = category, alerts = alerts) { "Hello from $key" }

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
        post("chess", Notification.CATEGORY_MESSAGE, AppAlerts.SILENT)
        assertEquals("a silent app stays silent", "com.example.clock", slot.visible.value?.packageName)
        post("again", Notification.CATEGORY_MESSAGE)
        assertEquals("com.example.again", slot.visible.value?.packageName)
    }

    /** "No more banners from this chat" is for this drive, whatever the phone's lock does in it. */
    @Test
    fun aHushedChatIsSilentUntilTheCarIsGoneAndNoLonger() = runTest {
        val slot = BannerSlot(backgroundScope) { testScheduler.currentTime }
        slot.attach(restricted = false)
        fun chat(text: String) {
            testScheduler.advanceTimeBy(3_600_000)
            slot.post("chat", "com.example.chat", previews = true, category = Notification.CATEGORY_MESSAGE) { text }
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
}
