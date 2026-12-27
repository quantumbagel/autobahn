// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.scenario

import dev.quantumbagel.autobahn.assistant.dashboard.DashboardHost
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.select.Selection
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
import dev.quantumbagel.autobahn.core.screen.PaneId
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The phone and the car have a layout each: a request changes the one on the display it was asked from, and says which. */
class AskedFromDisplayTest {
    @Test
    fun theLayoutOfTheDisplayAskedFromIsChangedAndNamed() = runTest {
        val phone = rig(screen = listOf("tile:clock", "tile:media"))
        val car = rig(screen = listOf("tile:vehicle", "tile:clock", "tile:media"))
        var onCar = false
        val dashboard = DashboardHost(
            { if (onCar) car.editor else phone.editor }, phone.tiles, { phone.profile },
            display = { if (onCar) "your car display" else "your phone" },
        )
        val close = step(call("layout_close", "pane" to "p1"))
        val session = AssistantSession(
            ScriptedProvider(listOf(close, say("Done."), close, say("Done."), step(call("layout_describe")), say("Two."))),
            StandardTools.registry(StandardPorts(apps = phone.apps, today = phone.today), phone.clock, phone.monitor, dashboard, null, null),
            phone.monitor, phone.confirmations, phone.clock, backgroundScope, dashboard, phone.apps,
        )
        val first = session.submit(UserInput.Typed("close the first window")).exec("layout_close").result
        assertEquals(ResultStatus.OK, first.status)
        assertEquals("Layout changed on your phone.", first.message)
        assertEquals(1, phone.editor.live.layout.panes.size)
        assertEquals(3, car.editor.live.layout.panes.size)

        session.tapPane(PaneId("p2"))
        onCar = true
        session.displayChanged(tapped = null)
        assertNull("a window chosen on the phone is not one on the car", session.selection.selected)
        session.displayChanged(tapped = PaneId("p3"))
        assertEquals(Selection.Pane(PaneId("p3")), session.selection.selected)

        val second = session.submit(UserInput.Typed("close the first window")).exec("layout_close").result
        assertEquals("Layout changed on your car display.", second.message)
        assertEquals(JsonPrimitive("your car display"), second.facts["display"])
        assertEquals(1, phone.editor.live.layout.panes.size)
        assertEquals(2, car.editor.live.layout.panes.size)
        val described = session.submit(UserInput.Typed("what is on it")).exec("layout_describe").result
        assertEquals(JsonPrimitive("your car display"), described.facts["display"])
    }
}
