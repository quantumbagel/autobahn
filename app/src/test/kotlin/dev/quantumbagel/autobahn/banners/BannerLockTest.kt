// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.banners

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The phone locks while a car display runs. */
@OptIn(ExperimentalCoroutinesApi::class)
class BannerLockTest {
    private class Rig(test: TestScope) {
        val slot = BannerSlot(test).apply {
            carSession = true
            attach(false)
        }
        var unlocked = true

        fun post(
            key: String, previews: Boolean = true, onCar: BannerDetail = BannerDetail.TEXT, locked: Boolean = false,
            refresh: Boolean = false, text: String = "Sam: hello",
        ) = slot.post(
            key, "app", previews, open = { true }, valid = { unlocked }, readConversation = { "Sam" },
            readReply = { { _: String -> true }.takeUnless { locked } }, readSpoken = { "$text, in full" }, onCar = onCar,
            readSender = { "Sam" }, locked = locked, refresh = refresh,
        ) { text }

        fun lock(keep: BannerDetail = BannerDetail.APP) {
            unlocked = false
            slot.lock(keep)
        }

        fun item(key: String) = slot.history.value.first { it.key == key }
    }

    @Test
    fun aLockedPhoneKeepsTheAlertsButNotWhoOrWhat() = runTest {
        val rig = Rig(this)
        rig.post("a")
        val before = rig.item("a")
        rig.lock()
        val locked = rig.item("a")
        assertTrue(locked.locked)
        assertEquals(before.receivedAt, locked.receivedAt)
        assertEquals(1, rig.slot.unread.value)
        for (car in listOf(true, false)) assertNull(locked.text(car))
        assertNull(locked.preview)
        assertNull(locked.sender)
        assertNull(locked.spoken)
        assertNull(locked.conversation)
        assertFalse(locked.canReply)
        assertFalse(rig.slot.canAct(locked))
        assertNull(rig.slot.consume(locked, fromHistory = true))
        assertFalse(rig.slot.reply(locked, "x"))
        // A new one while locked: a banner that says no more than the app.
        rig.post("b", previews = false, onCar = BannerDetail.APP, locked = true)
        assertEquals("b", rig.slot.visible.value?.key)
        assertNull(rig.slot.visible.value?.text(true))
        assertEquals(2, rig.slot.unread.value)
        assertEquals(listOf("a", "b"), rig.slot.lockedKeys)
    }

    @Test
    fun unlockingBringsTheContentBackInPlaceWithoutASecondBanner() = runTest {
        val rig = Rig(this)
        rig.post("a")
        rig.slot.markRead(rig.item("a"))
        rig.lock()
        rig.post("b", previews = false, onCar = BannerDetail.APP, locked = true)
        val arrived = rig.item("b").receivedAt
        advanceTimeBy(5_001)
        rig.unlocked = true
        rig.post("a", refresh = true)
        rig.post("b", refresh = true, text = "Alex: hi")
        rig.post("gone", refresh = true)
        assertNull("no second banner", rig.slot.visible.value)
        assertEquals(listOf("b", "a"), rig.slot.history.value.map { it.key })
        assertEquals("Alex: hi", rig.item("b").text(true))
        assertEquals(arrived, rig.item("b").receivedAt)
        assertEquals("only b is new", 1, rig.slot.unread.value)
        assertTrue(rig.slot.lockedKeys.isEmpty())
        assertTrue(rig.item("a").canReply)
        assertTrue(rig.slot.canAct(rig.item("a")))
    }

    @Test
    fun aBannerThatIsUpWhenThePhoneUnlocksShowsItsContent() = runTest {
        val rig = Rig(this)
        rig.lock()
        rig.post("a", previews = false, onCar = BannerDetail.APP, locked = true)
        rig.unlocked = true
        rig.post("a", refresh = true)
        assertEquals("Sam: hello", rig.slot.visible.value?.text(true))
        advanceTimeBy(5_001)
        assertNull("its five seconds are not extended", rig.slot.visible.value)
    }

    @Test
    fun eachDisplayShowsOnlyWhatWasChosenForIt() = runTest {
        val rig = Rig(this)
        rig.post("text on the car only", previews = false, onCar = BannerDetail.TEXT)
        rig.post("sender on the car", previews = true, onCar = BannerDetail.SENDER)
        rig.post("app on the car", previews = true, onCar = BannerDetail.APP)
        rig.post("sender only", previews = false, onCar = BannerDetail.SENDER)
        fun shown(key: String) = rig.item(key).let { it.text(car = false) to it.text(car = true) }
        assertEquals(null to "Sam: hello", shown("text on the car only"))
        assertEquals("Sam: hello" to "Sam", shown("sender on the car"))
        assertEquals("Sam: hello" to null, shown("app on the car"))
        assertEquals(null to "Sam", shown("sender only"))
        assertNull("text nobody may see is not read", rig.item("sender only").preview)
    }

    @Test
    fun theCarGoesOnShowingWhatThePersonLetsItWhileLocked() = runTest {
        val rig = Rig(this)
        rig.post("a")
        rig.post("b", onCar = BannerDetail.SENDER)
        rig.lock(BannerDetail.TEXT)
        assertEquals("Sam: hello", rig.item("a").text(true))
        assertNull(rig.item("a").text(false))
        assertEquals("Sam", rig.item("b").text(true))
        assertNull(rig.item("b").preview)
        assertFalse("no reply from a locked phone", rig.item("a").canReply)
        val audio = VoiceRig()
        val reader = MessageReader(this, rig.slot, VoiceTurn(MutableStateFlow(TalkActivity.NONE)) {}, audio.voice)
        reader.read(rig.item("a"))
        runCurrent()
        assertEquals(listOf("Sam: hello, in full"), audio.engine.spoken)
        reader.stop()
        reader.read(rig.item("b"))
        runCurrent()
        assertEquals(1, audio.engine.spoken.size)
    }

    @Test
    fun aMessageBeingReadIsNotCutOffByTheScreenTimeout() = runTest {
        val rig = Rig(this)
        rig.post("a")
        val audio = VoiceRig()
        val reader = MessageReader(this, rig.slot, VoiceTurn(MutableStateFlow(TalkActivity.NONE)) {}, audio.voice)
        reader.read(rig.item("a"))
        runCurrent()
        rig.lock()
        advanceTimeBy(10_000)
        assertEquals(0, audio.engine.stops)
        assertEquals("a", rig.slot.visible.value?.key)
        audio.engine.finish()
        runCurrent()
        assertNull(reader.state.value)
    }

    @Test
    fun withoutACarSessionALockStillClearsEverything() = runTest {
        val rig = Rig(this)
        rig.slot.carSession = false
        rig.post("a")
        rig.unlocked = false
        rig.slot.attach(false)
        assertFalse(rig.slot.hasData)
        rig.slot.carSession = true
        rig.unlocked = true
        rig.post("a", text = "Sam: one more")
        rig.unlocked = false
        rig.slot.attach(false)
        assertTrue("a returning car picture never flashes the old text", rig.item("a").locked)
    }
}
