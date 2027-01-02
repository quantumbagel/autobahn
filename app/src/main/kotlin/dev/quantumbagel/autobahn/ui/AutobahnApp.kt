// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.absolutePadding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.util.Consumer
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.app.collectKept
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.core.screen.ThemeRef
import dev.quantumbagel.autobahn.display.KeepsScreenOn
import dev.quantumbagel.autobahn.home.AppLaunchGuard
import dev.quantumbagel.autobahn.home.AppLauncher
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.home.HomeApp
import dev.quantumbagel.autobahn.home.HomeEffect
import dev.quantumbagel.autobahn.home.Notice
import dev.quantumbagel.autobahn.home.NoticeKind
import dev.quantumbagel.autobahn.home.ShellIntent
import dev.quantumbagel.autobahn.panes.openStore
import dev.quantumbagel.autobahn.prefs.Route
import dev.quantumbagel.autobahn.prefs.SettingsPage
import dev.quantumbagel.autobahn.settings.SettingsScreen
import dev.quantumbagel.autobahn.settings.settingsTwoPane
import dev.quantumbagel.autobahn.talk.TalkSurfaceKind
import dev.quantumbagel.autobahn.theme.AutobahnTheme
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.PersonalTextSize
import dev.quantumbagel.autobahn.theme.ThemeResolver
import dev.quantumbagel.autobahn.theme.toColor
import kotlinx.coroutines.withContext

private val RouteSaver = Saver<Route, String>(save = { it.saved() }, restore = { Route.restore(it) })

/** The activity's content: routes, theme from the document, notices, Back, and launching apps. */
@Composable
fun AutobahnApp(container: AppContainer, asHome: Boolean = false) {
    val controller = container.controller
    val ui by controller.state.collectAsStateWithLifecycle()
    val hostDark = isSystemInDarkTheme()
    val theme = ui.document?.theme ?: ThemeRef()
    val palette = remember(theme.mode, hostDark) { ThemeResolver.resolve(theme, hostDark) }
    var route by rememberSaveable(stateSaver = RouteSaver) { mutableStateOf<Route>(Route.Home) }
    val forced = container.developer?.forcedProfile?.collectAsStateWithLifecycle()?.value
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    val resources = LocalResources.current

    val car by container.car.state.collectAsStateWithLifecycle()
    SystemBarsFollow(palette)
    // Read once for a new task. A change in Display doesn't navigate away from Settings.
    val prefs = container.prefs.state.collectAsState().value ?: return
    val companion = rememberCarCompanionState(container, asHome || prefs.startInDashboard || container.safeStart)
    // Android may deliver Home to an existing task, including after All apps → Autobahn.
    val activity = LocalActivity.current as? ComponentActivity
    DisposableEffect(activity, companion, container) {
        val launch = Consumer<Intent> { intent ->
            if (intent.action == Intent.ACTION_MAIN && (HomeApp.isHome(intent) || intent.hasCategory(Intent.CATEGORY_LAUNCHER))) {
                route = Route.Home
                val dashboard = HomeApp.isHome(intent) || container.prefs.state.value?.startInDashboard == true
                if ((dashboard || container.safeStart) && !container.car.state.value.projecting) companion.startDashboard()
                else companion.show()
            }
        }
        activity?.addOnNewIntentListener(launch)
        onDispose { activity?.removeOnNewIntentListener(launch) }
    }
    // A disconnect can interrupt Settings too. Preserve the page state, including a report draft, until the
    // person leaves Settings. Don't compose the blocked pages or handle their Back actions in the meantime.
    val settingsState = if (route is Route.Settings) rememberSaveableStateHolder() else null
    val mode by container.windows.mode.collectAsState()
    val setup = requiredWindowSetup(mode, ui.appWindowsOn, container.safeStart)
    // A helper can reconnect while someone is writing. Keep this page and its draft above the setup gate.
    var reporting by rememberSaveable { mutableStateOf(false) }
    if (reporting) {
        RecoverHardwareKeyboard()
        AutobahnTheme(palette) { RecoveryReport(container) { reporting = false } }
        return
    }
    if (setup != null) {
        AutobahnTheme(palette) { RequiredWindows(container, setup, car) { reporting = true } }
        return
    }
    val talkOpen by container.assistant.openOn.collectAsStateWithLifecycle()
    // A phone window, Talk or an assistant settings link can also ask for a page.
    val asked by container.phonePages.request.collectAsStateWithLifecycle()
    LaunchedEffect(asked) {
        val page = asked ?: return@LaunchedEffect
        if (container.safeStart && page == SettingsPage.REPORT) reporting = true
        else route = (route as? Route.Settings)?.open(page) ?: Route.Settings(page)
        container.phonePages.shown(page)
    }
    val onCompanion = route == Route.Home && companion.visible(ui, talkOpen == TalkSurfaceKind.PHONE)
    BackHandler(enabled = route == Route.Home && companion.canReturn(car)) { companion.show() }
    val dashboardRail = if (route == Route.Home && !onCompanion) remember(ui.document, forced, ui.profile) {
        ui.document?.let { container.solver.solve(it, forced ?: ui.profile).rail }
    } else null
    if (route is Route.Settings || ui.sheetFor(onCar = false) != null) {
        RecoverHardwareKeyboard()
    }

    // Register before the page so a nested settings screen can handle Back first.
    val settingsTwoPane = settingsTwoPane()
    BackHandler(enabled = route is Route.Settings) {
        if (ui.sheet != null) controller.onIntent(ShellIntent.CloseSheet)
        else route = route.back(settingsTwoPane) ?: Route.Home
    }
    if (route == Route.Home && !onCompanion || car.projecting) KeepsScreenOn(carRuns = car.projecting)
    AutobahnTheme(palette) {
        // The field that the windows sit on, and the groups of every page.
        Box(Modifier.fillMaxSize().background(palette.background.toColor())) {
            when (val r = route) {
                Route.Home -> if (onCompanion) {
                    PersonalTextSize(theme) {
                        CarCompanion(
                            container, companion,
                            onOpenSettings = { route = Route.Settings() },
                            onOpenCar = { route = Route.Settings(SettingsPage.CAR_SCREEN, carShortcut = true) },
                            onStopSimulated = container.developer?.stopSimulated,
                        )
                    }
                } else CompositionLocalProvider(
                    LocalEdgeHost provides EdgeHost(
                        openNotifications = { route = Route.Settings(SettingsPage.APPS) },
                        stopSimulated = container.developer?.stopSimulated,
                    ),
                ) {
                    PersonalTextSize(theme) {
                        HomeScreen(
                            ui, container, palette, forced,
                            onOpenSettings = { route = Route.Settings() },
                            onOpenCompanion = { companion.show() },
                        )
                    }
                }

                is Route.Settings -> checkNotNull(settingsState).SaveableStateProvider("settings") {
                    SettingsScreen(
                        route = r,
                        ui = ui,
                        container = container,
                        palette = palette,
                        onNavigate = { route = it },
                        onBack = { route = r.back(settingsTwoPane) ?: Route.Home },
                        onExit = { route = Route.Home },
                        onTalk = {
                            container.assistant.writeTalk(it)
                            route = Route.Home
                        },
                    )
                }
            }
            // Clear of Autobahn's edge, and of a question, which asks for the middle.
            val noticeAt = if (onCompanion || ui.sheetFor(onCar = false) != null) Modifier.align(Alignment.TopCenter).safeDrawingPadding()
            else Modifier.align(Alignment.BottomCenter).safeDrawingPadding().absolutePadding(
                left = if (dashboardRail?.dock == DockPosition.START) LayoutSolver.RAIL_SIDE_DP.dp else 0.dp,
                right = if (dashboardRail?.dock == DockPosition.END) LayoutSolver.RAIL_SIDE_DP.dp else 0.dp,
                bottom = if (dashboardRail?.dock == DockPosition.BOTTOM) LayoutSolver.RAIL_BAR_DP.dp else 0.dp,
            )
            SnackbarHost(snackbar, noticeAt) {
                val paper = palette.surface.toColor()
                Snackbar(
                    it, shape = Dash.control, containerColor = palette.onSurface.toColor(), contentColor = paper, actionColor = paper,
                    actionContentColor = paper, dismissActionContentColor = paper,
                )
            }
        }
        AskAboutCar(container)
    }

    // Only what the phone opened: a question on the car display is the car's to leave.
    val phoneHasStep = ui.sheetFor(onCar = false) != null
    BackHandler(enabled = route == Route.Home && !onCompanion && phoneHasStep && !container.phoneWorkspace.roadVisible) {
        controller.onIntent(ShellIntent.Back)
    }
    // The road overlay handles its own Back. Otherwise Talk gets the first chance to close.
    BackHandler(enabled = route == Route.Home && talkOpen == TalkSurfaceKind.PHONE && !container.phoneWorkspace.roadVisible) {
        container.assistant.closeTalk()
    }

    val notice = ui.notice
    val message = notice?.let { noticeMessage(it) }
    val undoLabel = stringResource(R.string.action_undo)
    LaunchedEffect(notice?.id) {
        if (notice == null || message == null) return@LaunchedEffect
        val result = snackbar.showSnackbar(
            message = message,
            actionLabel = if (notice.offerUndo) undoLabel else null,
            withDismissAction = true,
            duration = if (notice.kind.name.startsWith("REJECTED") || notice.offerUndo || notice.kind == NoticeKind.MESSAGE)
                SnackbarDuration.Long else SnackbarDuration.Short,
        )
        if (result == SnackbarResult.ActionPerformed) controller.onIntent(EditIntent.UndoNotice(notice.id, notice.revision))
        controller.onIntent(ShellIntent.DismissNotice(notice.id))
    }

    val storeNotice = ui.storeNotice
    val storeMessage = storeNotice?.let { noticeMessage(it) }
    LaunchedEffect(storeNotice?.id) {
        if (storeNotice == null || storeMessage == null) return@LaunchedEffect
        snackbar.showSnackbar(storeMessage, withDismissAction = true, duration = SnackbarDuration.Indefinite)
        controller.onIntent(ShellIntent.DismissNotice(storeNotice.id))
    }

    val launches = remember(context) {
        AppLaunchGuard(SystemClock::uptimeMillis) { pkg ->
            val intent = context.packageManager.getLaunchIntentForPackage(pkg)
            try {
                if (intent == null) AppLauncher.Result.MISSING else AppLauncher.Result.STARTED.also {
                    context.startActivity(
                        intent
                    )
                }
            } catch (e: ActivityNotFoundException) {
                // Disabled or uninstalled between the lookup and the start.
                AppLauncher.Result.MISSING
            } catch (e: SecurityException) {
                AppLauncher.Result.REFUSED
            }
        }
    }
    LaunchedEffect(controller) {
        // One app that cannot be opened must not take the screen down with it.
        withContext(container.problems) {
            controller.effects.collectKept { effect ->
                when (effect) {
                    is HomeEffect.InstallApp -> if (!openStore(context, effect.packageName)) {
                        snackbar.showSnackbar(
                            resources.getString(R.string.window_no_store, effect.label), withDismissAction = true,
                        )
                    }

                    is HomeEffect.LaunchApp -> {
                        val text = when (val o = launches.launch(effect)) {
                            AppLaunchGuard.Outcome.Started, AppLaunchGuard.Outcome.Duplicate -> null
                            is AppLaunchGuard.Outcome.Missing -> resources.getString(R.string.launch_missing, o.label)
                            is AppLaunchGuard.Outcome.Refused -> resources.getString(R.string.launch_refused, o.label)
                        }
                        if (text != null) snackbar.showSnackbar(text, withDismissAction = true)
                    }
                }
            }
        }
    }
}

/** `:windows`' typed reason for a pane that did not appear, in words. */
fun paneFailureText(f: dev.quantumbagel.autobahn.windows.pane.PaneFailure): Int = when (f) {
    dev.quantumbagel.autobahn.windows.pane.PaneFailure.NO_SURFACE -> R.string.pane_failure_no_surface
    dev.quantumbagel.autobahn.windows.pane.PaneFailure.NOT_ATTACHED -> R.string.pane_failure_not_attached
    dev.quantumbagel.autobahn.windows.pane.PaneFailure.PROTECTED -> R.string.pane_failure_protected
    dev.quantumbagel.autobahn.windows.pane.PaneFailure.NO_FRAME -> R.string.pane_failure_no_frame
    dev.quantumbagel.autobahn.windows.pane.PaneFailure.ASKS_FIRST -> R.string.window_asks_detail
    dev.quantumbagel.autobahn.windows.pane.PaneFailure.NOT_CONFIRMED -> R.string.pane_failure_not_confirmed
    dev.quantumbagel.autobahn.windows.pane.PaneFailure.REQUEST_FAILED -> R.string.pane_failure_request_failed
    dev.quantumbagel.autobahn.windows.pane.PaneFailure.COMPANION_GONE -> R.string.pane_failure_companion_gone
    dev.quantumbagel.autobahn.windows.pane.PaneFailure.NOT_SETTLED -> dev.quantumbagel.autobahn.windows.R.string.windows_pane_failure_not_settled
    dev.quantumbagel.autobahn.windows.pane.PaneFailure.OTHER -> R.string.pane_failure_other
}

/**
 * A notice as one short line. A change that worked says what happened in a word or two. Something that was refused or
 * failed says why, in the sentence its owner wrote (`:core`'s, the driving policy's), without a heading in front of it:
 * "Park to edit your layout.", not "Not while driving: …".
 */
@Composable
fun noticeMessage(notice: Notice): String {
    return noticeText(notice)
}

@Composable
private fun noticeText(notice: Notice): String {
    val detail = notice.detail?.takeIf { it.isNotBlank() }
    val subject = notice.subject.orEmpty()
    return when (notice.kind) {
        NoticeKind.REJECTED_FIT -> detail
            ?: if (notice.subject != null) stringResource(R.string.notice_fit_on, subject)
            else stringResource(R.string.notice_fit)

        NoticeKind.REJECTED_CAPABILITY -> detail ?: stringResource(R.string.notice_capability)
        NoticeKind.REJECTED_REQUEST -> detail ?: stringResource(R.string.notice_request)
        NoticeKind.REJECTED_REVISION -> stringResource(R.string.notice_revision)
        NoticeKind.SAVE_FAILED -> detail ?: stringResource(R.string.notice_save_failed)
        NoticeKind.MESSAGE -> detail.orEmpty()
        NoticeKind.CHANGED -> stringResource(R.string.notice_changed)
        NoticeKind.RESET -> stringResource(R.string.notice_reset)
        NoticeKind.UNDONE -> stringResource(R.string.notice_undone)
        NoticeKind.PANE_RETRYING -> stringResource(R.string.notice_pane_retrying, subject)
        NoticeKind.STORE_RECOVERED -> detail ?: stringResource(R.string.notice_store_recovered)
        NoticeKind.STORE_UNAVAILABLE -> stringResource(R.string.notice_store_unavailable)
        // The failure's class name stays in the log; a person needs to know only that it happened.
        NoticeKind.INTERNAL_PROBLEM -> stringResource(R.string.notice_internal_problem)
    }
}

/**
 * The status and navigation bars' icons follow the in-app theme (dark icons on the day theme, light ones on night and
 * high contrast), not the system's dark mode, since the document's theme can differ from it.
 */
@Composable
private fun SystemBarsFollow(palette: dev.quantumbagel.autobahn.theme.Palette) {
    val view = androidx.compose.ui.platform.LocalView.current
    val light = palette.appearance == dev.quantumbagel.autobahn.theme.Appearance.DAY
    androidx.compose.runtime.SideEffect {
        var c = view.context
        while (c is android.content.ContextWrapper && c !is android.app.Activity) c = c.baseContext
        val window = (c as? android.app.Activity)?.window ?: return@SideEffect
        androidx.core.view.WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = light
            isAppearanceLightNavigationBars = light
        }
        // The page reaches to the foot of the screen, and its tone is light or dark as a whole.
        window.isNavigationBarContrastEnforced = false
    }
}
