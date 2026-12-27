// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.scenario

import dev.quantumbagel.autobahn.assistant.fake.AssistantRig
import dev.quantumbagel.autobahn.assistant.gate.Grant
import dev.quantumbagel.autobahn.assistant.gate.GateStage
import dev.quantumbagel.autobahn.assistant.port.ConfirmationAnswer
import dev.quantumbagel.autobahn.assistant.port.MediaAction
import dev.quantumbagel.autobahn.assistant.port.PlaybackState
import dev.quantumbagel.autobahn.assistant.port.PlaybackStatus
import dev.quantumbagel.autobahn.assistant.provider.ScriptStep
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.session.UserInput
import dev.quantumbagel.autobahn.assistant.support.call
import dev.quantumbagel.autobahn.assistant.support.exec
import dev.quantumbagel.autobahn.assistant.support.fact
import dev.quantumbagel.autobahn.assistant.support.rig
import dev.quantumbagel.autobahn.assistant.support.say
import dev.quantumbagel.autobahn.assistant.support.step
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private const val TUNES = "com.example.tunes"

/** An app is allowed where it is first needed, once; and "without playing" is kept after every step. */
class AllowAppTest {
    private val inspect = step(call("app_action", "op" to "inspect", "app" to "Tunes"))
    private val search = step(call("media_search", "app" to "Tunes", "query" to "Lumen Drift"))
    private fun click(node: String) = step(call("app_action", "op" to "act", "node" to node, "action" to "click"))

    private fun TestScope.tunes(vararg steps: ScriptStep): AssistantRig =
        rig(screen = listOf("app:$TUNES", "tile:clock"), provider = ScriptedProvider(steps.toList()))

    @Test
    fun usingAnAppAsksOnceSaysWhatLeavesThePhoneAndGoesOn() = runTest {
        val r = tunes(inspect, say("I see it."), inspect, say("Again."))
        r.confirmations.answer(ConfirmationAnswer.APPROVED)
        assertEquals(ResultStatus.OK, r.session.submit(UserInput.Typed("look at Tunes")).exec("app_action").result.status)
        val asked = r.confirmations.asked.single()
        assertEquals(ConsequenceKind.ALLOW_APP, asked.kind)
        assertTrue(asked.whatWillHappen, asked.whatWillHappen.contains("Tunes") && asked.whatWillHappen.contains("AI provider"))
        assertTrue(r.permissions.granted(TUNES, Grant.CONTROL) && r.permissions.granted(TUNES, Grant.SHARE_SCREEN))
        r.session.submit(UserInput.Typed("look again"))
        assertEquals("the yes is kept", 1, r.confirmations.asked.size)
    }

    @Test
    fun searchingAnAppsLibraryAsksForThatAndNotForItsScreen() = runTest {
        val r = tunes(search, say("Found it."))
        r.confirmations.answer(ConfirmationAnswer.APPROVED)
        r.session.submit(UserInput.Typed("find Lumen Drift"))
        assertEquals(1, r.media.searches.size)
        assertFalse(r.confirmations.asked.single().whatWillHappen.contains("screen"))
        assertTrue(r.permissions.granted(TUNES, Grant.CONTROL))
        assertFalse(r.permissions.granted(TUNES, Grant.SHARE_SCREEN))
    }

    @Test
    fun anAppAllowedForItsLibraryIsAskedAboutOnceMoreForItsScreen() = runTest {
        val r = tunes(search, inspect, say("I see it."), inspect, say("Again."))
        r.confirmations.answer(ConfirmationAnswer.APPROVED, ConfirmationAnswer.APPROVED)
        val out = r.session.submit(UserInput.Typed("find Lumen Drift in Tunes and show it there"))
        assertEquals("true", out.fact("app_action", "screen_shared"))
        assertEquals(2, r.confirmations.asked.size)
        assertTrue(r.confirmations.asked.last().whatWillHappen, "screen" in r.confirmations.asked.last().whatWillHappen)
        r.session.submit(UserInput.Typed("look again"))
        assertEquals("both are kept", 2, r.confirmations.asked.size)
    }

    @Test
    fun aNoToSharingTheScreenUsesTheAppWithoutItsTextAndIsNotAskedAgain() = runTest {
        val r = tunes(inspect, say("I can't read it."), inspect, say("Still not."))
        r.grant(TUNES, Grant.CONTROL)
        r.confirmations.answer(ConfirmationAnswer.DECLINED)
        val out = r.session.submit(UserInput.Typed("look at Tunes"))
        assertEquals(ResultStatus.OK, out.exec("app_action").result.status)
        assertEquals("false", out.fact("app_action", "screen_shared"))
        r.session.submit(UserInput.Typed("look again"))
        assertEquals(1, r.confirmations.asked.size)
        assertFalse(r.permissions.granted(TUNES, Grant.SHARE_SCREEN))
    }

    @Test
    fun aNoHoldsForTheConversationAndTellsTheModelNoName() = runTest {
        val r = tunes(search, search, say("No."), search, say("No."), search, say("Found it."))
        r.confirmations.answer(ConfirmationAnswer.DECLINED)
        val out = r.session.submit(UserInput.Typed("find Lumen Drift"))
        assertEquals(listOf(GateStage.APP_PERMISSION, GateStage.APP_PERMISSION), out.executions.map { it.blockedAt })
        assertFalse("an app's name is outside text", out.executions.any { "Tunes" in it.result.message })
        r.session.submit(UserInput.Typed("find it anyway"))
        assertEquals(1, r.confirmations.asked.size)
        assertTrue(r.media.searches.isEmpty())

        r.session.end()
        r.confirmations.answer(ConfirmationAnswer.APPROVED)
        r.session.submit(UserInput.Typed("find Lumen Drift"))
        assertEquals("a new conversation may ask again", 1, r.media.searches.size)
    }

    @Test
    fun anAppThatCannotBeOperatedIsNotAskedAbout() = runTest {
        val r = rig(
            screen = listOf("app:com.example.moonfin", "tile:clock"),
            provider = ScriptedProvider(listOf(step(call("app_action", "op" to "inspect", "app" to "Moonfin")), say("I can't."))),
        )
        assertEquals(ResultStatus.UNSUPPORTED, r.session.submit(UserInput.Typed("look at Moonfin")).exec("app_action").result.status)
        assertTrue(r.confirmations.asked.isEmpty())
    }

    @Test
    fun anAppThatBeginsToPlayIsPausedInTheSameStep() = runTest {
        val r = tunes(inspect, click("tab_library"), click("row_favourites"), say("Found them."))
        r.grant(TUNES, Grant.CONTROL, Grant.SHARE_SCREEN)
        r.control.onSettle = {
            if (r.control.acts.size == 2) r.media.app(TUNES)!!.playback = PlaybackState(PlaybackStatus.PLAYING, "x")
        }
        val out = r.session.submit(UserInput.Speech("find my favourites in Tunes, but don't play them"))
        assertEquals(listOf(Triple(TUNES, MediaAction.PAUSE, null)), r.media.controlCalls)
        assertEquals(PlaybackStatus.PAUSED, r.media.playback(TUNES).status)
        assertEquals(ResultStatus.OK, out.executions[1].result.status)
        val step = out.executions[2].result
        assertEquals(ResultStatus.PARTIAL, step.status)
        assertTrue(step.message, step.message.endsWith("It started playing, so I paused it."))
        assertEquals(JsonPrimitive(true), step.facts["playback_started"])
    }

    @Test
    fun musicThatWasAlreadyOnIsLeftAlone() = runTest {
        val r = tunes(inspect, click("tab_library"), say("There."))
        r.grant(TUNES, Grant.CONTROL)
        r.media.app(TUNES)!!.playback = PlaybackState(PlaybackStatus.PLAYING, "old")
        r.session.submit(UserInput.Speech("open the library without playing anything"))
        assertTrue(r.media.controlCalls.isEmpty())
    }

    @Test
    fun playbackThatBeginsLateIsCaughtBeforeTheReply() = runTest {
        lateinit var r: AssistantRig
        r = tunes(
            inspect, click("tab_library"),
            ScriptedProvider.react { _ ->
                r.media.app(TUNES)!!.playback = PlaybackState(PlaybackStatus.PLAYING, "x")
                listOf(dev.quantumbagel.autobahn.assistant.provider.Move.Say("Found it."))
            },
        )
        r.grant(TUNES, Grant.CONTROL)
        val out = r.session.submit(UserInput.Speech("open the library, don't play anything"))
        assertEquals("Found it. It started playing, so I paused it.", out.reply)
        assertEquals(PlaybackStatus.PAUSED, r.media.playback(TUNES).status)
    }

    @Test
    fun whatCannotBeSeenIsNotClaimed() = runTest {
        val r = tunes(inspect, click("tab_library"), say("There."))
        r.grant(TUNES, Grant.CONTROL)
        r.media.app(TUNES)!!.playback = PlaybackState(PlaybackStatus.UNKNOWN)
        val out = r.session.submit(UserInput.Speech("open the library without playing anything"))
        assertEquals("said once", 1, out.executions.count { it.result.message.contains("can't see whether it's playing") })
        assertEquals(JsonNull, out.executions.first().result.facts["playback_started"])
        assertTrue(r.media.controlCalls.isEmpty())
    }
}
