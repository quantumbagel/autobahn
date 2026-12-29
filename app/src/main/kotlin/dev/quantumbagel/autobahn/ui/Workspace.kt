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
import dev.quantumbagel.autobahn.display.AppOpenMode
import dev.quantumbagel.autobahn.display.ChromeSettings
import dev.quantumbagel.autobahn.display.DisplayPreferences
import dev.quantumbagel.autobahn.guest.Stage
import dev.quantumbagel.autobahn.home.AppPaneIntent
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.home.HomeIntent
import dev.quantumbagel.autobahn.home.HomeUiState
import dev.quantumbagel.autobahn.home.LaunchableApp
import dev.quantumbagel.autobahn.home.Sheet
import dev.quantumbagel.autobahn.home.ShellIntent
import dev.quantumbagel.autobahn.home.SurfaceIntent
import dev.quantumbagel.autobahn.panes.PhoneLock
import dev.quantumbagel.autobahn.render.RenderModelMapper
import dev.quantumbagel.autobahn.windows.ModeState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal class FrontPane(val pane: PaneId, val pkg: String, val immersive: Boolean)

/** A surface owns its sheets. The transient app itself belongs to the active display only. */
internal class Workspace(private val container: AppContainer, val car: Boolean) {
    internal val ui get() = container.controller.stateOn(onCar = car)
    private val home get() = ui.value
    val guests get() = container.guests
    val load get() = container.carLoad
    var center by mutableStateOf(false)
    val page = PageSlide()

    /** Talk's page was pulled out, whether or not there is something to read. */
    var talkOut by mutableStateOf(false)
    var bannerDetail by mutableStateOf(false)

    /** One step back inside the open notification (from the answer to its options), or null when Back closes it. */
    var bannerBack: (() -> Unit)? = null
    var reveal by mutableStateOf(false)
    val switching get() = home.sheetFor(car) == Sheet.RecentApps
    var front by mutableStateOf<FrontPane?>(null)
    var immersiveGuest by mutableStateOf<String?>(null)

    fun reset() {
        center = false
        bannerDetail = false
        reveal = false
        front = null
        immersiveGuest = null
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

        home.sheetFor(car) != null -> false
        home.appsOnCar == car && guests.back() -> true
        front != null -> {
            front = null; true
        }
        else -> false
    }

    fun canSwitch() = !home.editing && home.appWindowsOn && guests.mode.value is ModeState.On &&
            guests.available(car)

    /** [canSwitch] for something the person just pressed: on the car display a locked phone is said, not ignored. */
    private fun canSwitch(send: (HomeIntent) -> Unit): Boolean {
        if (canSwitch()) return true
        if (car && !home.editing && home.appWindowsOn && container.phoneLock.state.value != PhoneLock.OPEN) {
            send(AppPaneIntent.PhoneLocked)
        }
        return false
    }

    fun openTasks(send: (HomeIntent) -> Unit) {
        if (!canSwitch(send)) return
        center = false
        bannerDetail = false
        send(ShellIntent.OpenSheet(Sheet.RecentApps))
    }

    fun select(task: DesktopTask, prefs: DisplayPreferences, send: (HomeIntent) -> Unit) {
        if (!switching || !canSwitch()) return
        val pkg = task.app.packageName
        val latest = desktopTasks(home, guests.history.packages.value, guests.state.value)
            .firstOrNull { it.app.packageName == pkg } ?: return
        show(pkg, latest.app.label, latest.mode(prefs.profile(pkg).mode), send)
    }

    fun showOptions(app: LaunchableApp, send: (HomeIntent) -> Unit) {
        if (container.appInteraction.allowed()) send(ShellIntent.OpenSheet(Sheet.WindowOptions(app)))
    }

    fun toggleCenter(send: (HomeIntent) -> Unit) {
        if (home.sheetFor(car) != null) send(ShellIntent.CloseSheet)
        if (home.appsOnCar == car) guests.close()
        bannerDetail = false
        center = !center
    }

    fun window(pkg: String): PaneId? = home.document?.layout?.panes?.firstOrNull {
        val app = it.content as? PaneContent.App
        app?.packageName == pkg && app.mode == HostingMode.EMBEDDED
    }?.id

    /** Hardware keys and touch must unwind the same display-local layers before reaching Home. */
    fun navigation(intent: HomeIntent): HomeIntent {
        val dismissed = front != null || center || bannerDetail ||
                (home.appsOnCar == car && guests.active.value)
        reset()
        if (home.appsOnCar == car) guests.close()
        return if (dismissed && (intent as? SurfaceIntent.RailTapped)?.item == RailItem.Home) {
            ShellIntent.ReturnHome
        } else intent
    }

    /** Keep the normal Home editor responsible for changes to dashboard panes. */
    fun route(intent: HomeIntent, prefs: DisplayPreferences, send: (HomeIntent) -> Unit) {
        val rail = (intent as? SurfaceIntent.RailTapped)?.item
        val held = (intent as? SurfaceIntent.RailLongPressed)?.item
        if (intent is SurfaceIntent.AppPaneTouched) {
            val slot = home.appPanes[intent.pane]
            if (slot != null && canSwitch() && container.appPaneControls.displayFor(slot.content.packageName) != null) {
                guests.history.used(slot.content.packageName)
            }
        }
        if (rail == RailItem.Back) {
            if (!back()) send(intent)
            return
        }
        if (rail == RailItem.Home || rail == RailItem.Talk || held == RailItem.Home) {
            send(navigation(intent))
            return
        }
        if (rail != null || held != null) {
            bannerDetail = false
            center = false
            val sameGuest = rail is RailItem.App && guests.state.value?.packageName == rail.shortcut.packageName
            if (!sameGuest && home.appsOnCar == car) guests.close()

        }
        if (!home.editingOn(car) && container.appInteraction.allowed()) {
            if (held is RailItem.App) {
                showOptions(LaunchableApp(held.shortcut.packageName, RenderModelMapper.railLabel(held)), send)
                return
            }
            val pkg = when {
                rail is RailItem.App -> rail.shortcut.packageName
                intent is ShellIntent.OpenApp -> intent.packageName
                else -> null
            }
            if (pkg != null && home.appWindowsOn) {
                val mode = prefs.profile(pkg).mode
                val existing = window(pkg)
                if (home.document?.layout?.isMinimized(existing) == true && existing != null) {
                    front = null
                    send(EditIntent.RestorePane(existing))
                    return
                }
                val guest = guests.state.value
                // A temporary app opened via options or an alert can still have Dashboard as its saved default.
                if (existing == null && guest?.packageName == pkg && guest.hosted && home.appsOnCar == car) {
                    if (!canSwitch(send)) return
                    if (home.sheetFor(car) != null) send(ShellIntent.CloseSheet)
                    if (guest.stage == Stage.HIDDEN) guests.launch(pkg, guest.label, guest.target)
                    return
                }
                if (front?.pkg == pkg && rail != null) {
                    front = null
                    return
                }
                if (mode != AppOpenMode.DASHBOARD || (existing != null && home.appsOnCar == car)) {
                    if (!canSwitch(send)) return
                    val label =
                        if (rail is RailItem.App) RenderModelMapper.railLabel(rail) else (intent as ShellIntent.OpenApp).label
                    if (mode == AppOpenMode.DASHBOARD) {
                        if (home.sheetFor(car) != null) send(ShellIntent.CloseSheet)
                        front = FrontPane(existing ?: return, pkg, prefs.chrome.value.autoHideRail)
                    } else show(pkg, label, mode, send)
                    return
                }
            }
        }
        if (rail is RailItem.App || intent is ShellIntent.OpenApp || intent == ShellIntent.EnterEdit ||
            intent is SurfaceIntent.WindowMenu
        ) front = null
        send(intent)
    }

    fun show(pkg: String, label: String, mode: AppOpenMode, send: (HomeIntent) -> Unit) {
        if (!container.appInteraction.allowed()) return
        val pane = window(pkg)
        // Placement is still part of choosing where to open this app. Back should return to its options.
        if (home.sheetFor(car) != null && !(pane == null && mode == AppOpenMode.DASHBOARD)) {
            send(ShellIntent.CloseSheet)
        }
        front = null
        if (pane != null && home.appsOnCar == car) guests.close()
        when {
            pane != null && home.document?.layout?.isMinimized(pane) == true -> send(EditIntent.RestorePane(pane))
            mode == AppOpenMode.DASHBOARD && pane != null -> {
                if (home.document?.fullscreen != null && home.document?.fullscreen != pane && canSwitch()) {
                    front = FrontPane(pane, pkg, false)
                }
            }
            mode == AppOpenMode.DASHBOARD -> send(ShellIntent.OpenApp(pkg, label))
            !canSwitch(send) -> return
            pane != null -> front = FrontPane(pane, pkg, mode == AppOpenMode.IMMERSIVE)
            else -> {
                immersiveGuest = pkg.takeIf { mode == AppOpenMode.IMMERSIVE }
                val target = if (mode == AppOpenMode.TEMPORARY) BannerTarget.AUTO else BannerTarget.FULLSCREEN
                guests.launch(pkg, label, target)
            }
        }
    }
}

internal class WorkspaceFrame(
    val workspace: Workspace,
    val prefs: DisplayPreferences,
    val front: FrontPane?,
    val tasksEnabled: Boolean,
    val talkEnabled: Boolean,
    val foregroundPackage: String?,
    val immersive: Boolean,
    val fullscreenGuest: Boolean,
    val hideRail: Boolean,
    val unread: Int,
    val overlay: Boolean,
    val dispatch: (HomeIntent) -> Unit,
    val send: (HomeIntent) -> Unit,
) {
    fun alerts() = workspace.toggleCenter(send)
}

internal val LocalWorkspace = compositionLocalOf<WorkspaceFrame?> { null }

internal fun immersiveMode(mode: AppOpenMode?, chrome: ChromeSettings): Boolean = when (mode) {
    AppOpenMode.IMMERSIVE -> true
    AppOpenMode.EXPANDED -> false
    else -> chrome.autoHideRail
}

@Composable
internal fun workspaceFrame(
    container: AppContainer, ui: HomeUiState, car: Boolean, talking: Boolean, send: (HomeIntent) -> Unit,
): WorkspaceFrame {
    val ws = if (car) container.carWorkspace else container.phoneWorkspace
    val context = LocalContext.current
    val prefs = remember(context) { DisplayPreferences.get(context) }
    val chrome by prefs.chrome.collectAsState()
    val profiles by prefs.profiles.collectAsState()
    val unread by homeBanners.unread.collectAsState()
    val talkEnabled by container.assistant.enabled.collectAsState()
    val guest by container.guests.state.collectAsState()
    val active by container.guests.active.collectAsState()
    val guestHere = active && car == ui.appsOnCar
    val expanded = ui.document?.fullscreen
    val pkg = expanded?.let { ui.appPanes[it]?.content?.packageName }
    val tasksEnabled = !ui.editing && !talking && ui.appsOnCar == car && ui.appInteraction &&
            ui.appWindowsOn && !ui.drive.homeRestricted
    val front = ws.front?.takeIf {
        tasksEnabled && ws.window(it.pkg) == it.pane && ui.document?.layout?.isMinimized(it.pane) != true
    }
    val editing = ui.editingOn(car)
    val overlay = front != null || ws.center || ws.bannerDetail || guestHere
    val normal = editing || talking || ui.sheetFor(car) != null || ui.drive.homeRestricted
    val immersive = !normal && car == ui.appsOnCar && ui.appWindowsOn &&
            (front?.immersive ?: (pkg != null && immersiveMode(profiles[pkg]?.mode, chrome)))
    val guestFull = ui.appsOnCar == car && guest?.hosted == true && guest?.expanded == true &&
            ws.immersiveGuest == guest?.packageName
    val foreground = if (guestHere) guest?.takeIf { it.stage == Stage.LIVE }?.packageName else front?.pkg
    val hide = !normal && !ws.reveal && !ws.center && !ws.bannerDetail &&
            if (guestHere) guestFull else immersive
    DisposableEffect(ws) { onDispose { ws.reset() } }
    val recent by container.guests.history.packages.collectAsState()
    val switching = ui.sheetFor(car) == Sheet.RecentApps
    LaunchedEffect(tasksEnabled, switching, front, recent.isNotEmpty(), ui.appsOnCar) {
        if (front == null) ws.front = null
        if (!tasksEnabled && switching) send(ShellIntent.CloseSheet)
        if (ui.appsOnCar != car) return@LaunchedEffect
        while (ws.switching || ws.front != null || container.guests.history.packages.value.isNotEmpty()) {
            if (!ws.canSwitch()) {
                if (ws.switching) send(ShellIntent.CloseSheet)
                ws.front = null
                container.guests.history.clear()
                break
            }
            delay(1_000)
        }
    }
    LaunchedEffect(expanded, front) {
        ws.reveal = false
    }
    LaunchedEffect(guest == null) { if (guest == null) ws.immersiveGuest = null }
    LaunchedEffect(ws.reveal, overlay) {
        if (ws.reveal) {
            delay(4_000); ws.reveal = false
        }
    }
    LaunchedEffect(normal) {
        if (editing || talking || ui.sheetFor(car) != null) ws.center = false
    }
    LaunchedEffect(profiles) { homeBanners.applyAlerts { prefs.profile(it).alerts } }
    if (!car) BackHandler(enabled = !talking && ui.sheetFor(car) == null && (overlay || hide)) {
        if (!ws.back()) ws.reveal = true
    }
    return WorkspaceFrame(ws, prefs, front, tasksEnabled, talkEnabled, foreground, immersive, guestFull, hide, unread, overlay, send) {
        ws.route(it, prefs, send)
    }
}

@Composable
internal fun BoxScope.WorkspaceAlerts(container: AppContainer, frame: WorkspaceFrame, restricted: Boolean) {
    val ws = frame.workspace
    val failed = stringResource(R.string.home_banner_open_failed)
    val onPhone = stringResource(R.string.home_banner_sent_to_phone)

    HomeNotificationBanner(container, restricted, ws) { banner, target ->
        val pkg = banner.packageName
        val launch = banner.open ?: return@HomeNotificationBanner
        if (!container.appInteraction.allowed()) return@HomeNotificationBanner
        if (target == BannerTarget.PHONE || container.windows.mode.value !is ModeState.On) {
            // Said on the display that was pressed. Android took it; which screen it shows is not known here.
            val sent = runCatching { launch(Display.DEFAULT_DISPLAY) }.getOrDefault(false)
            if (!sent) container.controller.tell(failed, ws.car)
            else if (ws.car) container.controller.tell(onPhone, ws.car)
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
                if (display == null || !container.appInteraction.allowed() || !runCatching { launch(display) }.getOrDefault(false)) {
                    container.controller.tell(failed, ws.car)
                }
            }
        }
    }
}

/** How long an app may take to show itself in its window. */
private const val OPENS_MILLIS = 12_000L
