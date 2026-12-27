// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.scenario

import dev.quantumbagel.autobahn.assistant.fake.AssistantRig
import dev.quantumbagel.autobahn.assistant.gate.Grant
import dev.quantumbagel.autobahn.assistant.port.MediaAction
import dev.quantumbagel.autobahn.assistant.port.PlaybackState
import dev.quantumbagel.autobahn.assistant.port.PlaybackStatus
import dev.quantumbagel.autobahn.assistant.provider.Move
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.session.TurnOutcome
import dev.quantumbagel.autobahn.assistant.session.UserInput
import dev.quantumbagel.autobahn.assistant.support.call
import dev.quantumbagel.autobahn.assistant.support.exec
import dev.quantumbagel.autobahn.assistant.support.rig
import dev.quantumbagel.autobahn.assistant.support.say
import dev.quantumbagel.autobahn.assistant.support.step
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.core.edit.EditOp
import dev.quantumbagel.autobahn.core.edit.EditRequest
import dev.quantumbagel.autobahn.core.edit.EditSource
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.ThemeMode
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The dashboard's own controls by voice, and one "undo that" for a whole request. */
class VoiceParityTest {
    private val tunes = "com.example.tunes"

    /** Each request is one round of calls and a reply. */
    private fun TestScope.saying(vararg requests: List<Move.Call>, screen: List<String> = listOf("tile:clock", "app:$tunes")) =
        rig(screen = screen, provider = ScriptedProvider(requests.flatMap { listOf(step(*it.toTypedArray()), say("Ok.")) }))

    private suspend fun AssistantRig.next(words: String): TurnOutcome = session.submit(UserInput.Speech(words))

    private fun assertSame(expected: ScreenDocument, r: AssistantRig) =
        assertTrue("expected $expected\nbut was ${r.editor.live}", expected.sameContentAs(r.editor.live))

    private val undo = listOf(call("layout_undo"))

    @Test
    fun theRailTheThemeAndWindowsFollowTheVoice() = runTest {
        val r = saying(
            listOf(call("rail_pin", "app" to "Tunes")),
            listOf(call("rail_pin", "app" to "Tunes")),
            listOf(call("rail_position", "edge" to "right"), call("theme_set", "mode" to "night")),
            listOf(call("layout_describe")),
            listOf(call("rail_pin", "app" to "Tunes", "remove" to true), call("rail_position", "edge" to "automatic")),
            listOf(call("layout_dock", "pane" to "Tunes", "edge" to "left")),
            listOf(call("layout_minimize", "pane" to "clock")),
            listOf(call("layout_minimize", "restore" to true)),
            listOf(call("layout_minimize", "restore" to true)),
        )
        val pin = r.next("pin Tunes to the rail").exec("rail_pin").result
        assertEquals("Tunes is pinned to the rail.", pin.message)
        assertEquals(listOf(tunes), r.editor.live.rail.shortcuts.map { it.packageName })
        assertEquals(ResultStatus.EMPTY, r.next("pin it").exec("rail_pin").result.status)

        r.next("rail to the right, and make it dark")
        assertEquals(DockPosition.END, r.editor.live.rail.dock)
        assertEquals(ThemeMode.NIGHT, r.editor.live.theme.mode)
        val facts = r.next("what does it look like").exec("layout_describe").result.facts
        assertEquals(JsonPrimitive("right"), facts["rail_edge"])
        assertEquals(JsonPrimitive("night"), facts["theme"])
        assertTrue("Tunes" in facts["pinned_apps"].toString())

        r.next("take the pin away and let the rail decide")
        assertTrue(r.editor.live.rail.shortcuts.isEmpty())
        assertTrue(r.editor.live.rail.autoDock)

        val order = { r.dashboard.view().shownPanes.sortedBy { it.boundsDp.x }.map { it.label } }
        val before = order()
        r.next("Tunes along the left edge")
        assertEquals(before.reversed(), order())
        assertEquals("The window is minimized.", r.next("put the clock away").exec("layout_minimize").result.message)
        assertEquals(listOf("Tunes"), order())
        r.next("bring it back")
        assertEquals(2, order().size)
        assertEquals(ResultStatus.EMPTY, r.next("bring it back").exec("layout_minimize").result.status)
    }

    @Test
    fun aLayoutIsRenamedAndTheOneInUseIsMeantWithoutAName() = runTest {
        val r = saying(
            listOf(call("screen_rename", "new_name" to "Commute")),
            listOf(call("screen_save", "name" to "Work")),
            listOf(call("screen_rename", "new_name" to "Commute")),
            undo,
        )
        assertEquals(ResultStatus.REJECTED, r.next("call this Commute").exec("screen_rename").result.status)
        r.next("save as Work")
        val done = r.next("call it Commute").exec("screen_rename").result
        assertEquals("\"Work\" is now called \"Commute\".", done.message)
        assertEquals(listOf("Commute"), r.editor.namedScreens)
        assertEquals("Commute", r.editor.live.activeScreen)
        val undone = r.next("undo that").exec("layout_undo").result
        assertEquals("\"Work\" has its name back.", undone.message)
        assertEquals(listOf("Work"), r.editor.namedScreens)
        assertEquals("Work", r.editor.live.activeScreen)
    }

    @Test
    fun undoTakesBackTheWholeRequestAndThenTheOneBefore() = runTest {
        val r = saying(
            listOf(call("layout_place", "content" to "tile:trip", "beside" to "clock")),
            listOf(
                call("layout_close", "pane" to "trip"), call("layout_swap", "first" to "clock", "second" to "Tunes"),
                call("theme_set", "mode" to "night"), call("rail_pin", "app" to "Tunes"),
            ),
            undo, undo, undo,
        )
        val start = r.editor.live
        r.next("add the trip")
        val middle = r.editor.live
        val whole = r.next("close the trip, swap the others, dark, and pin Tunes").executions.map { it.result }
        assertEquals("${whole.map { it.message }}", List(4) { ResultStatus.OK }, whole.map { it.status })
        val undone = r.next("undo that").exec("layout_undo").result
        assertEquals(ResultStatus.OK, undone.status)
        assertEquals("Your layout is back as it was.", undone.message)
        assertSame(middle, r)
        r.next("undo that too")
        assertSame(start, r)
        assertEquals("nothing was changed before that", ResultStatus.REJECTED, r.next("and again").exec("layout_undo").result.status)
    }

    @Test
    fun aChangeByHandSinceThenIsNeverUndoneSilentlyWithIt() = runTest {
        val r = saying(listOf(call("theme_set", "mode" to "night"), call("rail_pin", "app" to "Tunes")), undo, undo)
        val start = r.editor.live
        r.next("dark, and pin Tunes")
        val voice = r.editor.live
        r.editor.submit(EditRequest("hand", EditSource.TOUCH, voice.revision, EditOp.SetDockPosition(DockPosition.TOP)))
        val first = r.next("undo that").exec("layout_undo").result
        assertTrue(first.message, first.message.startsWith("Your layout was changed since then"))
        assertSame(voice, r)
        r.next("undo that")
        assertSame(start, r)
    }

    @Test
    fun anArrangementThatWasNotSavedYetIsWhatUndoReturnsTo() = runTest {
        val r = saying(listOf(call("theme_set", "mode" to "night"), call("rail_pin", "app" to "Tunes")), undo)
        val hand = EditRequest("hand", EditSource.TOUCH, r.editor.live.revision, EditOp.SetDockPosition(DockPosition.TOP), temporary = true)
        r.editor.submit(hand)
        val arranged = r.editor.live
        assertTrue(r.editor.hasUnsavedChanges)
        r.next("dark, and pin Tunes")
        r.next("undo that")
        assertSame(arranged, r)
        assertEquals(DockPosition.TOP, r.editor.live.rail.dock)
    }

    @Test
    fun playbackIsPutBackAndWhatCannotBeIsNamed() = runTest {
        val r = saying(
            listOf(call("media_control", "app" to "Tunes", "action" to "pause"), call("theme_set", "mode" to "day")),
            undo,
            listOf(call("app_action", "op" to "inspect", "app" to "Tunes"), call("app_action", "op" to "act", "node" to "tab_library", "action" to "click")),
            undo,
        )
        r.grant(tunes, Grant.CONTROL, Grant.SHARE_SCREEN)
        r.media.app(tunes)!!.playback = PlaybackState(PlaybackStatus.PLAYING)
        val start = r.editor.live
        r.next("pause, and day theme")
        val undone = r.next("undo that").exec("layout_undo").result
        assertEquals("Your layout is back as it was. Playback is back.", undone.message)
        assertEquals(listOf(MediaAction.PAUSE, MediaAction.PLAY), r.media.controlCalls.map { it.second })
        assertSame(start, r)

        assertEquals(ResultStatus.OK, r.next("open my library").executions.last().result.status)
        val app = r.next("undo that").exec("layout_undo").result
        assertEquals(ResultStatus.REJECTED, app.status)
        assertEquals("That can't be undone. What was done in the app stays.", app.message)
        assertSame(start, r)
    }

    @Test
    fun aRequestWithoutTheGrantAnyMoreLeavesPlaybackAlone() = runTest {
        val r = saying(listOf(call("media_control", "app" to "Tunes", "action" to "next"), call("theme_set", "mode" to "day")), undo)
        r.grant(tunes, Grant.CONTROL)
        r.next("next song, and day theme")
        r.permissions.revoke(tunes, Grant.CONTROL)
        val undone = r.next("undo that").exec("layout_undo").result
        assertEquals(ResultStatus.PARTIAL, undone.status)
        assertEquals(1, r.media.controlCalls.size)
        assertFalse(undone.message, "Playback is back" in undone.message)
        assertNull(r.session.lastOutcome!!.failure)
    }
}
