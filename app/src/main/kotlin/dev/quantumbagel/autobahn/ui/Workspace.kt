// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import android.view.Display
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.banners.homeBanners
import dev.quantumbagel.autobahn.core.pane.PaneState
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.RailItem
import dev.quantumbagel.autobahn.core.screen.openPanes
import dev.quantumbagel.autobahn.display.DisplayPreferences
import dev.quantumbagel.autobahn.home.HomeIntent
import dev.quantumbagel.autobahn.home.HomeUiState
import dev.quantumbagel.autobahn.home.ShellIntent
import dev.quantumbagel.autobahn.home.SurfaceIntent
import dev.quantumbagel.autobahn.panes.AppPaneSlot
import dev.quantumbagel.autobahn.panes.PhoneLock
import dev.quantumbagel.autobahn.render.DeskAsk
import dev.quantumbagel.autobahn.talk.TalkSurfaceKind
import dev.quantumbagel.autobahn.windows.ModeState
import dev.quantumbagel.autobahn.windows.pane.PaneState as WindowState
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** What is out over the windows of one display besides the windows: its pages. */
internal class Workspace(private val container: AppContainer, val car: Boolean) {
    internal val ui get() = container.controller.stateOn(onCar = car)
    private val home get() = ui.value
    private val talking get() = container.assistant.openOn.value == if (car) TalkSurfaceKind.CAR else TalkSurfaceKind.PHONE
    val load get() = container.carLoad
    val dashboardShown = MutableStateFlow(false)

    /** The notifications are out. */
    var center by mutableStateOf(false)

    /** Talk's page was pulled out, whether or not there is something to read. */
    var talkOut by mutableStateOf(false)
    var bannerDetail by mutableStateOf(false)

    /** The set view is open, and what else of the app asks of it. */
    var far = false
    var ask by mutableStateOf<DeskAsk?>(null)

    /** One step back inside the open notification (from the answer to its options), or null when Back closes it. */
    var bannerBack: (() -> Unit)? = null
    var roadBack by mutableStateOf<(() -> Unit)?>(null)
    val roadVisible get() = roadBack != null
    var opening by mutableStateOf<Job?>(null)

    fun reset() {
        opening?.cancel()
        center = false
        bannerDetail = false
    }

    fun back(): Boolean = when {
        roadVisible -> {
            roadBack?.invoke(); true
        }

        bannerDetail && bannerBack != null -> {
            bannerBack?.invoke(); true
        }

        bannerDetail -> {
            bannerDetail = false; true
        }

        center -> {
            center = false; true
        }

        opening != null -> {
            opening?.cancel(); true
        }

        far -> {
            ask = DeskAsk(false); true
        }

        else -> false
    }

    fun toggleCenter(send: (HomeIntent) -> Unit) {
        opening?.cancel()
        if (home.sheetFor(car) != null) send(ShellIntent.CloseSheet)
        bannerDetail = false
        center = !center
    }

    /** Hardware keys and touch unwind the same layers of this display before they reach Home. */
    fun route(intent: HomeIntent, send: (HomeIntent) -> Unit) {
        val rail = (intent as? SurfaceIntent.RailTapped)?.item
        when {
            intent is ShellIntent.OpenApp -> reset()

            // Talk and a question lie over the rest. Home closes those.
            rail == RailItem.Back || intent == ShellIntent.Back -> if ((roadVisible || !talking && home.sheetFor(car) == null) && back()) return
            rail == RailItem.Home || rail == RailItem.Talk -> {
                val dismissed = center || bannerDetail
                reset()
                if (dismissed && rail == RailItem.Home) return send(ShellIntent.ReturnHome)
            }
        }
        send(intent)
    }
}

internal class WorkspaceFrame(
    val workspace: Workspace, val prefs: DisplayPreferences, val talkEnabled: Boolean, val send: (HomeIntent) -> Unit,
) {
    fun alerts() = workspace.toggleCenter(send)
}

internal val LocalWorkspace = compositionLocalOf<WorkspaceFrame?> { null }

@Composable
internal fun workspaceFrame(
    container: AppContainer, ui: HomeUiState, car: Boolean, talking: Boolean, send: (HomeIntent) -> Unit,
): WorkspaceFrame {
    val ws = if (car) container.carWorkspace else container.phoneWorkspace
    val context = LocalContext.current
    val prefs = remember(context) { DisplayPreferences.get(context) }
    val profiles by prefs.profiles.collectAsState()
    val talkEnabled by (if (car) container.assistant.enabled else container.assistant.offered).collectAsState()
    DisposableEffect(ws) {
        onDispose {
            ws.reset()
            // A new dashboard mustn't replay an old request to open Apps, or handle Back for the old one.
            ws.ask = null
            ws.far = false
        }
    }
    LaunchedEffect(talking, ui.sheetFor(car) != null) { if (talking || ui.sheetFor(car) != null) ws.center = false }
    LaunchedEffect(profiles) { homeBanners.mute { prefs.profile(it).muted } }
    if (!car) BackHandler(enabled = !talking && ui.sheetFor(car) == null && (ws.center || ws.bannerDetail)) { ws.back() }
    return WorkspaceFrame(ws, prefs, talkEnabled) { ws.route(it, send) }
}

@Composable
internal fun BoxScope.WorkspaceAlerts(container: AppContainer, frame: WorkspaceFrame) {
    val ws = frame.workspace
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LifecycleResumeEffect(ws) { onPauseOrDispose { ws.opening?.cancel() } }
    BackHandler(enabled = ws.opening != null && !ws.roadVisible) { ws.opening?.cancel() }
    val failed = stringResource(if (ws.car) R.string.home_banner_not_here else R.string.home_banner_open_failed)

    HomeNotificationBanner(container, ws) { banner ->
        val pkg = banner.packageName
        val launch = banner.open ?: return@HomeNotificationBanner
        // Said on the display that was pressed, and the notification stays in the list. On no display it is not opened at all.
        fun openOn(display: Int) {
            if (!runCatching { launch(display) }.getOrDefault(false)) container.controller.tell(failed, ws.car)
        }
        val windowsOn = container.windows.mode.value is ModeState.On
        val origin = ws.ui.value
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) || container.phoneLock.hidesApps(ws.car)) {
            homeBanners.abandon(banner)
        } else if (opensOnPhone(ws.car, origin.appsOnCar, windowsOn)) openOn(Display.DEFAULT_DISPLAY)
        else if (!windowsOn) {
            homeBanners.abandon(banner)
            container.controller.tell(failed, ws.car)
        } else {
            val target = NotificationWindow(origin, pkg, ws.car)
            val stay = container.carWhileLocked.state.value.stay
            var owner = target.slot?.let { container.appPaneControls.owner(it, ws.car) }
            val label = container.apps.apps.value?.firstOrNull { it.packageName == pkg }?.label ?: pkg
            frame.send(ShellIntent.OpenApp(pkg, label))
            val work = scope.launch {
                val display = withTimeoutOrNull(OPENS_MILLIS) {
                    while (true) {
                        val car = container.carWhileLocked.state.value
                        if (!ws.dashboardShown.value || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) ||
                            container.phoneLock.on(ws.car).value != PhoneLock.OPEN || container.windows.mode.value !is ModeState.On ||
                            car.stay != stay || ws.car && car.open != true ||
                            container.car.state.value.projecting != ws.car || !target.follow(ws.ui.value)
                        ) return@withTimeoutOrNull null
                        target.slot?.let { slot ->
                            val here = container.appPaneControls.owner(slot, ws.car)
                            if (owner != null && owner !== here) return@withTimeoutOrNull null
                            owner = here
                            val ready = here?.state as? WindowState.Interactive
                            if (slot.state == PaneState.INTERACTIVE && ready != null &&
                                ready.component.substringBefore('/') == pkg && ready.displayId > 0
                            ) return@withTimeoutOrNull ready.displayId
                        }
                        delay(100)
                    }
                    @Suppress("UNREACHABLE_CODE") null
                }
                if (display != null && !container.phoneLock.hidesApps(ws.car) && target.follow(ws.ui.value) &&
                    target.slot?.let { container.appPaneControls.owner(it, ws.car) } === owner && owner?.displayId == display
                ) openOn(display) else container.controller.tell(failed, ws.car)
            }
            ws.opening = work
            work.invokeOnCompletion {
                homeBanners.abandon(banner)
                if (ws.opening === work) ws.opening = null
            }
        }
    }
}

/** One request may add a window. Once it appears, no other set, generation or display can take the link. */
internal class NotificationWindow(start: HomeUiState, private val pkg: String, private val car: Boolean) {
    private val carKey = start.carKey
    private val initial = start.document?.revision
    private var revision: Long? = initial?.takeIf { start.visible() != null }
    private val previous = start.document?.openPanes?.firstOrNull { (it.content as? PaneContent.App)?.packageName == pkg }
        ?.let { start.appPanes[it.id] }
    var slot: AppPaneSlot? = previous?.takeIf { revision != null && it.state != PaneState.FAILED }
        private set

    private fun HomeUiState.visible(): PaneId? {
        val doc = document ?: return null
        return doc.layout.panes.firstOrNull {
            (doc.fullscreen == null || doc.fullscreen == it.id) && (it.content as? PaneContent.App)?.packageName == pkg
        }?.id
    }

    fun follow(ui: HomeUiState): Boolean {
        val doc = ui.document ?: return false
        if (!ui.appWindowsOn || ui.appsOnCar != car || ui.carKey != carKey || initial == null) return false
        val id = ui.visible() ?: return revision == null && doc.revision == initial
        if (id in ui.appsElsewhere || doc.revision != (revision ?: initial + 1)) return false
        revision = doc.revision
        val next = ui.appPanes[id] ?: return slot == null
        // Opening a failed window also asks Home for a retry. Only the new attempt can receive the link.
        if (slot == null && next == previous && next.state == PaneState.FAILED) return true
        if (next.content.packageName != pkg || next.state == PaneState.FAILED || next.covered != null || next.protected) return false
        val bound = slot ?: previous?.takeUnless { it.state == PaneState.FAILED }
        if (bound != null && (bound.pane != id || bound.number != next.number || bound.generation != next.generation)) return false
        slot = next
        return true
    }
}

/** How long an app may take to show itself in its window. */
private const val OPENS_MILLIS = 12_000L
