// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import android.content.ActivityNotFoundException
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.app.collectKept
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.core.screen.ThemeRef
import dev.quantumbagel.autobahn.display.KeepsScreenOn
import dev.quantumbagel.autobahn.home.AppPaneIntent
import dev.quantumbagel.autobahn.home.ArrangeTarget
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import dev.quantumbagel.autobahn.home.AppLaunchGuard
import dev.quantumbagel.autobahn.home.AppLauncher
import dev.quantumbagel.autobahn.home.HomeEffect
import dev.quantumbagel.autobahn.home.Notice
import dev.quantumbagel.autobahn.home.NoticeKind
import dev.quantumbagel.autobahn.home.ShellIntent
import dev.quantumbagel.autobahn.onboarding.SetupRouteKeys
import dev.quantumbagel.autobahn.prefs.Navigator
import dev.quantumbagel.autobahn.prefs.Route
import dev.quantumbagel.autobahn.prefs.SettingsPage
import dev.quantumbagel.autobahn.render.railToolArea
import dev.quantumbagel.autobahn.settings.SettingsScreen
import dev.quantumbagel.autobahn.settings.settingsTwoPane
import dev.quantumbagel.autobahn.panes.openStore
import dev.quantumbagel.autobahn.talk.TalkSurfaceKind
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.AutobahnTheme
import dev.quantumbagel.autobahn.theme.PersonalTextSize
import dev.quantumbagel.autobahn.theme.ThemeResolver
import dev.quantumbagel.autobahn.theme.toColor
import kotlinx.coroutines.withContext

private val RouteSaver = Saver<Route, String>(
    save = {
        when (it) {
            Route.Starting -> "starting"
            is Route.Setup -> SetupRouteKeys.save(it)
            is Route.SetupPage -> SetupRouteKeys.save(it)
            Route.Home -> "home"
            is Route.Settings -> "settings:" + (it.page?.name ?: "")
        }
    },
    restore = { s ->
        when {
            s == "starting" -> Route.Starting
            // A page this build does not know (renamed or removed since) opens the list.
            s.startsWith("settings:") -> Route.Settings(SettingsPage.fromSavedName(s.removePrefix("settings:")))
            else -> SetupRouteKeys.restore(s) ?: Route.Home
        }
    },
)

/** The activity's content: routes, theme from the document, notices, Back, and launching pinned apps. */
@Composable
fun AutobahnApp(container: AppContainer, navigator: Navigator) {
    val controller = container.controller
    val ui by controller.state.collectAsStateWithLifecycle()
    val hostDark = isSystemInDarkTheme()
    val saved = ui.document?.theme ?: ThemeRef()
    val night by temporaryControls.night.collectAsStateWithLifecycle()
    val theme = saved.withNight(night)
    val palette = remember(theme.mode, theme.accent, hostDark) { ThemeResolver.resolve(theme, hostDark) }
    var route by rememberSaveable(stateSaver = RouteSaver) { mutableStateOf(navigator.start()) }
    // The first steps were opened again from Settings, so Back leads there and not out of the app.
    var stepsAgain by rememberSaveable { mutableStateOf(false) }
    if (stepsAgain && (route == Route.Home || route is Route.Settings)) LaunchedEffect(route) { stepsAgain = false }
    // The first-launch answer is read on a worker; until it is, the frame shows the background only.
    if (route == Route.Starting) LaunchedEffect(navigator) { route = navigator.awaitStart() }
    val forced = container.developer?.forcedProfile?.collectAsStateWithLifecycle()?.value
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    val resources = LocalResources.current

    val car by container.car.state.collectAsStateWithLifecycle()
    val companion = rememberCarCompanionState(container)
    SystemBarsFollow(palette)
    // Keep the destination across reconnects, but don't compose it or handle its Back actions while blocked.
    val mode by container.windows.mode.collectAsState()
    val setup = requiredWindowSetup(mode, ui.appWindowsOn, container.safeStart)
    if (setup != null) {
        AutobahnTheme(palette) { RequiredWindows(container, setup, car) }
        return
    }
    val talkOpen by container.assistant.openOn.collectAsStateWithLifecycle()
    // A page asked for elsewhere (Turn on in a window on the car display), also while this was not in front.
    val asked by container.phonePages.request.collectAsStateWithLifecycle()
    LaunchedEffect(asked, route == Route.Starting) {
        val page = asked.takeIf { route != Route.Starting } ?: return@LaunchedEffect
        route = Route.Settings(page)
        container.phonePages.shown(page)
    }
    val onCompanion = route == Route.Home && companion.visible(ui, talkOpen == TalkSurfaceKind.PHONE)
    BackHandler(enabled = route == Route.Home && companion.canReturn(car)) { companion.show() }
    val dashboardRail = if (route == Route.Home && !onCompanion) remember(ui.document, forced, ui.profile) {
        ui.document?.let { container.solver.solve(it, forced ?: ui.profile).rail }
    } else null
    val railAtBottom = dashboardRail?.dock == DockPosition.BOTTOM
    if (route is Route.Settings || route is Route.SetupPage || ui.sheetFor(onCar = false) != null) {
        RecoverHardwareKeyboard()
    }

    if (route == Route.Home || car.projecting) KeepsScreenOn(container.prefs)
    AutobahnTheme(palette) {
        // Home is the field the windows sit on; every other screen is a page of paper.
        val ground = if (route == Route.Home || route == Route.Starting) palette.background else palette.surface
        Box(Modifier.fillMaxSize().background(ground.toColor())) {
            when (val r = route) {
                Route.Starting -> Unit

                is Route.Setup -> SetupScreen(r, container, ui, navigator) { route = it }

                // A settings page opened from a setup step: Back returns to that step.
                is Route.SetupPage -> SettingsScreen(
                    page = r.page,
                    ui = ui,
                    container = container,
                    palette = palette,
                    onOpen = { route = navigator.open(it, r.from) },
                    onBack = { route = navigator.back(r) ?: Route.Home },
                    onExit = { route = r.from },
                    onRunSetup = { route = Route.Choose },
                )

                Route.Home -> if (onCompanion) {
                    PersonalTextSize(theme) {
                        CarCompanion(
                            container, ui, companion,
                            onOpenSettings = { route = Route.Settings() },
                            onStopSimulated = container.developer?.stopSimulated,
                        )
                    }
                } else CompositionLocalProvider(
                    LocalControlCenterHost provides ControlCenterHost(
                        savedAppearance = ThemeResolver.appearance(saved.mode, hostDark),
                        openCompanion = companion::show,
                        openNotifications = { route = Route.Settings(SettingsPage.NOTIFICATIONS) },
                        stopSimulated = container.developer?.stopSimulated,
                    ),
                ) {
                    PersonalTextSize(theme) {
                        HomeScreen(
                            ui, container, palette, forced,
                            onOpenSettings = { route = Route.Settings() },
                            onOpenAppWindows = { route = Route.Settings(SettingsPage.APP_WINDOWS) },
                        )
                    }
                }

                is Route.Settings -> {
                    val twoPane = settingsTwoPane()
                    SettingsScreen(
                        page = r.page,
                        ui = ui,
                        container = container,
                        palette = palette,
                        onOpen = { route = Route.Settings(it) },
                        onBack = { route = navigator.back(r, twoPane) ?: Route.Home },
                        onExit = { route = navigator.back(Route.Settings()) ?: Route.Home },
                        onRunSetup = {
                            stepsAgain = true
                            route = Route.Choose
                        },
                    )
                }
            }
            // Only a compact dashboard puts edit tools below the windows. On larger screens the window
            // actions sit at the top, and the rail already has Undo, so keep notices away from that toolbar.
            val editing = route == Route.Home && ui.editingOn(onCar = false)
            val compactEdit = editing && dashboardRail != null && railToolArea(dashboardRail, 1f)?.fitsTools(Dash.TARGET) != true
            val barAlongBottom = route == Route.Home && !railAtBottom &&
                    (compactEdit || (!editing && ui.displayProblems.isNotEmpty()))
            val noticeAt = when (
                if (onCompanion) NoticeEdge.TOP else NoticePlacement.edge(
                    sheetOpen = ui.sheetFor(onCar = false) != null, barAlongBottom = barAlongBottom,
                )
            ) {
                NoticeEdge.TOP -> Modifier.align(Alignment.TopCenter).safeDrawingPadding()
                NoticeEdge.BOTTOM -> Modifier
                    .align(Alignment.BottomCenter)
                    .safeDrawingPadding()
                    .padding(bottom = if (railAtBottom) LayoutSolver.RAIL_BAR_DP.dp else 0.dp)
            }
            val failed = ui.notice?.takeIf { it.kind == NoticeKind.PANE_FAILED && it.recovery != null }
            if (failed != null && route == Route.Home && ui.sheetFor(onCar = false) == null) {
                PaneFailedBar(failed, onIntent = controller::onIntent, modifier = noticeAt)
            }
            SnackbarHost(snackbar, noticeAt)
        }
    }

    val settingsTwoPane = settingsTwoPane()
    val setupHasBack = route is Route.Setup && (route != Route.Choose || stepsAgain)
    BackHandler(enabled = route is Route.Settings || route is Route.SetupPage || setupHasBack) {
        if (route is Route.Settings && ui.sheet != null) {
            controller.onIntent(ShellIntent.CloseSheet)
        } else {
            route = navigator.back(route, settingsTwoPane, stepsAgain) ?: Route.Home
        }
    }
    // Only what the phone opened: a sheet or an edit on the car display is the car's to leave.
    val phoneHasStep =
        ui.sheetFor(onCar = false) != null || ui.editingOn(onCar = false) || ui.document?.fullscreen != null
    BackHandler(enabled = route == Route.Home && !onCompanion && phoneHasStep) {
        controller.onIntent(ShellIntent.Back)
    }
    // Declared last, so it is asked first: Back closes the phone's Talk surface before anything else.
    BackHandler(enabled = route == Route.Home && talkOpen == TalkSurfaceKind.PHONE) { container.assistant.closeTalk() }

    val notice = ui.notice
    val message = notice?.let { noticeMessage(it) }
    val undoLabel = stringResource(R.string.action_undo)
    val redundant = route == Route.Home && NoticePlacement.redundant(ui, onCar = false)
    LaunchedEffect(notice?.id, redundant) {
        if (notice == null || message == null || notice.kind == NoticeKind.PANE_FAILED) return@LaunchedEffect
        if (redundant) {
            controller.onIntent(ShellIntent.DismissNotice(notice.id))
            return@LaunchedEffect
        }
        val result = snackbar.showSnackbar(
            message = message,
            actionLabel = if (notice.offerUndo) undoLabel else null,
            withDismissAction = !notice.offerUndo,
            duration = if (notice.kind.name.startsWith("REJECTED") || notice.offerUndo || notice.kind == NoticeKind.MESSAGE)
                SnackbarDuration.Long else SnackbarDuration.Short,
        )
        if (result == SnackbarResult.ActionPerformed) controller.onIntent(notice.undo)
        controller.onIntent(ShellIntent.DismissNotice(notice.id))
    }

    val storeNotice = ui.storeNotice
    val storeMessage = storeNotice?.let { noticeMessage(it) }
    LaunchedEffect(storeNotice?.id) {
        if (storeNotice == null || storeMessage == null) return@LaunchedEffect
        snackbar.showSnackbar(storeMessage, withDismissAction = true, duration = SnackbarDuration.Indefinite)
        controller.onIntent(ShellIntent.DismissNotice(storeNotice.id))
    }

    // A layout came in through Android's share sheet: its preview is on the Layouts page. Setup is finished first.
    LaunchedEffect(container) {
        container.layoutSharing.arrived.collect { waiting ->
            if (waiting && (route == Route.Home || route is Route.Settings)) {
                route = Route.Settings(SettingsPage.LAYOUTS)
                container.layoutSharing.seen()
            }
        }
    }

    val launches = remember(context) {
        AppLaunchGuard(container.appInteraction, SystemClock::uptimeMillis) { pkg ->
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
                            is AppLaunchGuard.Outcome.Blocked -> o.message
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

/**
 * "Saved, but <app> did not appear", with `:core`'s reason and its two recovery actions: Retry (a new attempt of the
 * same content) and Restore (the screen as it was before the change). Stays until acted on or dismissed.
 */
@Composable
private fun PaneFailedBar(
    notice: Notice,
    onIntent: (dev.quantumbagel.autobahn.home.HomeIntent) -> Unit,
    modifier: Modifier
) {
    val recovery = notice.recovery ?: return
    val palette = dev.quantumbagel.autobahn.theme.LocalPalette.current
    androidx.compose.material3.Surface(
        modifier = modifier.padding(12.dp).widthIn(max = 640.dp).semantics { liveRegion = LiveRegionMode.Polite },
        color = palette.surfaceRaised.toColor(),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
        tonalElevation = 4.dp,
    ) {
        androidx.compose.foundation.layout.Column(Modifier.padding(16.dp)) {
            // Which pane, `:windows`' typed reason, then its own sentence.
            androidx.compose.material3.Text(
                stringResource(R.string.notice_pane_failed, notice.subject.orEmpty()),
                style = androidx.compose.material3.MaterialTheme.typography.titleMedium,
                color = palette.onSurface.toColor(),
            )
            recovery.failure?.let { f ->
                androidx.compose.material3.Text(
                    stringResource(paneFailureText(f)),
                    style = androidx.compose.material3.MaterialTheme.typography.bodyLarge,
                    color = palette.onSurface.toColor(),
                )
            }
            notice.detail?.let {
                androidx.compose.material3.Text(
                    it,
                    style = androidx.compose.material3.MaterialTheme.typography.bodyMedium,
                    color = palette.onSurfaceMuted.toColor(),
                )
            }
            androidx.compose.foundation.layout.Row(
                Modifier.fillMaxWidth().padding(top = 8.dp),
                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.End,
            ) {
                androidx.compose.material3.TextButton(
                    onClick = { onIntent(ShellIntent.DismissNotice(notice.id)) },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { androidx.compose.material3.Text(stringResource(R.string.action_dismiss)) }
                if (recovery.canRestore) {
                    androidx.compose.material3.TextButton(
                        onClick = { onIntent(AppPaneIntent.Restore(recovery.requestId)) },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { androidx.compose.material3.Text(stringResource(R.string.action_restore)) }
                }
                androidx.compose.material3.Button(
                    onClick = { onIntent(AppPaneIntent.Retry(recovery.requestId, recovery.pane)) },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { androidx.compose.material3.Text(stringResource(R.string.action_retry)) }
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
    val text = noticeText(notice)
    if (notice.tooSmallFor != null) {
        return stringResource(R.string.notice_with_detail, text, stringResource(R.string.notice_too_small_for, notice.tooSmallFor))
    }
    val warning = when {
        notice.tooSmallOn.isEmpty() -> return text
        notice.tooSmallOn.size > 1 -> R.string.notice_too_small_cars
        ArrangeTarget.WIDE_CAR in notice.tooSmallOn -> R.string.notice_too_small_wide
        else -> R.string.notice_too_small_compact
    }
    return stringResource(R.string.notice_with_detail, text, stringResource(warning))
}

@Composable
private fun noticeText(notice: Notice): String {
    val detail = notice.detail?.takeIf { it.isNotBlank() }
    val subject = notice.subject.orEmpty()
    return when (notice.kind) {
        NoticeKind.REJECTED_FIT -> detail
            ?: if (notice.subject != null) stringResource(R.string.notice_fit_on, subject)
            else stringResource(R.string.notice_fit)

        NoticeKind.REJECTED_DRIVING -> detail ?: stringResource(R.string.notice_driving)
        NoticeKind.REJECTED_CAPABILITY -> detail ?: stringResource(R.string.notice_capability)
        NoticeKind.REJECTED_REQUEST -> detail ?: stringResource(R.string.notice_request)
        NoticeKind.REJECTED_REVISION -> stringResource(R.string.notice_revision)
        NoticeKind.SAVE_FAILED -> detail ?: stringResource(R.string.notice_save_failed)
        // `:vehicle`'s own sentence says what to do: "Park to edit your layout."
        NoticeKind.EDITING_BLOCKED, NoticeKind.LAUNCH_BLOCKED, NoticeKind.MESSAGE -> detail.orEmpty()
        NoticeKind.CHANGED -> stringResource(R.string.notice_changed)
        NoticeKind.SAVED -> stringResource(R.string.notice_saved)
        NoticeKind.SAVED_AS -> stringResource(R.string.notice_saved_as, subject)
        NoticeKind.SWITCHED -> when (val left = notice.left) {
            null -> stringResource(R.string.notice_switched, subject)
            "" -> stringResource(R.string.notice_switched_unsaved, subject)
            else -> stringResource(R.string.notice_switched_changed, subject, left)
        }

        NoticeKind.SWITCH_REFUSED -> stringResource(R.string.notice_switch_refused, subject, detail.orEmpty())
        NoticeKind.UPDATED -> stringResource(R.string.notice_updated, subject)
        NoticeKind.REVERTED -> stringResource(R.string.notice_reverted, subject)
        NoticeKind.RESET -> stringResource(R.string.notice_reset)
        NoticeKind.RENAMED -> stringResource(R.string.notice_renamed, subject)
        NoticeKind.DELETED -> stringResource(R.string.notice_deleted, subject)
        NoticeKind.UNDONE -> stringResource(R.string.notice_undone)
        NoticeKind.RESTORED -> stringResource(R.string.notice_restored)
        NoticeKind.PANE_FAILED -> stringResource(R.string.notice_pane_failed, subject)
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
    val light = ThemeResolver.lightBackground(palette)
    androidx.compose.runtime.SideEffect {
        var c = view.context
        while (c is android.content.ContextWrapper && c !is android.app.Activity) c = c.baseContext
        val window = (c as? android.app.Activity)?.window ?: return@SideEffect
        androidx.core.view.WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = light
            isAppearanceLightNavigationBars = light
        }
    }
}
