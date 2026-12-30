// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.control

import dev.quantumbagel.autobahn.assistant.journal.Entry
import dev.quantumbagel.autobahn.assistant.journal.Journal
import dev.quantumbagel.autobahn.assistant.journal.Noted
import dev.quantumbagel.autobahn.assistant.port.ActOutcome
import dev.quantumbagel.autobahn.assistant.port.PaneBinding
import dev.quantumbagel.autobahn.assistant.port.UiAction
import dev.quantumbagel.autobahn.assistant.port.UiActionKind
import dev.quantumbagel.autobahn.assistant.tool.PermissionView
import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** A run that stopped "because you touched the app" has to say which event that was, or nobody can tell a finger from a fault of Autobahn's. */
class TouchNotesTest {
    private class Node(override val text: String?, override val clickable: Boolean = false, private vararg val children: Node) : A11yNode {
        override val className = "android.widget.TextView"
        override val contentDescription: String? = null
        override val hint: String? = null
        override val viewId: String? = null
        override val isPassword = false
        override val inputType = 0
        override val editable = false
        override val scrollable = false
        override val enabled = true
        override val visible = true
        override val childCount = children.size
        override fun child(index: Int) = children[index]
        override fun perform(action: NodeAction, text: String?) = true
    }

    private val host = object : A11yHost {
        override val seesOtherDisplays = true
        override fun windows(displayId: Int) = listOf(object : A11yWindow {
            override val id = 7
            override val packageName = APP
            override val system = false
            override val root = Node(null, false, Node("Play", clickable = true))
        })

        override fun displayOf(windowId: Int) = if (windowId == 7) 0 else 3
        override fun globalBack() = true
        override fun restrictEventsTo(packages: Set<String>) = Unit
    }

    @Test
    fun `each event says whether it counts as a touch, and why`() = runTest {
        var now = 0L
        val noted = ArrayList<Entry>()
        val control = AssistedAppControl(
            { host }, { true },
            object : PermissionView {
                override fun controlGranted(packageName: String) = true
                override fun shareGranted(packageName: String) = true
            },
            { PaneContent.App(APP, HostingMode.SYSTEM_SPLIT, "Tunes") }, Clock { now }, journal = Journal().apply { to { noted += it } },
        )
        val pane = PaneId("p1")
        val binding = PaneBinding(pane, 0, control.windowToken(pane)!!, APP)
        val play = control.inspect(binding)!!.nodes.single { it.label == "Play" }
        assertEquals(ActOutcome.Done, control.act(binding, UiAction(UiActionKind.CLICK, play.id)))
        now = 300
        control.onEvent(A11yEvent(APP, TouchSignal.CLICKED, 7))
        now = 5_000
        control.onEvent(A11yEvent(APP, TouchSignal.SCROLLED, 7))
        control.onEvent(A11yEvent(APP, TouchSignal.CLICKED, 9))
        control.onEvent(A11yEvent(APP, TouchSignal.TEXT_CHANGED, 7))
        control.onEvent(A11yEvent(APP, TouchSignal.LONG_CLICKED, 7))
        assertEquals(
            listOf(
                "CLICKED false autobahn_did_it 300", "SCROLLED false apps_do_that_by_themselves 5000", "CLICKED false another_display 5000",
                "TEXT_CHANGED false apps_do_that_by_themselves 5000", "LONG_CLICKED true nothing_of_autobahns_explains_it 5000",
            ),
            noted.filter { it.what == Noted.TOUCH }.map { e -> listOf("signal", "counts", "why", "since_own_ms").joinToString(" ") { "${e.fields[it]}" } },
        )
    }

    private companion object {
        const val APP = "com.example.tunes"
    }
}
