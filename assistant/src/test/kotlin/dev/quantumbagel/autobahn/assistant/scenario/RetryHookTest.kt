// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.scenario

import dev.quantumbagel.autobahn.assistant.dashboard.DashboardHost
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.session.AssistantSession
import dev.quantumbagel.autobahn.assistant.session.UserInput
import dev.quantumbagel.autobahn.assistant.support.call
import dev.quantumbagel.autobahn.assistant.support.exec
import dev.quantumbagel.autobahn.assistant.support.rig
import dev.quantumbagel.autobahn.assistant.support.say
import dev.quantumbagel.autobahn.assistant.support.step
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tools.StandardPorts
import dev.quantumbagel.autobahn.assistant.tools.StandardTools
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** F-11: a host without a way to show a pane again gets an honest "not available" from Retry, never a fake success. */
class RetryHookTest {
    @Test
    fun retryWithoutAHostHookSaysItIsUnavailable() = runTest {
        val r = rig(screen = listOf("tile:clock"))
        r.park()
        r.paneHost.failing += "com.example.tunes"
        // The production shape: no showAgain hook.
        val dashboard = DashboardHost(r.editor, r.tiles, { r.profile }, r.paneRuntime, r.paneHost)
        val provider = ScriptedProvider(
            listOf(
                step(call("layout_place", "content" to "app:com.example.tunes", "beside" to "p1")), say("It failed."),
                step(call("layout_recover", "action" to "retry")), say("Cannot retry."),
            ),
        )
        val session = AssistantSession(
            provider, StandardTools.registry(StandardPorts(apps = r.apps, today = r.today), r.clock, r.monitor, dashboard, null, null),
            r.monitor, r.confirmations, r.clock, backgroundScope, dashboard, r.apps,
        )
        val placed = session.submit(UserInput.Typed("open tunes")).exec("layout_place").result
        assertEquals(placed.message, ResultStatus.PARTIAL, placed.status)
        val retry = session.submit(UserInput.Typed("try again")).exec("layout_recover").result
        assertEquals(ResultStatus.UNSUPPORTED, retry.status)
    }
}
