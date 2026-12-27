// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.banners

import dev.quantumbagel.autobahn.display.AppAlerts
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MessageReaderTest {
    private class Rig(test: TestScope) {
        val slot = BannerSlot(test).apply { attach(false) }
        val talk = MutableStateFlow(TalkActivity.NONE)
        val audio = VoiceRig()
        val reader = MessageReader(test, slot, VoiceTurn(talk) { talk.value = TalkActivity.NONE }, audio.voice)

        fun post(key: String, text: String = key, alerts: AppAlerts = AppAlerts.BANNER, valid: () -> Boolean = { true }) {
            slot.post(key, "app", true, alerts = alerts, valid = valid, readSpoken = { "Sam: $text, in full" }) { text }
        }

        val shown get() = slot.visible.value
        fun item(key: String) = slot.history.value.first { it.key == key }
    }

    @Test
    fun theWholeMessageIsReadAndItsBannerStaysUpWithItsStop() = runTest {
        val rig = Rig(this)
        rig.post("a")
        val item = rig.shown!!
        rig.reader.read(item)
        advanceTimeBy(20_000)
        assertEquals(listOf("Sam: a, in full"), rig.audio.engine.spoken)
        assertSame(item, rig.shown)
        assertEquals("a", rig.reader.state.value?.key)
        rig.audio.engine.finish()
        runCurrent()
        assertNull(rig.reader.state.value)
        assertSame("a last moment to reply", item, rig.shown)
        advanceTimeBy(5_001)
        assertNull(rig.shown)
    }

    @Test
    fun anAlertThatArrivesMeanwhileWaitsForItsTurn() = runTest {
        val rig = Rig(this)
        rig.post("a")
        rig.reader.read(rig.shown!!)
        runCurrent()
        rig.post("b")
        rig.post("c")
        assertEquals("a", rig.shown?.key)
        assertEquals(3, rig.slot.history.value.size)
        rig.reader.stop()
        runCurrent()
        assertEquals("c", rig.shown?.key)
        assertEquals(1, rig.audio.engine.stops)
        advanceTimeBy(5_001)
        assertNull(rig.shown)
    }

    @Test
    fun anUpdateOfTheSameConversationDoesNotCutTheReadingShort() = runTest {
        val rig = Rig(this)
        rig.post("a")
        rig.reader.read(rig.shown!!)
        runCurrent()
        rig.post("a", "newer")
        advanceTimeBy(6_000)
        assertEquals(0, rig.audio.engine.stops)
        assertEquals("newer", rig.shown?.preview)
        rig.audio.engine.finish()
        runCurrent()
        assertNull(rig.reader.state.value)
    }

    @Test
    fun aMessageReadFromTheListShowsItsStopOnTheBannerToo() = runTest {
        val rig = Rig(this)
        rig.post("a")
        rig.post("b", alerts = AppAlerts.SILENT)
        advanceTimeBy(5_001)
        rig.reader.read(rig.item("b"))
        runCurrent()
        rig.slot.markRead(rig.item("b"))
        assertEquals("b", rig.shown?.key)
        assertEquals(1, rig.slot.unread.value)
    }

    @Test
    fun aHostThatIsCoveredForAMomentNeitherStopsTheReadingNorLosesItsBanner() = runTest {
        val slot = BannerSlot(this)
        val detach = slot.attach(false)
        val audio = VoiceRig()
        val reader = MessageReader(this, slot, VoiceTurn(MutableStateFlow(TalkActivity.NONE)) {}, audio.voice)
        slot.post("a", "app", true, readSpoken = { "a" }) { "a" }
        reader.read(slot.visible.value!!)
        runCurrent()
        detach()
        assertEquals(0, audio.engine.stops)
        slot.attach(false)
        assertEquals("a", slot.visible.value?.key)
        reader.stop()
    }

    @Test
    fun dismissingClearingMutingAndRemovalFallSilentAtOnce() = runTest {
        val ways = listOf<(BannerSlot) -> Unit>(
            { it.dismiss(it.history.value.single()) },
            { it.clearHistory() },
            { it.remove("a") },
            { it.applyAlerts { AppAlerts.MUTED } },
            { it.retain { false } },
        )
        for (end in ways) {
            val rig = Rig(this)
            rig.post("a")
            rig.reader.read(rig.shown!!)
            runCurrent()
            end(rig.slot)
            runCurrent()
            assertEquals(1, rig.audio.engine.stops)
            assertNull(rig.reader.state.value)
            assertNull(rig.shown)
            // The next alert is shown as ever.
            rig.post("b")
            assertEquals("b", rig.shown?.key)
        }
    }

    @Test
    fun oneMessageAtATimeAndANewOneReplacesTheOld() = runTest {
        val rig = Rig(this)
        rig.post("a")
        rig.post("b")
        rig.reader.read(rig.item("a"))
        runCurrent()
        rig.reader.read(rig.item("b"))
        runCurrent()
        assertEquals(listOf("Sam: a, in full", "Sam: b, in full"), rig.audio.engine.spoken)
        assertEquals(1, rig.audio.engine.stops)
        assertEquals("b", rig.reader.state.value?.key)
        assertEquals("b", rig.shown?.key)
    }

    @Test
    fun talkIsNeverSpokenOverAndTakesOver() = runTest {
        val rig = Rig(this)
        rig.post("a")
        rig.talk.value = TalkActivity.AUDIBLE
        rig.reader.read(rig.shown!!)
        runCurrent()
        assertEquals(TalkActivity.NONE, rig.talk.value)
        assertEquals(1, rig.audio.engine.spoken.size)
        rig.talk.value = TalkActivity.AUDIBLE
        runCurrent()
        assertEquals(1, rig.audio.engine.stops)
        assertNull(rig.reader.state.value)
    }

    @Test
    fun aFailureIsSaidUntilTheNextTry() = runTest {
        val rig = Rig(this)
        rig.audio.offline = false
        rig.post("a")
        rig.reader.read(rig.shown!!)
        runCurrent()
        assertEquals(Spoken.NO_VOICE, rig.reader.state.value?.problem)
        rig.audio.offline = true
        rig.reader.read(rig.item("a"))
        runCurrent()
        assertNull(rig.reader.state.value?.problem)
        assertEquals("a", rig.reader.state.value?.key)
    }

    @Test
    fun nothingIsReadThatMayNotBeShown() = runTest {
        val rig = Rig(this)
        rig.slot.post("hidden", "app", false, readSpoken = { error("private") }) { error("private") }
        rig.reader.read(rig.shown!!)
        var unlocked = true
        rig.post("a", valid = { unlocked })
        unlocked = false
        rig.reader.read(rig.item("a"))
        rig.reader.read(rig.item("a")) { false }
        runCurrent()
        assertTrue(rig.audio.engine.spoken.isEmpty())
        assertFalse(rig.reader.state.value != null)
    }
}
