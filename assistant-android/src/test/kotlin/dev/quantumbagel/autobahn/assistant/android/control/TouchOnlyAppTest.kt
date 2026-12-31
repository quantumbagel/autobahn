// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.control

import dev.quantumbagel.autobahn.assistant.android.ports.AppPaneHosting
import dev.quantumbagel.autobahn.assistant.android.ports.EmbeddedPanes
import dev.quantumbagel.autobahn.assistant.android.ports.HostedWindow
import dev.quantumbagel.autobahn.assistant.android.ports.WindowPicture
import dev.quantumbagel.autobahn.assistant.port.ActOutcome
import dev.quantumbagel.autobahn.assistant.port.AppScreen
import dev.quantumbagel.autobahn.assistant.port.ControlAvailability
import dev.quantumbagel.autobahn.assistant.port.PaneBinding
import dev.quantumbagel.autobahn.assistant.port.Picture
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
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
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
        override var span: Span? = null
        override fun child(index: Int): A11yNode = children[index]
        override fun perform(action: NodeAction, text: String?): Boolean {
            if (action == NodeAction.SET_TEXT && focused) typed = text
            if (action == NodeAction.CLICK && takes) does?.invoke()
            if (action == NodeAction.SET_PROGRESS) span = span?.copy(now = text!!.toFloat())
            return takes
        }
    }

    private class W(override val id: Int, override val root: N, override val box: Box? = Box(0, 0, 800, 600), override val system: Boolean = false, asks: Boolean = false) : A11yWindow {
        override val packageName = if (asks) "com.google.android.permissioncontroller" else if (system) "com.example.keyboard" else "com.example.app"
        override val focused = !system
    }

    private var windows: List<W> = emptyList()
    private var listed = true
    private var entered = 0
    private var taken: Picture? = null
    private var whileTaken: () -> Unit = {}
    private val taps = ArrayList<Pair<Float, Float>>()
    private var takenOver = 0
    private val pane = PaneId("p1")

    private val searched = ArrayList<String>()
    private val held = ArrayList<Pair<Pair<Float, Float>, Pair<Float, Float>?>>()

    private inner class Hosting(override val touches: Boolean) : AppPaneHosting {
        override suspend fun search(window: HostedWindow, words: String) = searched.add(words)
        override suspend fun hold(window: HostedWindow, at: Pair<Float, Float>, to: Pair<Float, Float>?) = held.add(at to to)
        override fun embedded() = EmbeddedPanes.Available
        override fun window(pane: PaneId) = HostedWindow(1, 1, displayId = 7)
        override suspend fun enter(window: HostedWindow) = true.also { entered++ }
        override suspend fun picture(window: HostedWindow) = WindowPicture(Picture(ByteArray(1), 100, 50, ByteArray(1)), 1_600, 900).also { taken = it.picture; whileTaken() }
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
                    override fun windows(displayId: Int) = windows.takeIf { listed }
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
        val result = N(text = "Skylark", box = Box(100, 100, 300, 400), focusable = true)
        windows = screen(button("Home", Box(0, 0, 80, 80)), button("Search", Box(0, 100, 80, 180)) { windows = screen(field, result) }, button("Broken", Box(0, 200, 80, 280), enabled = false))
        val first = look()
        assertEquals(setOf(UiActionKind.CLICK), first.the("Search").actions)
        assertEquals("a switched-off one stays what it is", emptySet<UiActionKind>(), first.the("Broken").actions)
        assertEquals(ActOutcome.Done, click(first.the("Search")))
        assertEquals("the middle of it", 40f to 140f, taps.single())
        assertEquals("a tap of Autobahn's is no touch by the person", 0, takenOver)

        val into = look().nodes.single { it.role == "search_field" }
        assertEquals(setOf(UiActionKind.TYPE, UiActionKind.SUBMIT), into.actions)
        assertEquals(ActOutcome.Done, control.act(binding, UiAction(UiActionKind.TYPE, into.id, "Skylark")))
        assertEquals("it took the text once it had the focus", "Skylark", field.typed)
        assertEquals(ActOutcome.Done, control.act(binding, UiAction(UiActionKind.SUBMIT, look().nodes.single { it.role == "search_field" }.id)))
        assertEquals(1, entered)
        // As on a television: it can have the focus, and nothing says that it can be clicked.
        val series = look().nodes.single { it.label == "Skylark" }
        assertEquals(setOf(UiActionKind.CLICK), series.actions)
        assertEquals(ActOutcome.Done, click(series))
        assertEquals(200f to 250f, taps.last())
    }

    /** A video app asked for the microphone, and the assistant waited for its window and said that it hadn't come up. */
    @Test
    fun anAppThatAsksForAPermissionIsSaidToAskAtOnce() = runTest {
        windows = listOf(W(3, button("Allow", Box(0, 0, 80, 80)), asks = true))
        assertEquals(null, control.awaitWindow(pane))
        assertEquals("nobody waits for that", 0, testScheduler.currentTime)
        val app = PaneContent.App("com.example.app", HostingMode.EMBEDDED, "App")
        assertEquals(ControlReasons.ASKS_PERMISSION, (control.reach(pane, app) as ControlAvailability.Unavailable).reason)


        windows = screen(button("Search", Box(0, 0, 80, 80)))
        suspend fun search(words: String) = control.act(binding, UiAction(UiActionKind.SEARCH, text = words))
        assertEquals(ActOutcome.Done, search("Skylark"))
        windows += W(3, button("Allow", Box(0, 0, 80, 80)), asks = true)
        assertTrue("nothing is opened under it", search("Night Ferry") is ActOutcome.Refused)
        assertEquals(listOf("Skylark"), searched)
    }

    @Test
    fun aPlaceInAPictureIsAPlaceOnTheDisplayAndNothingSecretIsPicturedOrPressed() = runTest {
        val password = N("android.widget.EditText", box = Box(0, 0, 400, 60), editable = true, isPassword = true)
        windows = screen(N(box = Box(0, 0, 800, 600)))
        assertTrue("nobody has seen it yet", control.touch(binding, 0.5f, 0.5f) is ActOutcome.Refused)
        val first = control.picture(binding)
        assertTrue(first != null && first === taken)
        assertEquals(ActOutcome.Done, control.touch(binding, 0.25f, 0.5f))
        assertEquals("the display is bigger than the picture", listOf(400f to 450f), taps)

        whileTaken = { windows = screen(password) }
        assertEquals("it came up meanwhile", null, control.picture(binding))
        assertEquals("and that picture is gone", null, taken!!.jpeg)
        assertTrue(control.touch(binding, 0.25f, 0.5f) is ActOutcome.Refused)
        taken = null
        assertEquals(null to null, control.picture(binding) to taken)
        assertEquals(1, taps.size)
    }

    @Test
    fun aFieldInWhichAMachineIsAskedOnlyLooksThingsUpAndOneInWhichPeopleAreDoesNot() = runTest {
        for ((hint, role) in listOf("Search or ask YouTube" to "search_field", "Search or ask the group" to "text_field", "Search or send a message" to "message_field")) {
            windows = screen(N("android.widget.EditText", box = Box(100, 0, 700, 60), focusable = true, editable = true, hint = hint))
            assertEquals(hint, role, look().nodes.single { it.label == hint }.role)
        }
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
    fun aClickNothingComesOfIsTriedByTouchOnlyWhereItLeadsSomewhereSoNothingIsDoneTwice() = runTest {
        fun clickable(says: String, takes: Boolean = true, kind: String = "android.widget.Button") = N(kind, says, Box(0, 0, 100, 100), clickable = true, takes = takes)
        for ((node, tapped) in listOf(
            clickable("Library", kind = "com.example.TabView") to 1, clickable("Library") to 0, clickable("Next") to 0, clickable("Send") to 0,
            clickable("Next", takes = false) to 1,
        )) {
            windows = screen(node)
            taps.clear()
            assertEquals(ActOutcome.Done, click(look().the(node.text)))
            assertEquals(node.text, tapped, taps.size)
        }
    }

    @Test
    fun theSecondPressDoesNotComeOnceThePersonTookOver() = runTest {
        windows = screen(N("com.example.TabView", "Library", Box(0, 0, 100, 100), clickable = true))
        val tab = look().the("Library")
        val pressing = async { click(tab) }
        advanceTimeBy(600)
        // What a run does when it ends, whoever ended it.
        control.release(binding)
        pressing.await()
        assertEquals(emptyList<Pair<Float, Float>>(), taps)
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
    fun anAppThatIsNotUpYetIsNoFaultOfTheDeviceOnceAWindowWasSeen() = runTest {
        fun reach() = control.reach(pane, PaneContent.App("com.example.app", HostingMode.EMBEDDED, "App"))
        listed = false
        assertTrue("nothing was ever listed here", reach() is ControlAvailability.Unavailable)
        listed = true
        windows = screen(button("Search", Box(0, 0, 80, 80)))
        look()
        listed = false
        assertTrue(reach() is ControlAvailability.Available)
    }

    @Test
    fun aSliderIsSetOnItsOwnScaleAndALongPressOrADragGoesInAsAFinger() = runTest {
        val slider = N("android.widget.SeekBar", "Volume", Box(0, 0, 100, 100)).also { it.span = Span(-10f, 10f, 0f, settable = true) }
        windows = screen(slider, clickable("Night Ferry", box = Box(100, 0, 200, 100)), clickable("Queue", box = Box(0, 200, 200, 300)), clickable("Off", box = Box(900, 900, 950, 950)))
        val seen = look()
        suspend fun act(kind: UiActionKind, on: String, text: String? = null) = control.act(binding, UiAction(kind, seen.the(on).id, text, anyway = true))
        assertEquals(ActOutcome.Done, act(UiActionKind.SET, "Volume", "75"))
        assertEquals(5f, slider.span!!.now)
        assertTrue(act(UiActionKind.SET, "Volume", "120") is ActOutcome.Refused)
        assertTrue(act(UiActionKind.SET, "Queue", "10") is ActOutcome.Refused)
        assertEquals(ActOutcome.Done, act(UiActionKind.HOLD, "Night Ferry"))
        assertEquals(ActOutcome.Done, act(UiActionKind.DRAG, "Night Ferry", seen.the("Queue").id))
        assertTrue("a place outside the window", act(UiActionKind.DRAG, "Night Ferry", seen.the("Off").id) is ActOutcome.Refused)
        assertEquals(listOf((150f to 50f) to null, (150f to 50f) to (100f to 250f)), held)
        assertEquals(emptyList<Any>(), taps)
    }

    /** YouTube fills its list anew while its results come in. Asked for a child that is gone, Android throws. */
    @Test
    fun aControlWhoseListIsShorterByNowIsGoneAndALongNameKeepsItsEnd() = runTest {
        val long = "The bridge over the bay and how it was built, told by those who were there and by those who came after, 453 thousand views - play Short"
        windows = screen(clickable("Queue", box = Box(0, 0, 200, 100)), clickable(long, box = Box(0, 100, 200, 200)))
        val seen = look()
        val short = seen.nodes.first { it.label!!.startsWith("The bridge over the bay") }
        assertTrue(short.label, short.label!!.endsWith("play Short") && short.label!!.length <= 100)
        windows = screen(clickable("Queue", box = Box(0, 0, 200, 100)))
        assertEquals(ActOutcome.Stale, click(short))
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

    private fun clickable(says: String?, vararg inside: N, box: Box = Box(0, 0, 400, 200), does: (() -> Unit)? = null) =
        N("android.widget.Button", says, box, clickable = true, does = does, children = inside.toList())

    /** Slow server: the click arrived, the app shows nothing for longer than 1.2 s. The dialog says what "Confirm" does, its label alone doesn't. */
    @Test
    fun aConfirmThatWasTakenIsNotPressedASecondTimeHoweverSlowTheAppIs() = runTest {
        var paid = 0
        windows = screen(N("android.app.Dialog", box = Box(0, 0, 800, 600), children = listOf(N("android.widget.TextView", "Send \$50 to Sam?"), clickable("Confirm") { paid++ })))
        val confirm = look().the("Confirm")
        assertTrue("it is asked about", confirm.consequence != null)
        click(confirm)
        assertEquals(1, paid)
    }

    @Test
    fun norAnythingElseWhoseWordsDoNotSayWhereItLeads() = runTest {
        val twice = ArrayList<String?>()
        for (says in listOf("\u9001\u4fe1", "Choose UberX", "Submit", null)) {
            var sent = 0
            windows = screen(clickable(says) { sent++ })
            click(look().nodes.single { UiActionKind.CLICK in it.actions })
            if (sent > 1) twice += says
        }
        assertEquals(emptyList<String?>(), twice)
    }

    /** Nobody judged the button: the step was judged by the text in it. */
    @Test
    fun aTextInAButtonIsNoWayRoundTheButton() = runTest {
        var bought = 0
        val inside = N("android.widget.TextView", "Arrives tomorrow", Box(0, 100, 400, 200))
        windows = screen(clickable("Buy now", inside) { bought++ })
        val text = look().nodes.single { it.label == "Arrives tomorrow" }
        assertEquals("nothing says what a press on it does", null, text.consequence)
        control.act(binding, UiAction(UiActionKind.CLICK, text.id, null, true))
        assertEquals("taps $taps", 0, taps.size)
    }

    /** The yes was for one dialog; the next one in the same window has a button that looks the same. */
    @Test
    fun aYesForOneOkIsNoneForTheNextInTheSamePlace() = runTest {
        fun dialog(says: String) = N("android.app.Dialog", box = Box(0, 0, 800, 600), children = listOf(N("android.widget.TextView", says), clickable("OK")))
        windows = screen(dialog("Delete this draft?"))
        val ok = look().the("OK")
        windows = screen(dialog("Delete your account for good?"))
        assertEquals(ActOutcome.Stale, click(ok))
    }

    /** A caption over a button, beside it in the tree: nothing says that they belong together, and the finger would hit the button. */
    @Test
    fun aLooseTextThatLiesOverAButtonIsNotTappedEither() = runTest {
        windows = screen(clickable("Buy now"), N("android.widget.TextView", "Arrives tomorrow", Box(0, 100, 400, 200)), N("android.widget.TextView", "About this", Box(0, 300, 400, 360)))
        fun text(says: String) = UiAction(UiActionKind.CLICK, runCatching { nodes.single { it.label == says }.id }.getOrThrow(), null, true)
        nodes = look().nodes
        assertTrue(control.act(binding, text("Arrives tomorrow")) is ActOutcome.Refused)
        assertEquals("one that stands alone can be", ActOutcome.Done, control.act(binding, text("About this")))
        assertEquals(listOf(200f to 330f), taps)
    }

    private var nodes: List<UiNode> = emptyList()
}
