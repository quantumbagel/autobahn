// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.scenario

import dev.quantumbagel.autobahn.assistant.fake.ScriptedConfirmations
import dev.quantumbagel.autobahn.assistant.gate.Grant
import dev.quantumbagel.autobahn.assistant.port.ConfirmationAnswer
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.session.UserInput
import dev.quantumbagel.autobahn.assistant.support.call
import dev.quantumbagel.autobahn.assistant.support.exec
import dev.quantumbagel.autobahn.assistant.support.rig
import dev.quantumbagel.autobahn.assistant.support.say
import dev.quantumbagel.autobahn.assistant.support.step
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * An app running in a window (App windows, a display of its own) is operated there, bound to the window's attempt. On a
 * phone that does not report such displays to the accessibility service the tool says so plainly and touches nothing.
 */
class AppInPaneTest {
    @Test
    fun anAppRunningInAWindowIsOperatedThere() = runTest {
        val provider = ScriptedProvider(
            listOf(
                step(call("app_action", "op" to "inspect", "app" to "Autobahn Probe")),
                step(call("app_action", "op" to "act", "node" to "btn_count", "action" to "click")),
                step(call("app_action", "op" to "finish")),
                say("Pressed."),
            )
        )
        val r = rig(
            screen = listOf("app:com.example.probe", "tile:clock"), provider = provider,
            confirmations = ScriptedConfirmations(default = ConfirmationAnswer.APPROVED),
        )
        assertEquals(HostingMode.EMBEDDED, (r.editor.live.layout.content(PaneId("p1")) as PaneContent.App).mode)
        r.park()
        r.grant("com.example.probe", Grant.CONTROL, Grant.SHARE_SCREEN)
        val out = r.session.submit(UserInput.Typed("press the probe button"))
        assertEquals(ResultStatus.OK, out.executions.last().result.status)
        assertEquals(PaneId("p1"), r.control.acts.single().first.pane)
        assertEquals(r.paneRuntime.status(PaneId("p1"))!!.generation.value, r.control.acts.single().first.generation)
    }

    @Test
    fun aPhoneThatDoesNotReportTheWindowsDisplaySaysSo() = runTest {
        val provider = ScriptedProvider(
            listOf(
                step(call("app_action", "op" to "inspect", "app" to "Autobahn Probe")),
                say("I cannot.")
            )
        )
        val r = rig(screen = listOf("app:com.example.probe", "tile:clock"), provider = provider)
        r.control.windowsUnseen = "this phone doesn't let me see apps inside windows"
        r.park()
        r.grant("com.example.probe", Grant.CONTROL, Grant.SHARE_SCREEN)
        val out = r.session.submit(UserInput.Typed("press the probe button"))
        val result = out.exec("app_action").result
        assertEquals(ResultStatus.UNSUPPORTED, result.status)
        assertTrue(result.message, result.message.contains("inside windows"))
        assertEquals(JsonPrimitive(r.control.windowsUnseen), result.facts["unsupported_reason"])
        assertTrue(r.control.acts.isEmpty())
    }

    @Test
    fun anAppOnThePhonesOwnDisplayCanStillBeInspected() = runTest {
        val provider =
            ScriptedProvider(listOf(step(call("app_action", "op" to "inspect", "app" to "Tunes")), say("Done.")))
        val r = rig(screen = listOf("app:com.example.tunes", "tile:clock"), provider = provider)
        r.park()
        r.grant("com.example.tunes", Grant.CONTROL)
        assertEquals(
            ResultStatus.OK,
            r.session.submit(UserInput.Typed("look at tunes")).exec("app_action").result.status
        )
    }
}
