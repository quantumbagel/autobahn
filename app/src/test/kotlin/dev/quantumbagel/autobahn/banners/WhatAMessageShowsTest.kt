// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.banners

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Passengers see the car display, and the phone lies somewhere: what isn't allowed there must not even be read. All messages are made up. */
class WhatAMessageShowsTest {
    @Test
    fun onlyWhatIsChosenIsReadAndTheLockTakesAllButTheApp() = runTest {
        val slot = BannerSlot(backgroundScope) { testScheduler.currentTime }
        slot.attach()
        fun post(key: String, shows: BannerDetail, text: () -> String = { "Sam: dinner at six" }) = slot.post(
            key, "com.example.$key", shows, open = { true }, readReply = { { _ -> true } }, readSpoken = { "Sam: dinner at six, at the harbor" },
            readSender = { if (shows == BannerDetail.APP) error("not to be read") else "Sam" }, readText = text,
        )
        post("app", BannerDetail.APP) { error("not to be read") }
        post("who", BannerDetail.SENDER) { error("not to be read") }
        post("all", BannerDetail.TEXT)
        val (all, who, app) = slot.history.value
        assertEquals(listOf(null, null, null, false), app.run { listOf(sender, preview, spoken, canReply) })
        assertEquals(listOf("Sam", null, null, false), who.run { listOf(sender, preview, spoken, canReply) })
        assertEquals(listOf("Sam", "Sam: dinner at six", "Sam: dinner at six, at the harbor", true), all.run { listOf(sender, preview, spoken, canReply) })
        assertTrue(slot.mayHear("all"))

        slot.carSession = true
        slot.lock()
        for (it in slot.history.value) assertEquals(listOf(null, null, null, null, false, true), it.run { listOf(sender, preview, spoken, conversation, canReply, locked) })
        assertFalse("nor read aloud", slot.mayHear("all"))
        assertEquals("they come back whole after the unlock", 3, slot.lockedKeys.size)
    }

    @Test
    fun aMessageThatIsCutSaysSoAndNamesItsWriterOnce() {
        val long = "Meet at six at the harbor ".repeat(8)
        for (body in listOf(long, "Sam: $long")) {
            val shown = BannerPolicy.summary("Sam", body)!!
            assertTrue(shown, shown.length <= 96 && shown.endsWith("…") && shown.startsWith("Sam: Meet"))
            assertEquals(shown, 1, shown.split("Sam:").size - 1)
        }
        assertEquals("a whole one stays as it is", "Sam: dinner at six", BannerPolicy.summary("Sam", "dinner at six"))
    }

    @Test
    fun behindTheLockItGoesByWhetherTheCarIsAllowed() {
        fun reach(car: Boolean, allowed: Boolean, asked: Boolean = true) =
            BannerPolicy.reach(asked, granted = true, started = true, unlocked = false, carSession = car, carGoesOn = allowed)
        assertEquals(BannerReach.OPEN, reach(car = true, allowed = true))
        assertEquals(BannerReach.LOCKED, reach(car = true, allowed = false))
        assertEquals(BannerReach.NONE, reach(car = false, allowed = true))
        assertEquals("without the consent there is nothing", BannerReach.NONE, reach(car = true, allowed = true, asked = false))
    }
}
