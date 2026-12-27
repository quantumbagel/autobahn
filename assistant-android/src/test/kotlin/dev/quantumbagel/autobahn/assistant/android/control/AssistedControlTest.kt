// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.control

import dev.quantumbagel.autobahn.assistant.android.ports.AppPaneHosting
import dev.quantumbagel.autobahn.assistant.android.ports.EmbeddedPanes
import dev.quantumbagel.autobahn.assistant.android.ports.HostedWindow
import dev.quantumbagel.autobahn.assistant.android.shownApp
import dev.quantumbagel.autobahn.assistant.dashboard.DashboardHost
import dev.quantumbagel.autobahn.assistant.gate.AppPermissions
import dev.quantumbagel.autobahn.assistant.gate.Grant
import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.port.ActOutcome
import dev.quantumbagel.autobahn.assistant.port.ControlAvailability
import dev.quantumbagel.autobahn.assistant.port.PaneBinding
import dev.quantumbagel.autobahn.assistant.port.SensitiveKind
import dev.quantumbagel.autobahn.assistant.port.UiAction
import dev.quantumbagel.autobahn.assistant.port.UiActionKind
import dev.quantumbagel.autobahn.assistant.select.SelectionContext
import dev.quantumbagel.autobahn.assistant.tool.Consequence
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.tool.PermissionView
import dev.quantumbagel.autobahn.assistant.tool.Resolved
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.ToolArgs
import dev.quantumbagel.autobahn.assistant.tool.ToolContext
import dev.quantumbagel.autobahn.assistant.tools.AppActionTool
import dev.quantumbagel.autobahn.assistant.tools.InAppActions
import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.edit.DriveState
import dev.quantumbagel.autobahn.core.edit.EditOp
import dev.quantumbagel.autobahn.core.edit.EditRequest
import dev.quantumbagel.autobahn.core.edit.EditResult
import dev.quantumbagel.autobahn.core.edit.EditSource
import dev.quantumbagel.autobahn.core.edit.ParkGate
import dev.quantumbagel.autobahn.core.edit.ScreenEditor
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.screen.Axis
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.LayoutNode
import dev.quantumbagel.autobahn.core.screen.Pane
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.ScreenLayout
import dev.quantumbagel.autobahn.core.store.InMemoryScreenStore
import dev.quantumbagel.autobahn.core.tile.TileRegistry
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistedControlTest {
    private class Node(
        override val className: String? = "android.widget.TextView",
        override var text: String? = null,
        override var contentDescription: String? = null,
        override var hint: String? = null,
        override val viewId: String? = null,
        override val isPassword: Boolean = false,
        override var inputType: Int = 0,
        override val clickable: Boolean = false,
        override val editable: Boolean = false,
        override var submittable: Boolean = false,
        override val scrollable: Boolean = false,
        override val item: Boolean = false,
        override val roleDescription: String? = null,
        override val checkable: Boolean = false,
        override val enabled: Boolean = true,
        override val visible: Boolean = true,
        val children: MutableList<Node> = ArrayList(),
        /** What the field makes of the text that is entered. */
        val takes: (String?) -> String? = { it },
        /** Not null: it reports its hint the way Android's own text fields do. */
        override var showsHint: Boolean? = null,
    ) : A11yNode {
        val performed = ArrayList<Pair<NodeAction, String?>>()
        override val childCount: Int get() = children.size

        override fun child(index: Int): A11yNode? = children.getOrNull(index)

        override fun perform(action: NodeAction, text: String?): Boolean {
            performed += action to text
            if (action == NodeAction.SET_TEXT) {
                this.text = takes(text)
                if (showsHint != null) {
                    showsHint = this.text.isNullOrEmpty()
                    if (showsHint == true) this.text = hint
                }
            }
            return true
        }
    }

    private class Window(
        override val id: Int,
        override val packageName: String?,
        override val root: A11yNode?,
        override val system: Boolean = false,
        override val focused: Boolean = false,
    ) : A11yWindow

    private class Host(var windows: List<A11yWindow>) : A11yHost {
        var backs = 0
        var restricted: Set<String>? = null

        /** Whether it was asked to report screen changes; null: never asked. */
        var following: Boolean? = null

        override fun followScreen(on: Boolean) {
            following = on
        }

        /** What Android lists on the displays of apps in windows. */
        val others = HashMap<Int, List<A11yWindow>>()
        override var seesOtherDisplays = true
        override var dialer: String? = null

        override fun windows(displayId: Int): List<A11yWindow>? = if (displayId == 0) windows else others[displayId]

        override fun displayOf(windowId: Int): Int? =
            if (windows.any { it.id == windowId }) 0 else others.entries.firstOrNull { e -> e.value.any { it.id == windowId } }?.key

        override fun globalBack(): Boolean {
            backs++
            return true
        }

        override fun restrictEventsTo(packages: Set<String>) {
            restricted = packages
        }
    }

    private val pkg = "org.example.music"
    private val pane = PaneId("p2")
    private var now = 0L
    private val search = Node(className = "android.widget.EditText", hint = "Search", editable = true, clickable = true)
    private val play = Node(className = "android.widget.Button", text = "Play", clickable = true)
    private val list = Node(className = "androidx.recyclerview.widget.RecyclerView", scrollable = true)
    private val password =
        Node(className = "android.widget.EditText", hint = "Password", editable = true, isPassword = true)
    private val card =
        Node(className = "android.widget.EditText", viewId = "org.example.music:id/card_number", editable = true)
    private val send = Node(className = "android.widget.Button", text = "Send", clickable = true)
    private val root = Node(
        className = "android.widget.FrameLayout",
        children = mutableListOf(search, play, list, Node(text = null), send)
    )
    private val host = Host(listOf(Window(7, pkg, root)))
    private val permissions = AppPermissions().apply { grant(pkg, Grant.CONTROL) }
    private var optedIn = true
    private val takeovers = ArrayList<String>()
    private var connected: A11yHost? = host
    private var shown = PaneContent.App(pkg, HostingMode.SHORTCUT)

    /** The app of the pane, running in its window: what `:windows` and Home know about it. */
    private var hosted: HostedWindow? = null

    /** The car's window shows the app in this one's stead. */
    private var elsewhere = false
    private val windowBacks = ArrayList<HostedWindow>()
    private val hosting = object : AppPaneHosting {
        override fun embedded() = EmbeddedPanes.Available
        override fun window(pane: PaneId) = hosted.takeUnless { elsewhere }
        override fun shownElsewhere(pane: PaneId) = elsewhere
        override fun back(window: HostedWindow) = windowBacks.add(window)
    }

    private val control = AssistedAppControl(
        host = { connected }, optedIn = { optedIn }, grants = permissions, paneApp = { if (it == pane) shown else null },
        clock = Clock { now }, hosting = hosting, onTakeover = { takeovers += it },
    )

    private fun touch(signal: TouchSignal = TouchSignal.CLICKED, app: String = pkg, window: Int? = null) =
        control.onEvent(A11yEvent(app, signal, window))

    /** The app runs in the pane's window, on display 31 with window 40, and nothing of it is on the phone. */
    private fun inWindow() {
        shown = PaneContent.App(pkg, HostingMode.EMBEDDED)
        hosted = HostedWindow(number = 5, generation = 3, displayId = 31)
        host.windows = listOf(Window(1, "dev.quantumbagel.autobahn", Node()))
        host.others[31] = listOf(Window(40, pkg, root))
    }

    private fun binding(): PaneBinding = PaneBinding(pane, 1, control.windowToken(pane)!!, pkg)

    @Test
    fun `availability names each missing step`() {
        assertTrue(control.availability(pkg) is ControlAvailability.Available)
        optedIn = false
        assertEquals(ControlAvailability.Unavailable(ControlReasons.OFF), control.availability(pkg))
        optedIn = true
        connected = null
        assertEquals(ControlAvailability.Unavailable(ControlReasons.SERVICE_NOT_ENABLED), control.availability(pkg))
        assertTrue(ControlReasons.SERVICE_NOT_ENABLED.contains("restricted settings"))
    }

    @Test
    fun `an app in a window is read and operated on that window's own display`() = runTest {
        inWindow()
        assertTrue(control.reach(pane, shown) is ControlAvailability.Available)
        assertEquals(3L, control.generation(pane))
        val b = binding()
        assertEquals("search_field", control.inspect(b)!!.nodes.first().role)
        assertEquals(ActOutcome.Done, control.act(b, UiAction(UiActionKind.TYPE, "0.0", "example band")))
        assertEquals(listOf(NodeAction.SET_TEXT to "example band"), search.performed)

        assertEquals(ActOutcome.Done, control.act(b, UiAction(UiActionKind.BACK)))
        assertEquals("Back goes to the window, never to the phone", listOf(hosted), windowBacks)
        assertEquals(0, host.backs)
    }

    @Test
    fun `an app the other display shows is not operated from here, and that is said at once`() = runTest {
        inWindow()
        val b = binding()
        control.inspect(b)
        elsewhere = true
        assertEquals(ControlAvailability.Unavailable(ControlReasons.WINDOW_ON_CAR), control.reach(pane, shown))
        assertNull(control.awaitWindow(pane))
        assertEquals("not waited for", 0L, testScheduler.currentTime)
        assertEquals(ActOutcome.Gone, control.act(b, UiAction(UiActionKind.CLICK, "0.1")))
        assertTrue(play.performed.isEmpty())
    }

    @Test
    fun `a run ends when its window runs another attempt or another display`() = runTest {
        inWindow()
        val b = binding()
        control.inspect(b)
        hosted = HostedWindow(number = 5, generation = 4, displayId = 31)
        assertEquals("the app was started again there", ActOutcome.Gone, control.act(b, UiAction(UiActionKind.CLICK, "0.1")))
        hosted = HostedWindow(number = 5, generation = 3, displayId = 32)
        host.others[32] = listOf(Window(40, pkg, root))
        assertNull(control.inspect(b))
        hosted = null
        assertNull("the window is closed", control.windowToken(pane))
        assertTrue(play.performed.isEmpty())
    }

    @Test
    fun `a display Android says nothing about is named, not guessed around`() {
        inWindow()
        host.others.clear()
        assertEquals(ControlAvailability.Unavailable(ControlReasons.WINDOW_NOT_REPORTED, passing = true), control.reach(pane, shown))
        assertNull(control.windowToken(pane))
        host.seesOtherDisplays = false
        assertEquals(ControlAvailability.Unavailable(ControlReasons.WINDOWS_NEED_ANDROID_11), control.reach(pane, shown))
        // The same app open on the phone itself is not the one in the window.
        host.windows = listOf(Window(7, pkg, root))
        assertNull(control.windowToken(pane))
        shown = PaneContent.App(pkg, HostingMode.SHORTCUT)
        assertTrue(control.reach(pane, shown) is ControlAvailability.Available)
        assertNotNull("one the window only links to is used on the phone", control.windowToken(pane))
    }

    @Test
    fun `in a window a system screen or a prompt over the app is left to the person`() = runTest {
        inWindow()
        val b = binding()
        host.others[31] = listOf(Window(41, "com.android.permissioncontroller", Node(text = "Allow?")), Window(40, pkg, root))
        assertEquals(SensitiveKind.SYSTEM_PERMISSION_DIALOG, control.inspect(b)!!.nodes.last().sensitive)
        assertTrue(control.act(b, UiAction(UiActionKind.BACK)) is ActOutcome.Refused)
        assertTrue(windowBacks.isEmpty())

        host.others[31] = listOf(Window(42, "com.android.settings", Node(text = "Reset")), Window(40, pkg, root))
        assertNull(control.inspect(b))
        assertEquals(ActOutcome.Gone, control.act(b, UiAction(UiActionKind.CLICK, "0.1")))
    }

    @Test
    fun `a touch in the same app on the phone does not take over the one in the window`() = runTest {
        inWindow()
        host.windows = listOf(Window(7, pkg, root))
        val b = binding()
        control.inspect(b)
        now = 5_000
        touch(window = 7)
        assertTrue(takeovers.isEmpty())
        assertNotNull(control.inspect(b))
        touch(window = 40)
        assertEquals(listOf(pkg), takeovers)
        assertNull(control.inspect(b))
    }

    @Test
    fun `the phone's own system bars do not keep Back from the app in front`() = runTest {
        host.windows = listOf(Window(2, "com.android.systemui", Node(), system = true), Window(7, pkg, root))
        assertEquals(ActOutcome.Done, control.act(binding(), UiAction(UiActionKind.BACK)))
        assertEquals(1, host.backs)
    }

    @Test
    fun `no grant means no window, no screen and no action`() = runTest {
        val b = binding()
        permissions.revoke(pkg, Grant.CONTROL)
        assertNull(control.windowToken(pane))
        assertNull(control.inspect(b))
        assertTrue(control.act(b, UiAction(UiActionKind.CLICK, "0.1")) is ActOutcome.Refused)
        assertTrue(play.performed.isEmpty())
    }

    @Test
    fun `a minimized window has no token until it is restored, and its grant is kept`() {
        val clock = Clock { 0 }
        val panes = listOf(
            Pane(pane, PaneContent.App(pkg, HostingMode.SHORTCUT)),
            Pane(PaneId("p1"), PaneContent.Tile("clock")),
        )
        val doc = ScreenDocument(
            layout = ScreenLayout(panes, LayoutNode.Split(Axis.ROW, panes.map { LayoutNode.Leaf(it.id) })),
        )
        val editor = ScreenEditor(
            InMemoryScreenStore(doc, clock), TileRegistry.builtIn(), clock, { DisplayProfiles.WIDE_CAR },
            ParkGate { DriveState.OFF_TRIP },
        )
        fun edit(id: String, op: EditOp) =
            assertTrue(editor.submit(EditRequest(id, EditSource.TOUCH, editor.live.revision, op)) is EditResult.Committed)

        val wired = AssistedAppControl({ host }, { true }, permissions, editor::shownApp, clock)
        val token = wired.windowToken(pane)
        assertNotNull(token)
        edit("min", EditOp.MinimizePane(pane))
        assertNull(wired.windowToken(pane))
        assertTrue(permissions.controlGranted(pkg))
        edit("back", EditOp.RestorePane(pane))
        assertEquals(token, wired.windowToken(pane))
    }

    @Test
    fun `inspect reads a compact tree with roles and actions`() = runTest {
        val screen = control.inspect(binding())!!
        assertEquals(pkg, screen.packageName)
        val byId = screen.nodes.associateBy { it.id }
        assertEquals("search_field", byId.getValue("0.0").role)
        assertEquals("Search", byId.getValue("0.0").label)
        assertEquals(setOf(UiActionKind.CLICK, UiActionKind.TYPE), byId.getValue("0.0").actions)
        assertEquals(setOf(UiActionKind.CLICK), byId.getValue("0.1").actions)
        assertEquals(setOf(UiActionKind.SCROLL_FORWARD, UiActionKind.SCROLL_BACKWARD), byId.getValue("0.2").actions)
        assertNull("an empty, inert node is left out", byId["0.3"])
        assertEquals(ConsequenceKind.SEND_MESSAGE, byId.getValue("0.4").consequence)
    }

    @Test
    fun `the tree is bounded`() = runTest {
        repeat(300) { root.children += Node(text = "Row $it", clickable = true) }
        val bounded = AssistedAppControl(
            { host },
            { true },
            permissions,
            { shown },
            Clock { 0 },
            bounds = AssistedBounds(maxNodes = 50, maxLabel = 3)
        )
        val screen = bounded.inspect(PaneBinding(pane, 1, bounded.windowToken(pane)!!, pkg))!!
        assertEquals(50, screen.nodes.size)
        assertTrue(screen.nodes.all { (it.label?.length ?: 0) <= 3 })
    }

    @Test
    fun `passwords, payment fields and permission prompts are flagged and never operated`() = runTest {
        root.children += password
        root.children += card
        root.children += Node(className = "android.widget.Button", text = "Pay now", clickable = true)
        val b = binding()
        val nodes = control.inspect(b)!!.nodes.associateBy { it.id }
        assertEquals(SensitiveKind.PASSWORD, nodes.getValue("0.5").sensitive)
        assertEquals(SensitiveKind.PAYMENT, nodes.getValue("0.6").sensitive)
        assertEquals(SensitiveKind.PAYMENT, nodes.getValue("0.7").sensitive)
        assertTrue(control.act(b, UiAction(UiActionKind.TYPE, "0.5", "hunter2")) is ActOutcome.Refused)
        assertTrue(password.performed.isEmpty())
        assertEquals(SensitiveKind.PASSWORD, AssistedAppControl.sensitivity(Node(inputType = 0x81)))

        host.windows =
            host.windows + Window(9, "com.google.android.permissioncontroller", Node(text = "Allow?"), system = false)
        val withPrompt = control.inspect(b)!!
        assertEquals(SensitiveKind.SYSTEM_PERMISSION_DIALOG, withPrompt.nodes.last().sensitive)
        assertTrue(control.act(b, UiAction(UiActionKind.CLICK, "0.1")) is ActOutcome.Refused)
        assertTrue(play.performed.isEmpty())
    }

    @Test
    fun `actions run on the inspected node and are refused when the screen changed`() = runTest {
        val b = binding()
        control.inspect(b)
        assertEquals(ActOutcome.Done, control.act(b, UiAction(UiActionKind.TYPE, "0.0", "example band")))
        assertEquals(listOf(NodeAction.SET_TEXT to "example band"), search.performed)
        assertEquals(ActOutcome.Done, control.act(b, UiAction(UiActionKind.SCROLL_FORWARD, "0.2")))
        assertTrue(control.act(b, UiAction(UiActionKind.CLICK, "0.2")) is ActOutcome.Refused)

        play.text = "Pause"
        assertTrue(
            "label changed since inspect",
            control.act(b, UiAction(UiActionKind.CLICK, "0.1")) is ActOutcome.Stale
        )
        assertTrue("never seen", control.act(b, UiAction(UiActionKind.CLICK, "0.9")) is ActOutcome.Refused)

        assertEquals(ActOutcome.Done, control.act(b, UiAction(UiActionKind.BACK)))
        assertEquals(1, host.backs)
        host.windows = listOf(Window(8, "org.example.other", Node()))
        assertEquals("the app is gone", ActOutcome.Gone, control.act(b, UiAction(UiActionKind.BACK)))
        assertNull(control.inspect(b))
    }

    @Test
    fun `a new activity and a dialog of the same app are followed`() = runTest {
        val b = binding()
        control.inspect(b)
        val results = Node(children = mutableListOf(Node(text = "Twenty One Pilots", clickable = true)))
        host.windows = listOf(Window(8, pkg, results))
        assertEquals("a control of the screen before is not looked for in the new one",
            ActOutcome.Stale, control.act(b, UiAction(UiActionKind.CLICK, "0.1")))
        assertEquals(listOf("Twenty One Pilots"), control.inspect(b)!!.nodes.map { it.label })
        assertEquals(ActOutcome.Done, control.act(b, UiAction(UiActionKind.CLICK, "0.0")))

        val dialog = Node(children = mutableListOf(Node(text = "Not now", clickable = true)))
        host.windows = listOf(Window(9, pkg, dialog, focused = true), Window(8, pkg, results))
        assertEquals("under a dialog with focus nothing can be used",
            listOf("Not now"), control.inspect(b)!!.nodes.map { it.label })
        assertEquals("the same run all along", b.windowToken, control.windowToken(pane))
    }

    @Test
    fun `a list of suggestions leaves the field under it in use`() = runTest {
        val b = binding()
        val suggestion = Node(text = "twenty one pilots", clickable = true)
        host.windows = listOf(
            Window(9, pkg, Node(children = mutableListOf(suggestion))), Window(7, pkg, root, focused = true),
        )
        val nodes = control.inspect(b)!!.nodes.associateBy { it.id }
        assertEquals("twenty one pilots", nodes.getValue("0.0").label)
        assertTrue(nodes.getValue("1:0.0").behind && !nodes.getValue("0.0").behind)
        assertEquals(ActOutcome.Done, control.act(b, UiAction(UiActionKind.TYPE, "1:0.0", "twenty")))
        assertEquals(listOf(NodeAction.SET_TEXT to "twenty"), search.performed)
        assertEquals(ActOutcome.Done, control.act(b, UiAction(UiActionKind.CLICK, "0.0")))
        assertEquals(1, suggestion.performed.size)
    }

    @Test
    fun `a control that only moved is used where it is, one of two alike is not`() = runTest {
        val b = binding()
        control.inspect(b)
        root.children.add(0, Node(text = "Offline"))
        assertEquals(ActOutcome.Done, control.act(b, UiAction(UiActionKind.CLICK, "0.1")))
        assertEquals(1, play.performed.size)

        val another = Node(className = "android.widget.Button", text = "Play", clickable = true)
        root.children += another
        assertEquals(ActOutcome.Stale, control.act(b, UiAction(UiActionKind.CLICK, "0.1")))
        assertEquals(1, play.performed.size)
        assertTrue(another.performed.isEmpty())
    }

    @Test
    fun `settling waits for the first change and then for a pause in them`() = runTest {
        val timed = timed()
        val b = PaneBinding(pane, 1, timed.windowToken(pane)!!, pkg)
        timed.inspect(b)
        timed.act(b, UiAction(UiActionKind.CLICK, "0.1"))
        val from = testScheduler.currentTime
        backgroundScope.launch {
            delay(600) // the app thinks about it, then draws in three goes
            repeat(3) {
                timed.onEvent(A11yEvent(pkg, null))
                delay(200)
            }
        }
        timed.settle(b)
        assertEquals("600 to the first, 400 to the last, 350 of quiet", 1_350L, testScheduler.currentTime - from)
    }

    @Test
    fun `settling is bounded when nothing changes and when it never stops`() = runTest {
        val timed = timed()
        val b = PaneBinding(pane, 1, timed.windowToken(pane)!!, pkg)
        timed.inspect(b)
        timed.act(b, UiAction(UiActionKind.CLICK, "0.1"))
        var from = testScheduler.currentTime
        timed.settle(b)
        assertEquals("1.2 s for a first change, and a short look after it", 1_550L, testScheduler.currentTime - from)

        timed.act(b, UiAction(UiActionKind.CLICK, "0.1"))
        val spinner = backgroundScope.launch {
            while (true) {
                delay(100)
                timed.onEvent(A11yEvent(pkg, null))
            }
        }
        from = testScheduler.currentTime
        timed.settle(b)
        spinner.cancel()
        assertEquals(4_000L, testScheduler.currentTime - from)
    }

    @Test
    fun `settling waits through the moment between two screens`() = runTest {
        val timed = timed()
        val b = PaneBinding(pane, 1, timed.windowToken(pane)!!, pkg)
        timed.inspect(b)
        timed.act(b, UiAction(UiActionKind.CLICK, "0.1"))
        host.windows = emptyList()
        backgroundScope.launch {
            delay(2_000)
            host.windows = listOf(Window(8, pkg, root))
        }
        timed.settle(b)
        assertNotNull(timed.inspect(b))
    }

    @Test
    fun `an app that was only just opened gets a moment to appear in its window`() = runTest {
        val timed = timed()
        inWindow()
        hosted = null
        backgroundScope.launch {
            delay(1_000)
            hosted = HostedWindow(number = 5, generation = 3, displayId = 31)
        }
        assertNotNull(timed.awaitWindow(pane))
        assertTrue(testScheduler.currentTime in 1_000..1_200)
        hosted = null
        assertNull(timed.awaitWindow(pane))
        assertTrue("and not for ever", testScheduler.currentTime <= 6_500)
    }

    private fun TestScope.timed() = AssistedAppControl(
        { host }, { true }, permissions, { shown }, Clock { testScheduler.currentTime }, hosting,
        onTakeover = { takeovers += it },
    )

    @Test
    fun `what an app does by itself is not the person's touch`() = runTest {
        val timed = timed()
        val b = PaneBinding(pane, 1, timed.windowToken(pane)!!, pkg)
        timed.inspect(b)
        testScheduler.advanceTimeBy(20_000)
        timed.onEvent(A11yEvent(pkg, TouchSignal.SCROLLED)) // a carousel moves on
        timed.onEvent(A11yEvent(pkg, null))
        assertTrue(takeovers.isEmpty())

        // A slow app reports Autobahn's own click late, while the screen still settles.
        timed.act(b, UiAction(UiActionKind.CLICK, "0.1"))
        backgroundScope.launch {
            repeat(8) {
                delay(300)
                timed.onEvent(A11yEvent(pkg, null))
            }
        }
        backgroundScope.launch {
            delay(1_500)
            timed.onEvent(A11yEvent(pkg, TouchSignal.CLICKED))
        }
        timed.settle(b)
        assertTrue(takeovers.isEmpty())
        assertNotNull(timed.inspect(b))

        timed.onEvent(A11yEvent(pkg, TouchSignal.CLICKED))
        assertEquals("a second click is somebody else's", listOf(pkg), takeovers)
    }

    @Test
    fun `the service reports screen changes only while an app is operated`() = runTest {
        val b = binding()
        assertNull(host.following)
        control.inspect(b)
        assertEquals(true, host.following)
        control.release(b)
        assertEquals(false, host.following)
        assertTrue(control.emptyFields(b).isEmpty())
        assertTrue(control.act(b, UiAction(UiActionKind.TYPE, "0.0", "stale")) is ActOutcome.Refused)
        assertTrue(search.performed.isEmpty())
    }

    @Test
    fun `Enter goes to a field that takes it`() = runTest {
        search.submittable = true
        val b = binding()
        assertTrue(UiActionKind.SUBMIT in control.inspect(b)!!.nodes.first().actions)
        assertEquals(ActOutcome.Done, control.act(b, UiAction(UiActionKind.SUBMIT, "0.0")))
        assertEquals(NodeAction.SUBMIT, search.performed.single().first)
        assertTrue(control.act(b, UiAction(UiActionKind.SUBMIT, "0.1")) is ActOutcome.Refused)
    }

    @Test
    fun `a search field only searches, by everything the app calls it`() {
        fun role(hint: String? = null, id: String? = null, says: String? = null, type: Int = 0, text: String? = null) =
            AssistedAppControl.role(
                Node(hint = hint, viewId = id?.let { "org.example:id/$it" }, contentDescription = says, inputType = type, text = text, editable = true),
            )
        for (hint in listOf("Search", "Search songs, artists and more", "Search messages", "Suchen", "Rechercher", "Buscar", "Cerca", "Zoeken")) {
            assertEquals(hint, "search_field", role(hint))
        }
        for (id in listOf("search_src_text", "etSearch", "searchbar", "openSearchField")) assertEquals(id, "search_field", role(id = id))
        assertEquals("search_field", role("What do you want to listen to?", id = "search_src_text"))
        assertEquals("typed words are not the field's name", "search_field", role("Search", text = "Search or send a message"))

        for (hint in listOf(
            "Search or send a message", "Send a message or search", "Search or start new chat", "Search, ask, chat",
            "Search or type URL", "Suchen oder Nachricht schreiben", "Rechercher ou envoyer un message",
            "Buscar o escribir a alguien", "Cerca o chiama", "Zoeken of bellen", "Research topic", "Message",
        )) assertEquals(hint, "text_field", role(hint))
        assertEquals("text_field", role("Search", id = "message_input"))
        assertEquals("text_field", role("Search", id = "searchOrMessageField"))
        assertEquals("text_field", role("Message", id = "search_src_text"))
        assertEquals("text_field", role("Search", says = "Send a message"))
        assertEquals("a short message, by its input type", "text_field", role("Search", type = 0x41))
        assertEquals("text_field", role(text = "Search"))
    }

    @Test
    fun `Enter is asked about in a field that also sends, and entries over it are no suggestions`() = runTest {
        fun field() = Node(hint = "Search or send a message", editable = true, submittable = true)
        screen(field())
        assertEquals(
            ConsequenceKind.SUBMIT_IN_APP,
            InAppActions.classify(UiActionKind.SUBMIT, read().getValue("0.0"), null, "search for Sam"),
        )
        val entries = Node(scrollable = true, children = mutableListOf(group(text("Sam"), clickable = true, item = true)))
        host.windows = listOf(Window(9, pkg, entries), Window(7, pkg, group(field())))
        assertEquals("menu_item", read().getValue("0.0").role)
    }

    private suspend fun shownAfter(entered: String, field: Node): String? {
        screen(field)
        val b = binding()
        control.inspect(b)
        assertEquals(ActOutcome.Done, control.act(b, UiAction(UiActionKind.TYPE, "0.0", entered)))
        return control.inspect(b)!!.nodes.single { it.id == "0.0" }.label.also { control.release(b) }
    }

    @Test
    fun `a field is listed with the text it took, and never with a name that only reads like it`() = runTest {
        fun field(says: String? = null, takes: (String?) -> String?) =
            Node(hint = "Search", contentDescription = says, editable = true, takes = takes)
        val long = "lumen drift ".repeat(15).trim()
        assertEquals("all of it, however long", long, shownAfter(long, field { it }))
        assertEquals("changed where a label is cut off", long.take(100), shownAfter(long, field { "$it live" }))


        assertEquals("Search", shownAfter("lumen drift", field { null }))
        assertNull("empty, with a hint", shownAfter("Search", field { null }))
        assertNull("Android gives an empty field's hint as its text", shownAfter("Search", field { "Search" }))
        assertNull("empty, with a description", shownAfter("Find", field(says = "Find") { null }))
        assertEquals("Find", shownAfter("Find", field(says = "Find") { it }))
    }

    /** What `app_action` makes of typing [words] into the first of [fields], over the real port and without a shared screen. */
    private suspend fun typed(words: String, vararg fields: Node): ResultStatus {
        screen(*fields)
        val clock = Clock { 0 }
        val doc = ScreenDocument(layout = ScreenLayout(listOf(Pane(pane, shown)), LayoutNode.Leaf(pane)))
        val editor = ScreenEditor(
            InMemoryScreenStore(doc, clock), TileRegistry.builtIn(), clock, { DisplayProfiles.WIDE_CAR },
            ParkGate { DriveState.OFF_TRIP },
        )
        val port = AssistedAppControl({ host }, { true }, permissions, editor::shownApp, clock)
        val tool = AppActionTool(port, DashboardHost(editor, TileRegistry.builtIn(), { DisplayProfiles.WIDE_CAR }), clock)
        val ctx = object : ToolContext {
            override val callId = "c1"
            override val requestId = "q1"
            override val nowMs = 0L
            override val userText = words
            override val selection = SelectionContext()
            override val permissions: PermissionView = this@AssistedControlTest.permissions
            override fun newResultId() = "r1"
            override fun isCurrent() = true
            override suspend fun confirm(consequence: Consequence): Boolean = error("not asked about: $consequence")
        }
        val looked = tool.execute(ToolArgs(obj("op" to "inspect", "pane" to pane.value), mapOf("pane" to Resolved.Pane(pane))), ctx)
        assertEquals(looked.message, ResultStatus.OK, looked.status)
        val result = tool.execute(ToolArgs(obj("op" to "act", "node" to "0.0", "action" to "type", "text" to words)), ctx)
        assertEquals(listOf(NodeAction.SET_TEXT to words), fields.first().performed)
        assertTrue(result.items.none { "label" in it.fields })
        return result.status
    }

    @Test
    fun `typing the very words of the hint is seen to work only where Android tells the two apart`() = runTest {
        fun field(text: String?, showsHint: Boolean?, takes: (String?) -> String? = { it }) =
            Node(hint = "Search", text = text, editable = true, takes = takes, showsHint = showsHint)
        assertEquals("it was empty and took it", ResultStatus.OK, typed("Search", field("Search", true)))
        assertEquals("beside another empty one", ResultStatus.OK, typed("Search", field("Search", true), field("Search", true)))
        assertEquals("in place of other text", ResultStatus.OK, typed("Search", field("lumen", false)))

        assertEquals("it stayed empty", ResultStatus.PARTIAL, typed("Search", field("Search", true) { null }))
        assertEquals("it was emptied", ResultStatus.PARTIAL, typed("Search", field("lumen", false) { null }))
        assertEquals("it had the text already", ResultStatus.PARTIAL, typed("Search", field("Search", false)))
        assertEquals("the host can't tell", ResultStatus.PARTIAL, typed("Search", field("Search", null)))
        assertEquals("nor here", ResultStatus.PARTIAL, typed("Search", field(null, null)))
        assertEquals("other words need no telling apart", ResultStatus.OK, typed("lumen", field("Search", null)))
    }

    @Test
    fun `a hint that is only shown as text still names the field`() {
        fun field(text: String, showsHint: Boolean?) =
            Node(viewId = "org.example:id/search_box", text = text, editable = true, showsHint = showsHint)
        assertEquals("text_field", AssistedAppControl.role(field("Search or send a message", true)))
        assertEquals("search_field", AssistedAppControl.role(field("Search or send a message", false)))
        assertEquals(SensitiveKind.PAYMENT, AssistedAppControl.sensitivity(field("Card number", true)))
        assertNull(AssistedAppControl.sensitivity(field("Card number", false)))
    }

    @Test
    fun `Enter never goes to a field that became another one under the same words`() = runTest {
        val long = "lumen drift ".repeat(15).trim()
        fun field(text: String = long) = Node(hint = "Search", text = text, editable = true, submittable = true, showsHint = false)
        val changes = mapOf<String, (Node) -> Unit>(
            "hint" to { it.hint = "Search or send a message" },
            "description" to { it.contentDescription = "Send a message" },
            "input type" to { it.inputType = 0x41 },
            "the end of a long text" to { it.text = "$long live" },
            "now only a hint" to { it.showsHint = true },
        )
        for ((what, change) in changes) {
            val field = field()
            screen(field)
            val b = binding()
            assertEquals(what, "search_field", control.inspect(b)!!.nodes.single { it.id == "0.0" }.role)
            change(field)
            assertEquals(what, ActOutcome.Stale, control.act(b, UiAction(UiActionKind.SUBMIT, "0.0")))
            assertEquals(what, ActOutcome.Stale, control.act(b, UiAction(UiActionKind.TYPE, "0.0", "lumen")))
            assertTrue(what, field.performed.isEmpty())
        }

        val searching = field()
        val message = field().apply { hint = "Search or send a message" }
        screen(searching)
        val b = binding()
        control.inspect(b)
        screen(message, searching)
        assertEquals(ActOutcome.Done, control.act(b, UiAction(UiActionKind.SUBMIT, "0.0")))
        assertEquals("the one that moved", listOf<Pair<NodeAction, String?>>(NodeAction.SUBMIT to null), searching.performed)
        assertTrue("not the one in its place", message.performed.isEmpty())
    }

    @Test
    fun `a text that is too long is refused whole, not cut off`() = runTest {
        val field = Node(hint = "Search", editable = true)
        screen(field)
        val b = binding()
        control.inspect(b)
        assertTrue(control.act(b, UiAction(UiActionKind.TYPE, "0.0", "x".repeat(501))) is ActOutcome.Refused)
        assertTrue(field.performed.isEmpty())
        val longest = "x".repeat(500)
        assertEquals(ActOutcome.Done, control.act(b, UiAction(UiActionKind.TYPE, "0.0", longest)))
        assertEquals(longest, control.inspect(b)!!.nodes.single { it.id == "0.0" }.label)
    }

    @Test
    fun `a long text in a field is listed the same until the run ends, so Enter alone changes nothing`() = runTest {
        val long = "lumen drift ".repeat(15).trim()
        screen(Node(hint = "Search", editable = true, submittable = true))
        val b = binding()
        control.inspect(b)
        control.act(b, UiAction(UiActionKind.TYPE, "0.0", long))
        val typed = control.inspect(b)
        assertEquals(ActOutcome.Done, control.act(b, UiAction(UiActionKind.SUBMIT, "0.0")))
        assertEquals(typed, control.inspect(b))
        control.release(b)
        assertEquals(long.take(100), control.inspect(b)!!.nodes.single { it.id == "0.0" }.label)
    }

    @Test
    fun `payment is a payment field or a button that pays, not a word on the screen`() {
        fun kind(node: Node) = AssistedAppControl.sensitivity(node)
        fun button(text: String) = Node(text = text, clickable = true)
        fun field(hint: String? = null, id: String? = null, text: String? = null) =
            Node(hint = hint, viewId = id, text = text, editable = true)

        for (label in listOf("Pay", "Pay now", "Pay $12.99", "Pay 12,99 €", "Pay with Example Wallet", "Place order",
            "Place your order", "Confirm purchase", "Complete payment", "Jetzt kaufen", "Payer", "Pagar")) {
            assertEquals(label, SensitiveKind.PAYMENT, kind(button(label)))
        }
        for (hint in listOf("Card number", "CVV", "Expiration date", "IBAN", "Name on card", "Kartennummer", "Número de tarjeta",
            "Numéro de carte", "Número do cartão", "Numero della carta")) {
            assertEquals(hint, SensitiveKind.PAYMENT, kind(field(hint = hint)))
        }
        assertEquals(SensitiveKind.PAYMENT, kind(field(id = "org.example:id/card_cvc")))

        // Music, video and shop apps show these everywhere. Pressing one is asked about, seeing one stops nothing.
        for (label in listOf("Subscribe", "Upgrade to Premium", "Buy now", "Checkout", "Purchases", "Pay Me My Money Down",
            "Payphone", "Expired", "Credit card offers")) {
            assertNull(label, kind(button(label)))
            assertNull(label, kind(Node(text = label)))
        }
        assertNull("typed words are not the field's name", kind(field(hint = "Search", text = "credit card")))
        assertNull(AssistedAppControl.consequence(Node(text = "Call Me Maybe", clickable = true, editable = true)))
    }

    private fun text(value: String) = Node(text = value)
    private fun group(vararg children: Node, clickable: Boolean = false, item: Boolean = false, id: String? = null) =
        Node(className = "android.view.ViewGroup", viewId = id, clickable = clickable, item = item, children = children.toMutableList())

    private fun screen(vararg children: Node) {
        host.windows = listOf(Window(7, pkg, group(*children)))
    }

    private suspend fun read() = control.inspect(binding())!!.nodes.filter { it.actions.isNotEmpty() }.associateBy { it.id }

    @Test
    fun `an entry of a list is a row named by what it shows, a button in it stays a button`() = runTest {
        val more = Node(contentDescription = "More options", clickable = true)
        screen(
            Node(
                className = "androidx.recyclerview.widget.RecyclerView", scrollable = true,
                children = mutableListOf(
                    group(text("Stressed Out"), text("Twenty One Pilots"), more, clickable = true, item = true),
                    // The entry itself takes no press; the part of it that does carries the text.
                    group(Node(contentDescription = "Like", clickable = true), group(text("Ride"), text("Twenty One Pilots"), clickable = true), item = true),
                ),
            ),
        )
        val nodes = read()
        assertEquals("row", nodes.getValue("0.0.0").role)
        assertEquals("Stressed Out \u00b7 Twenty One Pilots", nodes.getValue("0.0.0").label)
        assertEquals("button", nodes.getValue("0.0.0.2").role)
        assertEquals("button", nodes.getValue("0.0.1.0").role)
        assertEquals("row", nodes.getValue("0.0.1.1").role)
        for (id in listOf("0.0.0", "0.0.0.2", "0.0.1.1")) {
            assertNull(id, InAppActions.classify(UiActionKind.CLICK, nodes.getValue(id), null, "find Twenty One Pilots"))
        }
        assertNotNull("a heart is not", InAppActions.classify(UiActionKind.CLICK, nodes.getValue("0.0.1.0"), null, ""))
    }

    @Test
    fun `tabs, the search and switches are known by what the platform says`() = runTest {
        screen(
            Node(className = "android.widget.FrameLayout", contentDescription = "Radio", roleDescription = "Tab", clickable = true, item = true),
            Node(className = "com.google.android.material.tabs.TabLayout\$TabView", contentDescription = "Charts", clickable = true),
            Node(className = "android.widget.ImageButton", viewId = "org.example.music:id/search_button", contentDescription = "Rechercher", clickable = true),
            group(text("Equalizer"), Node(className = "android.widget.Switch", checkable = true), clickable = true, item = true),
        )
        val nodes = read()
        assertEquals(listOf("tab", "tab", "search", "switch"), nodes.values.map { it.role })
        val asked = nodes.values.map { InAppActions.classify(UiActionKind.CLICK, it, null, "") }
        assertEquals(listOf(null, null, null, ConsequenceKind.UNCLASSIFIED_APP_ACTION), asked)
    }

    @Test
    fun `the entries of a menu do things and are no rows, suggestions under a search are`() = runTest {
        fun entries() = Node(
            className = "android.widget.ListView", scrollable = true,
            children = mutableListOf(group(text("Hide this artist"), clickable = true, item = true)),
        )
        host.windows = listOf(Window(9, pkg, entries(), focused = true), Window(7, pkg, root))
        assertEquals("menu_item", read().getValue("0.0").role)
        // No focus is named on a window's display while something else is in front: the search under it tells.
        host.windows = listOf(Window(9, pkg, entries()), Window(7, pkg, root))
        assertEquals("row", read().getValue("0.0").role)
        host.windows = listOf(Window(9, pkg, entries()), Window(7, pkg, group(text("Album"))))
        assertEquals("menu_item", read().getValue("0.0").role)
    }

    @Test
    fun `a tap in the calling app's lists can place a call`() = runTest {
        screen(Node(scrollable = true, children = mutableListOf(group(text("Sam"), text("Mobile"), clickable = true, item = true))))
        assertNull(read().getValue("0.0.0").consequence)
        host.dialer = pkg
        assertEquals(ConsequenceKind.PLACE_CALL, read().getValue("0.0.0").consequence)
    }

    @Test
    fun `a button that pays is known by the text inside it`() = runTest {
        screen(group(text("Pay \$12.99"), clickable = true), group(text("Delete"), clickable = true))
        val nodes = control.inspect(binding())!!.nodes.associateBy { it.id }
        assertEquals(SensitiveKind.PAYMENT, nodes.getValue("0.0").sensitive)
        assertEquals(ConsequenceKind.DELETE_CONTENT, nodes.getValue("0.1").consequence)
        assertTrue(control.act(binding(), UiAction(UiActionKind.CLICK, "0.0")) is ActOutcome.Refused)
    }

    @Test
    fun `a short message from the system over a window changes nothing`() = runTest {
        inWindow()
        val b = binding()
        host.others[31] = listOf(Window(50, "com.android.systemui", Node(text = "Saved")), Window(40, pkg, root))
        assertNotNull(control.inspect(b))
    }

    @Test
    fun `a touch by the person stops the run at once and own actions do not`() = runTest {
        val b = binding()
        control.inspect(b)
        now = 1_000
        control.act(b, UiAction(UiActionKind.CLICK, "0.4"))
        now = 1_400
        touch()
        assertTrue("caused by Autobahn's own click", takeovers.isEmpty())
        assertNotNull(control.inspect(b))

        now = 5_000
        touch(TouchSignal.TOUCH_STARTED)
        assertEquals(listOf(pkg), takeovers)
        assertEquals(TouchSignal.TOUCH_STARTED, control.lastSignal)
        assertNull("the old token is dead", control.inspect(b))
        assertEquals(ActOutcome.Gone, control.act(b, UiAction(UiActionKind.CLICK, "0.1")))

        touch(app = "org.example.other")
        assertEquals("apps without a grant are ignored", 1, takeovers.size)
        touch()
        assertEquals("no run inspected the new window, nothing to stop", 1, takeovers.size)
    }

    @Test
    fun `the port classifies clickable controls with the shared vocabulary, not one exact word list`() {
        fun c(text: String?, desc: String? = null, clickable: Boolean = true) =
            AssistedAppControl.consequence(Node(text = text, contentDescription = desc, clickable = clickable))
        assertEquals(ConsequenceKind.PLACE_CALL, c("Call Alex"))
        assertEquals(ConsequenceKind.DELETE_CONTENT, c("Delete"))
        assertEquals(ConsequenceKind.START_NAVIGATION, c("Navigate"))
        assertEquals(ConsequenceKind.SEND_MESSAGE, c(null, desc = "Send SMS"))
        assertEquals(ConsequenceKind.SPEND_MONEY, c("Place order"))
        assertEquals(ConsequenceKind.SUBMIT_IN_APP, c("Confirm"))
        assertEquals(null, c("Library"))
        assertEquals("not clickable, nothing to run", null, c("Delete", clickable = false))
    }

    @Test
    fun `events are limited to granted packages`() {
        control.watchedPackages(setOf(pkg))
        assertEquals(setOf(pkg), host.restricted)
    }
}
