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
import dev.quantumbagel.autobahn.assistant.port.Picture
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
import java.util.Locale

/** Why operating other apps is unavailable by default (docs/COMPATIBILITY.md, "Input into a hosted app"). */
object ControlReasons {
    const val OFF: String =
        "Using apps is off. Turn it on in Assistant settings, Apps. " +
                "It works through an Android accessibility service."
    const val SERVICE_NOT_ENABLED: String =
        "Assisted control needs its accessibility service turned on in Android settings. " +
                "On Android 13 and later, allow restricted settings in App info first."

    /** Android 10 tells an accessibility service about the phone's own display only. */
    const val WINDOWS_NEED_ANDROID_11: String =
        "using an app inside a window needs Android 11 or later"

    /** The window runs, but Android lists nothing on its display. */
    const val WINDOW_NOT_REPORTED: String =
        "Android doesn't show me what is in its window right now. Try it once more"

    /** Android's question lies over the app, and only the person may answer it. */
    const val ASKS_PERMISSION: String =
        "it asks for a permission. That one is yours to answer"

    /** An app that is in both displays' layouts runs once, in the car's window. */
    const val WINDOW_ON_CAR: String =
        "it's open on your car display now. Ask me from there, or close it there first"
}

/** The default [AppControlPort]: control is unavailable, with the reason. Nothing is inspected or touched. */
class UnavailableAppControl(private val reason: String = ControlReasons.OFF) : AppControlPort {
    override val off: String get() = reason

    override fun availability(packageName: String): ControlAvailability = ControlAvailability.Unavailable(reason)

    override fun windowToken(pane: PaneId): String? = null

    override suspend fun inspect(binding: PaneBinding, find: String?): AppScreen? = null

    override suspend fun act(binding: PaneBinding, action: UiAction): ActOutcome = ActOutcome.Refused(reason)
}

// ---------------------------------------------------------------- the accessibility model, as plain interfaces

enum class NodeAction {
    CLICK, SET_TEXT,

    /** Enter on the keyboard, in the focused text field. */
    SUBMIT,
    SCROLL_FORWARD, SCROLL_BACKWARD, LONG_CLICK,

    /** A slider, to the value that the text is. */
    SET_PROGRESS,
}

/** A rectangle in the pixels of the display it is on. */
data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    operator fun contains(at: Pair<Float, Float>) = at.first >= left && at.first < right && at.second >= top && at.second < bottom

    fun holds(other: Box) = left <= other.left && top <= other.top && right >= other.right && bottom >= other.bottom

    fun within(other: Box): Box? = Box(maxOf(left, other.left), maxOf(top, other.top), minOf(right, other.right), minOf(bottom, other.bottom))
        .takeIf { it.left < it.right && it.top < it.bottom }
}

/** A control that stands somewhere between two ends: a slider, a progress bar. [settable]: it can be put elsewhere. */
data class Span(val min: Float, val max: Float, val now: Float, val settable: Boolean)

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

    /** It says that it takes a long press. */
    val longClickable: Boolean get() = false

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

    /** What it can still scroll to. A list says so itself, and stops saying it at its end. */
    val scrollsOn: Boolean get() = scrollable
    val scrollsBack: Boolean get() = scrollable

    /** An entry of a list, a grid or a row of tabs, as that collection itself says. */
    val item: Boolean get() = false

    /** What the app calls this kind of control ("Tab"), in its own language. */
    val roleDescription: String? get() = null

    /** What it is on a web page, in the browser's own fixed words ("link", "button"). Null outside of one. */
    val webRole: String? get() = null
    val checkable: Boolean get() = false
    val checked: Boolean get() = false
    val selected: Boolean get() = false

    /** Null for what doesn't open and close. */
    val expanded: Boolean? get() = null

    /** What the app says about how it stands now ("On", "3 of 5"). */
    val state: String? get() = null
    val tooltip: String? get() = null
    val heading: Boolean get() = false

    /** What the app calls the part of the screen that begins here. */
    val paneTitle: String? get() = null
    val span: Span? get() = null

    /** Something loads, and nobody can say how long. */
    val busy: Boolean get() = false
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
    /** How many controls and texts of a screen are listed, and how many are read to choose them from. */
    val maxNodes: Int = 120,
    val maxRead: Int = 1_500,
    val maxDepth: Int = 30,
    val maxLabel: Int = 100,
    val maxTypedText: Int = 500,
    /** Events in the app this soon after Autobahn's own action are taken as caused by it. */
    val ownActionWindowMs: Long = 1_000,
    /** After an action: how long to wait for the first change, then for a pause in the changes, and at most in all. */
    val firstChangeMs: Long = 1_200,
    val quietMs: Long = 350,
    val settleMs: Long = 4_000,
    /** How much longer when the app itself says that it is loading. */
    val loadMs: Long = 5_000,
    /** How long an app that was only just opened in a window may take to show up there. A big one that starts from nothing took more than 5 s. */
    val appearMs: Long = 12_000,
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
    private val language: () -> String = { Locale.getDefault().language },
) : AppControlPort {
    override val understood: Boolean get() = InAppActions.understands(language())

    /**
     * A node as it was read: the window it is in, its child-index path there, and what it looked like. [empty]: a text field
     * without [content].
     */
    private class Print(val windowId: Int, val path: String, val look: List<Any?>, val empty: Boolean)

    /** [guarded]: a password or a payment was asked for on it. */
    private class Seen(val token: String, val packageName: String, val displayId: Int, val prints: Map<String, Print>, val nodes: Map<String, UiNode>, val guarded: Boolean)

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

    /** [changes] when the last [inspect] began to read. */
    private var changesSeen = 0L

    /** What was read last. One run at a time, so there is one. */
    private var inspected: Seen? = null

    /** Android has listed the windows on a display of ours at least once. */
    private var reported = false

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
        if (windowToken(pane) == null && asksPermission(pane)) return ControlAvailability.Unavailable(ControlReasons.ASKS_PERMISSION)
        // Where a window of ours was ever seen, the device does report them, and this app just isn't up yet.
        return if (h.windows(window.displayId) == null && !reported) ControlAvailability.Unavailable(ControlReasons.WINDOW_NOT_REPORTED, passing = true)
        else ControlAvailability.Available(MECHANISM)
    }

    private fun asksPermission(pane: PaneId): Boolean =
        hosting.window(pane)?.let { host()?.windows(it.displayId) }?.any(::isPermissionPrompt) == true

    override fun generation(pane: PaneId): Long? = hosting.window(pane)?.generation?.toLong()

    override fun windowToken(pane: PaneId): String? {
        val app = paneApp(pane) ?: return null
        return find(usable(app.packageName) ?: return null, pane, app)?.let { token(it, app.packageName) }
    }

    /** The app of [pane] where it runs now, or null when it is not to be seen there. */
    private fun find(h: A11yHost, pane: PaneId, app: PaneContent.App): Found? {
        val place = if (app.mode == HostingMode.EMBEDDED) Place(hosting.window(pane) ?: return null) else Place(null)
        val windows = (h.windows(place.displayId) ?: return null).also { if (place.hosted != null) reported = true }.let { if (place.hosted != null && hosting.touches) it.map(::TouchableWindow) else it }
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

    /** Everything the app's windows show, each control judged with what stands around it. Null while there is nothing of it. */
    private fun readAll(h: A11yHost, binding: PaneBinding, found: Found, titles: Titles? = null): List<Entry>? {
        val read = ArrayList<Entry>()
        found.own.mapNotNull { w -> w.root?.let { w to it } }.ifEmpty { return null }.forEachIndexed { i, (window, root) ->
            Walk(i, window.id, found.menu && i == 0, h.dialer == binding.packageName, read, titles.takeIf { i == 0 }).node(root, "0", 0, Spot())
        }
        nameWhatIsInFields(read)
        // A text in a button is pressed with the button.
        val pressed = read.filter { UiActionKind.CLICK in it.node.actions }.mapTo(HashSet()) { it.node.id }
        read.replaceAll { e ->
            if (UiActionKind.CLICK in e.node.actions) return@replaceAll e
            val around = generateSequence(e.node.id.substringBeforeLast('.', "")) { it.substringBeforeLast('.', "") }.takeWhile { it.isNotEmpty() }.firstOrNull { it in pressed }
            if (around == null) e else e.with(e.node.copy(within = around))
        }
        return read
    }

    override suspend fun inspect(binding: PaneBinding, find: String?): AppScreen? {
        val h = usable(binding.packageName) ?: return null
        val found = current(h, binding) ?: return null
        h.followScreen(true)
        changesSeen = changes.value
        val titles = Titles()
        val read = readAll(h, binding, found, titles) ?: return null
        val roots = found.own.mapNotNull { w -> w.root?.let { w to it } }
        val listed = chosen(read, find)
        val nodes = listed.mapTo(ArrayList()) { it.node }
        if (found.windows.any { isPermissionPrompt(it) }) {
            nodes += UiNode("system-dialog", "dialog", null, emptySet(), SensitiveKind.SYSTEM_PERMISSION_DIALOG)
        }
        inspected = Seen(binding.windowToken, binding.packageName, found.place.displayId, read.associate { it.node.id to it.print }, read.associate { it.node.id to it.node }, guarded = read.any { it.node.sensitive != null })
        // Beside a field to write in it is whose page this is, and nothing else will do: the question before sending says it.
        val header = title(roots.first().second)
        val writes = read.any { it.node.actions.contains(UiActionKind.TYPE) && it.node.role !in InAppActions.LOOKS_UP && !it.node.behind }
        val title = if (writes) header else titles.best() ?: header
        return AppScreen(
            binding.windowToken, binding.packageName, nodes, title, left = read.size - listed.size,
            notice = found.own.size == 1 && isNotice(read.map { it.node }), loading = titles.busy,
        )
    }

    /**
     * A button without a name that stands in a text field empties it. A model that takes it for the one that searches types, clears and types
     * again without end, so it is told.
     */
    private fun nameWhatIsInFields(read: MutableList<Entry>) {
        val fields = read.filter { UiActionKind.TYPE in it.node.actions }.mapNotNull { it.box }
        if (fields.isEmpty()) return
        read.replaceAll { e ->
            val n = e.node
            val inside = n.label == null && n.name == null && UiActionKind.CLICK in n.actions && UiActionKind.TYPE !in n.actions && e.box?.let { b -> fields.any { it != b && it.holds(b) } } == true
            if (inside) e.with(n.copy(name = "clear")) else e
        }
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
        var left = bounds.maxRead
        fun walk(node: A11yNode, path: String, depth: Int) {
            if (left-- <= 0 || depth > bounds.maxDepth || !node.visible || node.scrollable || node.item ||
                node.className?.let { LISTS.containsMatchIn(it) } == true
            ) return
            if (node.editable) {
                if (role(node) !in InAppActions.LOOKS_UP) {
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

    /** One control or text as it was read. The lower its [rank], the sooner it is listed. */
    private class Entry(val node: UiNode, val print: Print, val rank: Int, val box: Box?) {
        fun with(node: UiNode) = Entry(node, print, rank, box)
    }

    /** What the front window says it shows, best first, and whether it is still loading. */
    private class Titles {
        var pane: String? = null
        var named: String? = null
        var heading: String? = null
        var busy = false
        fun best(): String? = pane ?: named ?: heading
    }

    /**
     * The part of a screen that is listed: what [find] asks for, or else as much as there is room for. A long page doesn't push
     * out the app's own bar at its end, and of two texts and a button the button is worth more.
     */
    private fun chosen(read: List<Entry>, find: String?): List<Entry> {
        val wanted = find?.lowercase()?.split(NOT_WORDS)?.filter { it.isNotEmpty() }.orEmpty()
        fun Entry.has(): Int = listOfNotNull(node.label, node.name, node.value).joinToString(" ").lowercase().let { says -> wanted.count { it in says } }
        // What has all of the words, or if nothing does, what has the most of them.
        val best = if (wanted.isEmpty()) 0 else read.maxOfOrNull { it.has() }?.coerceAtLeast(1) ?: 1
        val some = if (wanted.isEmpty()) read else read.filter { it.has() == best }
        if (some.size <= bounds.maxNodes) return some
        val kept = some.sortedBy { it.rank }.take(bounds.maxNodes).toSet()
        return some.filter { it in kept }
    }

    /** The app only says something: a few words, and nothing to press but what closes them or agrees. */
    private fun isNotice(nodes: List<UiNode>): Boolean {
        val pressable = nodes.filter { n -> n.actions.any { it != UiActionKind.SCROLL_FORWARD && it != UiActionKind.SCROLL_BACKWARD } }
        return nodes.size <= NOTICE_NODES && pressable.size in 1..3 && pressable.all { UiActionKind.CLICK in it.actions && UiActionKind.TYPE !in it.actions } &&
                pressable.any { InAppActions.closes(it.label) || InAppActions.saysLittle(it.label) } && nodes.any { it.actions.isEmpty() && it.label != null }
    }

    override fun emptyFields(binding: PaneBinding): Set<String> =
        inspected?.takeIf { it.token == binding.windowToken }?.prints?.filterValues { it.empty }?.keys.orEmpty()

    override suspend fun act(binding: PaneBinding, action: UiAction): ActOutcome {
        val h = usable(binding.packageName) ?: return ActOutcome.Refused("assisted control isn't available right now")
        val found = current(h, binding) ?: return ActOutcome.Gone
        if (found.windows.any { isPermissionPrompt(it) }) {
            return ActOutcome.Refused("a permission prompt is showing. That one is yours to answer")
        }
        if (action.kind == UiActionKind.ADDRESS_BAR) {
            val hosted = found.place.hosted?.takeIf { hosting.touches } ?: return ActOutcome.Refused("its address bar can't be opened here")
            return own(binding, action) { hosting.addressBar(hosted) }
        }
        if (action.kind == UiActionKind.SEARCH) {
            val hosted = found.place.hosted?.takeIf { hosting.touches } ?: return ActOutcome.Refused("it can't be asked to search here")
            return own(binding, action) { hosting.search(hosted, action.text.orEmpty()) }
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
        val seen = inspected?.nodes?.get(id)
        if ((action.kind == UiActionKind.CLICK || action.kind == UiActionKind.HOLD) && seen != null) {
            if (!node.clickable && seen.within != null) return ActOutcome.Refused("that text is a part of a button. Press the button")
            // What it does was judged by what stands around it, and in the same place there can be another dialog by now.
            if (seen.consequence != null || seen.around != null || seen.dialog) {
                val now = readAll(h, binding, found)?.firstOrNull { it.node.id == id }?.node
                if (now == null || now.around != seen.around || now.consequence != seen.consequence || now.sensitive != seen.sensitive || now.label != seen.label) return ActOutcome.Stale
            }
        }
        return when (action.kind) {
            UiActionKind.CLICK -> when {
                !node.clickable && !(action.anyway && !node.editable && hosting.touches && label(node)?.let { PAYS.matches(it) } != true) ->
                    ActOutcome.Refused("that control cannot be clicked")

                !node.clickable || node.onlyByTouch -> {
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
                        else -> mayPressAgain(id) && withTimeoutOrNull(bounds.firstChangeMs) { changes.first { it != changesBeforeAct } } == null &&
                                // The person's finger ended the run while this waited.
                                inspected != null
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
                val field = opened(binding, action, found, print, node)
                own(binding, action) { field.perform(NodeAction.SET_TEXT, text).also { if (it) entered = text.trim() } }
            }

            UiActionKind.SUBMIT -> when {
                !node.submittable && !(action.anyway && node.editable && !node.multiLine && hosting.touches) -> ActOutcome.Refused("that field doesn't take Enter")
                !node.submittable || node.entersByKey -> {
                    val hosted = found.place.hosted ?: return ActOutcome.Refused("that field doesn't take Enter")
                    // The key goes to whatever has the focus, so that has to be this field.
                    if (node.focused || opened(binding, action, found, print, node).focused) own(binding, action) { hosting.enter(hosted) }
                    else ActOutcome.Refused("that field doesn't take Enter")
                }

                else -> own(binding, action) { node.perform(NodeAction.SUBMIT, null) }
            }

            UiActionKind.SCROLL_FORWARD, UiActionKind.SCROLL_BACKWARD -> if (!node.scrollable) {
                ActOutcome.Refused("that control does not scroll")
            } else if (!(if (action.kind == UiActionKind.SCROLL_FORWARD) node.scrollsOn else node.scrollsBack)) {
                ActOutcome.Refused("it doesn't scroll any further that way")
            } else {
                val a =
                    if (action.kind == UiActionKind.SCROLL_FORWARD) NodeAction.SCROLL_FORWARD else NodeAction.SCROLL_BACKWARD
                own(binding, action) { node.perform(a, null) }
            }

            UiActionKind.HOLD -> if (node.longClickable) own(binding, action) { node.perform(NodeAction.LONG_CLICK, null) } else byFinger(binding, action, found, print.windowId, node, null)

            UiActionKind.SET -> {
                val part = action.text?.toFloatOrNull()?.takeIf { it in 0f..100f } ?: return ActOutcome.Refused("how far?")
                val span = node.span?.takeIf { it.settable && it.max > it.min } ?: return ActOutcome.Refused("that is no slider that can be set")
                own(binding, action) { node.perform(NodeAction.SET_PROGRESS, "${span.min + (span.max - span.min) * part / 100}") }
            }

            UiActionKind.DRAG -> {
                val onto = inspected?.prints?.get(action.text) ?: return ActOutcome.Refused("where to?")
                val to = find(found, onto) ?: return ActOutcome.Stale
                if (sensitivity(to, label(to)) != null) return ActOutcome.Refused("that control is off limits")
                byFinger(binding, action, found, print.windowId, node, freePlace(found, onto.windowId, to) ?: return ActOutcome.Refused("where it goes is covered or off the screen"))
            }

            UiActionKind.BACK, UiActionKind.ADDRESS_BAR, UiActionKind.SEARCH -> ActOutcome.Refused("unreachable")
        }
    }

    /** What was last shown of an app, and how big its display is. */
    private class Pictured(val token: String, val width: Int, val height: Int)

    private var pictured: Pictured? = null

    /** The window of [binding] while nothing but the app is in front there and nothing on it is to be kept from the service. */
    private fun shownAlone(binding: PaneBinding): HostedWindow? {
        val h = usable(binding.packageName) ?: return null
        val found = current(h, binding) ?: return null
        if (found.windows.any { isPermissionPrompt(it) } || readAll(h, binding, found)?.any { it.node.sensitive != null } != false) return null
        return found.place.hosted
    }

    override suspend fun picture(binding: PaneBinding): Picture? {
        val shown = hosting.picture(shownAlone(binding) ?: return null) ?: return null
        // While it was taken a password can have been asked for.
        if (shownAlone(binding) == null) return null.also { shown.picture.drop() }
        pictured = Pictured(binding.windowToken, shown.displayWidth, shown.displayHeight)
        return shown.picture
    }

    override suspend fun touch(binding: PaneBinding, x: Float, y: Float): ActOutcome {
        val size = pictured?.takeIf { it.token == binding.windowToken } ?: return ActOutcome.Refused("I haven't seen a picture of it")
        if (usable(binding.packageName)?.let { current(it, binding) } == null) return ActOutcome.Gone
        val hosted = shownAlone(binding) ?: return ActOutcome.Refused("something on it is off limits")
        return own(binding, UiAction(UiActionKind.CLICK)) { hosting.tap(hosted, x * size.width, y * size.height) }
    }

    /** [node], pressed as a finger does it: one tap in it, at a place where nothing else is. */
    private suspend fun press(binding: PaneBinding, action: UiAction, found: Found, windowId: Int, node: A11yNode): ActOutcome {
        val hosted = found.place.hosted ?: return ActOutcome.Refused("that control cannot be clicked")
        val at = freePlace(found, windowId, node) ?: return ActOutcome.Refused("that control is covered or off the screen")
        return own(binding, action) { hosting.tap(hosted, at.first, at.second) }
    }

    /** A long press on [node], let go at [to] if that is given. */
    private suspend fun byFinger(binding: PaneBinding, action: UiAction, found: Found, windowId: Int, node: A11yNode, to: Pair<Float, Float>?): ActOutcome {
        val hosted = found.place.hosted?.takeIf { hosting.touches } ?: return ActOutcome.Refused("that can't be done here")
        if (label(node)?.let { PAYS.matches(it) } == true) return ActOutcome.Refused("that one is yours to press")
        val at = freePlace(found, windowId, node) ?: return ActOutcome.Refused("that control is covered or off the screen")
        return own(binding, action) { hosting.hold(hosted, at, to) }
    }

    /** Where in [node] a tap reaches it and nothing else, the middle first. The window's display is the app's alone, so its pixels are the window's. */
    private fun freePlace(found: Found, windowId: Int, node: A11yNode): Pair<Float, Float>? {
        val window = found.own.firstOrNull { it.id == windowId } ?: return null
        val whole = node.box ?: return null
        val box = window.box?.let { whole.within(it) ?: return null } ?: whole
        // Windows over it (a menu, the keyboard), and other controls that share its place and come after it, for they are drawn later. What
        // is around it isn't in the way, and neither is a picture or a text: a page's background can reach under the bar at its edge.
        val inTheWay = found.windows.takeWhile { it.id != windowId }.mapNotNullTo(ArrayList()) { it.box }
        val own = look(node)
        // A text that stands alone has nobody to answer for what is under it, whatever comes first in the tree.
        val loose = !node.clickable && !node.editable
        var reached = false
        var left = bounds.maxRead
        fun search(at: A11yNode, depth: Int) {
            if (left-- <= 0 || depth > bounds.maxDepth || !at.visible) return
            if (loose && (at.clickable || at.editable)) at.box?.let { inTheWay += it }
            else if (!reached) reached = at.box == whole && look(at) == own
            else if (at.editable || at.clickable && (!at.onlyByTouch || isPressed(at))) at.box?.takeIf { !it.holds(whole) }?.let { inTheWay += it }
            for (i in 0 until at.childCount) at.child(i)?.let { search(it, depth + 1) }
        }
        window.root?.let { search(it, 0) }
        val places = listOf(0.5f, 0.25f, 0.75f)
        return places.flatMap { y -> places.map { x -> (box.left + (box.right - box.left) * x) to (box.top + (box.bottom - box.top) * y) } }
            .firstOrNull { at -> inTheWay.none { at in it } }
    }

    /**
     * The field to type in for [node]. A browser's address bar and many search bars are only a picture of one until they are
     * pressed: they take text then, but no Enter. Others take text only with the focus. So such a field is pressed first, and the one that
     * opens, or has the focus then, is it.
     */
    private suspend fun opened(binding: PaneBinding, action: UiAction, found: Found, print: Print, node: A11yNode): A11yNode {
        if (node.focused || node.submittable && !node.entersByKey) return node
        val press = UiAction(UiActionKind.CLICK, action.nodeId)
        when {
            node.clickable && (role(node) in InAppActions.LOOKS_UP || !node.takesText) -> own(binding, press) { node.perform(NodeAction.CLICK, null) }
            !node.takesText || action.kind == UiActionKind.SUBMIT -> if (press(binding, press, found, print.windowId, node) != ActOutcome.Done) return node
            else -> return node
        }
        return withTimeoutOrNull(bounds.firstChangeMs) {
            var field: A11yNode? = null
            while (field == null) {
                delay(APPEAR_POLL_MS)
                field = usable(binding.packageName)?.let { current(it, binding) }?.own?.firstNotNullOfOrNull { w -> w.root?.let(::ready) }
            }
            field
        } ?: node
    }

    /** The field in [root] that has the focus, or that looks something up and takes Enter by itself. */
    private fun ready(root: A11yNode): A11yNode? {
        var left = bounds.maxRead
        fun search(node: A11yNode, depth: Int): A11yNode? {
            if (left-- <= 0 || depth > bounds.maxDepth || !node.visible) return null
            if (node.editable && node.focused || node.submittable && !node.entersByKey && role(node) in InAppActions.LOOKS_UP) return node
            return (0 until node.childCount).firstNotNullOfOrNull { i -> node.child(i)?.let { search(it, depth + 1) } }
        }
        return search(root, 0)
    }

    /** Whether pressing [node] a second time can't do anything twice, for a click that nothing came of. */
    private fun mayPressAgain(id: String): Boolean = inspected?.nodes?.get(id)?.let(InAppActions::mayRepeat) == true

    override suspend fun awaitWindow(pane: PaneId): String? {
        windowToken(pane)?.let { return it }
        val app = paneApp(pane)?.takeIf { it.mode == HostingMode.EMBEDDED && !hosting.shownElsewhere(pane) } ?: return null
        if (usable(app.packageName)?.seesOtherDisplays != true) return null
        return withTimeoutOrNull(bounds.appearMs) {
            var token: String? = null
            while (token == null && !asksPermission(pane)) {
                delay(APPEAR_POLL_MS)
                token = windowToken(pane)
            }
            token
        }
    }

    override suspend fun changed(binding: PaneBinding, withinMs: Long): Boolean {
        val since = changesSeen
        if (withTimeoutOrNull(withinMs) { changes.first { it != since } } == null) return false
        // Events come in bursts, and reading a screen in the middle of one is work for nothing.
        delay(BURST_MS)
        return true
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
        // It is quiet, but the app shows that something is still to come: a page, the next part of a list.
        withTimeoutOrNull(bounds.loadMs) {
            while (epochs[binding.packageName] == epoch && usable(binding.packageName)?.let { current(it, binding) }?.own?.any { w -> w.root?.let(::loads) == true } == true) {
                delay(LOAD_POLL_MS)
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

    /**
     * What is known on the way down to a node. [opens]: the control that opens the list entry it is in. [listed]: something just
     * above it scrolls, and [scrolls]: anything above it does. [told]: what the control around it is already called.
     */
    private data class Spot(
        val opens: Any? = null, val listed: Boolean = false, val scrolls: Boolean = false, val told: String = "", val dialog: Boolean = false,
        val above: List<A11yNode> = emptyList(), val web: Boolean = false,
    )

    /** Reads window [index] (0 is the front one) of the app into [out], and what it calls itself into [titles]. */
    private inner class Walk(
        private val index: Int,
        private val windowId: Int,
        private val menu: Boolean,
        private val calls: Boolean,
        private val out: MutableList<Entry>,
        private val titles: Titles?,
    ) {
        private var left = bounds.maxRead * 2

        fun node(node: A11yNode, path: String, depth: Int, spot: Spot) {
            if (left-- <= 0 || out.size >= bounds.maxRead || depth > bounds.maxDepth || !node.visible) return
            titles?.let { t ->
                if (loading(node)) t.busy = true
                if (t.pane == null) t.pane = node.paneTitle?.trim()?.takeIf { it.isNotEmpty() }
            }
            val dialog = menu || spot.dialog || isDialog(node)
            val label = label(node)
            val sensitive = sensitivity(node, label)
            val actions = buildSet {
                if (node.enabled && node.clickable) add(UiActionKind.CLICK)
                if (node.enabled && node.editable) {
                    add(UiActionKind.TYPE)
                    if (node.submittable) add(UiActionKind.SUBMIT)
                }
                if (node.enabled && node.scrollsOn) add(UiActionKind.SCROLL_FORWARD)
                if (node.enabled && node.scrollsBack) add(UiActionKind.SCROLL_BACKWARD)
            }
            val own = if (node.item) opener(node, path) else spot.opens
            val repeats = actions.isEmpty() && label != null && label.lowercase() in spot.told
            if (!repeats && (label != null || actions.isNotEmpty() || sensitive != null)) {
                val id = if (index == 0) path else "$index:$path"
                val entry = own == path || (spot.listed && node.clickable && own == null && texts(node).size > 1)
                val role = role(node, entry, menu)
                // What is in a password or card field is nobody's to read. Its name says what it is for.
                val says = if (sensitive != null && node.editable) names(node).firstOrNull() else shown(node, label)
                val little = node.clickable && !node.editable && InAppActions.saysLittle(label)
                val on = switched(node, 0)
                val read = UiNode(
                    id, role, says, if (sensitive == null) actions else emptySet(), sensitive,
                    consequence = ConsequenceKind.PLACE_CALL.takeIf { calls && role == InAppActions.ROW },
                    behind = index > 0,
                    name = if (little) node.tooltip?.trim()?.takeIf { it.isNotEmpty() && it != label } ?: makersName(node) else null,
                    around = if (node.clickable && !node.editable && (dialog || little)) around(node, spot.above, dialog) else null,
                    dialog = dialog && node.clickable,
                    on = on, chosen = node.selected || (role == InAppActions.OPTION && on == true),
                    open = node.expanded, value = value(node, on), byKey = node.entersByKey, web = spot.web,
                )
                val judged = read.copy(consequence = InAppActions.consequenceOf(read).takeIf { node.clickable && !node.editable })
                out += Entry(judged, Print(windowId, path, look(node), empty = node.editable && content(node) == null), rank(judged, node, spot.scrolls), node.box.takeIf { node.editable || node.clickable && judged.label == null })
                if (actions.isEmpty() && label != null) titles?.let { t ->
                    if (t.heading == null && node.heading) t.heading = label
                    if (t.named == null && !spot.scrolls && node.viewId?.let { TITLE_ID.containsMatchIn(it) } == true) t.named = label
                }
            }
            val told = if (node.clickable && label != null) label.lowercase() else spot.told
            val below = Spot(
                own, listed = node.scrollable || (spot.listed && !node.clickable), scrolls = spot.scrolls || node.scrollable, told, dialog,
                above = (spot.above + node).takeLast(ABOVE), web = spot.web || node.webRole != null || node.className?.endsWith("WebView") == true,
            )
            for (i in 0 until node.childCount) {
                if (out.size >= bounds.maxRead) return
                node.child(i)?.let { node(it, "$path.$i", depth + 1, below) }
            }
        }

        private fun rank(n: UiNode, node: A11yNode, scrolls: Boolean): Int = when {
            n.behind -> 4
            node.editable || n.sensitive != null || n.dialog || n.role == InAppActions.TAB -> 0
            n.actions.isNotEmpty() -> if (scrolls) 1 else 0
            node.heading -> 1
            else -> 2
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
        var left = bounds.maxRead * 2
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
        // A list that was filled anew can have fewer by now, and Android throws for one that isn't there.
        for (i in parts.drop(1)) node = (if (i in 0 until node.childCount) node.child(i) else null) ?: return null
        return node
    }

    /**
     * The texts beside [node] that aren't controls: those of the nearest thing around it that has any, or in a [dialog] all of it.
     */
    private fun around(node: A11yNode, above: List<A11yNode>, dialog: Boolean): String? {
        val near = above.asReversed()
        for ((i, at) in near.withIndex()) {
            val found = LinkedHashSet<String>()
            var left = AROUND_NODES
            fun search(n: A11yNode, depth: Int) {
                for (c in 0 until n.childCount) {
                    if (left-- <= 0 || found.size >= AROUND_TEXTS) return
                    val child = n.child(c)?.takeIf { it.visible && !it.editable && !it.clickable } ?: continue
                    (child.text ?: child.contentDescription)?.trim()?.takeIf { it.isNotEmpty() }?.let { found += it }
                    if (depth < bounds.maxDepth) search(child, depth + 1)
                }
            }
            search(at, 0)
            // In a dialog the button is often in a row of its own, two steps away from what it is about.
            val enough = if (dialog) i == near.lastIndex || isDialog(at) else found.isNotEmpty()
            if (enough && found.isNotEmpty()) return found.joinToString(" ").take(AROUND_CHARS)
        }
        return null
    }

    /** What its maker calls [node] in the code, without the words for what kind of thing it is: "btn_send" is "send". */
    private fun makersName(node: A11yNode): String? = idWords(node)?.replace(CAMEL, " ")?.lowercase()?.split(NOT_WORDS)
        ?.filter { it.isNotEmpty() && it !in KIND_WORDS && !it.all(Char::isDigit) }?.joinToString(" ")?.takeIf { it.length > 1 }

    /** Whether it is on, for something that can be: itself, or the switch that pressing it moves. */
    private fun switched(node: A11yNode, depth: Int): Boolean? = when {
        node.checkable -> node.checked
        depth > 0 && node.clickable || depth >= 3 || !node.clickable && depth == 0 -> null
        else -> (0 until node.childCount).firstNotNullOfOrNull { i -> node.child(i)?.let { switched(it, depth + 1) } }
    }

    private fun value(node: A11yNode, on: Boolean?): String? {
        val span = node.span
        return when {
            !node.state.isNullOrBlank() && on == null -> node.state!!.trim().take(bounds.maxLabel)
            span != null && span.max > span.min -> "${((span.now - span.min) / (span.max - span.min) * 100).toInt()} %"
            else -> null
        }
    }

    /** What the node says of itself, or for something that can be pressed, what the texts in it say. */
    private fun label(node: A11yNode): String? =
        (listOf(node.text, node.contentDescription, node.hint).firstOrNull { !it.isNullOrBlank() }
            ?: if (node.clickable && !node.editable) texts(node).joinToString(InAppActions.ROW_PARTS) else null)
            ?.trim()?.takeIf { it.isNotEmpty() }?.let(::cut)

    /** What a control does often stands at the end of a long name: "... - play video". */
    private fun cut(text: String): String =
        if (text.length <= bounds.maxLabel) text else text.take(bounds.maxLabel - LABEL_END - 1).trimEnd() + "\u2026" + text.takeLast(LABEL_END)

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
        private const val LABEL_END = 24

        const val MECHANISM: String = "assisted control (accessibility service the person enabled)"

        /** `android.view.Display.DEFAULT_DISPLAY`. */
        const val PHONE_DISPLAY: Int = 0

        private val PERMISSION_PACKAGES = setOf(
            "com.google.android.permissioncontroller",
            "com.android.permissioncontroller",
            "com.android.packageinstaller",
        )
        private const val APPEAR_POLL_MS = 150L
        private const val BURST_MS = 40L

        /** Lists too short to scroll say so by their class only. */
        private val LISTS = Regex("(Recycler|List|Grid|Scroll)View|ViewPager")

        /** How deep a list entry, a button's text or a search field is looked for, and how many texts make a label. */
        private const val SEARCH_DEPTH = 6
        private const val LABEL_PARTS = 3

        /** No path: a list entry with several controls, none of which opens it. */
        private const val NOTHING = "-"

        private const val LOAD_POLL_MS = 250L

        /** How far up, and how much of it, the text beside a control is looked for. */
        private const val ABOVE = 6
        private const val AROUND_NODES = 80
        private const val AROUND_TEXTS = 10
        private const val AROUND_CHARS = 400

        /** A message of the app's has no more than this. */
        private const val NOTICE_NODES = 8
        private val NOT_WORDS = Regex("[^\\p{L}\\p{N}]+")
        private val TITLE_ID = Regex("/(toolbar_|action_bar_|page_|screen_|header_|main_)?title$", RegexOption.IGNORE_CASE)
        private val LOADS_ID = Regex("load|toolbar_progress|page_progress", RegexOption.IGNORE_CASE)

        /** What a control's name in the code says about its kind and place, and not about what it does. */
        private val KIND_WORDS = setOf(
            "btn", "button", "image", "img", "icon", "ic", "iv", "ib", "view", "layout", "container", "wrapper", "root", "item", "fab", "bar", "row", "cell", "tile",
            "frame", "holder", "group", "text", "txt", "tv", "touch", "target", "area", "left", "right", "top", "bottom", "start", "end", "primary", "secondary",
            "main", "content", "toolbar", "id", "the", "ripple", "click", "clickable", "action",
        )

        private fun isDialog(node: A11yNode): Boolean =
            node.webRole in WEB_DIALOGS || node.className?.substringAfterLast('.')?.endsWith("Dialog") == true
        private val WEB_DIALOGS = setOf("dialog", "alertDialog")

        /** Something is still on its way, by what the app shows for it. */
        private fun loading(node: A11yNode): Boolean = node.busy ||
                node.span?.let { it.now < it.max } == true && node.viewId?.let { LOADS_ID.containsMatchIn(it) } == true

        /** The same anywhere in the first part of a screen. */
        private fun loads(root: A11yNode): Boolean {
            var left = 300
            fun search(node: A11yNode, depth: Int): Boolean = left-- > 0 && depth <= 30 && node.visible &&
                    (loading(node) || (0 until node.childCount).any { i -> node.child(i)?.let { search(it, depth + 1) } == true })
            return search(root, 0)
        }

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

        /** A browser's address bar. What it takes is an address or a search, whatever its hint says besides. */
        private fun isAddress(node: A11yNode): Boolean =
            node.viewId?.let { ADDRESS_ID.containsMatchIn(it) } == true || names(node).any { ADDRESS_HINT.containsMatchIn(it) }
        private val ADDRESS_ID = Regex("/(url_bar|location_bar(_edit_text)?|address_?bar|url_?field|omnibox(_?text)?|mozac_browser_toolbar_url_view|mozac_browser_toolbar_edit_url_view|url)$", RegexOption.IGNORE_CASE)
        private val ADDRESS_HINT = Regex(
            "(search|such\\w*|recherch\\w*|busca\\w*|cerca|zoek\\w*|pesquis\\w*).{1,30}\\b(url|web ?address|address|webadresse|adresse|dirección|indirizzo|endereço|adres)\\b|^(url|web ?address|webadresse)$",
            RegexOption.IGNORE_CASE,
        )

        /** A field for writing to somebody, by its input type or by what it says. */
        private fun writes(node: A11yNode): Boolean =
            node.inputType and CLASS_MASK == CLASS_TEXT && node.inputType and VARIATION_MASK in TEXT_MESSAGES ||
                    names(node).any { WRITES.containsMatchIn(it) }
        private val WRITES = Regex(
            "(?<!\\p{L})(message|reply|comment|chat|text message|say something|nachricht|antwort(en)?|kommentar|message|répon(se|dre)|commentaire|mensaje|respuesta|responder|comentario|" +
                    "messaggio|rispost?a|rispondi|commento|mensagem|resposta|comentário|bericht|antwoord|reactie)(?!\\p{L})",
            RegexOption.IGNORE_CASE,
        )

        /**
         * A text field that does nothing but look things up. Enter in one is not asked about, so a single sign of another
         * use ("Search or send a message", the id of a message field, a message's input type) makes it an ordinary field.
         */
        private fun onlySearches(node: A11yNode): Boolean {
            val message = node.inputType and CLASS_MASK == CLASS_TEXT && node.inputType and VARIATION_MASK in TEXT_MESSAGES
            return searches(node) && !message && names(node).none { ALSO.containsMatchIn(it.replace(ASKS_A_MACHINE, " ")) }
        }

        /** "Search or ask YouTube": whoever is asked there is no person. */
        private val ASKS_A_MACHINE = Regex(
            "(or|oder|ou|o|of) (ask|frag\\p{L}*|demand\\p{L}*|pregunt\\p{L}*|chied\\p{L}*|pergunt\\p{L}*|vra\\p{L}*) (youtube|google|gemini|amazon|rufus|alexa|copilot|spotify|ai|ki|ia)\\b", RegexOption.IGNORE_CASE,
        )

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
         * What kind of control it is, from the platform's data about it. [entry]: it opens an entry of a list. [menu]: it
         * is in a menu or a dialog over the app, whose entries do things instead of opening them.
         */
        fun role(node: A11yNode, entry: Boolean = false, menu: Boolean = false): String = when {
            node.editable -> when {
                isAddress(node) -> InAppActions.ADDRESS_FIELD
                onlySearches(node) -> InAppActions.SEARCH_FIELD
                writes(node) -> InAppActions.MESSAGE_FIELD
                else -> "text_field"
            }
            node.span?.settable == true -> InAppActions.SLIDER
            node.webRole == "link" || node.clickable && node.roleDescription?.trim()?.lowercase() in LINK_NAMES -> InAppActions.LINK
            node.scrollable && !node.clickable -> "list"
            node.clickable && (node.webRole == "radioButton" || isOption(node)) -> InAppActions.OPTION
            node.clickable && toggles(node, 0) -> InAppActions.SWITCH
            node.clickable && isTab(node) -> InAppActions.TAB
            node.clickable && searches(node) -> InAppActions.SEARCH
            node.clickable && entry -> if (menu) InAppActions.MENU_ITEM else InAppActions.ROW
            node.clickable -> "button"
            node.scrollable -> "list"
            node.heading -> "heading"
            node.webRole != null -> "text"
            else -> node.className?.substringAfterLast('.')?.lowercase() ?: "view"
        }

        /** Pressing it turns something on or off, itself or a switch inside it. */
        private fun toggles(node: A11yNode, depth: Int): Boolean = node.checkable || depth < 3 &&
                (0 until node.childCount).any { i -> node.child(i)?.let { !it.clickable && toggles(it, depth + 1) } == true }

        /** People press this kind of thing, whether or not it says that it can be clicked. */
        internal fun isPressed(node: A11yNode): Boolean = isTab(node) || node.className?.let { PRESSED_CLASS.containsMatchIn(it) } == true

        internal fun looksUp(node: A11yNode): Boolean = isAddress(node) || onlySearches(node)

        private val PRESSED_CLASS = Regex("(Button|CheckBox|Switch|Chip|Spinner|CheckedTextView|MenuItem(View)?)$")

        private fun isTab(node: A11yNode): Boolean =
            node.roleDescription?.trim()?.lowercase() in TAB_NAMES || node.className?.let { TAB_CLASS.containsMatchIn(it) } == true

        private fun isOption(node: A11yNode): Boolean = node.className?.let { OPTION_CLASS.containsMatchIn(it) } == true
        private val OPTION_CLASS = Regex("RadioButton$|\\.Chip$")
        private val LINK_NAMES = setOf("link", "lien", "enlace", "collegamento", "koppeling")
        private val TAB_CLASS = Regex("(ActionBar\\$|\\.)Tab(View)?$|TabLayout|NavigationBarItemView|BottomNavigationItemView")
        private val TAB_NAMES = setOf("tab", "onglet", "pestaña", "scheda", "guia", "aba", "tabblad", "registerkarte")
    }
}
