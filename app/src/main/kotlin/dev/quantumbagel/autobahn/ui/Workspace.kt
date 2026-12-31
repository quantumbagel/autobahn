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
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.banners.BannerTarget
import dev.quantumbagel.autobahn.banners.homeBanners
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.RailItem
import dev.quantumbagel.autobahn.display.DisplayPreferences
import dev.quantumbagel.autobahn.home.HomeIntent
import dev.quantumbagel.autobahn.home.HomeUiState
import dev.quantumbagel.autobahn.home.ShellIntent
import dev.quantumbagel.autobahn.home.SurfaceIntent
import dev.quantumbagel.autobahn.render.DeskAsk
import dev.quantumbagel.autobahn.talk.TalkSurfaceKind
import dev.quantumbagel.autobahn.windows.ModeState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** The apps used last, the latest first, so that they are the ones beside the sets. In memory only. Main thread. */
internal class AppHistory {
    private val recent = MutableStateFlow<List<String>>(emptyList())
    val packages: StateFlow<List<String>> = recent.asStateFlow()

    fun used(pkg: String) {
        recent.value = (listOf(pkg) + (recent.value - pkg)).take(12)
    }
}

/** What is out over the windows of one display besides the windows: its pages. */
internal class Workspace(private val container: AppContainer, val car: Boolean) {
    internal val ui get() = container.controller.stateOn(onCar = car)
    private val home get() = ui.value
    private val talking get() = container.assistant.openOn.value == if (car) TalkSurfaceKind.CAR else TalkSurfaceKind.PHONE
    val load get() = container.carLoad

    /** The notifications are out. */
    var center by mutableStateOf(false)
    val page = PageSlide()

    /** Talk's page was pulled out, whether or not there is something to read. */
    var talkOut by mutableStateOf(false)
    var bannerDetail by mutableStateOf(false)

    /** The set view is open, and what else of the app asks of it. */
    var far = false
    var ask by mutableStateOf<DeskAsk?>(null)

    /** One step back inside the open notification (from the answer to its options), or null when Back closes it. */
    var bannerBack: (() -> Unit)? = null

    fun reset() {
        center = false
        bannerDetail = false
    }

    fun back(): Boolean = when {
        bannerDetail && bannerBack != null -> {
            bannerBack?.invoke(); true
        }

        bannerDetail -> {
            bannerDetail = false; true
        }

        center -> {
            center = false; true
        }

        far -> {
            ask = DeskAsk(false); true
        }

        else -> false
    }

    fun toggleCenter(send: (HomeIntent) -> Unit) {
        if (home.sheetFor(car) != null) send(ShellIntent.CloseSheet)
        bannerDetail = false
        center = !center
    }

    /** The app's window on this display's screen. */
    fun window(pkg: String): PaneId? = home.document?.layout?.panes?.firstOrNull {
        val app = it.content as? PaneContent.App
        app?.packageName == pkg && app.mode == HostingMode.EMBEDDED
    }?.id

    /** Hardware keys and touch unwind the same layers of this display before they reach Home. */
    fun route(intent: HomeIntent, send: (HomeIntent) -> Unit) {
        val rail = (intent as? SurfaceIntent.RailTapped)?.item
        when {
            intent is SurfaceIntent.AppPaneTouched -> home.appPanes[intent.pane]?.let { container.history.used(it.content.packageName) }
            intent is ShellIntent.OpenApp -> {
                container.history.used(intent.packageName)
                reset()
            }

            // Talk and a question lie over the rest. Home closes those.
            rail == RailItem.Back || intent == ShellIntent.Back -> if (!talking && home.sheetFor(car) == null && back()) return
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
    DisposableEffect(ws) { onDispose { ws.reset() } }
    LaunchedEffect(talking, ui.sheetFor(car) != null) { if (talking || ui.sheetFor(car) != null) ws.center = false }
    LaunchedEffect(profiles) { homeBanners.applyAlerts { prefs.profile(it).alerts } }
    if (!car) BackHandler(enabled = !talking && ui.sheetFor(car) == null && (ws.center || ws.bannerDetail)) { ws.back() }
    return WorkspaceFrame(ws, prefs, talkEnabled) { ws.route(it, send) }
}

@Composable
internal fun BoxScope.WorkspaceAlerts(container: AppContainer, frame: WorkspaceFrame, restricted: Boolean) {
    val ws = frame.workspace
    val failed = stringResource(if (ws.car) R.string.home_banner_not_here else R.string.home_banner_open_failed)

    HomeNotificationBanner(container, restricted, ws) { banner, target ->
        val pkg = banner.packageName
        val launch = banner.open ?: return@HomeNotificationBanner
        // Said on the display that was pressed, and the notification stays in the list. On no display it is not opened at all.
        fun openOn(display: Int) {
            if (!runCatching { launch(display) }.getOrDefault(false)) container.controller.tell(failed, ws.car)
        }
        if (target == BannerTarget.PHONE || container.windows.mode.value !is ModeState.On) {
            // The phone is put away in the car, so nothing opens on it from there.
            openOn(if (ws.car) Display.INVALID_DISPLAY else Display.DEFAULT_DISPLAY)
        } else {
            // The app gets its window first, then what the notification leads to opens in that. The action is spent on one attempt.
            val label = container.apps.apps.value?.firstOrNull { it.packageName == pkg }?.label ?: pkg
            frame.send(ShellIntent.OpenApp(pkg, label))
            container.scope.launch {
                val display = withTimeoutOrNull(OPENS_MILLIS) {
                    while (true) {
                        container.appPaneControls.displayFor(pkg)?.let { return@withTimeoutOrNull it }
                        delay(100)
                    }
                    @Suppress("UNREACHABLE_CODE") null
                }
                openOn(display ?: Display.INVALID_DISPLAY)
            }
        }
    }
}

/** How long an app may take to show itself in its window. */
private const val OPENS_MILLIS = 12_000L
