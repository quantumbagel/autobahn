// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.control

import dev.quantumbagel.autobahn.assistant.android.ports.AppPaneHosting
import dev.quantumbagel.autobahn.assistant.android.ports.EmbeddedPanes
import dev.quantumbagel.autobahn.assistant.android.ports.HostedWindow
import dev.quantumbagel.autobahn.assistant.port.ActOutcome
import dev.quantumbagel.autobahn.assistant.port.AppScreen
import dev.quantumbagel.autobahn.assistant.port.PaneBinding
import dev.quantumbagel.autobahn.assistant.port.SensitiveKind
import dev.quantumbagel.autobahn.assistant.port.UiAction
import dev.quantumbagel.autobahn.assistant.port.UiActionKind
import dev.quantumbagel.autobahn.assistant.port.UiNode
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.tool.PermissionView
import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Apps made for a television, and others that draw themselves: their buttons have names and take touches and focus, but offer no click, and
 * their fields know neither Enter nor new text before they have the focus. The pretend one here is like that.
 */
class TouchOnlyAppTest {
    private class N(
        override val className: String? = "android.view.View", override val text: String? = null, override val box: Box? = null, override val clickable: Boolean = false,
        override val focusable: Boolean = false, override val editable: Boolean = false, override val hint: String? = null, override val isPassword: Boolean = false,
        override val enabled: Boolean = true, val children: List<N> = emptyList(), val takes: Boolean = true, val does: (() -> Unit)? = null,
    ) : A11yNode {
        override val contentDescription = null
        override val viewId = null
        override val inputType = 0
        override val scrollable = false
        override val visible = true
        override var focused = false
        override val takesText get() = focused
        override val childCount get() = children.size
        var typed: String? = null
        override fun child(index: Int): A11yNode = children[index]
        override fun perform(action: NodeAction, text: String?): Boolean {
            if (action == NodeAction.SET_TEXT && focused) typed = text
            if (action == NodeAction.CLICK && takes) does?.invoke()
            return takes
        }
    }

    private class W(override val id: Int, override val root: N, override val box: Box? = Box(0, 0, 800, 600), override val system: Boolean = false) : A11yWindow {
        override val packageName = if (system) "com.example.keyboard" else "com.example.app"
        override val focused = !system
    }

    private var windows: List<W> = emptyList()
    private var entered = 0
    private val taps = ArrayList<Pair<Float, Float>>()
    private var takenOver = 0
    private val pane = PaneId("p1")

    private inner class Hosting(override val touches: Boolean) : AppPaneHosting {
        override fun embedded() = EmbeddedPanes.Available
        override fun window(pane: PaneId) = HostedWindow(1, 1, displayId = 7)
        override suspend fun enter(window: HostedWindow) = true.also { entered++ }
        override suspend fun tap(window: HostedWindow, x: Float, y: Float): Boolean {
            taps += x to y
            // The app sees a finger: whatever is there gets the focus and does what it does. It also says that it was clicked.
            fun at(node: N): N? = node.children.firstNotNullOfOrNull(::at) ?: node.takeIf { (it.focusable || it.does != null) && it.box?.contains(x to y) == true }
            at(windows.first { !it.system }.root)?.let {
                it.focused = true
                it.does?.invoke()
            }
            control.onEvent(A11yEvent("com.example.app", TouchSignal.CLICKED, 1))
            return true
        }
    }

    private var hosting: AppPaneHosting = Hosting(touches = true)
    private val control: AssistedAppControl by lazy {
        AssistedAppControl(
            host = {
                object : A11yHost {
                    override val seesOtherDisplays = true
                    override fun windows(displayId: Int) = windows
                    override fun displayOf(windowId: Int) = 7
                    override fun globalBack() = false
                    override fun restrictEventsTo(packages: Set<String>) = Unit
                }
            },
            optedIn = { true },
            grants = object : PermissionView {
                override fun controlGranted(packageName: String) = true
                override fun shareGranted(packageName: String) = true
            },
            paneApp = { PaneContent.App("com.example.app", HostingMode.EMBEDDED, "App") }, clock = Clock { 0 }, hosting = hosting, onTakeover = { takenOver++ },
        )
    }
    private val binding get() = PaneBinding(pane, 0, control.windowToken(pane)!!, "com.example.app")

    private fun screen(vararg nodes: N) = listOf(W(1, N(box = Box(0, 0, 800, 600), children = nodes.toList())))
    private fun button(says: String?, box: Box?, enabled: Boolean = true, does: (() -> Unit)? = null) = N("android.widget.Button", says, box, enabled = enabled, does = does)
    private fun AppScreen.the(label: String?): UiNode = nodes.single { it.label == label && it.role != "view" }
    private suspend fun look() = control.inspect(binding)!!
    private suspend fun click(node: UiNode) = control.act(binding, UiAction(UiActionKind.CLICK, node.id))

    @Test
    fun aSearchInAnAppThatOnlyKnowsTouchesIsOpenedTypedAndEntered() = runTest {
        val field = N("android.widget.EditText", box = Box(100, 0, 700, 60), focusable = true, editable = true, hint = "Search")
        val result = N(text = "Arcane", box = Box(100, 100, 300, 400), focusable = true)
        windows = screen(button("Home", Box(0, 0, 80, 80)), button("Search", Box(0, 100, 80, 180)) { windows = screen(field, result) }, button("Broken", Box(0, 200, 80, 280), enabled = false))
        val first = look()
        assertEquals(setOf(UiActionKind.CLICK), first.the("Search").actions)
        assertEquals("a switched-off one stays what it is", emptySet<UiActionKind>(), first.the("Broken").actions)
        assertEquals(ActOutcome.Done, click(first.the("Search")))
        assertEquals("the middle of it", 40f to 140f, taps.single())
        assertEquals("a tap of Autobahn's is no touch by the person", 0, takenOver)

        val into = look().nodes.single { it.role == "search_field" }
        assertEquals(setOf(UiActionKind.TYPE, UiActionKind.SUBMIT), into.actions)
        assertEquals(ActOutcome.Done, control.act(binding, UiAction(UiActionKind.TYPE, into.id, "Arcane")))
        assertEquals("it took the text once it had the focus", "Arcane", field.typed)
        assertEquals(ActOutcome.Done, control.act(binding, UiAction(UiActionKind.SUBMIT, look().nodes.single { it.role == "search_field" }.id)))
        assertEquals(1, entered)
        // As on a television: it can have the focus, and nothing says that it can be clicked.
        val series = look().nodes.single { it.label == "Arcane" }
        assertEquals(setOf(UiActionKind.CLICK), series.actions)
        assertEquals(ActOutcome.Done, click(series))
        assertEquals(200f to 250f, taps.last())
    }

    @Test
    fun aTapGoesWhereNothingLiesOverItAndNowhereElse() = runTest {
        val covered = button("Episode 2", Box(0, 0, 400, 200))
        val heart = button("Favorite", Box(150, 50, 250, 150))
        windows = screen(covered, heart, button("Below", Box(0, 500, 400, 580)), button("Off the screen", Box(900, 0, 990, 80)))
        click(look().the("Episode 2"))
        assertEquals("beside the heart in its middle", 100f to 100f, taps.single())
        windows = listOf(W(9, N(), Box(0, 400, 800, 600), system = true)) + windows
        assertTrue("the keyboard lies over it", click(look().the("Below")) is ActOutcome.Refused)
        assertTrue(click(look().the("Off the screen")) is ActOutcome.Refused)
        assertEquals(1, taps.size)
    }

    @Test
    fun aClickNothingComesOfIsTriedByTouchUnlessItCouldCountTwice() = runTest {
        fun clickable(says: String, takes: Boolean = true) = N("android.widget.Button", says, Box(0, 0, 100, 100), clickable = true, takes = takes)
        for ((node, tapped) in listOf(clickable("Library") to 1, clickable("Next") to 0, clickable("Send") to 0, clickable("Next", takes = false) to 1)) {
            windows = screen(node)
            taps.clear()
            assertEquals(ActOutcome.Done, click(look().the(node.text)))
            assertEquals(node.text, tapped, taps.size)
        }
    }

    @Test
    fun suchAButtonIsJudgedLikeAnyOtherAndWithoutANameNotTouchedBesideAPayment() = runTest {
        windows = screen(button("Send", Box(0, 0, 80, 80)), button("Delete", Box(0, 100, 80, 180)), button("Pay now", Box(0, 200, 80, 280)), button(null, Box(0, 300, 80, 380)))
        val seen = look()
        assertEquals(ConsequenceKind.SEND_MESSAGE, seen.the("Send").consequence)
        assertEquals(ConsequenceKind.DELETE_CONTENT, seen.the("Delete").consequence)
        assertEquals(SensitiveKind.PAYMENT, seen.the("Pay now").sensitive)
        assertTrue(click(seen.the("Pay now")) is ActOutcome.Refused)
        assertTrue("nobody knows what it does", click(seen.nodes.single { it.role == "button" && it.label == null }) is ActOutcome.Refused)
        assertEquals(emptyList<Pair<Float, Float>>(), taps)
    }

    @Test
    fun whereNoTouchCanBeSentNothingIsOffered() = runTest {
        hosting = Hosting(touches = false)
        windows = screen(button("Search", Box(0, 0, 80, 80)))
        val button = look().the("Search")
        assertFalse(UiActionKind.CLICK in button.actions)
        assertTrue(click(button) is ActOutcome.Refused)
        assertEquals(emptyList<Pair<Float, Float>>(), taps)
    }
}
