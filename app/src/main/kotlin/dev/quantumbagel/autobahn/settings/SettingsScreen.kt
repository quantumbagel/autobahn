// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.settings

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.app.SafeStart
import dev.quantumbagel.autobahn.app.SafeStartPage
import dev.quantumbagel.autobahn.assistant.android.settings.AssistantSettingsScreen
import dev.quantumbagel.autobahn.car.wireless.WirelessProjection
import dev.quantumbagel.autobahn.home.HomeIntent
import dev.quantumbagel.autobahn.home.HomeUiState
import dev.quantumbagel.autobahn.onboarding.SetupPage
import dev.quantumbagel.autobahn.prefs.Route
import dev.quantumbagel.autobahn.prefs.SettingsPage
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.Palette
import dev.quantumbagel.autobahn.theme.toColor
import dev.quantumbagel.autobahn.ui.CarLink
import dev.quantumbagel.autobahn.ui.CarScreenContent
import dev.quantumbagel.autobahn.ui.HelperRoadStop
import dev.quantumbagel.autobahn.ui.IconAction
import dev.quantumbagel.autobahn.ui.LocalPageBackLabel
import dev.quantumbagel.autobahn.ui.LocalPageBesideList
import dev.quantumbagel.autobahn.ui.Page
import dev.quantumbagel.autobahn.ui.PlainPage
import dev.quantumbagel.autobahn.ui.edged
import dev.quantumbagel.autobahn.ui.keyboardInsets
import dev.quantumbagel.autobahn.ui.linkLook
import dev.quantumbagel.autobahn.ui.surfaceStill
import dev.quantumbagel.autobahn.vehicle.automation.ApprovalState
import dev.quantumbagel.autobahn.windows.ModeLabel
import dev.quantumbagel.autobahn.windows.ModeState
import dev.quantumbagel.autobahn.windows.label
import dev.quantumbagel.autobahn.windows.ui.TurnOnAppWindowsPage

/**
 * In a window at least [SETTINGS_TWO_PANE_FROM] wide the list stays on the left with the current page’s
 * destination selected, and the page is on the right; otherwise the list and the page take turns.
 *
 * [onBack] is Back from the page shown (the activity's navigator decides where that goes), [onNavigate] opens a page and
 * [onExit] closes Settings from the list column.
 */
@Composable
fun SettingsScreen(
    route: Route.Settings,
    ui: HomeUiState,
    container: AppContainer,
    palette: Palette,
    onNavigate: (Route.Settings) -> Unit,
    onBack: () -> Unit,
    onExit: () -> Unit,
    /** To Home with Talk open and this in its text field; null where Home isn't what comes next. */
    onTalk: ((String) -> Unit)? = null,
) {
    val twoPane = settingsTwoPane()
    val safe = WindowInsets.systemBars.union(WindowInsets.displayCutout).union(keyboardInsets())
    // Beside the list the first destination is shown at the list level, so the right side is never empty.
    val shown = route.page ?: SettingsPage.destinations.first().takeIf { twoPane }
    // A sidebar selection starts a new journey. A link on the visible page should take us back there.
    val select: (SettingsPage) -> Unit = { onNavigate(Route.Settings(it)) }
    val onOpen: (SettingsPage) -> Unit = { onNavigate(route.copy(page = shown).open(it)) }
    val visitingApps = shown?.destination == SettingsPage.APPS || SettingsPage.APP in route.history
    var appPackage by rememberSaveable(visitingApps) { mutableStateOf<String?>(null) }
    var license by rememberSaveable { mutableStateOf<String?>(null) }
    val sides = if (twoPane) WindowInsetsSides.End + WindowInsetsSides.Vertical
    else WindowInsetsSides.Horizontal + WindowInsetsSides.Vertical
    Box(Modifier.fillMaxSize().background(palette.background.toColor())) {
        Row(Modifier.fillMaxSize()) {
            if (twoPane && shown != null) DestinationColumn(shown.destination, select, onExit)
            SettingsPane(
                shown, route.history, twoPane, surfaceStill(),
                Modifier.weight(1f).fillMaxHeight().windowInsetsPadding(safe.only(sides)),
            ) {
                if (shown == null) {
                    DestinationList(ui, container, select, onBack)
                } else {
                    val backTo = route.history.lastOrNull() ?: shown.parent
                    val label = backTo?.let { stringResource(R.string.settings_back_to, stringResource(SettingsLabels.title(it))) }
                    CompositionLocalProvider(LocalPageBesideList provides twoPane, LocalPageBackLabel provides label) {
                        PageFor(
                            shown, ui, container, onOpen,
                            if (!twoPane || shown.parent != null || route.history.isNotEmpty()) onBack else null,
                            appPackage,
                            onApp = { packageName ->
                                appPackage = packageName
                                onOpen(SettingsPage.APP)
                            },
                            license = license,
                            onLicense = { name ->
                                license = name
                                onOpen(SettingsPage.LICENSE)
                            },
                            onTalk = onTalk,
                        )
                    }
                }
            }
        }
    }
}

/** The title of each settings page, and the icon of each row of the list. */
internal object SettingsLabels {
    @StringRes
    fun title(page: SettingsPage): Int = when (page) {
        SettingsPage.SETUP -> R.string.settings_setup
        SettingsPage.DISPLAY -> R.string.settings_page_display
        SettingsPage.APPS -> R.string.settings_page_apps
        SettingsPage.APP_WINDOWS -> R.string.settings_app_windows
        SettingsPage.APP -> R.string.app_title
        SettingsPage.CAR_SCREEN -> R.string.settings_page_car
        SettingsPage.ASSISTANT -> R.string.settings_assistant
        SettingsPage.AUTOMATIONS -> R.string.settings_automations
        SettingsPage.AUTOMATION_EDITOR -> R.string.automation_editor_title
        SettingsPage.ABOUT -> R.string.settings_about
        SettingsPage.PRIVACY -> R.string.privacy_title
        SettingsPage.REPORT -> R.string.report_title
        SettingsPage.DEVELOPER -> R.string.settings_developer
        SettingsPage.LICENSES, SettingsPage.LICENSE -> R.string.settings_licenses
    }

    /** The list row's icon; null for a sub-page, which has no row in the list. */
    @DrawableRes
    fun icon(page: SettingsPage): Int? = when (page) {
        SettingsPage.SETUP -> R.drawable.ic_settings
        SettingsPage.DISPLAY -> R.drawable.ic_appearance
        SettingsPage.APPS -> R.drawable.ic_window
        SettingsPage.CAR_SCREEN -> R.drawable.ic_car
        SettingsPage.ASSISTANT -> R.drawable.ic_mic
        SettingsPage.AUTOMATIONS -> R.drawable.ic_bolt
        SettingsPage.ABOUT -> R.drawable.ic_info
        else -> null
    }

    /** App windows' state in a word. */
    @StringRes
    fun appWindowsState(mode: ModeState): Int = when (mode.label()) {
        ModeLabel.OFF -> R.string.apps_state_off
        ModeLabel.CONNECTING -> R.string.apps_state_connecting
        ModeLabel.ON -> R.string.apps_state_on
        ModeLabel.NEEDS_RESTART -> R.string.apps_state_needs_restart
        ModeLabel.UNSUPPORTED -> R.string.apps_state_unsupported
    }
}

/** Summaries here must be safe to read even if the assistant caused the previous crash. */
@Composable
private fun DestinationList(ui: HomeUiState, container: AppContainer, onOpen: (SettingsPage) -> Unit, onBack: () -> Unit) {
    Page(stringResource(R.string.settings_title), onBack, drawing = { Wordmark() }) {
        if (container.safeStart) SettingsGroup {
            SettingRow(stringResource(R.string.report_title)) { container.phonePages.open(SettingsPage.REPORT) }
        }
        CarRow(container) { onOpen(SettingsPage.CAR_SCREEN) }
        @Composable
        fun row(page: SettingsPage, value: String?) =
            SettingRow(stringResource(SettingsLabels.title(page)), icon = SettingsLabels.icon(page), value = value) { onOpen(page) }
        SettingsGroup(inset = ICON_ROWS) {
            for (page in SettingsPage.destinations) when (page) {
                SettingsPage.CAR_SCREEN -> Unit
                SettingsPage.SETUP -> row(page, if (container.safeStart) null else stringResource(R.string.setup_all_ready))
                SettingsPage.DISPLAY -> row(page, ui.document?.let { stringResource(themeLabel(it.theme.mode)) })
                SettingsPage.ASSISTANT -> {
                    val enabled = !container.safeStart && container.assistant.enabled.collectAsState().value
                    row(page, stringResource(if (enabled) R.string.apps_state_on else R.string.apps_state_off))
                }
                SettingsPage.AUTOMATIONS -> {
                    val approved = if (container.safeStart) 0 else container.assistant.automations.collectAsState().value.rules.count { it.state == ApprovalState.APPROVED }
                    row(page, approved.takeIf { it > 0 }?.let { stringResource(R.string.automations_on, it) })
                }
                else -> row(page, null)
            }
        }
    }
}

/** The car and its connection, as on the page it opens. */
@Composable
private fun CarRow(container: AppContainer, onOpen: () -> Unit) {
    val source by container.carSources.collectAsState()
    val projection by source.state.collectAsState()
    val wireless by WirelessProjection.state.collectAsState()
    val certificate by container.certificate.collectAsState()
    val link = linkLook(projection, wireless, certificate)
    val palette = LocalPalette.current
    Column(
        Modifier.fillMaxWidth().clip(Dash.group).background(palette.surface.toColor()).edged(Dash.group)
            .clickable(role = Role.Button, onClick = onOpen).padding(Dash.space4),
        Arrangement.spacedBy(Dash.space3), Alignment.CenterHorizontally,
    ) {
        CarLink(link.done, link.there, Modifier.padding(top = Dash.space1), broken = link.broken != null)
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(stringResource(SettingsLabels.title(SettingsPage.CAR_SCREEN)), color = palette.onSurface.toColor(), style = MaterialTheme.typography.titleLarge)
            Text(
                stringResource(if (link.done >= 1f) R.string.car_connected_now else if (link.done > 0f && link.broken == null) R.string.car_phase_connecting else R.string.car_phase_idle),
                color = palette.onSurfaceMuted.toColor(), style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

/** The name as it is on the sign, in the page's own ink. */
@Composable
internal fun Wordmark() {
    val size = Modifier.height(30.dp).aspectRatio(6f)
    Box {
        Icon(painterResource(R.drawable.wordmark_ink), contentDescription = null, size, LocalPalette.current.onSurface.toColor())
        Icon(painterResource(R.drawable.wordmark_road), contentDescription = null, size, Color.Unspecified)
    }
}

/**
 * The list column of the two-column settings, a tone above the page: its own title with Close Settings, and the
 * destinations, the selected one in the page's tone with its icon in the accent. It scrolls by itself on a short
 * screen and keeps its place while pages change.
 */
@Composable
private fun DestinationColumn(
    selected: SettingsPage,
    onOpen: (SettingsPage) -> Unit,
    onExit: () -> Unit,
) {
    val palette = LocalPalette.current
    // The tone reaches the edges of the window; only what is on it keeps clear of the system bars.
    val insets = WindowInsets.systemBars.union(WindowInsets.displayCutout).union(keyboardInsets())
        .only(WindowInsetsSides.Start + WindowInsetsSides.Vertical)
    Column(
        Modifier.fillMaxHeight().background(palette.background.toColor()).windowInsetsPadding(insets)
            .width(SETTINGS_LIST_WIDTH),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = Dash.space2, vertical = Dash.space1),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconAction(R.drawable.ic_close, stringResource(R.string.settings_close), onClick = onExit)
            Spacer(Modifier.width(Dash.space1))
            Text(
                stringResource(R.string.settings_title),
                style = MaterialTheme.typography.headlineSmall,
                color = palette.onSurface.toColor(),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(vertical = Dash.space3).semantics { heading() },
            )
        }
        Column(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Dash.space3, vertical = Dash.space2),
            verticalArrangement = Arrangement.spacedBy(Dash.space1),
        ) {
            SettingsPage.destinations.forEach { d ->
                SideRow(
                    title = stringResource(SettingsLabels.title(d)),
                    icon = SettingsLabels.icon(d),
                    selected = d == selected,
                ) { onOpen(d) }
            }
            Spacer(Modifier.size(Dash.space4))
        }
    }
}

@Composable
private fun SideRow(
    title: String,
    @DrawableRes icon: Int?,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalPalette.current
    // The page may have been opened from somewhere else, and on a low screen its row may be further down.
    val place = remember { BringIntoViewRequester() }
    if (selected) LaunchedEffect(Unit) {
        withFrameNanos {}
        place.bringIntoView()
    }
    Row(
        Modifier
            .fillMaxWidth()
            .bringIntoViewRequester(place)
            .clip(Dash.control)
            .background(if (selected) palette.surface.toColor() else Color.Transparent)
            .clickable(role = Role.Tab, onClick = onClick)
            .semantics { this.selected = selected }
            .heightIn(min = Dash.TARGET)
            .padding(horizontal = Dash.space3, vertical = Dash.space2),
        horizontalArrangement = Arrangement.spacedBy(Dash.space3),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(
                painterResource(icon), contentDescription = null,
                tint = (if (selected) palette.accent else palette.onSurface).toColor(),
                modifier = Modifier.size(24.dp),
            )
        }
        Text(
            title, Modifier.weight(1f),
            style = MaterialTheme.typography.titleMedium, color = palette.onSurface.toColor(),
        )
        if (selected) Icon(
            painterResource(R.drawable.ic_check), contentDescription = null,
            tint = palette.accent.toColor(), modifier = Modifier.size(20.dp),
        )
    }
}

/**
 * One page with its title bar. [onBack] is the title bar's back arrow (null: none). The assistant's own
 * settings draw their own title bar and take the same arrow.
 */
@Composable
private fun PageFor(
    page: SettingsPage,
    ui: HomeUiState,
    container: AppContainer,
    onOpen: (SettingsPage) -> Unit,
    onBack: (() -> Unit)?,
    appPackage: String?,
    onApp: (String) -> Unit,
    license: String?,
    onLicense: (String) -> Unit,
    onTalk: ((String) -> Unit)?,
) {
    val onIntent: (HomeIntent) -> Unit = { container.controller.onIntent(it) }
    val title = stringResource(SettingsLabels.title(page))
    val scrolling: @Composable (@Composable ColumnScope.() -> Unit) -> Unit =
        { content -> Page(title, onBack, content = content) }
    if (container.safeStart && SafeStart.leavesOut(page)) return scrolling { SafeStartPage(container::startNormally, { onOpen(SettingsPage.REPORT) }) }
    when (page) {
        SettingsPage.SETUP -> scrolling {
            SetupPage(container, onOpen)
        }

        SettingsPage.DISPLAY -> scrolling { DisplayPage(ui, container, onIntent) }

        SettingsPage.APPS -> AppsPage(container, title, onApp, onBack)
        SettingsPage.APP ->
            if (appPackage == null) LaunchedEffect(Unit) { onOpen(SettingsPage.APPS) }
            else AppPage(container, title, appPackage, onOpen, checkNotNull(onBack))

        // `:windows`' own page: what the mode does, live state, the command for this install, how to turn it off.
        SettingsPage.APP_WINDOWS -> PlainPage(title, onBack) {
            val mode by container.windows.mode.collectAsState()
            val guide = remember { container.windows.guide }
            TurnOnAppWindowsPage(
                guide, mode, onTurnOff = container.windowTurnOn::turnOff, shizuku = container.windowTurnOn.shizuku,
                stop = { stop, content -> HelperRoadStop(stop, content) }, onAsked = container.windowTurnOn::asked,
            )
        }

        SettingsPage.CAR_SCREEN -> scrolling {
            CarScreenContent(container, onReport = { onOpen(SettingsPage.REPORT) }) { onOpen(SettingsPage.APP_WINDOWS) }
        }

        // The library's own screen, with its own pages and Back; it reads the app's MaterialTheme.
        SettingsPage.ASSISTANT -> {
            val state by container.assistant.runtime.settings.collectAsState()
            AssistantSettingsScreen(
                state, container.assistant.runtime::onSettingsIntent, onBack,
                besideList = LocalPageBesideList.current, onTry = onTalk,
            )
        }

        SettingsPage.AUTOMATIONS -> scrolling { AutomationsPage(container) { onOpen(SettingsPage.AUTOMATION_EDITOR) } }
        SettingsPage.AUTOMATION_EDITOR -> scrolling {
            AutomationEditorPage(container) { onOpen(SettingsPage.AUTOMATIONS) }
        }

        SettingsPage.DEVELOPER -> scrolling {
            container.developer?.SettingsPage() ?: Note(stringResource(R.string.developer_absent))
        }

        SettingsPage.ABOUT -> scrolling { AboutPage(container.developer != null, onOpen) }
        SettingsPage.PRIVACY -> scrolling { PrivacyPage { onOpen(SettingsPage.APPS) } }
        SettingsPage.REPORT -> PlainPage(title, onBack) { ReportPage(container) }
        SettingsPage.LICENSES -> scrolling { LicensesPage(onLicense) }
        SettingsPage.LICENSE ->
            if (license == null) LaunchedEffect(Unit) { onOpen(SettingsPage.LICENSES) } else LicensePage(license, onBack)
    }
}
