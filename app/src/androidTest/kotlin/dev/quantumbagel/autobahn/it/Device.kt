// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.it

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.app.UiAutomation
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dev.quantumbagel.autobahn.AutobahnApplication
import dev.quantumbagel.autobahn.MainActivity
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.core.geometry.RectPx
import dev.quantumbagel.autobahn.core.geometry.SolvedLayout
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.developer.DeveloperToolsImpl
import dev.quantumbagel.autobahn.home.HomeUiState
import dev.quantumbagel.autobahn.home.Sheet
import dev.quantumbagel.autobahn.ui.SheetPlacement
import dev.quantumbagel.autobahn.windows.EnableGuide
import dev.quantumbagel.autobahn.windows.ModeState
import dev.quantumbagel.autobahn.windows.wire.Wire
import org.junit.Assert.fail
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * The suite's hands and eyes. Hands: real touches injected through the instrumentation into Autobahn's own window,
 * at points computed from `:core`'s solved layout (the same geometry the renderer draws). Eyes: Home's state holder,
 * `:core`, `:vehicle`, `:car` and `:windows` state, accessibility look-ups of Autobahn's own nodes, and pixel copies
 * of Autobahn's own surfaces. Observations go to logcat (tag [TAG]) and to `files/it-observations.txt`.
 */
object Device {
    const val TAG = "AutobahnAppIt"

    /** The Clock app of this device (`ACTION_SHOW_ALARMS`, override `-e clockPackage`); AOSP DeskClock as the fallback. */
    val CLOCK_APP: String by lazy { ClockApp.resolve() }
    val clockIsAosp: Boolean get() = CLOCK_APP == ClockApp.AOSP

    /** The Clock app's own launcher label (the picker row), "Clock" when it cannot be read. */
    val CLOCK_LABEL: String by lazy {
        val pm = instrumentation.targetContext.packageManager
        try {
            pm.getApplicationInfo(CLOCK_APP, 0).loadLabel(pm).toString()
        } catch (e: android.content.pm.PackageManager.NameNotFoundException) {
            "Clock"
        }
    }

    val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    val ui: UiAutomation by lazy { instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES) }
    val app: AutobahnApplication get() = instrumentation.targetContext.applicationContext as AutobahnApplication
    val container: AppContainer get() = app.container
    val home: HomeUiState get() = container.controller.state.value

    /** What the car display shows: a layout of its own. */
    val onCar: HomeUiState get() = container.controller.carState.value

    /** The simulated car starts with the phone's layout, like a car that never connected. Call it while none is connected. */
    fun forgetCarLayouts() {
        app.filesDir.resolve(AppContainer.SCREENS_DIR).resolve("cars").deleteRecursively()
    }
    val developer: DeveloperToolsImpl get() = container.developer as DeveloperToolsImpl

    private val frames by lazy { HandlerThread("it-frames").apply { start() } }

    fun observe(test: String, key: String, value: Any?) {
        val line = "$test | $key = $value"
        Log.i(TAG, line)
        File(instrumentation.targetContext.filesDir, "it-observations.txt").appendText(line + "\n")
    }

    fun string(id: Int, vararg args: Any): String = instrumentation.targetContext.getString(id, *args)

    fun await(what: String, timeoutMs: Long = 10_000, condition: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < end) {
            if (runCatching(condition).getOrDefault(false)) return
            SystemClock.sleep(50)
        }
        if (!condition()) fail("timed out after $timeoutMs ms waiting for: $what")
    }

    fun <T> onMain(block: () -> T): T {
        val ref = AtomicReference<T>()
        instrumentation.runOnMainSync { ref.set(block()) }
        return ref.get()
    }

    /**
     * Starts Autobahn's activity, fails at once when the device is locked, and keeps the screen on for as long as the
     * activity lives (a window flag of the activity under test; no setting is changed), so a retail screen timeout cannot
     * lock the device in the middle of a long test.
     *
     * Home needs App windows, and [home] is ready behind the required page too, so this waits for the companion first.
     * [appWindows] false is for the tests of that page.
     */
    fun launch(appWindows: Boolean = true): ActivityScenario<MainActivity> {
        wake()
        if (appWindows) awaitAppWindows()
        val s = ActivityScenario.launch(MainActivity::class.java)
        s.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        instrumentation.waitForIdleSync()
        return s
    }

    // ------------------------------------------------------------------------------------------------ App windows

    /** The companion finds the app's new process by itself, within a few seconds of the instrumentation's start. */
    fun awaitAppWindows() {
        try {
            await("App windows on (companion connected)", 15_000) { container.windows.mode.value is ModeState.On }
        } catch (e: AssertionError) {
            throw AssertionError(
                "${e.message}; mode is ${container.windows.mode.value}. Start the companion with: ${container.windows.guide.command}",
                e,
            )
        }
    }

    fun companionRunning(): Boolean = shell("ps -A -o NAME").lines().any { it.trim() == Wire.PROCESS_NAME }

    /** For the tests that start with App windows off: a companion still running would connect in the middle of them. */
    fun requireNoCompanion() {
        val mode = container.windows.mode.value
        check(!companionRunning() && mode == ModeState.Off) {
            "This test starts without the companion (mode is $mode): run `adb shell pkill ${Wire.PROCESS_NAME}` first"
        }
    }

    /** Starts the companion as the instrumentation's shell user, with the command the page shows, and waits for On. */
    fun startCompanion() {
        // No shell interprets the command here, so `env` sets its CLASSPATH.
        val said = shell("env ${EnableGuide.deviceCommand(container.windows.guide.apkPath).text}")
        observe("startCompanion", "output", said.trim())
        awaitAppWindows()
    }

    fun requiredPageShown(): Boolean = node(string(R.string.windows_required_title)) != null

    private fun pastRequiredPage(): Boolean =
        node(string(R.string.first_title)) != null || node(string(R.string.rail_home)) != null

    /** The required App windows page is on screen, with neither the first question nor Home. */
    fun awaitRequiredPage(timeoutMs: Long = 10_000) =
        await("the required App windows page, alone", timeoutMs) { requiredPageShown() && !pastRequiredPage() }

    /** Back may leave Autobahn from the required page but never leads past it, and the next launch shows it again. */
    fun backAndRelaunchToRequiredPage(scenario: ActivityScenario<MainActivity>): ActivityScenario<MainActivity> {
        val activity = activity(scenario)
        onMain { activity.onBackPressedDispatcher.onBackPressed() }
        instrumentation.waitForIdleSync()
        SystemClock.sleep(600)
        check(!pastRequiredPage()) { "Back led past the required App windows page: ${texts()}" }
        scenario.close()
        return launch(appWindows = false).also { awaitRequiredPage() }
    }

    /** Pixels for [value] dp on this display: nothing here assumes a particular screen. */
    fun dp(value: Float): Float = value * instrumentation.targetContext.resources.displayMetrics.density

    /** True when the phone is in landscape (the shape several scenarios claim). */
    val isLandscape: Boolean
        get() = instrumentation.targetContext.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE

    /** A diagnostic read from a shell command: "unknown" when the command or its text format does not work here. */
    fun diag(command: String, pick: (List<String>) -> Any?): String = try {
        pick(shell(command).lines())?.toString() ?: "unknown"
    } catch (e: Exception) {
        "unknown (${e.javaClass.simpleName})"
    }

    /**
     * The package of the window in front on the default display, from the accessibility window list (no `dumpsys` text:
     * other displays, such as the panes', cannot be mistaken for it). Null when none can be read at the moment.
     */
    fun frontPackage(): String? = try {
        val info = ui.serviceInfo
        if (info.flags and AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS == 0) {
            info.flags = info.flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            ui.serviceInfo = info
        }
        ui.windows.filter { it.isActive }.firstNotNullOfOrNull { it.root?.packageName?.toString() }
            ?: ui.rootInActiveWindow?.packageName?.toString()
    } catch (e: Exception) {
        null
    }

    fun activity(scenario: ActivityScenario<MainActivity>): MainActivity {
        val ref = AtomicReference<MainActivity>()
        scenario.onActivity { ref.set(it) }
        return ref.get()
    }

    fun wake() {
        shell("input keyevent KEYCODE_WAKEUP")
        shell("wm dismiss-keyguard")
        DeviceLock.requireUnlocked()
    }

    fun shell(command: String): String {
        val pfd = ui.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(pfd).bufferedReader().use { it.readText() }
    }

    // ------------------------------------------------------------------------------------------------ touches

    fun tap(x: Float, y: Float) = press(x, y) { SystemClock.sleep(60) }

    fun longPress(x: Float, y: Float) = press(x, y) {
        SystemClock.sleep(maxOf(900L, ViewConfiguration.getLongPressTimeout() + 200L))
    }

    fun holdHome(whileDown: () -> Unit) {
        val button = awaitHomeButton().bounds()
        press(button.exactCenterX(), button.exactCenterY(), whileDown)
    }

    private fun press(x: Float, y: Float, whileDown: () -> Unit) {
        val down = SystemClock.uptimeMillis()
        inject(MotionEvent.ACTION_DOWN, down, x, y)
        try {
            whileDown()
        } finally {
            inject(MotionEvent.ACTION_UP, down, x, y)
        }
        instrumentation.waitForIdleSync()
        SystemClock.sleep(150)
    }

    fun drag(x0: Float, y0: Float, x1: Float, y1: Float, steps: Int = 20) {
        val down = SystemClock.uptimeMillis()
        inject(MotionEvent.ACTION_DOWN, down, x0, y0)
        SystemClock.sleep(100)
        for (i in 1..steps) {
            inject(MotionEvent.ACTION_MOVE, down, x0 + (x1 - x0) * i / steps, y0 + (y1 - y0) * i / steps)
            SystemClock.sleep(16)
        }
        inject(MotionEvent.ACTION_UP, down, x1, y1)
        instrumentation.waitForIdleSync()
        SystemClock.sleep(300)
    }

    /**
     * One finger down at ([x0], [y0]) for as long as [whileDown] runs, which moves it with the function it is given. It is
     * let go where it was moved to last. A failure cancels the gesture instead, so a failed check never drops anything.
     */
    fun holdDrag(x0: Float, y0: Float, whileDown: (moveTo: (Float, Float) -> Unit) -> Unit) {
        val down = SystemClock.uptimeMillis()
        var x = x0
        var y = y0
        inject(MotionEvent.ACTION_DOWN, down, x, y)
        try {
            SystemClock.sleep(100)
            whileDown { toX, toY ->
                val fromX = x
                val fromY = y
                for (i in 1..HOLD_DRAG_STEPS) {
                    x = fromX + (toX - fromX) * i / HOLD_DRAG_STEPS
                    y = fromY + (toY - fromY) * i / HOLD_DRAG_STEPS
                    inject(MotionEvent.ACTION_MOVE, down, x, y)
                    SystemClock.sleep(16)
                }
            }
        } catch (e: Throwable) {
            inject(MotionEvent.ACTION_CANCEL, down, x, y)
            throw e
        }
        inject(MotionEvent.ACTION_UP, down, x, y)
        instrumentation.waitForIdleSync()
        SystemClock.sleep(300)
    }

    private const val HOLD_DRAG_STEPS = 12

    private fun inject(action: Int, down: Long, x: Float, y: Float) {
        val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
        e.source = InputDevice.SOURCE_TOUCHSCREEN
        check(ui.injectInputEvent(e, true)) { "injecting into Autobahn's window failed" }
        e.recycle()
    }

    fun type(text: String) {
        instrumentation.sendStringSync(text)
        instrumentation.waitForIdleSync()
    }

    // ------------------------------------------------------------------------------------------------ geometry

    /** Where the dashboard's top-left is on screen: Home draws inside the safe-drawing insets, at scale 1. */
    fun origin(activity: Activity): Pair<Int, Int> = onMain {
        val insets = activity.window.decorView.rootWindowInsets
            .getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        val loc = IntArray(2)
        activity.window.decorView.getLocationOnScreen(loc)
        (loc[0] + insets.left) to (loc[1] + insets.top)
    }

    fun solved(): SolvedLayout = container.solver.solve(home.document!!, home.profile)

    fun paneOf(content: PaneContent): PaneId = home.document!!.layout.panes.first { it.content == content }.id

    fun screenRect(activity: Activity, px: RectPx): Rect {
        val (ox, oy) = origin(activity)
        return Rect(ox + px.left, oy + px.top, ox + px.right, oy + px.bottom)
    }

    fun paneRect(activity: Activity, pane: PaneId): Rect = screenRect(activity, solved().pane(pane)!!.boundsPx)

    fun tapPane(activity: Activity, pane: PaneId) {
        val r = paneRect(activity, pane)
        tap(r.exactCenterX(), r.exactCenterY())
    }

    // ------------------------------------------------------------------------------------------------ nodes

    /**
     * Autobahn's own window on the phone's screen. Not simply the active window: an app running in a pane sits on a
     * display of its own and can be the active one.
     */
    private fun ownRoot(): AccessibilityNodeInfo? {
        val info = ui.serviceInfo
        // The view ids are the sheets' test tags.
        val flags =
            AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        if (info.flags and flags != flags) {
            info.flags = info.flags or flags
            ui.serviceInfo = info
        }
        val own = instrumentation.targetContext.packageName
        // Read the screen as it is now. The instrumentation keeps a cache of nodes that is only refreshed by
        // accessibility events, and on a Samsung tablet none arrived for changes inside Autobahn's window (a counter
        // going from 0 to 1, a sheet opening, a hint going away): every such look-up saw the old screen.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) ui.clearCache()
        return ui.windows.mapNotNull { it.root }.firstOrNull { it.packageName?.toString() == own }
            ?: ui.rootInActiveWindow?.takeIf { it.packageName?.toString() == own }
    }

    private fun AccessibilityNodeInfo.bounds() = Rect().also { getBoundsInScreen(it) }

    private fun AccessibilityNodeInfo.matches(label: String) =
        text?.toString() == label || contentDescription?.toString() == label

    /** Autobahn's own node whose text or content description is [label] (inside [within] when given). */
    fun node(label: String, within: Rect? = null): Rect? =
        ownRoot()?.let { root -> search(root, within) { it.matches(label) } }?.bounds()

    fun awaitNode(label: String, within: Rect? = null, timeoutMs: Long = 10_000): Rect =
        awaitMatching("node '$label'", within, timeoutMs) { it.matches(label) }.bounds()

    private fun awaitMatching(
        what: String, within: Rect? = null, timeoutMs: Long = 10_000, matches: (AccessibilityNodeInfo) -> Boolean,
    ): AccessibilityNodeInfo {
        var found: AccessibilityNodeInfo? = null
        await(what, timeoutMs) {
            found = ownRoot()?.let { search(it, within, matches) }
            found != null
        }
        return checkNotNull(found)
    }

    private fun AccessibilityNodeInfo.hasAction(id: Int, label: String) =
        actionList.any { it.id == id && it.label?.toString() == label }

    // Compose can expose a description as a separate child of its actionable node.
    private fun AccessibilityNodeInfo.button(): AccessibilityNodeInfo =
        generateSequence(this) { it.parent }.firstOrNull { it.isClickable } ?: this

    /** Autobahn's own control whose tap is announced as [action], for one whose text depends on its state. */
    fun control(action: String): Rect? = ownRoot()?.let { root ->
        search(root, null) { it.hasAction(AccessibilityNodeInfo.ACTION_CLICK, action) }
    }?.bounds()

    /** Nothing is open or in progress over the dashboard: Home offers Apps again. */
    fun awaitDashboard() = await("the bare dashboard") { awaitHomeButton(); true }

    /** On a bare dashboard Home advertises Apps, and Talk only when the assistant is enabled. */
    fun awaitHomeButton(): AccessibilityNodeInfo {
        val home = string(R.string.rail_home)
        val apps = string(R.string.rail_home_apps)
        val talk = string(R.string.rail_home_talk)
        val enabled = container.assistant.runtime.settings.value.settings.enabled
        return awaitMatching("Home button with Apps and Talk enabled=$enabled") {
            if (!it.matches(home)) return@awaitMatching false
            val button = it.button()
            button.hasAction(AccessibilityNodeInfo.ACTION_CLICK, apps) &&
                    button.hasAction(AccessibilityNodeInfo.ACTION_LONG_CLICK, talk) == enabled
        }.button()
    }

    /** The optional time prefix changes every minute. Match the action and the notification part only. */
    fun awaitRailStatus(unread: Int? = null): Rect {
        val action = string(R.string.rail_home_notifications)
        val alerts = when (unread) {
            null -> null
            0 -> string(R.string.workspace_alerts)
            else -> string(R.string.workspace_unread, unread)
        }
        return awaitMatching("rail status: ${alerts ?: action}") {
            it.contentDescription != null && (alerts == null || it.contentDescription.toString().endsWith(alerts)) &&
                    it.button().hasAction(AccessibilityNodeInfo.ACTION_CLICK, action)
        }.button().bounds()
    }

    fun openApps(accessibilityClick: Boolean = false) {
        if (accessibilityClick) {
            check(awaitHomeButton().performAction(AccessibilityNodeInfo.ACTION_CLICK)) { "Home click failed" }
        } else {
            tapNode(string(R.string.rail_home))
        }
        await("Apps on the phone") { home.sheetFor(onCar = false) == Sheet.HomeMenu }
        awaitNode(string(R.string.menu_apps))
    }

    fun openSettings() {
        openApps()
        tapNode(string(R.string.menu_settings))
    }

    /**
     * Opens the page called [title] from the settings list, which must be on screen. In a wide window the list is a column
     * beside the page and scrolls by itself, so it is dragged under its own title.
     */
    fun openSettingsPage(activity: Activity, title: Int) {
        val list = awaitNode(string(R.string.settings_title))
        val r = scrollTo(activity, string(title), x = list.exactCenterX())
        tap(r.exactCenterX(), r.exactCenterY())
    }

    fun openOverview() {
        openApps()
        tapNode(string(R.string.launcher_overview))
        await("Overview on the phone") { home.sheetFor(onCar = false) == Sheet.Screens }
    }

    /** The driving-policy test also takes this path, so leave success or refusal to the caller. */
    fun requestEdit() {
        openOverview()
        tapNode(string(R.string.menu_edit))
    }

    private val editTools: String get() = string(R.string.edit_tools)

    /** Edit mode is drawn, with its tools on the rail or, where the rail is too small for them, in the edit bar. */
    fun awaitEditTools() = await("edit mode's tools, on the rail or in the bar") {
        node(editTools) != null || node(string(R.string.edit_add_window)) != null
    }

    /** Add window, Pin app, Displays: behind Edit tools on the rail, directly in the edit bar. Undo and Done are in both. */
    fun tapEditTool(label: Int) {
        awaitEditTools()
        if (node(string(label)) == null && node(editTools) != null) tapNode(editTools)
        tapNode(string(label))
    }

    /** Use accessibility clicks, not a hold or a controller shortcut. Compose may expose the text as a child. */
    fun openTalkFromApps() {
        openApps(accessibilityClick = true)
        val talk = string(R.string.rail_talk)
        val label = awaitMatching("Talk in Apps") { it.matches(talk) }
        val button = label.button()
        check(button.performAction(AccessibilityNodeInfo.ACTION_CLICK)) { "Talk click failed" }
    }

    private val sheetTags = SheetPlacement.entries.map { it.tag }

    /** A notice names itself a pane too, and would be searched and dragged in place of the page under it. */
    private val notice by lazy { string(androidx.compose.material3.R.string.m3c_snackbar_pane_title) }

    /**
     * The bounds of what is open over the dashboard: a sheet by its test tag, else Control Center, a window's menu or the
     * car display page by its pane title. Null on the bare dashboard and in settings. A sheet Home has just opened is
     * waited for, since the state is there before the picture.
     */
    private fun openSurface(): Rect? {
        var found: Rect? = null
        await("the open sheet to be drawn") {
            found = ownRoot()?.let { root ->
                search(root, null) { it.viewIdResourceName in sheetTags } ?: search(root, null) { it.paneTitle != null && it.paneTitle.toString() != notice }
            }?.bounds()
            found != null || home.sheetFor(onCar = false) == null
        }
        return found
    }

    /**
     * Scrolls until [label] is on screen, first down to the end and then back up; its bounds. Only what is open over the
     * dashboard is searched and dragged, when something is: the rail can have the same name, and the dimmed dashboard
     * closes a sheet. [x] is where to drag when the middle is another column.
     */
    fun scrollTo(activity: Activity, label: String, attempts: Int = 30, x: Float? = null): Rect =
        scroll(activity, label, attempts, x) { it.matches(label) }

    /** [scrollTo] for a text that can share its node with others, such as a notification's message. */
    fun scrollToText(activity: Activity, part: String): Rect = scroll(activity, part) { n ->
        n.text?.contains(part) == true || n.contentDescription?.contains(part) == true
    }

    // Compose may expose a row behind the taskbar before scrolling it into view. Use the same
    // screen coordinates as the accessibility nodes, clipped to both the window and its sheet.
    private fun scrollArea(activity: Activity, surface: Rect?): Rect = onMain {
        val visible = Rect()
        activity.window.decorView.getWindowVisibleDisplayFrame(visible)
        if (surface != null && !visible.intersect(surface)) visible.setEmpty()
        visible
    }

    private fun scroll(
        activity: Activity, what: String, attempts: Int = 30, x: Float? = null, matches: (AccessibilityNodeInfo) -> Boolean,
    ): Rect {
        for (back in listOf(false, true)) {
            var unmoved = 0
            for (i in 1..attempts) {
                val surface = openSurface()
                val area = scrollArea(activity, surface)
                if (area.isEmpty) continue
                ownRoot()?.let { search(it, area, matches) }?.let { return it.bounds() }
                check(surface != null || !home.editingOn(onCar = false)) {
                    "'$what' is not on screen, and a drag over the dashboard would move a window while editing"
                }
                val at = x ?: area.exactCenterX()
                val low = area.top + area.height() * 0.8f
                val high = area.top + area.height() * 0.35f
                val before = drawn()
                holdDrag(at, if (back) high else low) { moveTo ->
                    moveTo(at, if (back) low else high)
                    // Stopping before letting go leaves no fling, which could carry a short sheet past the label.
                    SystemClock.sleep(100)
                }
                if (drawn() != before) {
                    unmoved = 0
                    continue
                }
                // The end, or a list that is still loading: give it a moment before believing it.
                if (++unmoved == 3) break
                SystemClock.sleep(1_000)
            }
        }
        observe("scrollTo", "'$what' not found; on screen", texts())
        return awaitMatching("'$what' after scrolling", scrollArea(activity, openSurface()), timeoutMs = 2_000, matches).bounds()
    }

    fun tapNode(label: String, within: Rect? = null) {
        val r = awaitNode(label, within)
        tap(r.exactCenterX(), r.exactCenterY())
    }

    /** Scrolls a sheet or page until [label] is on screen, then taps it (a short screen hides the end of a list). */
    fun scrollToAndTap(activity: Activity, label: String) {
        val r = scrollTo(activity, label)
        tap(r.exactCenterX(), r.exactCenterY())
    }

    /** What is on screen and where, to tell whether a drag still moved anything. */
    private fun drawn(): List<Pair<String, Rect>> {
        val out = mutableListOf<Pair<String, Rect>>()
        fun walk(n: AccessibilityNodeInfo) {
            out += "${n.text}|${n.contentDescription}" to n.bounds()
            for (i in 0 until n.childCount) n.getChild(i)?.let(::walk)
        }
        ownRoot()?.let(::walk)
        return out
    }

    /** What a screen reader can press on screen but has no name for: nothing said on it, nor on anything in it. */
    fun unnamedControls(): List<String> {
        val out = mutableListOf<String>()
        fun named(n: AccessibilityNodeInfo): Boolean =
            !n.text.isNullOrBlank() || !n.contentDescription.isNullOrBlank() ||
                    (0 until n.childCount).any { i -> n.getChild(i)?.let(::named) == true }

        fun walk(n: AccessibilityNodeInfo) {
            if (n.isClickable && !n.bounds().isEmpty && !named(n)) out += "${n.className} at ${n.bounds()}"
            for (i in 0 until n.childCount) n.getChild(i)?.let(::walk)
        }
        ownRoot()?.let(::walk)
        return out
    }

    /** The names of the panels on screen, which a screen reader says when they appear. */
    fun panels(): List<String> {
        val out = mutableListOf<String>()
        fun walk(n: AccessibilityNodeInfo) {
            n.paneTitle?.toString()?.let(out::add)
            for (i in 0 until n.childCount) n.getChild(i)?.let(::walk)
        }
        ownRoot()?.let(::walk)
        return out
    }

    /** All visible texts (for observations). */
    fun texts(): List<String> {
        val out = mutableListOf<String>()
        fun walk(n: AccessibilityNodeInfo) {
            n.text?.toString()?.takeIf { it.isNotBlank() }?.let(out::add)
            n.contentDescription?.toString()?.takeIf { it.isNotBlank() }?.let { out += "[$it]" }
            for (i in 0 until n.childCount) n.getChild(i)?.let(::walk)
        }
        ownRoot()?.let(::walk)
        return out
    }

    private fun search(
        n: AccessibilityNodeInfo, within: Rect?, matches: (AccessibilityNodeInfo) -> Boolean,
    ): AccessibilityNodeInfo? {
        if (matches(n)) {
            val r = n.bounds()
            if (!r.isEmpty && (within == null || within.contains(r.centerX(), r.centerY()))) return n
        }
        for (i in 0 until n.childCount) {
            val c = n.getChild(i) ?: continue
            search(c, within, matches)?.let { return it }
        }
        return null
    }

    // ------------------------------------------------------------------------------------------------ pixels

    fun surfaceViews(activity: Activity): List<SurfaceView> = onMain {
        val out = mutableListOf<SurfaceView>()
        fun walk(v: View) {
            if (v is SurfaceView) out += v
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(activity.window.decorView)
        out
    }

    /** A small copy of one of Autobahn's own surfaces; null when it has no frame. */
    fun copy(view: SurfaceView, size: Int = 64): Bitmap? {
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val latch = CountDownLatch(1)
        var result = -1
        onMain {
            try {
                PixelCopy.request(view, bitmap, { r -> result = r; latch.countDown() }, Handler(frames.looper))
            } catch (_: IllegalArgumentException) {
                latch.countDown()
            }
        }
        latch.await(3, TimeUnit.SECONDS)
        return bitmap.takeIf { result == PixelCopy.SUCCESS }
    }

    /** Variance of the luma: 0 for a uniform (blank) picture. */
    fun variance(b: Bitmap): Double {
        val px = IntArray(b.width * b.height)
        b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        val y = px.map { p -> 0.299 * ((p shr 16) and 255) + 0.587 * ((p shr 8) and 255) + 0.114 * (p and 255) }
        val mean = y.average()
        return y.sumOf { (it - mean) * (it - mean) } / y.size
    }

    /**
     * A picture of Autobahn's own window only (not the whole screen: no status bar, no notification icons, no other
     * app), saved as `files/it-shot-<name>.png`, and only while no app pane is on screen, so no third-party pixel can
     * be in it. Otherwise nothing is saved and the observation says why.
     */
    fun screenshot(name: String, activity: Activity) {
        if (home.appPanes.isNotEmpty()) {
            observe("screenshot", name, "not saved: an app pane is on screen")
            return
        }
        val bmp = Bitmap.createBitmap(activity.window.decorView.width.coerceAtLeast(1), activity.window.decorView.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val latch = CountDownLatch(1)
        var result = -1
        onMain {
            try {
                PixelCopy.request(activity.window, bmp, { r -> result = r; latch.countDown() }, Handler(frames.looper))
            } catch (e: IllegalArgumentException) {
                latch.countDown()
            }
        }
        latch.await(3, TimeUnit.SECONDS)
        if (result != PixelCopy.SUCCESS) {
            observe("screenshot", name, "not saved: PixelCopy result $result")
            return
        }
        File(instrumentation.targetContext.filesDir, "it-shot-$name.png").outputStream().use {
            bmp.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }
}
