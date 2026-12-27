// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.scenario

import dev.quantumbagel.autobahn.assistant.dashboard.DashboardHost
import dev.quantumbagel.autobahn.assistant.dashboard.ModeSwitch
import dev.quantumbagel.autobahn.assistant.fake.AssistantRig
import dev.quantumbagel.autobahn.assistant.provider.Move
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.session.AssistantSession
import dev.quantumbagel.autobahn.assistant.session.TurnOutcome
import dev.quantumbagel.autobahn.assistant.session.UserInput
import dev.quantumbagel.autobahn.assistant.support.call
import dev.quantumbagel.autobahn.assistant.support.exec
import dev.quantumbagel.autobahn.assistant.support.rig
import dev.quantumbagel.autobahn.assistant.support.say
import dev.quantumbagel.autobahn.assistant.support.step
import dev.quantumbagel.autobahn.assistant.tool.Param
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.Sensitivity
import dev.quantumbagel.autobahn.assistant.tool.Tool
import dev.quantumbagel.autobahn.assistant.tool.ToolArgs
import dev.quantumbagel.autobahn.assistant.tool.ToolCapability
import dev.quantumbagel.autobahn.assistant.tool.ToolContext
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import dev.quantumbagel.autobahn.assistant.tool.result
import dev.quantumbagel.autobahn.assistant.tools.StandardPorts
import dev.quantumbagel.autobahn.assistant.tools.StandardTools
import dev.quantumbagel.autobahn.core.edit.EditOp
import dev.quantumbagel.autobahn.core.edit.EditRequest
import dev.quantumbagel.autobahn.core.edit.EditSource
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.ThemeMode
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** One "undo that" with a layout per display: what the last request changed is taken back wherever it was. */
class UndoOnEveryDisplayTest {
    /** Two displays with an editor each, and a session that asks from [onCar]'s. */
    private class Displays(val phone: AssistantRig, val car: AssistantRig, scope: TestScope, requests: List<List<Move.Call>>) {
        var onCar = false
        var connected = true

        private val dashboard = DashboardHost(
            { editor(onCar) }, phone.tiles, { phone.profile },
            display = { if (onCar) "your car display" else if (connected) "your phone" else null },
            modeSwitch = {
                val display = onCar
                val switch: ModeSwitch = { mode, id ->
                    val e = editor(display)
                    e.submit(EditRequest(id, EditSource.VOICE, e.live.revision, EditOp.SetTheme(e.live.theme.copy(mode = mode))))
                    null
                }
                switch
            },
            isOpen = { it === phone.editor || (connected && it === car.editor) },
        )

        /** A request that goes on on the other display. */
        private val elsewhere = object : Tool {
            override val name = "elsewhere"
            override val description = "Goes on on the other display."
            override val params = emptyList<Param>()
            override val capability = ToolCapability("elsewhere")
            override val sensitivity = Sensitivity.READ

            override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
                onCar = !onCar
                return ctx.result(this, ResultStatus.OK, "There.")
            }
        }
        private val session = AssistantSession(
            ScriptedProvider(requests.flatMap { listOf(step(*it.toTypedArray()), say("Ok.")) }),
            StandardTools.registry(
                StandardPorts(apps = phone.apps, today = phone.today), phone.clock, phone.monitor, dashboard, null, null,
            ).with(elsewhere),
            phone.monitor, phone.confirmations, phone.clock, scope.backgroundScope, dashboard, phone.apps,
        )

        fun editor(car: Boolean) = if (car) this.car.editor else phone.editor

        suspend fun next(words: String): TurnOutcome = session.submit(UserInput.Speech(words))
    }

    private fun TestScope.displays(vararg requests: List<Move.Call>) = Displays(
        rig(screen = listOf("tile:clock", "tile:media")), rig(screen = listOf("tile:vehicle", "tile:clock", "tile:media")),
        this, requests.toList(),
    )

    private val undo = listOf(call("layout_undo"))
    private val both = listOf(
        call("theme_set", "mode" to "night"), call("layout_close", "pane" to "p1"), call("elsewhere"),
        call("layout_swap", "first" to "p1", "second" to "p3"), call("theme_set", "mode" to "high_contrast"),
    )

    private fun assertSame(expected: ScreenDocument, now: ScreenDocument) =
        assertTrue("expected $expected\nbut was $now", expected.sameContentAs(now))

    @Test
    fun aRequestThatChangedBothDisplaysIsTakenBackOnBoth() = runTest {
        val d = displays(both, undo)
        val phone = d.phone.editor.live
        val car = d.car.editor.live
        val done = d.next("dark here without the clock, and swap them in the car")
        assertTrue("${done.executions.map { it.result }}", done.executions.all { it.result.status == ResultStatus.OK })
        assertEquals("Changed to the night theme on your phone.", done.executions.first().result.message)
        assertEquals(ThemeMode.NIGHT, d.phone.editor.live.theme.mode)
        assertEquals("a display keeps its own light", ThemeMode.HIGH_CONTRAST, d.car.editor.live.theme.mode)

        val undone = d.next("undo that").exec("layout_undo").result
        assertEquals(ResultStatus.OK, undone.status)
        assertEquals("Your layout is back as it was on your phone. Your layout is back as it was on your car display.", undone.message)
        assertSame(phone, d.phone.editor.live)
        assertSame(car, d.car.editor.live)
    }

    @Test
    fun whatTheCarShowedIsTakenBackFromThePhoneToo() = runTest {
        val d = displays(listOf(call("layout_close", "pane" to "p1")), undo)
        val car = d.car.editor.live
        d.onCar = true
        d.next("close the first window")
        d.onCar = false
        val phone = d.phone.editor.live
        val undone = d.next("undo that").exec("layout_undo").result
        assertEquals("Your layout is back as it was on your car display.", undone.message)
        assertSame(car, d.car.editor.live)
        assertEquals("the phone's own layout is not touched", phone.revision, d.phone.editor.live.revision)
    }

    @Test
    fun aCarThatIsGoneIsNamedAndThePhoneIsStillPutBack() = runTest {
        val d = displays(both, undo, undo)
        val phone = d.phone.editor.live
        d.next("dark here without the clock, and swap them in the car")
        d.connected = false
        d.onCar = false
        val undone = d.next("undo that").exec("layout_undo").result
        assertEquals(ResultStatus.PARTIAL, undone.status)
        assertEquals(
            "Your layout is back as it was. What changed on your car display stays: it isn't connected.", undone.message,
        )
        assertSame(phone, d.phone.editor.live)
        val again = d.next("undo that").exec("layout_undo").result
        assertEquals("a second one never brings the change back", ResultStatus.REJECTED, again.status)
        assertSame(phone, d.phone.editor.live)
    }

    @Test
    fun aChangeByHandOnOneOfThemIsNotTakenWithIt() = runTest {
        val d = displays(both, undo)
        d.next("dark here without the clock, and swap them in the car")
        val voice = d.car.editor.live
        d.car.editor.submit(EditRequest("hand", EditSource.TOUCH, voice.revision, EditOp.Fullscreen(voice.layout.panes.last().id)))
        val phone = d.phone.editor.live
        val undone = d.next("undo that").exec("layout_undo").result
        assertEquals(
            "Your layout was changed since then, so only that last change is undone on your car display.", undone.message,
        )
        assertSame(voice, d.car.editor.live)
        assertSame(phone, d.phone.editor.live)
    }
}
