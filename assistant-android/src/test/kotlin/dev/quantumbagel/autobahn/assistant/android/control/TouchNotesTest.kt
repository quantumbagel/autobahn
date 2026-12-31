// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.control

import dev.quantumbagel.autobahn.assistant.android.ports.AppPaneHosting
import dev.quantumbagel.autobahn.assistant.android.ports.EmbeddedPanes
import dev.quantumbagel.autobahn.assistant.android.ports.HostedWindow
import dev.quantumbagel.autobahn.assistant.journal.Entry
import dev.quantumbagel.autobahn.assistant.journal.Journal
import dev.quantumbagel.autobahn.assistant.journal.Noted
import dev.quantumbagel.autobahn.assistant.port.ActOutcome
import dev.quantumbagel.autobahn.assistant.port.PaneBinding
import dev.quantumbagel.autobahn.assistant.port.UiAction
import dev.quantumbagel.autobahn.assistant.port.UiActionKind
import dev.quantumbagel.autobahn.assistant.tool.PermissionView
import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** Why a click that Android reports was not taken for the person's touch: without that, nobody can tell a finger from a fault of Autobahn's. */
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

        override fun displayOf(windowId: Int) = if (windowId == 7) 5 else 3
        override fun restrictEventsTo(packages: Set<String>) = Unit
    }

    private val hosting = object : AppPaneHosting {
        override fun embedded() = EmbeddedPanes.Available
        override fun window(pane: PaneId) = HostedWindow(1, 1, displayId = 5)
    }

    @Test
    fun `each event says whether it counts as a touch, and why`() = runTest {
        var now = 0L
        val noted = ArrayList<Entry>()
        val control = AssistedAppControl(
            { host },
            object : PermissionView {
                override fun controlGranted(packageName: String) = true
                override fun shareGranted(packageName: String) = true
            },
            { PaneContent.App(APP, "Tunes") }, Clock { now }, hosting, journal = Journal().apply { to { noted += it } },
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
                "TEXT_CHANGED false apps_do_that_by_themselves 5000", "LONG_CLICKED false autobahn_would_have_seen_the_finger 5000",
            ),
            noted.filter { it.what == Noted.TOUCH }.map { e -> listOf("signal", "counts", "why", "since_own_ms").joinToString(" ") { "${e.fields[it]}" } },
        )
    }

    private companion object {
        const val APP = "com.example.tunes"
    }
}
