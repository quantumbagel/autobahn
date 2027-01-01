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
import android.view.Display
import android.view.InputDevice
import android.view.InputEvent
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inspector.WindowInspector
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dev.quantumbagel.autobahn.AutobahnApplication
import dev.quantumbagel.autobahn.MainActivity
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.carlink.Leave
import dev.quantumbagel.autobahn.core.geometry.RectDp
import dev.quantumbagel.autobahn.core.geometry.RectPx
import dev.quantumbagel.autobahn.core.geometry.SolvedLayout
import dev.quantumbagel.autobahn.core.screen.Axis
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.allSets
import dev.quantumbagel.autobahn.core.screen.openPanes
import dev.quantumbagel.autobahn.developer.DeveloperToolsImpl
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.home.HomeUiState
import dev.quantumbagel.autobahn.render.EdgePlace
import dev.quantumbagel.autobahn.render.edgePlaces
import dev.quantumbagel.autobahn.render.key
import dev.quantumbagel.autobahn.windows.EnableGuide
import dev.quantumbagel.autobahn.windows.ModeState
import dev.quantumbagel.autobahn.windows.wire.Wire
import kotlinx.coroutines.launch
import org.junit.Assert.fail
import java.io.File
import java.lang.reflect.Method
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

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

    /** The Clock app's own launcher label, as Apps has it, "Clock" when it cannot be read. */
    val CLOCK_LABEL: String by lazy {
        val pm = instrumentation.targetContext.packageManager
        try {
            pm.getApplicationInfo(CLOCK_APP, 0).loadLabel(pm).toString()
        } catch (e: android.content.pm.PackageManager.NameNotFoundException) {
            "Clock"
        }
    }

    /** That app in a window, for tests that open one and don't care which. App windows has to be on. */
    val clock: PaneContent.App get() = PaneContent.App(CLOCK_APP, CLOCK_LABEL)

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

    /** The simulated car is a new one to a fresh app, whose question would lie over what a test presses. */
    private val answerForNewCars by lazy {
        container.scope.launch {
            container.carWhileLocked.state.collect { now -> now.mark?.takeIf { now.leave == Leave.ASK && now.open == true }?.let { container.carsWhileLocked.answer(it, false) } }
        }
    }

    /**
     * Starts Autobahn's activity, fails at once when the device is locked, and keeps the screen on for as long as the
     * activity lives (a window flag of the activity under test; no setting is changed), so a retail screen timeout cannot
     * lock the device in the middle of a long test.
     *
     * Home needs App windows, and [home] is ready behind the required page too, so this waits for the companion first.
     * [appWindows] false is for the tests of that page. Leave [dashboard] off to check what the launcher shows.
     */
    fun launch(appWindows: Boolean = true, dashboard: Boolean = appWindows): ActivityScenario<MainActivity> {
        wake()
        answerForNewCars
        if (appWindows) awaitAppWindows()
        val s = ActivityScenario.launch(MainActivity::class.java)
        s.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        instrumentation.waitForIdleSync()
        if (dashboard) {
            await("the phone companion or the dashboard") { pastRequiredPage() }
            if (phoneCompanionShown()) openPhoneDashboard()
        }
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

    /** By its title the first time, or the one after an update, a restart or a helper that stopped. */
    fun requiredPageShown(): Boolean =
        listOf(R.string.windows_required_title, R.string.windows_required_again).any { node(string(it)) != null }

    private fun pastRequiredPage(): Boolean = edgeShown() || phoneCompanionShown()

    /** The required App windows page is on screen, with neither the phone companion nor the dashboard. */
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

    private fun press(x: Float, y: Float, whileDown: () -> Unit) {
        val down = fingerDown(x, y)
        try {
            whileDown()
        } finally {
            inject(MotionEvent.ACTION_UP, down, x, y)
        }
        instrumentation.waitForIdleSync()
        SystemClock.sleep(150)
    }

    fun drag(x0: Float, y0: Float, x1: Float, y1: Float, steps: Int = 20) {
        val down = fingerDown(x0, y0)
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
        var x = x0
        var y = y0
        val down = fingerDown(x, y)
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

    /** `UiAutomation`'s wait for window animations, and its injection without one: test APIs, null where this Android has or allows none. */
    private val animationWait by lazy { testApi("syncInputTransactions") }
    private val injectAtOnce by lazy {
        testApi("injectInputEvent", InputEvent::class.java, Boolean::class.javaPrimitiveType!!, Boolean::class.javaPrimitiveType!!)
    }

    private fun testApi(name: String, vararg parameters: Class<*>): Method? = try {
        UiAutomation::class.java.getMethod(name, *parameters)
    } catch (_: NoSuchMethodException) {
        Log.w(TAG, "UiAutomation.$name is missing: an injected touch-down can be as old as the animations it waited for")
        null
    }

    /**
     * Puts a finger down and returns the gesture's down time. `UiAutomation` holds an injected touch-down until every window animation has
     * ended. The same wait comes first here, so that the event is as new as a finger's when it goes in, not as old as the wait was long.
     */
    private fun fingerDown(x: Float, y: Float): Long {
        animationWait?.invoke(ui)
        val down = SystemClock.uptimeMillis()
        val e = MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN, x, y, 0)
        e.source = InputDevice.SOURCE_TOUCHSCREEN
        val injected = injectAtOnce?.let { it.invoke(ui, e, true, false) as Boolean } ?: ui.injectInputEvent(e, true)
        check(injected) { "touch-down into Autobahn's window failed after ${SystemClock.uptimeMillis() - down} ms" }
        e.recycle()
        return down
    }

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
        // The view ids are Compose's test tags, where a screen exports them.
        val flags =
            AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        // Before Android 14 nothing else clears the cache that is spoken of below: setting this again does.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE || info.flags and flags != flags) {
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

    // Compose can expose a description as a separate child of its actionable node.
    private fun AccessibilityNodeInfo.button(): AccessibilityNodeInfo =
        generateSequence(this) { it.parent }.firstOrNull { it.isClickable } ?: this

    /**
     * Where [label] is once it stands still. What comes out of the edge can be found before it has arrived, and a tap
     * where it was then would miss it.
     */
    fun awaitStill(label: String, within: Rect? = null): Rect = awaitStill("'$label' standing still") { node(label, within) }

    private fun awaitStill(what: String, find: () -> Rect?): Rect {
        var last: Rect? = null
        await(what) {
            val now = find()
            (now != null && now == last).also { last = now }
        }
        return checkNotNull(last)
    }

    // ------------------------------------------------------------------------------------------------ Autobahn's edge

    /** The edge is drawn, whatever is out beside it: its first place is always there. */
    private fun edgeShown(): Boolean = texts().any { it.startsWith("[") && it.endsWith("${string(R.string.edge_now)}]") }

    /** The edge offers Apps, and neither the set view, a page of the edge nor Talk is out over the windows. */
    fun onDashboard(): Boolean {
        val seen = texts()
        fun said(label: Int) = "[${string(label)}]" in seen
        return said(R.string.edge_apps) &&
                listOf(R.string.edge_close, R.string.sets_new, R.string.panel_outside).none(::said)
    }

    fun awaitDashboard() = await("the bare dashboard") { onDashboard() }

    /** Where the edge has [place] on the display of [ui], in that display's pixels. */
    fun edgePlace(place: EdgePlace, ui: HomeUiState = home): RectPx {
        val rail = container.solver.solve(ui.document!!, ui.profile).rail
        val upright = rail.dock == DockPosition.START || rail.dock == DockPosition.END
        return edgePlaces(rail.boundsDp, upright).getValue(place).toPx(ui.profile.density)
    }

    /** The same on the phone's screen. */
    fun edgeRect(activity: Activity, place: EdgePlace): Rect = screenRect(activity, edgePlace(place))

    /** A place of the edge as an accessibility service presses it, without a touch. */
    fun clickOnEdge(label: Int) {
        val name = string(label)
        val place = awaitMatching("'$name' on the edge") { it.contentDescription?.toString() == name }.button()
        check(place.performAction(AccessibilityNodeInfo.ACTION_CLICK)) { "'$name' could not be clicked" }
    }

    /** The edge's first place. The time in front of its name changes every minute, so only the name is matched. */
    fun awaitNotificationsPlace(): Rect {
        val name = string(R.string.edge_now)
        return awaitMatching("the time and '$name' on the edge") { it.contentDescription?.endsWith(name) == true }.bounds()
    }

    fun openNotifications() {
        tapNotificationsPlace()
        val name = string(R.string.home_banner_center)
        awaitStill("the notifications page") { pane { it == name } }
    }

    /** The time closes its page as it opened it. */
    fun closeNotifications() {
        tapNotificationsPlace()
        awaitDashboard()
    }

    private fun tapNotificationsPlace() = awaitNotificationsPlace().let { tap(it.exactCenterX(), it.exactCenterY()) }

    /**
     * Pushes the notification that says [message] out to the side, which dismisses it. How far it has to go is a part of its row's width,
     * and the words can be much narrower, so the row is what can be pressed around them.
     */
    fun swipeAway(message: Rect) {
        var row: Rect? = null
        fun walk(n: AccessibilityNodeInfo) {
            if (n.isClickable && n.bounds().contains(message)) row = n.bounds() // The innermost is the last.
            for (i in 0 until n.childCount) n.getChild(i)?.let(::walk)
        }
        ownRoot()?.let(::walk)
        val r = checkNotNull(row) { "nothing to press around the message at $message" }
        drag(r.left + r.width() * 0.85f, message.exactCenterY(), r.left + r.width() * 0.15f, message.exactCenterY())
    }

    /** Undo on the edge, a few seconds after windows opened, closed or changed place. A notice can have its own Undo. */
    fun tapUndo(activity: Activity) =
        tapNode(string(R.string.action_undo), within = screenRect(activity, solved().rail.boundsPx))

    // ------------------------------------------------------------------------------------------------ Apps

    /** The set view, with the apps beside the sets. */
    fun openApps(accessibilityClick: Boolean = false) {
        awaitDashboard()
        if (accessibilityClick) clickOnEdge(R.string.edge_apps) else tapNode(string(R.string.edge_apps))
        await("the apps are listed") { container.apps.apps.value != null }
        awaitStill(string(R.string.sets_new))
    }

    fun closeApps() {
        tapNode(string(R.string.edge_close))
        awaitDashboard()
    }

    /**
     * Where the open set view has the app called [name]; one that is [open] says so. They lie in one run that goes
     * on past the display, which is moved along until this one is in sight.
     */
    fun findApp(name: String, open: Boolean = false): Rect {
        val label = if (open) string(R.string.sets_app_open, name) else name
        // The run is under its head: the tabs, or what to do while a set is being started, and a button at the far end.
        val first = node(string(R.string.sets_pick)) ?: awaitStill(string(R.string.sets_apps))
        val last = node(string(R.string.sets_new)) ?: awaitStill(string(R.string.action_cancel))
        val run = Rect(first.left, first.bottom, last.right, checkNotNull(ownRoot()).bounds().bottom)
        repeat(MAX_MOVES) {
            if (node(label, run) != null) return awaitStill(label, run)
            val before = drawn()
            val y = run.top + dp(40f)
            holdDrag(run.left + run.width() * 0.8f, y) { moveTo ->
                moveTo(run.left + run.width() * 0.3f, y)
                // Stopping before letting go leaves no throw, which could carry the run past it.
                SystemClock.sleep(100)
            }
            if (drawn() == before) throw AssertionError("'$label' is not in Apps; on screen at its end: ${texts()}")
        }
        throw AssertionError("'$label' is not in Apps")
    }

    private const val MAX_MOVES = 60

    /** Presses [content], called [name], in Apps: it opens beside what is on screen, or the set that has it comes. */
    fun openFromApps(content: PaneContent, name: String) {
        val open = home.document!!.openPanes.any { it.content.key == content.key }
        openApps()
        val r = findApp(name, open)
        tap(r.exactCenterX(), r.exactCenterY())
        awaitDashboard()
    }

    fun phoneCompanionShown(): Boolean = node(string(R.string.car_companion_phone_dashboard)) != null

    fun openPhoneDashboard() {
        val r = awaitStill(string(R.string.car_companion_phone_dashboard))
        tap(r.exactCenterX(), r.exactCenterY())
        awaitDashboard()
    }

    /** Autobahn in All apps leads back to the phone companion. */
    fun openPhoneCompanion() {
        openApps()
        val r = findApp(string(R.string.app_name))
        tap(r.exactCenterX(), r.exactCenterY())
        awaitStill(string(R.string.car_companion_phone_dashboard))
    }

    fun openSettings() {
        openPhoneCompanion()
        val name = string(R.string.settings_title)
        val gear = awaitMatching("the Settings gear") { it.contentDescription?.toString() == name }.bounds()
        tap(gear.exactCenterX(), gear.exactCenterY())
        // The gear and the settings list have the same name.
        await("the settings list") { !phoneCompanionShown() && node(name) != null }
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

    // ------------------------------------------------------------------------------------------------ pages and sheets

    /** A notice names itself a pane too, and would be searched and dragged in place of the page under it. */
    private val notice by lazy { string(androidx.compose.material3.R.string.m3c_snackbar_pane_title) }

    private fun pane(titled: (String) -> Boolean): Rect? =
        ownRoot()?.let { root -> search(root, null) { n -> n.paneTitle?.toString()?.let(titled) == true } }?.bounds()

    /**
     * The bounds of what is open over the dashboard, a sheet or a page of the edge, by its pane title. Null on the bare
     * dashboard and in settings. A sheet Home has just opened is waited for, since the state is there before the picture.
     */
    private fun openSurface(): Rect? {
        var found: Rect? = null
        await("the open sheet to be drawn") {
            found = pane { it != notice }
            found != null || home.sheetFor(onCar = false) == null
        }
        return found
    }

    /**
     * Scrolls until [label] is on screen, first down to the end and then back up; its bounds. Only what is open over the
     * dashboard is searched and dragged, when something is: the edge can have the same name, and the dimmed dashboard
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

    /** A disclosure may already be open when the app knows which setup method was used. */
    fun expand(activity: Activity, label: String) {
        val at = scrollTo(activity, label)
        val row = awaitMatching(label) { it.matches(label) }.button()
        if (row.actionList.none { it.id == AccessibilityNodeInfo.ACTION_COLLAPSE }) {
            tap(at.exactCenterX(), at.exactCenterY())
        }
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

    // ------------------------------------------------------------------------------------------------ windows

    /**
     * A line between windows of the phone: [at] on screen, and in [rests] how far from there it can settle without a window
     * leaving, the nearest first. It is in a [row] when the windows are beside each other.
     */
    class WindowLine(val row: Boolean, val at: Rect, val rests: List<Float>)

    /**
     * The first line that can be moved, or the first of those that touch the window [beside], from the rules the dashboard itself asks. Where
     * three windows share an upright phone, a line between two small ones has nowhere else to rest.
     */
    fun line(activity: Activity, beside: PaneId? = null): WindowLine = checkNotNull(lineOrNull(activity, beside)) { "no line has anywhere else to rest" }

    fun lineOrNull(activity: Activity, beside: PaneId? = null): WindowLine? {
        val profile = home.profile
        val doc = home.document!!
        val plans = container.environment.plans
        val rules = plans.rules(doc, profile)
        val now = checkNotNull(plans.standing(doc, doc.allSets.first { it.id == doc.sets.current }, rules, profile))
        return rules.lines(now).filter { it.ref != null && (beside == null || beside in it.before || beside in it.after) }.firstNotNullOfOrNull { line ->
            val row = line.axis == Axis.ROW
            fun end(places: Map<PaneId, RectDp>) =
                line.before.maxOf { id -> places.getValue(id).let { if (row) it.right else it.bottom } }
            val here = end(rules.places(now))
            val rests = rules.rests(now, line).filter { it.brink == null }
                .map { ((end(rules.places(it.next)) - here) * profile.density).toFloat() }
                .filter { abs(it) > dp(8f) }.sortedBy { abs(it) }
            if (rests.isEmpty()) null else WindowLine(row, screenRect(activity, line.bounds.toPx(profile.density)), rests)
        }
    }

    /** Drags [line] by [by] px and keeps it there while [held] runs. Let go without speed, it settles at the nearest place. */
    fun holdLine(line: WindowLine, by: Float, held: () -> Unit = {}) {
        val x = line.at.exactCenterX()
        val y = line.at.exactCenterY()
        holdDrag(x, y) { moveTo ->
            moveTo(if (line.row) x + by else x, if (line.row) y else y + by)
            SystemClock.sleep(100)
            held()
        }
    }

    /** Two windows trade places by their handles: a press on [line], on the handle of [first] and on that of [second]. Then the handles go. */
    fun swapByHandles(line: Rect, first: PaneId, second: PaneId) {
        val before = home.document!!
        tap(line.exactCenterX(), line.exactCenterY())
        for (id in listOf(first, second)) {
            val name = container.contentName(before.layout.content(id)!!, instrumentation.targetContext.resources)
            awaitStill(string(R.string.desk_move, name)).let { tap(it.exactCenterX(), it.exactCenterY()) }
        }
        await("swapped") { home.document!!.layout != before.layout }
        ui.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
        await("the handles are gone") { node(string(R.string.desk_done)) == null }
    }

    /** Back to what this suite starts with: three windows of our own, one of them the counter, in the only set. */
    fun reset() {
        val before = home.document!!.revision
        container.controller.onIntent(EditIntent.Reset)
        await("the default screen") { home.document!!.revision != before }
    }

    /** The phone's windows can be changed now, [whenever] that is: two of them trade places, and Undo puts them back. */
    fun changeWindows(whenever: String) {
        val before = home.document!!
        val (first, second) = before.layout.panes.map { it.id }
        container.controller.onIntent(EditIntent.SwapPanes(first, second))
        await("two windows trade places $whenever") { home.document!!.layout != before.layout }
        container.controller.onIntent(EditIntent.Undo)
        await("and back $whenever") { home.document!!.layout == before.layout }
    }

    // ------------------------------------------------------------------------------------------------ the car display

    /** What the car display draws. Read inside this process, on the main thread: no service may look at that display. */
    fun carNodes(): List<SemanticsNode> = WindowInspector.getGlobalWindowViews()
        .filter { it.display != null && it.display.displayId != Display.DEFAULT_DISPLAY }
        .firstNotNullOfOrNull(::composeRoot)
        ?.semanticsOwner?.getAllSemanticsNodes(mergingEnabled = true).orEmpty()

    private fun composeRoot(view: View): RootForTest? {
        if (view is RootForTest) return view
        val group = view as? ViewGroup ?: return null
        return (0 until group.childCount).firstNotNullOfOrNull { composeRoot(group.getChildAt(it)) }
    }

    /** Whether something on the car display is described as [label]. */
    fun onCarDisplay(label: Int): Boolean {
        val name = string(label)
        return onMain { carNodes().any { name in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() } }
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
