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
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the assistant is told about an app's screen, from trees as Chrome, Amazon Music, Google Maps and a chat report them
 * (tablet, Android 17, 2026-12-30), and what it can do with one.
 */
class AssistedAppControlTest {
    private class N(
        override val className: String? = "android.view.View", override val text: String? = null, override val contentDescription: String? = null,
        override val hint: String? = null, id: String? = null, override val clickable: Boolean = false, override val editable: Boolean = false,
        override val submittable: Boolean = false, override val scrollable: Boolean = false, override val item: Boolean = false, override val webRole: String? = null,
        override val checkable: Boolean = false, override var checked: Boolean = false, override val heading: Boolean = false, override val isPassword: Boolean = false,
        override val inputType: Int = 0, override val busy: Boolean = false, val onClick: (() -> Unit)? = null, val children: List<N> = emptyList(),
    ) : A11yNode {
        override val viewId = id?.let { "app:id/$it" }
        override val enabled = true
        override val visible = true
        override val childCount get() = children.size
        var typed: String? = null
        override fun child(index: Int): A11yNode = children[index]
        override fun perform(action: NodeAction, text: String?): Boolean {
            if (action == NodeAction.CLICK) onClick?.invoke()
            if (action == NodeAction.SET_TEXT) typed = text
            return true
        }
    }

    private fun button(says: String? = null, id: String? = null, onClick: (() -> Unit)? = null, vararg inside: N) =
        N("android.widget.Button", contentDescription = says, id = id, clickable = true, onClick = onClick, children = inside.toList())

    private fun text(says: String, id: String? = null, heading: Boolean = false) = N("android.widget.TextView", text = says, id = id, heading = heading)
    private fun group(vararg nodes: N, scrollable: Boolean = false) = N("android.view.ViewGroup", scrollable = scrollable, children = nodes.toList())

    private var windows: List<N> = emptyList()
    private val pane = PaneId("p1")
    private val control = AssistedAppControl(
        host = {
            object : A11yHost {
                override val seesOtherDisplays = true
                override fun windows(displayId: Int) = windows.mapIndexed { i, root ->
                    object : A11yWindow {
                        override val id = root.hashCode()
                        override val packageName = "com.example.app"
                        override val system = false
                        override val focused = i == 0
                        override val root = root
                    }
                }

                override fun displayOf(windowId: Int) = window?.displayId ?: 0
                override fun globalBack() = true
                override fun restrictEventsTo(packages: Set<String>) = Unit
            }
        },
        optedIn = { true },
        grants = object : PermissionView {
            override fun controlGranted(packageName: String) = true
            override fun shareGranted(packageName: String) = true
        },
        paneApp = { PaneContent.App("com.example.app", if (window == null) HostingMode.entries.first { it != HostingMode.EMBEDDED } else HostingMode.EMBEDDED, "App") },
        clock = Clock { 0 }, language = { "en" },
        hosting = object : AppPaneHosting {
            override fun embedded() = EmbeddedPanes.Available
            override fun window(pane: PaneId) = window
            override fun back(window: HostedWindow) = true
        },
        onTakeover = { takenOver++ },
    )
    private var window: HostedWindow? = null
    private var takenOver = 0
    private val binding get() = PaneBinding(pane, 0, control.windowToken(pane)!!, "com.example.app")

    private fun look(vararg roots: N, find: String? = null, check: suspend TestScope.(AppScreen) -> Unit) = runTest {
        windows = roots.toList()
        check(control.inspect(binding, find)!!)
    }

    private fun AppScreen.the(label: String): UiNode = nodes.single { it.label == label }

    @Test
    fun aLongPageKeepsTheBrowsersOwnBarSaysWhatIsMissingAndFindsIt() {
        val links = (1..200).map { N(contentDescription = "Story $it", clickable = true, webRole = "link", children = listOf(text("Story $it"))) }
        val page = N("android.webkit.WebView", webRole = "rootWebArea", scrollable = true, children = links)
        val bar = N("android.widget.EditText", text = "wikipedia.org", hint = "Search Google or type URL", id = "url_bar", clickable = true, editable = true)
        look(group(page, button("Go back", "back_button"), bar)) { screen ->
            assertEquals(120, screen.nodes.size)
            assertEquals("the page itself, the bar and a button, and each link once", 203 - 120, screen.left)
            assertEquals("address_field", screen.the("wikipedia.org").role)
            assertTrue(screen.nodes.any { it.label == "Go back" })
            assertEquals("link", screen.the("Story 1").role)
            val found = control.inspect(binding, "story 187")!!
            assertTrue(found.nodes.any { it.label == "Story 187" })
            assertEquals("what was found can be used", ActOutcome.Done, control.act(binding, UiAction(UiActionKind.CLICK, found.the("Story 187").id)))
        }
    }

    @Test
    fun anAddressBarIsPressedFirstSoThatItTakesEnter() {
        val open = N("android.widget.EditText", text = "Search Google or type URL", hint = "Search Google or type URL", id = "url_bar", clickable = true, editable = true, submittable = true)
        val closed = N(
            "android.widget.EditText", text = "example.com", hint = "Search Google or type URL", id = "url_bar", clickable = true, editable = true,
            onClick = { windows = listOf(group(open, button("Clear"))) },
        )
        look(group(text("Example"), closed)) { screen ->
            assertEquals(ActOutcome.Done, control.act(binding, UiAction(UiActionKind.TYPE, screen.the("example.com").id, "nytimes.com")))
            assertEquals("nytimes.com" to null, open.typed to closed.typed)
        }
    }

    @Test
    fun onlyWhatAFingerDoesCountsAsTheirTouchAndInAWindowAutobahnSeesThatItself() {
        fun page() = group(text("Example"), button("More"))
        for ((where, counts) in listOf(null to 1, HostedWindow(1, 1, displayId = 7) to 0)) {
            window = where
            takenOver = 0
            look(page()) {
                // Chrome does this as it starts: it writes the address of the page into its bar.
                for (own in listOf(TouchSignal.TEXT_CHANGED, TouchSignal.SCROLLED, null)) control.onEvent(A11yEvent("com.example.app", own, 1))
                assertEquals(0, takenOver)
                control.onEvent(A11yEvent("com.example.app", TouchSignal.CLICKED, 1))
                assertEquals(counts, takenOver)
            }
        }
    }

    @Test
    fun aDialogsButtonKnowsWhatItIsAboutAndAnAppsMessageIsToldAsOne() {
        val gone = group(
            group(button("Close", "close_button"), text("Playlist isn't available", "title"), text("This playlist is private.", "message"), button("OK", "button1"), scrollable = true),
        )
        look(gone) { screen ->
            assertTrue(screen.notice)
            assertEquals("Playlist isn't available This playlist is private.", screen.the("OK").around)
            assertNull(screen.the("OK").consequence)
        }
        val photos = group(text("Photos", heading = true), button("IMG 1"))
        look(group(text("Delete 14 photos?"), group(button("Cancel"), button("OK"))), photos) { screen ->
            assertEquals(ConsequenceKind.DELETE_CONTENT, screen.the("OK").consequence)
            assertNull(screen.the("Cancel").consequence)
        }
    }

    @Test
    fun stateIsSeenAndWhatIsSecretIsNot() {
        val shuffle = N("android.widget.Switch", contentDescription = "Shuffle", clickable = true, checkable = true)
        val password = N("android.widget.EditText", text = "hunter2", hint = "Password", editable = true, isPassword = true)
        val card = N("android.widget.EditText", text = "4111 1111 1111 1111", hint = "Card number", editable = true)
        look(group(shuffle, password, card, button("Pay"), text("Player", heading = true), N("android.widget.ProgressBar", busy = true))) { screen ->
            assertEquals(false, screen.the("Shuffle").on)
            assertEquals("Player" to true, screen.title to screen.loading)
            val secret = screen.nodes.filter { it.sensitive != null }
            assertEquals(listOf("Password", "Card number", "Pay"), secret.map { it.label })
            assertEquals(listOf(SensitiveKind.PASSWORD, SensitiveKind.PAYMENT, SensitiveKind.PAYMENT), secret.map { it.sensitive })
            assertTrue("nothing to do with any of them", secret.all { it.actions.isEmpty() })
            assertFalse(screen.nodes.any { n -> listOfNotNull(n.label, n.name, n.around, n.value).any { "hunter2" in it || "4111" in it } })
            shuffle.checked = true
            assertTrue("so a step that worked can be told from one that didn't", control.inspect(binding)!!.the("Shuffle").on!! && control.inspect(binding) != screen)
        }
    }

    @Test
    fun aChatIsKnownByItsFieldAndAButtonWithoutWordsByItsNameInTheCode() {
        val field = N("android.widget.EditText", text = "Message", hint = "Message", id = "chat_input", editable = true, submittable = true, inputType = 0x41)
        val compose = N(clickable = true, children = listOf(N(contentDescription = "Directions")))
        look(group(field, button(id = "btn_send"), N("android.widget.ImageView", id = "iv_7", clickable = true), compose)) { screen ->
            assertEquals("message_field", screen.the("Message").role)
            assertEquals(listOf("send", null), screen.nodes.filter { it.label == null && it.actions.isNotEmpty() }.map { it.name })
            assertEquals(ConsequenceKind.SEND_MESSAGE, screen.nodes.single { it.name == "send" }.consequence)
            assertEquals("named by what is in it, which isn't listed again", 1, screen.nodes.count { it.label == "Directions" })
        }
    }
}
