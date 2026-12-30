// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.control

import dev.quantumbagel.autobahn.assistant.android.ports.AppPaneHosting
import dev.quantumbagel.autobahn.assistant.android.ports.HostedWindow
import dev.quantumbagel.autobahn.assistant.journal.Journal
import dev.quantumbagel.autobahn.assistant.journal.Noted
import dev.quantumbagel.autobahn.assistant.port.ActOutcome
import dev.quantumbagel.autobahn.assistant.port.AppControlPort
import dev.quantumbagel.autobahn.assistant.port.AppScreen
import dev.quantumbagel.autobahn.assistant.port.ControlAvailability
import dev.quantumbagel.autobahn.assistant.port.PaneBinding
import dev.quantumbagel.autobahn.assistant.port.SensitiveKind
import dev.quantumbagel.autobahn.assistant.port.UiAction
import dev.quantumbagel.autobahn.assistant.port.UiActionKind
import dev.quantumbagel.autobahn.assistant.port.UiNode
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.tools.InAppActions

import dev.quantumbagel.autobahn.assistant.tool.PermissionView
import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** Why operating other apps is unavailable by default (docs/COMPATIBILITY.md, "Input into a hosted app"). */
object ControlReasons {
    const val OFF: String =
        "Assisted control is off. Turn it on in Assistant settings to use an app's screen. " +
                "It works through an Android accessibility service."
    const val SERVICE_NOT_ENABLED: String =
        "Assisted control needs its accessibility service turned on in Android settings. " +
                "On Android 13 and later, allow restricted settings in App info first."

    /** Android 10 tells an accessibility service about the phone's own display only. */
    const val WINDOWS_NEED_ANDROID_11: String =
        "using an app inside a window needs Android 11 or later. Open it on your phone instead"

    /** The window runs, but Android lists nothing on its display. Not seen on a phone yet, so it is said when it happens. */
    const val WINDOW_NOT_REPORTED: String =
        "this phone doesn't let me see apps inside windows. Open it on your phone instead"

    /** An app that is in both displays' layouts runs once, in the car's window. */
    const val WINDOW_ON_CAR: String =
        "it's open on your car display now. Ask me from there, or close it there first"
}

/** The default [AppControlPort]: control is unavailable, with the reason. Nothing is inspected or touched. */
class UnavailableAppControl(private val reason: String = ControlReasons.OFF) : AppControlPort {
    override val off: String get() = reason

    override fun availability(packageName: String): ControlAvailability = ControlAvailability.Unavailable(reason)

    override fun windowToken(pane: PaneId): String? = null

    override suspend fun inspect(binding: PaneBinding): AppScreen? = null

    override suspend fun act(binding: PaneBinding, action: UiAction): ActOutcome = ActOutcome.Refused(reason)
}

// ---------------------------------------------------------------- the accessibility model, as plain interfaces

enum class NodeAction {
    CLICK, SET_TEXT,

    /** Enter on the keyboard, in the focused text field. */
    SUBMIT,
    SCROLL_FORWARD, SCROLL_BACKWARD,
}

/** A rectangle in the pixels of the display it is on. */
data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    operator fun contains(at: Pair<Float, Float>) = at.first >= left && at.first < right && at.second >= top && at.second < bottom

    fun holds(other: Box) = left <= other.left && top <= other.top && right >= other.right && bottom >= other.bottom

    fun within(other: Box): Box? = Box(maxOf(left, other.left), maxOf(top, other.top), minOf(right, other.right), minOf(bottom, other.bottom))
        .takeIf { it.left < it.right && it.top < it.bottom }
}

/** One accessibility node as this module reads it (the Android side wraps `AccessibilityNodeInfo`). */
interface A11yNode {
    val className: String?

    /** For a text field its content, or its [hint] while it is empty: Android reports that in the same place. */
    val text: String?
    val contentDescription: String?
    val hint: String?

    /** Whether [text] is the hint of an empty field. Null when the host can't tell: text that equals [hint] then counts as it. */
    val showsHint: Boolean? get() = null
    val viewId: String?
    val isPassword: Boolean
    val inputType: Int
    val clickable: Boolean

    /** It can have the focus of a keyboard or a remote control. */
    val focusable: Boolean get() = false
    val focused: Boolean get() = false
    val box: Box? get() = null

    /** It offers no click, and yet a finger can press it: see [Touchable]. [clickable] is true for it. */
    val onlyByTouch: Boolean get() = false
    val editable: Boolean
    val multiLine: Boolean get() = false

    /** A text field that takes [NodeAction.SET_TEXT] now. Some do so only once they have the focus. */
    val takesText: Boolean get() = true

    /** A text field that takes [NodeAction.SUBMIT] only from a keyboard's Enter key: see [Touchable]. [submittable] is true for it. */
    val entersByKey: Boolean get() = false

    /** A text field that takes [NodeAction.SUBMIT] (Android 11 and later). */
    val submittable: Boolean get() = false
    val scrollable: Boolean

    /** An entry of a list, a grid or a row of tabs, as that collection itself says. */
    val item: Boolean get() = false

    /** What the app calls this kind of control ("Tab"), in its own language. */
    val roleDescription: String? get() = null
    val checkable: Boolean get() = false
    val enabled: Boolean
    val visible: Boolean
    val childCount: Int

    fun child(index: Int): A11yNode?

    fun perform(action: NodeAction, text: String?): Boolean
}

interface A11yWindow {
    val id: Int
    val packageName: String?

    /** Not an app's own window: a system bar, the keyboard, an overlay of another service. */
    val system: Boolean

    /** It has the keyboard's focus on its display. */
    val focused: Boolean get() = false
    val box: Box? get() = null
    val root: A11yNode?
}

/**
 * A node in a window that takes Autobahn's touches ([AppPaneHosting.tap]). Apps made for a television, and many that draw themselves, name
 * their buttons but offer no click, because they only know touches and focus. So whatever people press by its kind, or can have the focus and
 * has a name, counts as [clickable] there, and everything else is decided about it as about any other button. A search field without an Enter
 * of its own gets one from the keyboard.
 */
private class Touchable(private val n: A11yNode) : A11yNode by n {
    override val onlyByTouch: Boolean
        get() = !n.clickable && n.enabled && !n.editable && !n.scrollable && n.box != null &&
                (AssistedAppControl.isPressed(n) || (n.focusable || n.item) && !(n.text ?: n.contentDescription).isNullOrBlank())
    override val clickable: Boolean get() = n.clickable || onlyByTouch
    override val entersByKey: Boolean get() = !n.submittable && n.editable && !n.multiLine && AssistedAppControl.looksUp(n)
    override val submittable: Boolean get() = n.submittable || entersByKey

    override fun child(index: Int): A11yNode? = n.child(index)?.let(::Touchable)
}

private class TouchableWindow(private val w: A11yWindow) : A11yWindow by w {
    override val root: A11yNode? get() = w.root?.let(::Touchable)
}

/** The connected accessibility service. */
interface A11yHost {
    /** Whether windows on other displays than the phone's own can be read here at all (Android 11 and later). */
    val seesOtherDisplays: Boolean

    /** Windows on [displayId], top first. Null when Android reports nothing about that display. */
    fun windows(displayId: Int): List<A11yWindow>?

    /** The display window [windowId] is on, or null when it is on none (any more). */
    fun displayOf(windowId: Int): Int?

    /** The phone's calling app, in whose lists a tap can place a call. */
    val dialer: String? get() = null

    /** Back on the phone's own display. A window's app gets its Back from its host ([AppPaneHosting.back]). */
    fun globalBack(): Boolean

    /** Limits the events the service receives to these packages. */
    fun restrictEventsTo(packages: Set<String>)

    /** Also report, or stop reporting, that something on such an app's screen changed. Only asked for during a run. */
    fun followScreen(on: Boolean) = Unit
}

/**
 * Accessibility events that mean something was done in an app: by Autobahn just now, or else by a person. [byFinger]: only a
 * person does it otherwise. Apps scroll by themselves (a carousel, lyrics, a list that loads), and they fill in text (a browser writes
 * the page's address into its bar), so neither proves anybody's touch.
 */
enum class TouchSignal(val byFinger: Boolean = true) { CLICKED, LONG_CLICKED, SCROLLED(false), TEXT_CHANGED(false), TOUCH_STARTED }

/**
 * One of them, and the app and window it came from ([windowId] is null when Android names none). Without a [signal] it
 * only says that the app's screen changed.
 */
data class A11yEvent(val packageName: String?, val signal: TouchSignal?, val windowId: Int? = null)

data class AssistedBounds(
    val maxNodes: Int = 120,
    val maxDepth: Int = 30,
    val maxLabel: Int = 100,
    val maxTypedText: Int = 500,
    /** Events in the app this soon after Autobahn's own action are taken as caused by it. */
    val ownActionWindowMs: Long = 1_000,
    /** After an action: how long to wait for the first change, then for a pause in the changes, and at most in all. */
    val firstChangeMs: Long = 1_200,
    val quietMs: Long = 350,
    val settleMs: Long = 4_000,
    /** How long an app that was only just opened in a window may take to show up there. */
    val appearMs: Long = 5_000,
)

/**
 * Assisted control: operates an app the person granted control for, through the accessibility service they enabled. Off
 * unless [optedIn].
 *
 * - An app running in a window is reached on that window's **own display**, also while a car display runs; one that a
 *   window only links to is reached while it is open in front on the phone itself. A run is bound by its token to the
 *   display, the window's attempt ([HostedWindow.generation]) and the person not having touched the app since. It names no
 *   single screen of the app: a new activity or a dialog is followed. Where Android lists nothing on a window's display,
 *   [reach] says so and nothing is tried.
 * - [inspect] reads a bounded, compact node tree of the app's windows there, the front one first and those under it only
 *   while the front one leaves them in use (a list of suggestions does, a dialog with focus does not). Each act re-reads
 *   its node and compares it with what was inspected. One that moved is used only if exactly one node still matches it;
 *   otherwise the answer is [ActOutcome.Stale] and nothing is done.
 * - [settle] waits after an act until the app's screen stops changing, by its events, for a bounded time.
 * - Password fields (flag or input type), payment fields, buttons that pay, and any system permission prompt on
 *   that display are flagged [SensitiveKind]; `:assistant`'s loop then hands over, and [act] refuses them as well.
 * - A touch by the person in that app on the phone itself (a click or a long press Autobahn did not cause) ends the run's token at
 *   once and calls [onTakeover]; the run stops and nothing more is done there. Scrolling and new text don't: apps do both by
 *   themselves. In a window Autobahn sees every touch itself and tells the session, so there no event counts as one.
 * - What offers no click is pressed by touch, in a window ([Touchable], [press]): one tap in it, where nothing lies over it.
 * - Screen contents reach the AI provider only when that app's screen-sharing grant is on; `:assistant`'s
 *   disclosure filter withholds them otherwise. This class never sends anything anywhere.
 */
class AssistedAppControl(
    private val host: () -> A11yHost?,
    private val optedIn: () -> Boolean,
    private val grants: PermissionView,
    /** The app a window shows, while it is one the person can see. */
    private val paneApp: (PaneId) -> PaneContent.App?,
    private val clock: Clock,
    private val hosting: AppPaneHosting = AppPaneHosting.NONE,
    private val bounds: AssistedBounds = AssistedBounds(),
    private val onTakeover: (String) -> Unit = {},
    /** Where the person's allowed packages go: the service's event filter (through the hub in the app). */
    private val watch: (Set<String>) -> Unit = { host()?.restrictEventsTo(it) },
    private val journal: Journal = Journal(),
    /** Why there is no [host]. */
    private val missing: () -> String = { ControlReasons.SERVICE_NOT_ENABLED },
) : AppControlPort {
    /**
     * A node as it was read: the window it is in, its child-index path there, and what it looked like. [empty]: a text field
     * without [content].
     */
    private class Print(val windowId: Int, val path: String, val look: List<Any?>, val empty: Boolean)

    /** [guarded]: a password or a payment was asked for on it. */
    private class Seen(val token: String, val packageName: String, val displayId: Int, val prints: Map<String, Print>, val guarded: Boolean)

    /** Where the app of a pane is now. [hosted] is null on the phone's own display. */
    private class Place(val hosted: HostedWindow?) {
        val displayId: Int get() = hosted?.displayId ?: PHONE_DISPLAY
    }

    /**
     * Everything on the app's display, and of that the app's own windows that are in use, front first. [menu]: the front
     * one lies over another of the app's, as a menu or a dialog does, and is no list of suggestions for a search.
     */
    private class Found(val place: Place, val windows: List<A11yWindow>, val own: List<A11yWindow>, val menu: Boolean)

    /** Autobahn's last action, and which of its own events are still to come. */
    private class Own(val packageName: String, val kind: UiActionKind, val at: Long) {
        var settling = true
        var clickSeen = false
    }

    private val epochs = HashMap<String, Int>()
    private var lastOwn: Own? = null

    /** Counts what happens on the screen of the app being operated, for [settle]. */
    private val changes = MutableStateFlow(0L)
    private var changesBeforeAct = 0L

    /** What was read last. One run at a time, so there is one. */
    private var inspected: Seen? = null

    /** The text this run entered last, see [shown]. */
    private var entered: String? = null

    override val off: String?
        get() = when {
            !optedIn() -> ControlReasons.OFF
            host() == null -> missing()
            else -> null
        }

    override fun availability(packageName: String): ControlAvailability =
        off?.let { ControlAvailability.Unavailable(it) } ?: ControlAvailability.Available(MECHANISM)

    override fun reach(pane: PaneId, content: PaneContent.App): ControlAvailability {
        if (content.mode != HostingMode.EMBEDDED) return ControlAvailability.Available(MECHANISM)
        val h = host() ?: return ControlAvailability.Unavailable(missing())
        if (!h.seesOtherDisplays) return ControlAvailability.Unavailable(ControlReasons.WINDOWS_NEED_ANDROID_11)
        if (hosting.shownElsewhere(pane)) return ControlAvailability.Unavailable(ControlReasons.WINDOW_ON_CAR)
        // An app that is not running in its window (yet) is no matter of reach: it has no window token, which says so.
        val window = hosting.window(pane) ?: return ControlAvailability.Available(MECHANISM)
        return if (h.windows(window.displayId) == null) ControlAvailability.Unavailable(ControlReasons.WINDOW_NOT_REPORTED, passing = true)
        else ControlAvailability.Available(MECHANISM)
    }

    override fun generation(pane: PaneId): Long? = hosting.window(pane)?.generation?.toLong()

    override fun windowToken(pane: PaneId): String? {
        val app = paneApp(pane) ?: return null
        return find(usable(app.packageName) ?: return null, pane, app)?.let { token(it, app.packageName) }
    }

    /** The app of [pane] where it runs now, or null when it is not to be seen there. */
    private fun find(h: A11yHost, pane: PaneId, app: PaneContent.App): Found? {
        val place = if (app.mode == HostingMode.EMBEDDED) Place(hosting.window(pane) ?: return null) else Place(null)
        val windows = (h.windows(place.displayId) ?: return null).let { if (place.hosted != null && hosting.touches) it.map(::TouchableWindow) else it }
        val all = windows.filter { it.packageName == app.packageName && !it.system }
        if (all.isEmpty()) return null
        // The window's display is this app's alone: whatever else is in front there (Settings, say) is not to be worked.
        if (place.hosted != null) {
            val front = front(windows)
            if (front != null && front.packageName != app.packageName && !isPermissionPrompt(front)) return null
        }
        // Under a window with focus nothing of the app can be used. Android names no focus on a display that is not in
        // front, so there every window of the app counts, and those under the first one are marked as such.
        val focus = all.indexOfFirst { it.focused }
        val menu = all.size > 1 && (focus == 0 || (focus < 0 && all.drop(1).none { w -> w.root?.let { hasSearch(it, 0) } == true }))
        return Found(place, windows, if (focus < 0) all else all.take(focus + 1), menu)
    }

    private fun hasSearch(node: A11yNode, depth: Int): Boolean = depth <= SEARCH_DEPTH && node.visible &&
            ((node.editable && onlySearches(node)) || (0 until node.childCount).any { i -> node.child(i)?.let { hasSearch(it, depth + 1) } == true })

    /** The app window in front. System UI draws other apps' short messages as one, and they cover nothing for long. */
    private fun front(windows: List<A11yWindow>): A11yWindow? =
        windows.firstOrNull { !it.system && it.packageName != "com.android.systemui" }

    private fun current(h: A11yHost, binding: PaneBinding): Found? {
        val app = paneApp(binding.pane)?.takeIf { it.packageName == binding.packageName } ?: return null
        return find(h, binding.pane, app)?.takeIf { token(it, binding.packageName) == binding.windowToken }
    }

    override suspend fun inspect(binding: PaneBinding): AppScreen? {
        val h = usable(binding.packageName) ?: return null
        val found = current(h, binding) ?: return null
        h.followScreen(true)
        val nodes = ArrayList<UiNode>()
        val prints = HashMap<String, Print>()
        val roots = found.own.mapNotNull { w -> w.root?.let { w to it } }
        if (roots.isEmpty()) return null
        roots.forEachIndexed { i, (window, root) ->
            Walk(i, window.id, found.menu && i == 0, h.dialer == binding.packageName, nodes, prints).node(root, "0", 0, null, false)
        }
        if (found.windows.any { isPermissionPrompt(it) }) {
            nodes += UiNode("system-dialog", "dialog", null, emptySet(), SensitiveKind.SYSTEM_PERMISSION_DIALOG)
        }
        inspected = Seen(binding.windowToken, binding.packageName, found.place.displayId, prints, guarded = nodes.any { it.sensitive != null })
        return AppScreen(binding.windowToken, binding.packageName, nodes, title(roots.first().second))
    }

    /**
     * What the page calls itself: the first line of text over what scrolls. Where an app shows a list and a page beside each other, it is
     * the one nearest around the field to write in, as the header of a chat is. What stands in a list is never one: anybody can have
     * written it.
     */
    private fun title(root: A11yNode): String? {
        val lines = ArrayList<Pair<String, String>>()
        var field: String? = null
        var before = 0
        var left = bounds.maxNodes * SEARCH_FACTOR
        fun walk(node: A11yNode, path: String, depth: Int) {
            if (left-- <= 0 || depth > bounds.maxDepth || !node.visible || node.scrollable || node.item ||
                node.className?.let { LISTS.containsMatchIn(it) } == true
            ) return
            if (node.editable) {
                if (!onlySearches(node)) {
                    field = path
                    before = lines.size
                }
                return
            }
            if (!node.clickable || node.onlyByTouch) node.text?.trim()?.takeIf { it.length <= bounds.maxLabel && InAppActions.titles(it) }?.let { lines += path to it }
            for (i in 0 until node.childCount) node.child(i)?.let { walk(it, "$path.$i", depth + 1) }
        }
        walk(root, "0", 0)
        val at = field ?: return lines.firstOrNull()?.second
        val over = lines.take(before)
        val around = at.split('.')
        return (around.size - 1 downTo 1).firstNotNullOfOrNull { n ->
            val part = around.take(n).joinToString(".", postfix = ".")
            over.firstOrNull { it.first.startsWith(part) }?.second
        }
    }

    override fun emptyFields(binding: PaneBinding): Set<String> =
        inspected?.takeIf { it.token == binding.windowToken }?.prints?.filterValues { it.empty }?.keys.orEmpty()

    override suspend fun act(binding: PaneBinding, action: UiAction): ActOutcome {
        val h = usable(binding.packageName) ?: return ActOutcome.Refused("assisted control isn't available right now")
        val found = current(h, binding) ?: return ActOutcome.Gone
        if (found.windows.any { isPermissionPrompt(it) }) {
            return ActOutcome.Refused("a permission prompt is showing. That one is yours to answer")
        }
        if (action.kind == UiActionKind.BACK) {
            val hosted = found.place.hosted
            if (hosted != null) return own(binding, action) { hosting.back(hosted) }
            if (front(found.windows)?.id != found.own.first().id) {
                return ActOutcome.Refused("the app is not in front")
            }
            return own(binding, action) { h.globalBack() }
        }
        val id = action.nodeId ?: return ActOutcome.Refused("which control?")
        val print = inspected?.takeIf { it.token == binding.windowToken }?.prints?.get(id)
            ?: return ActOutcome.Refused("that control wasn't on the screen when I looked")
        val node = find(found, print) ?: return ActOutcome.Stale
        if (sensitivity(node, label(node)) != null) return ActOutcome.Refused("that control is off limits")
        if (!node.enabled) return ActOutcome.Refused("that control is disabled")
        return when (action.kind) {
            UiActionKind.CLICK -> when {
                !node.clickable -> ActOutcome.Refused("that control cannot be clicked")
                node.onlyByTouch -> {
                    // What it does can't be told, and a wrong guess could pay.
                    if (label(node) == null && inspected?.guarded == true) ActOutcome.Refused("I can't tell what that control does, and this screen asks for a payment or a password")
                    else press(binding, action, found, print.windowId, node)
                }

                else -> {
                    val clicked = own(binding, action) { node.perform(NodeAction.CLICK, null) }
                    val again = when {
                        found.place.hosted == null || !hosting.touches -> false
                        clicked != ActOutcome.Done -> true
                        // An app that reacts to touches only takes the click and does nothing.
                        else -> mayPressAgain(node) && withTimeoutOrNull(bounds.firstChangeMs) { changes.first { it != changesBeforeAct } } == null
                    }
                    if (again && press(binding, action, found, print.windowId, node) == ActOutcome.Done) ActOutcome.Done else clicked
                }
            }

            UiActionKind.TYPE -> {
                val text = action.text ?: return ActOutcome.Refused("no text to type")
                if (!node.editable) return ActOutcome.Refused("that control does not take text")
                if (text.length > bounds.maxTypedText) {
                    return ActOutcome.Refused("that text is too long. I can type at most ${bounds.maxTypedText} characters")
                }
                val field = if (node.takesText || node.focused) node else focused(binding, action, found, print, node)
                own(binding, action) { field.perform(NodeAction.SET_TEXT, text).also { if (it) entered = text.trim() } }
            }

            UiActionKind.SUBMIT -> when {
                !node.submittable -> ActOutcome.Refused("that field doesn't take Enter")
                node.entersByKey -> {
                    val hosted = found.place.hosted ?: return ActOutcome.Refused("that field doesn't take Enter")
                    // The key goes to whatever has the focus, so that has to be this field.
                    if (node.focused || focused(binding, action, found, print, node).focused) own(binding, action) { hosting.enter(hosted) }
                    else ActOutcome.Refused("that field doesn't take Enter")
                }

                else -> own(binding, action) { node.perform(NodeAction.SUBMIT, null) }
            }

            UiActionKind.SCROLL_FORWARD, UiActionKind.SCROLL_BACKWARD -> if (!node.scrollable) {
                ActOutcome.Refused("that control does not scroll")
            } else {
                val a =
                    if (action.kind == UiActionKind.SCROLL_FORWARD) NodeAction.SCROLL_FORWARD else NodeAction.SCROLL_BACKWARD
                own(binding, action) { node.perform(a, null) }
            }

            UiActionKind.BACK -> ActOutcome.Refused("unreachable")
        }
    }

    /** [node], pressed as a finger does it: one tap in it, at a place where nothing else is. */
    private suspend fun press(binding: PaneBinding, action: UiAction, found: Found, windowId: Int, node: A11yNode): ActOutcome {
        val hosted = found.place.hosted ?: return ActOutcome.Refused("that control cannot be clicked")
        val at = freePlace(found, windowId, node) ?: return ActOutcome.Refused("that control is covered or off the screen")
        return own(binding, action) { hosting.tap(hosted, at.first, at.second) }
    }

    /** Where in [node] a tap reaches it and nothing else, the middle first. The window's display is the app's alone, so its pixels are the window's. */
    private fun freePlace(found: Found, windowId: Int, node: A11yNode): Pair<Float, Float>? {
        val window = found.own.firstOrNull { it.id == windowId } ?: return null
        val whole = node.box ?: return null
        val box = window.box?.let { whole.within(it) ?: return null } ?: whole
        // Windows over it (a menu, the keyboard), and other controls that share its place. What is around it isn't in the way.
        val inTheWay = found.windows.takeWhile { it.id != windowId }.mapNotNullTo(ArrayList()) { it.box }
        var left = bounds.maxNodes * SEARCH_FACTOR
        fun search(at: A11yNode, depth: Int) {
            if (left-- <= 0 || depth > bounds.maxDepth || !at.visible) return
            if (at.clickable || at.editable) at.box?.takeIf { !it.holds(whole) }?.let { inTheWay += it }
            for (i in 0 until at.childCount) at.child(i)?.let { search(it, depth + 1) }
        }
        window.root?.let { search(it, 0) }
        val places = listOf(0.5f, 0.25f, 0.75f)
        return places.flatMap { y -> places.map { x -> (box.left + (box.right - box.left) * x) to (box.top + (box.bottom - box.top) * y) } }
            .firstOrNull { at -> inTheWay.none { at in it } }
    }

    /** Text field [node] once a tap gave it the focus, or [node] as it was. */
    private suspend fun focused(binding: PaneBinding, action: UiAction, found: Found, print: Print, node: A11yNode): A11yNode {
        if (found.place.hosted == null || !hosting.touches) return node
        if (press(binding, action.copy(kind = UiActionKind.CLICK), found, print.windowId, node) != ActOutcome.Done) return node
        return withTimeoutOrNull(bounds.firstChangeMs) {
            var field: A11yNode? = null
            while (field == null) {
                delay(APPEAR_POLL_MS)
                field = usable(binding.packageName)?.let { current(it, binding) }?.let { now -> find(now, print)?.takeIf { it.focused } ?: now.own.firstNotNullOfOrNull { w -> w.root?.let(::withFocus) } }
            }
            field
        } ?: node
    }

    private fun withFocus(root: A11yNode): A11yNode? {
        var left = bounds.maxNodes * SEARCH_FACTOR
        fun search(node: A11yNode, depth: Int): A11yNode? {
            if (left-- <= 0 || depth > bounds.maxDepth || !node.visible) return null
            if (node.editable && node.focused) return node
            return (0 until node.childCount).firstNotNullOfOrNull { i -> node.child(i)?.let { search(it, depth + 1) } }
        }
        return search(root, 0)
    }

    /** Whether pressing [node] a second time can't do anything twice, for a click that nothing came of. */
    private fun mayPressAgain(node: A11yNode): Boolean {
        val label = label(node)
        val role = role(node)
        return role != "switch" && consequence(node, label, role) == null && label?.let { ONCE.containsMatchIn(it) } != true
    }

    override suspend fun awaitWindow(pane: PaneId): String? {
        windowToken(pane)?.let { return it }
        val app = paneApp(pane)?.takeIf { it.mode == HostingMode.EMBEDDED && !hosting.shownElsewhere(pane) } ?: return null
        if (usable(app.packageName)?.seesOtherDisplays != true) return null
        return withTimeoutOrNull(bounds.appearMs) {
            var token: String? = null
            while (token == null) {
                delay(APPEAR_POLL_MS)
                token = windowToken(pane)
            }
            token
        }
    }

    override suspend fun settle(binding: PaneBinding) {
        val epoch = epochs[binding.packageName]
        withTimeoutOrNull(bounds.settleMs) {
            withTimeoutOrNull(bounds.firstChangeMs) { changes.first { it != changesBeforeAct } }
            while (true) {
                val seen = changes.value
                val more = withTimeoutOrNull(bounds.quietMs) { changes.first { it != seen } }
                // Between two screens of an app there can be a moment with no window of it at all.
                val there = usable(binding.packageName)?.let { current(it, binding) } != null
                if (more == null && (there || epochs[binding.packageName] != epoch)) break
            }
        }
        lastOwn?.takeIf { it.packageName == binding.packageName }?.settling = false
    }

    override fun release(binding: PaneBinding) {
        if (inspected?.let { it.token != binding.windowToken } == true) return
        inspected = null
        entered = null
        lastOwn = null
        host()?.followScreen(false)
    }

    /** From the accessibility service: something happened in an app. */
    fun onEvent(event: A11yEvent) {
        val pkg = event.packageName ?: return
        if (!grants.controlGranted(pkg)) return
        val active = inspected?.takeIf { it.packageName == pkg }
        if (active != null) changes.value++
        if (event.signal == null) return
        val sinceOwn = lastOwn?.takeIf { it.packageName == pkg }?.let { clock.nowMillis() - it.at }
        val display = event.windowId?.let { host()?.displayOf(it) } ?: active?.displayId
        fun noted(counts: Boolean, why: String) {
            if (active != null) journal.note(Noted.TOUCH) {
                mapOf(
                    "by" to "accessibility", "signal" to event.signal, "package" to pkg, "counts" to counts, "why" to why, "since_own_ms" to sinceOwn,
                    "window" to event.windowId, "display" to display,
                )
            }
        }
        if (!event.signal.byFinger) return noted(false, "apps_do_that_by_themselves")
        if (causedHere(pkg, event.signal)) return noted(false, "autobahn_did_it")
        // The same app can be open on the phone and in a window. A touch in the other one takes nothing over here.
        if (active != null && display != active.displayId) return noted(false, "another_display")
        // Every finger and every press of the knob in a window of Autobahn's goes through Autobahn, which reports it itself. So what is
        // clicked there by anything else is the app's own doing, or Autobahn's.
        if (display != null && display != PHONE_DISPLAY) return noted(false, "autobahn_would_have_seen_the_finger")
        noted(true, "nothing_of_autobahns_explains_it")
        // Any later step needs a fresh token, so an inspected screen is never acted on after the person touched it.
        epochs[pkg] = (epochs[pkg] ?: 0) + 1
        if (active == null) return
        inspected = null
        takeovers++
        lastSignal = event.signal
        onTakeover(pkg)
    }

    /**
     * Whether Autobahn's own last action explains [signal]: anything right after it, and in an app that answers slowly
     * the one click it made or the text it entered.
     */
    private fun causedHere(pkg: String, signal: TouchSignal): Boolean {
        val own = lastOwn?.takeIf { it.packageName == pkg } ?: return false
        val late = own.settling && when (signal) {
            TouchSignal.CLICKED -> own.kind == UiActionKind.CLICK && !own.clickSeen
            TouchSignal.TEXT_CHANGED -> own.kind == UiActionKind.TYPE || own.kind == UiActionKind.SUBMIT
            else -> false
        }
        if (signal == TouchSignal.CLICKED) own.clickSeen = true
        return late || clock.nowMillis() - own.at <= bounds.ownActionWindowMs
    }

    /** How many runs were stopped by the person's touch (for tests and the settings page). */
    var takeovers: Int = 0
        private set
    var lastSignal: TouchSignal? = null
        private set

    /** Which packages the service should hear about. */
    fun watchedPackages(granted: Set<String>) = watch(granted)

    private fun usable(pkg: String): A11yHost? {
        if (availability(pkg) !is ControlAvailability.Available) return null
        if (!grants.controlGranted(pkg)) return null
        return host()
    }

    private fun token(f: Found, pkg: String): String =
        "a11y:${f.place.displayId}:${f.place.hosted?.generation ?: 0}:$pkg:${epochs[pkg] ?: 0}"

    private inline fun own(binding: PaneBinding, action: UiAction, block: () -> Boolean): ActOutcome {
        lastOwn = Own(binding.packageName, action.kind, clock.nowMillis())
        changesBeforeAct = changes.value
        return if (block()) ActOutcome.Done else ActOutcome.Refused("the app did not accept the action")
    }

    /** Reads window [index] (0 is the front one) of the app into [out] and [prints]. */
    private inner class Walk(
        private val index: Int,
        private val windowId: Int,
        private val menu: Boolean,
        private val calls: Boolean,
        private val out: MutableList<UiNode>,
        private val prints: MutableMap<String, Print>,
    ) {
        /** [opens] is the control that opens the list entry this node is in; [listed]: something just above it scrolls. */
        fun node(node: A11yNode, path: String, depth: Int, opens: Any?, listed: Boolean) {
            if (out.size >= bounds.maxNodes || depth > bounds.maxDepth || !node.visible) return
            val label = label(node)
            val actions = buildSet {
                if (node.enabled && node.clickable) add(UiActionKind.CLICK)
                if (node.enabled && node.editable) {
                    add(UiActionKind.TYPE)
                    if (node.submittable) add(UiActionKind.SUBMIT)
                }
                if (node.enabled && node.scrollable) {
                    add(UiActionKind.SCROLL_FORWARD)
                    add(UiActionKind.SCROLL_BACKWARD)
                }
            }
            val sensitive = sensitivity(node, label)
            val own = if (node.item) opener(node, path) else opens
            if (label != null || actions.isNotEmpty() || sensitive != null) {
                val id = if (index == 0) path else "$index:$path"
                val entry = own == path || (listed && node.clickable && own == null && texts(node).size > 1)
                val role = role(node, entry, menu)
                val does = if (calls && role == InAppActions.ROW) ConsequenceKind.PLACE_CALL else consequence(node, label, role)
                out += UiNode(id, role, shown(node, label), actions, sensitive, does, behind = index > 0)
                prints[id] = Print(windowId, path, look(node), empty = node.editable && content(node) == null)
            }
            for (i in 0 until node.childCount) {
                if (out.size >= bounds.maxNodes) return
                node.child(i)?.let { node(it, "$path.$i", depth + 1, own, node.scrollable || (listed && !node.clickable)) }
            }
        }

        /**
         * The path of the one control that opens list entry [item]: the entry itself, or the only thing in it that can be
         * pressed, or the first such thing that carries text. A button beside it ("More", a heart) opens nothing.
         */
        private fun opener(item: A11yNode, path: String): String {
            if (item.clickable) return path
            val pressable = ArrayList<Pair<String, A11yNode>>()
            fun search(node: A11yNode, at: String, depth: Int) {
                for (i in 0 until node.childCount) {
                    val child = node.child(i)?.takeIf { it.visible } ?: continue
                    if (child.clickable) pressable += "$at.$i" to child
                    else if (depth < SEARCH_DEPTH) search(child, "$at.$i", depth + 1)
                }
            }
            search(item, path, 0)
            val one = pressable.singleOrNull() ?: pressable.firstOrNull { texts(it.second).isNotEmpty() }
            return one?.first ?: NOTHING
        }
    }

    /** The node [print] was read from: still in its place, or the only one in its window that looks the same. */
    private fun find(found: Found, print: Print): A11yNode? {
        val root = found.own.firstOrNull { it.id == print.windowId }?.root ?: return null
        nodeAt(root, print.path)?.takeIf { look(it) == print.look }?.let { return it }
        val same = ArrayList<A11yNode>()
        var left = bounds.maxNodes * SEARCH_FACTOR
        fun search(node: A11yNode, depth: Int) {
            if (same.size > 1 || left-- <= 0 || depth > bounds.maxDepth || !node.visible) return
            if (label(node) != null && look(node) == print.look) same += node
            for (i in 0 until node.childCount) node.child(i)?.let { search(it, depth + 1) }
        }
        search(root, 0)
        // Cut short, the search has not shown that there is only one.
        return same.singleOrNull()?.takeIf { left > 0 }
    }

    private fun nodeAt(root: A11yNode, id: String): A11yNode? {
        val parts = id.split('.').map { it.toIntOrNull() ?: return null }
        if (parts.firstOrNull() != 0) return null
        var node = root
        for (i in parts.drop(1)) node = node.child(i) ?: return null
        return node
    }

    /** What the node says of itself, or for something that can be pressed, what the texts in it say. */
    private fun label(node: A11yNode): String? =
        (listOf(node.text, node.contentDescription, node.hint).firstOrNull { !it.isNullOrBlank() }
            ?: if (node.clickable && !node.editable) texts(node).joinToString(InAppActions.ROW_PARTS) else null)
            ?.trim()?.takeIf { it.isNotEmpty() }?.take(bounds.maxLabel)

    /**
     * [label] as an inspection lists it. `app_action` sees by it whether a text field took what was entered, so a field that
     * did is listed with all of that text, and one whose name merely reads the same is listed without a label.
     */
    private fun shown(node: A11yNode, label: String?): String? {
        val entry = entered?.takeIf { node.editable } ?: return label
        return when {
            content(node) == entry -> entry
            label == entry -> null
            else -> label
        }
    }

    /** What was entered in text field [node]; null while it is empty, or may be (see [A11yNode.showsHint]). */
    private fun content(node: A11yNode): String? = node.text?.trim()?.takeIf {
        it.isNotEmpty() && !(node.showsHint ?: (it == node.hint?.trim()))
    }

    /** The first few texts inside [node], leaving out other controls in it. */
    private fun texts(node: A11yNode): List<String> {
        val found = LinkedHashSet<String>()
        fun search(at: A11yNode, depth: Int) {
            for (i in 0 until at.childCount) {
                if (found.size >= LABEL_PARTS) return
                val child = at.child(i)?.takeIf { it.visible && !it.clickable && !it.editable } ?: continue
                (child.text ?: child.contentDescription)?.trim()?.takeIf { it.isNotEmpty() }?.let { found += it }
                if (depth < SEARCH_DEPTH) search(child, depth + 1)
            }
        }
        search(node, 0)
        return found.toList()
    }

    /**
     * What tells [node] from another one. For a text field that is everything its role is judged by and all of its text: a
     * search field that became a message field can still show the same words, or the same beginning of a long text.
     */
    private fun look(node: A11yNode): List<Any?> = buildList<Any?> {
        addAll(listOf(node.className, node.viewId, label(node), node.editable, node.clickable))
        if (node.editable) {
            addAll(listOf(node.text, node.contentDescription, node.hint, node.showsHint, node.inputType, node.isPassword))
        }
    }

    companion object {
        const val MECHANISM: String = "assisted control (accessibility service the person enabled)"

        /** `android.view.Display.DEFAULT_DISPLAY`. */
        const val PHONE_DISPLAY: Int = 0

        private val PERMISSION_PACKAGES = setOf(
            "com.google.android.permissioncontroller",
            "com.android.permissioncontroller",
            "com.android.packageinstaller",
        )
        private const val APPEAR_POLL_MS = 150L

        /** Lists too short to scroll say so by their class only. */
        private val LISTS = Regex("(Recycler|List|Grid|Scroll)View|ViewPager")

        /** How deep a list entry, a button's text or a search field is looked for, and how many texts make a label. */
        private const val SEARCH_DEPTH = 6
        private const val LABEL_PARTS = 3

        /** No path: a list entry with several controls, none of which opens it. */
        private const val NOTHING = "-"

        /** Looking for a node that moved reads at most this many times the nodes an inspection lists. */
        private const val SEARCH_FACTOR = 4

        /** What a field that takes card or account details calls itself, in its hint, its description or its id. */
        private val PAYMENT_FIELD = Regex(
            "card ?(number|no\\b)|(credit|debit) ?card|name on card|\\bcvv\\b|\\bcvc\\b|security code|expir(y|ation|es)|" +
                    "\\biban\\b|routing number|account number|sort code|" +
                    "kartennummer|kreditkarte|prüfziffer|ablaufdatum|kontonummer|" +
                    "n[uú]m[eé]ro d[eo] (la )?(carte|tarjeta|cart[aã]o)|tarjeta de cr[eé]dito|carte (bancaire|de cr[eé]dit)|" +
                    "date d'expiration|fecha de (caducidad|vencimiento)|numero (della )?carta|kaartnummer",
            RegexOption.IGNORE_CASE,
        )

        /**
         * The whole label of a button that pays when it is pressed. "Subscribe", "Buy now" or "Checkout" only lead
         * there (or follow a channel): `:assistant` asks before those are pressed, and seeing one stops nothing.
         */
        private val PAYS = Regex(
            "(pay|pay now|(slide|tap|hold) to pay|pay (with|by|using) .{1,30}|(pay|confirm and pay|pay and .{1,20}) ?[^a-z]*[0-9][0-9.,' ]*.{0,5}|" +
                    "confirm (and pay|payment|purchase|order)|(place|submit) (your |my )?order|complete (purchase|order|payment)|make payment|" +
                    "(jetzt )?(be)?zahlen|(jetzt )?zahlungspflichtig bestellen|(jetzt )?kaufen|payer( maintenant)?|passer (la )?commande|" +
                    "pagar( ahora| agora)?|realizar pedido|paga( ora| adesso)?|nu betalen|betalen)[.!]?",
            RegexOption.IGNORE_CASE,
        )
        // android.text.InputType values, so this stays testable on the JVM.
        private const val CLASS_MASK = 0x0f
        private const val CLASS_TEXT = 0x01
        private const val CLASS_NUMBER = 0x02
        private const val VARIATION_MASK = 0xff0
        private val TEXT_PASSWORDS = setOf(0x80, 0x90, 0xe0)
        private const val NUMBER_PASSWORD = 0x10

        fun isPermissionPrompt(w: A11yWindow): Boolean = w.packageName in PERMISSION_PACKAGES

        /** [label] is what the node is known by here, for a button whose text is in a child of it. */
        fun sensitivity(node: A11yNode, label: String? = null): SensitiveKind? {
            val cls = node.inputType and CLASS_MASK
            val variation = node.inputType and VARIATION_MASK
            val passwordType =
                (cls == CLASS_TEXT && variation in TEXT_PASSWORDS) || (cls == CLASS_NUMBER && variation == NUMBER_PASSWORD)
            if (node.isPassword || passwordType) return SensitiveKind.PASSWORD
            if (node.editable) {
                // Not its text: that is what somebody typed, "credit card offers" in a search field for example.
                val names = listOfNotNull(node.contentDescription, node.hint, shownHint(node), idWords(node))
                if (names.any { PAYMENT_FIELD.containsMatchIn(it) }) return SensitiveKind.PAYMENT
            } else if (node.clickable) {
                if (listOfNotNull(node.text, node.contentDescription, label).any { PAYS.matches(it.trim()) }) return SensitiveKind.PAYMENT
            }
            return null
        }

        private fun idWords(node: A11yNode): String? = node.viewId?.substringAfter('/')?.replace('_', ' ')

        /** The text of a field that says it is only its hint. Not every app names that hint as one as well. */
        private fun shownHint(node: A11yNode): String? = node.text.takeIf { node.showsHint == true }

        /** What the app calls [node], a name of several words in its id taken apart. Not its text: that can be typed. */
        private fun names(node: A11yNode): List<String> =
            listOfNotNull(idWords(node)?.replace(CAMEL, " "), node.hint, shownHint(node), node.contentDescription)

        /** It has to do with searching, by the platform's own search widgets, its id or what it says. */
        private fun searches(node: A11yNode): Boolean =
            (names(node) + listOfNotNull(node.className)).any { SEARCH.containsMatchIn(it) }

        /**
         * A text field that does nothing but look things up. Enter in one is not asked about, so a single sign of another
         * use ("Search or send a message", the id of a message field, a message's input type) makes it an ordinary field.
         */
        private fun onlySearches(node: A11yNode): Boolean {
            val message = node.inputType and CLASS_MASK == CLASS_TEXT && node.inputType and VARIATION_MASK in TEXT_MESSAGES
            return searches(node) && !message &&
                    names(node).none { ALSO.containsMatchIn(it) || InAppActions.consequenceOfLabel(it) != null }
        }

        private val CAMEL = Regex("(?<=\\p{Ll})(?=\\p{Lu})")
        private val SEARCH =
            Regex("(?<!re)search|such(e|en)\\b|recherche|buscar|busca\\b|cerca\\b|zoeken|pesquisa", RegexOption.IGNORE_CASE)

        /**
         * A second use, besides the consequential words `:assistant` knows: an "or", or a word for writing to somebody. The
         * short words for "or" mean other things in other languages, so they count only after their own word for searching.
         */
        private val ALSO = Regex(
            "(?<!\\p{L})(or|oder|ou|ask|chat|compose|write|fragen|schreiben|nachricht|demander|écrire|preguntar|escribir|mensaje|" +
                    "chiedi|scrivi|messaggio|perguntar|escrever|mensagem|vragen|schrijven|bericht)(?!\\p{L})|" +
                    "(buscar|cerca) (.* )?o |zoeken (.* )?of ",
            RegexOption.IGNORE_CASE,
        )

        /** Subject, short and long message variations of a text field. */
        private val TEXT_MESSAGES = setOf(0x30, 0x40, 0x50)

        /**
         * What a clickable control's words say it does (`:assistant`'s shared vocabulary: pay, send, call, delete,
         * navigate, confirm...). Playback and anything unclassified are decided by `app_action` itself, which knows the
         * person's words and confirms whatever it cannot classify as benign.
         */
        fun consequence(node: A11yNode, label: String? = null, role: String? = null): ConsequenceKind? {
            // What a text field says is what was typed into it, not what pressing it does.
            if (!node.clickable || node.editable) return null
            val said = listOfNotNull(node.text, node.contentDescription).joinToString(" ").ifBlank { label }
            return InAppActions.consequenceOfLabel(said, role)
        }

        /**
         * What kind of control it is, from the platform's data about it. [entry]: it opens an entry of a list. [menu]: it
         * is in a menu or a dialog over the app, whose entries do things instead of opening them.
         */
        fun role(node: A11yNode, entry: Boolean = false, menu: Boolean = false): String = when {
            node.editable -> if (onlySearches(node)) InAppActions.SEARCH_FIELD else "text_field"
            node.scrollable -> "list"
            node.clickable && toggles(node, 0) -> "switch"
            node.clickable && isTab(node) -> InAppActions.TAB
            node.clickable && searches(node) -> InAppActions.SEARCH
            node.clickable && entry -> if (menu) InAppActions.MENU_ITEM else InAppActions.ROW
            node.clickable -> "button"
            else -> node.className?.substringAfterLast('.')?.lowercase() ?: "view"
        }

        /** Pressing it turns something on or off, itself or a switch inside it. */
        private fun toggles(node: A11yNode, depth: Int): Boolean = node.checkable || depth < 3 &&
                (0 until node.childCount).any { i -> node.child(i)?.let { !it.clickable && toggles(it, depth + 1) } == true }

        /** People press this kind of thing, whether or not it says that it can be clicked. */
        internal fun isPressed(node: A11yNode): Boolean = isTab(node) || node.className?.let { PRESSED_CLASS.containsMatchIn(it) } == true

        internal fun looksUp(node: A11yNode): Boolean = onlySearches(node)

        private val PRESSED_CLASS = Regex("(Button|CheckBox|Switch|Chip|Spinner|CheckedTextView|MenuItem(View)?)$")

        /** What would count twice if it were pressed twice. */
        private val ONCE = Regex("\\b(add|next|previous|skip|play|pause|like|vote|up|down|more|less|hinzufügen|weiter|ajouter|suivant|añadir|siguiente)\\b|[+\u2212-]", RegexOption.IGNORE_CASE)

        private fun isTab(node: A11yNode): Boolean =
            node.roleDescription?.trim()?.lowercase() in TAB_NAMES || node.className?.let { TAB_CLASS.containsMatchIn(it) } == true

        private val TAB_CLASS = Regex("(ActionBar\\$|\\.)Tab(View)?$|TabLayout|NavigationBarItemView|BottomNavigationItemView")
        private val TAB_NAMES = setOf("tab", "onglet", "pestaña", "scheda", "guia", "aba", "tabblad", "registerkarte")
    }
}
