// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.banners

import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.pane.PaneState
import dev.quantumbagel.autobahn.core.screen.Pane
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.ScreenLayout
import dev.quantumbagel.autobahn.home.HomeUiState
import dev.quantumbagel.autobahn.panes.AppPaneSlot
import dev.quantumbagel.autobahn.ui.NotificationWindow
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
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
        assertFalse(reach(car = true, allowed = false).allowsMessages)
        assertTrue(reach(car = true, allowed = true).allowsMessages)
    }

    @Test
    fun aReusedTitleDoesNotRedirectAReviewedReply() = runTest {
        val slot = BannerSlot(backgroundScope).apply { attach() }
        val sent = mutableListOf<String>()
        val turn = VoiceTurn(MutableStateFlow(TalkActivity.NONE)) {}
        fun post(thread: String?, destination: String) {
            Shade.posted("chat")
            slot.post("chat", "example.chat", BannerDetail.TEXT, readConversation = { thread },
                readReply = { { text -> sent.add("$destination $text") } }) { "Alex" }
        }
        fun draft() = MessageReply(slot.history.value.single(), backgroundScope, slot, turn, VoiceRig().voice, { null }, {})
            .apply { choose("hello") }
        try {
            post(null, "first")
            val unknown = draft()
            val first = Shade.identity("chat", null, 1)
            post(null, "second")
            assertFalse(first == Shade.identity("chat", null, 1))
            assertFalse(unknown.send())
            assertTrue(sent.isEmpty())
            post("shortcut:a", "third")
            val known = draft()
            val id = Shade.identity("chat", "shortcut:a", 1)
            post("shortcut:a", "updated")
            assertEquals(id, Shade.identity("chat", "shortcut:a", 2))
            assertTrue(known.send())
            assertEquals(listOf("updated hello"), sent)
        } finally {
            Shade.removed("chat")
        }
    }

    @Test
    fun redactionStopsSpeechAndAQuietRefreshRestoresOnlyListedMessages() = runTest {
        val slot = BannerSlot(backgroundScope).apply { attach() }
        val voice = VoiceRig(engine = FakeEngine(maxInputLength = 8))
        val reader = MessageReader(backgroundScope, slot, VoiceTurn(MutableStateFlow(TalkActivity.NONE)) {}, voice.voice)
        fun post(key: String, refresh: Boolean = false) = slot.post(
            key, "example.$key", BannerDetail.TEXT, open = { true }, refresh = refresh, readSpoken = { "One two three four" },
        ) { "Message" }
        post("mail")
        post("chat")
        assertEquals(listOf("example.chat", "example.mail"), slot.freshApps.value)
        slot.dismiss(slot.history.value.last())
        reader.read(slot.history.value.single())
        testScheduler.runCurrent()
        assertEquals(1, voice.engine.spoken.size)
        slot.lock()
        testScheduler.runCurrent()
        assertTrue(voice.engine.stops > 0)
        assertEquals(null, reader.state.value)
        voice.engine.finish()
        testScheduler.runCurrent()
        assertEquals("no further chunks", 1, voice.engine.spoken.size)

        slot.refreshLocked = { post("mail", true); post("chat", true) }
        slot.reconcile()
        assertEquals("example.chat", slot.history.value.single().packageName)
        val claim = slot.consume(slot.history.value.single(), fromHistory = true)!!
        slot.conceal()
        assertTrue(slot.history.value.isEmpty())
        slot.reconcile()
        assertEquals("Message", slot.history.value.single().preview)
        assertFalse(claim.open!!(5))
        assertEquals(null, slot.visible.value)
        val again = slot.consume(slot.history.value.single(), fromHistory = true)!!
        slot.abandon(again)
        val fresh = slot.consume(slot.history.value.single(), fromHistory = true)!!
        assertFalse(again.open!!(5))
        assertTrue(fresh.open!!(5))
    }

    @Test
    fun aCameraInterruptsDictationAndOnlyThePersonCanResumeIt() = runTest {
        val slot = BannerSlot(backgroundScope).apply { attach() }
        var starts = 0
        var listening = false
        var sends = 0
        slot.post("one", "example.chat", BannerDetail.TEXT, readReply = { { _ -> sends++; true } }) { "Alex" }
        val reply = MessageReply(slot.history.value.single(), backgroundScope, slot,
            VoiceTurn(MutableStateFlow(TalkActivity.NONE)) {}, VoiceRig().voice, {
                starts++
                listening = true
                try { awaitCancellation() } finally { listening = false }
            }, {})
        reply.openOnCar()
        testScheduler.runCurrent()
        assertTrue(listening)
        reply.interrupt()
        reply.openOnCar()
        testScheduler.runCurrent()
        assertFalse(listening)
        assertEquals(1, starts)
        reply.choose("After lunch")
        reply.interrupt()
        reply.openOnCar()
        assertEquals("After lunch", (reply.step.value as MessageReply.Step.Review).text)
        assertEquals(0, sends)
        reply.discard()
        assertFalse(reply.send())
        assertEquals(0, sends)
    }

    @Test
    fun aPendingNotificationCannotFollowItsAppToAnotherDisplaySetOrAttempt() {
        val id = PaneId("chat")
        val app = PaneContent.App("example.chat")
        val slot = AppPaneSlot(id, 2, 3, app, PaneState.ATTACHED, null)
        val screen = ScreenDocument(layout = ScreenLayout.single(Pane(id, app)))
        val start = HomeUiState(DisplayProfiles.WIDE_CAR, document = screen, appWindowsOn = true, appPanes = mapOf(id to slot))
        val ready = start.copy(appPanes = mapOf(id to slot.copy(state = PaneState.INTERACTIVE)))
        fun target() = NotificationWindow(start, app.packageName, car = false)
        assertTrue(target().follow(ready))
        assertFalse(target().follow(ready.copy(appsOnCar = true, appsElsewhere = setOf(id))))
        assertFalse(target().follow(ready.copy(document = screen.copy(revision = 1))))
        assertFalse(target().follow(ready.copy(appPanes = mapOf(id to slot.copy(generation = 4)))))
        val opening = start.copy(document = ScreenDocument(layout = ScreenLayout.single(Pane(id, PaneContent.Empty))), appPanes = emptyMap())
        val add = NotificationWindow(opening, app.packageName, car = false)
        assertTrue(add.follow(opening))
        assertTrue(add.follow(ready.copy(document = screen.copy(revision = 1))))
        assertFalse(add.follow(ready.copy(document = screen.copy(revision = 2))))
    }
}
