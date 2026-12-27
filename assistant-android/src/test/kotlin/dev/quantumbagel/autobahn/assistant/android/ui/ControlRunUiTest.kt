// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ui

import dev.quantumbagel.autobahn.assistant.android.settle
import dev.quantumbagel.autobahn.assistant.fake.AssistantRig
import dev.quantumbagel.autobahn.assistant.fake.RigCorpus
import dev.quantumbagel.autobahn.assistant.fake.Screens
import dev.quantumbagel.autobahn.assistant.gate.Grant
import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.metrics.Counter
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.tools.AppActionTool
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** F-09: a running app-control run is shown in the Talk state, and the existing Stop ends it. */
class ControlRunUiTest {
    private val apps =
        """{"apps":[{"package":"com.example.tunes","label":"Tunes","modes":["system_split","shortcut"],"control":"accessibility (user-enabled)"}]}"""
    private val uis =
        """{"apps":[{"package":"com.example.tunes","available":true,"start":"home","screens":{"home":[{"id":"tab_library","role":"tab","label":"Library","actions":["click"]}]}}]}"""

    @Test
    fun `an active run is shown with its app and stop ends it`() = runTest {
        val rig = AssistantRig(
            now = { testScheduler.currentTime }, scope = backgroundScope,
            corpus = RigCorpus(apps = apps, appUis = uis),
            initialScreen = { Screens.row(listOf("app:com.example.tunes", "tile:clock"), it) },
            provider = ScriptedProvider().enqueue(
                ScriptedProvider.call("app_action", obj("op" to "inspect", "app" to "Tunes")),
                ScriptedProvider.say("I see the library tab."),
            ),
        )
        rig.park()
        rig.grant("com.example.tunes", Grant.CONTROL)
        val controller = TalkController(rig.session, UiConfirmationPort {}, null, backgroundScope)
        controller.onIntent(TalkIntent.Send("look at tunes"))
        settle()
        assertEquals("Tunes", controller.state.value.controlling)
        assertEquals("the step was counted", 1L, rig.metrics.snapshot().counter(Counter.APP_ACTION_STEPS))

        controller.onIntent(TalkIntent.Stop)
        assertNull(controller.state.value.controlling)
        assertNull("Stop ended the run", (rig.session.registry["app_action"] as AppActionTool).activeBinding)
    }
}
