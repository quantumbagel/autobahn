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
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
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
import dev.quantumbagel.autobahn.display.AppProfileSettings
import dev.quantumbagel.autobahn.day.DayPage
import dev.quantumbagel.autobahn.home.HomeIntent
import dev.quantumbagel.autobahn.home.HomeUiState
import dev.quantumbagel.autobahn.media.MusicSettings
import dev.quantumbagel.autobahn.onboarding.SetupDevice
import dev.quantumbagel.autobahn.onboarding.SetupPage
import dev.quantumbagel.autobahn.places.ParkingSettings
import dev.quantumbagel.autobahn.prefs.SettingsPage
import dev.quantumbagel.autobahn.prefs.SettingsSection
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.Palette
import dev.quantumbagel.autobahn.theme.toColor
import dev.quantumbagel.autobahn.ui.Body
import dev.quantumbagel.autobahn.ui.CarScreenContent
import dev.quantumbagel.autobahn.ui.IconAction
import dev.quantumbagel.autobahn.ui.LocalPageBesideList
import dev.quantumbagel.autobahn.ui.Page
import dev.quantumbagel.autobahn.ui.PlainPage
import dev.quantumbagel.autobahn.ui.SectionTitle
import dev.quantumbagel.autobahn.ui.keyboardInsets
import dev.quantumbagel.autobahn.ui.surfaceStill
import dev.quantumbagel.autobahn.windows.ModeLabel
import dev.quantumbagel.autobahn.windows.ModeState
import dev.quantumbagel.autobahn.windows.label
import dev.quantumbagel.autobahn.windows.ui.TurnOnAppWindowsPage

/**
 * In a window at least [SETTINGS_TWO_PANE_FROM] wide the list stays on the left with the current page’s
 * destination selected, and the page is on the right; otherwise the list and the page take turns.
 *
 * [onBack] is Back from the page shown (the activity's navigator decides where that goes), [onOpen] opens a page and
 * [onExit] leaves settings from the list column's own back arrow.
 */
@Composable
fun SettingsScreen(
    page: SettingsPage?,
    ui: HomeUiState,
    container: AppContainer,
    palette: Palette,
    onOpen: (SettingsPage) -> Unit,
    onBack: () -> Unit,
    onExit: () -> Unit,
    /** The first-launch steps again; they come back to the Setup page. */
    onRunSetup: () -> Unit = {},
    /** To Home with Talk open and this in its text field; null where Home isn't what comes next. */
    onTalk: ((String) -> Unit)? = null,
) {
    val twoPane = settingsTwoPane()
    val safe = WindowInsets.systemBars.union(WindowInsets.displayCutout).union(keyboardInsets())
    // Beside the list the first destination is shown at the list level, so the right side is never empty.
    val shown = page ?: SettingsPage.destinations.first().takeIf { twoPane }
    // The package travels between two separately saved panes. Forget it when leaving App profiles.
    var profilePackage by rememberSaveable(shown?.isAppProfilePage == true) { mutableStateOf<String?>(null) }
    var license by rememberSaveable { mutableStateOf<String?>(null) }
    val sides = if (twoPane) WindowInsetsSides.End + WindowInsetsSides.Vertical
    else WindowInsetsSides.Horizontal + WindowInsetsSides.Vertical
    Box(Modifier.fillMaxSize().background(palette.surface.toColor())) {
        Row(Modifier.fillMaxSize()) {
            if (twoPane && shown != null) DestinationColumn(shown.destination, onOpen, onExit)
            SettingsPane(
                shown, twoPane, surfaceStill(),
                Modifier.weight(1f).fillMaxHeight().windowInsetsPadding(safe.only(sides)),
            ) {
                if (shown == null) {
                    DestinationList(onOpen, onBack)
                } else {
                    // A top-level page is the list level beside the list, so only a sub-page has a back arrow there.
                    CompositionLocalProvider(LocalPageBesideList provides twoPane) {
                        PageFor(
                            shown, ui, container, palette, onOpen,
                            if (!twoPane || shown.parent != null) onBack else null,
                            onRunSetup, profilePackage,
                            onEditProfile = { packageName ->
                                profilePackage = packageName
                                onOpen(SettingsPage.APP_PROFILE_EDITOR)
                            },
                            license = license,
                            onLicense = { name ->
                                license = name
                                onOpen(SettingsPage.LICENSE)
                            },
                            onHome = onExit,
                            onTalk = onTalk,
                        )
                    }
                }
            }
        }
    }
}

/** The title of each settings page and group, and the icon of each row of the list. */
internal object SettingsLabels {
    @StringRes
    fun section(section: SettingsSection): Int? = when (section) {
        SettingsSection.SETUP -> null
        SettingsSection.DASHBOARD -> R.string.settings_section_dashboard
        SettingsSection.CAR -> R.string.settings_section_car
        SettingsSection.SYSTEM -> R.string.settings_section_system
    }

    @StringRes
    fun title(page: SettingsPage): Int = when (page) {
        SettingsPage.SETUP -> R.string.settings_setup
        SettingsPage.APPEARANCE -> R.string.settings_appearance
        SettingsPage.DASHBOARD -> R.string.settings_page_dashboard
        SettingsPage.RAIL_POSITION -> R.string.display_dock
        SettingsPage.LAYOUTS -> R.string.dashboard_layouts
        SettingsPage.APPS -> R.string.settings_page_apps
        SettingsPage.APP_WINDOWS -> R.string.settings_app_windows
        SettingsPage.APP_PROFILES -> R.string.display_app_profiles
        SettingsPage.APP_PROFILE_EDITOR -> R.string.app_profile_editor
        SettingsPage.CAR_SCREEN -> R.string.settings_page_car
        SettingsPage.ASSISTANT -> R.string.settings_assistant
        SettingsPage.DAY -> R.string.day_title
        SettingsPage.NOTIFICATIONS -> R.string.settings_page_notifications
        SettingsPage.AUTOMATIONS -> R.string.settings_automations
        SettingsPage.AUTOMATION_EDITOR -> R.string.automation_editor_title
        SettingsPage.PRIVACY -> R.string.settings_page_privacy
        SettingsPage.BACKUP -> R.string.settings_page_backup
        SettingsPage.HEALTH -> R.string.settings_health
        SettingsPage.PREVIEW -> R.string.settings_preview
        SettingsPage.DEVELOPER -> R.string.settings_developer
        SettingsPage.ABOUT -> R.string.settings_about
        SettingsPage.LICENSES, SettingsPage.LICENSE -> R.string.settings_licenses
    }

    /** The list row's icon; null for a sub-page, which has no row in the list. */
    @DrawableRes
    fun icon(page: SettingsPage): Int? = when (page) {
        SettingsPage.SETUP -> R.drawable.ic_settings
        SettingsPage.APPEARANCE -> R.drawable.ic_appearance
        SettingsPage.DASHBOARD -> R.drawable.ic_layout
        SettingsPage.APPS -> R.drawable.ic_window
        SettingsPage.CAR_SCREEN -> R.drawable.ic_car
        SettingsPage.ASSISTANT -> R.drawable.ic_mic
        SettingsPage.DAY -> R.drawable.ic_clock
        SettingsPage.NOTIFICATIONS -> R.drawable.ic_alerts
        SettingsPage.AUTOMATIONS -> R.drawable.ic_bolt
        SettingsPage.PRIVACY -> R.drawable.ic_shield
        SettingsPage.BACKUP -> R.drawable.ic_backup
        SettingsPage.HEALTH -> R.drawable.ic_health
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

/** The one-column list: each part under its title. */
@Composable
private fun DestinationList(onOpen: (SettingsPage) -> Unit, onBack: () -> Unit) {
    Page(stringResource(R.string.settings_title), onBack) {
        SettingsSection.entries.forEach { section ->
            SettingsLabels.section(section)?.let { SectionTitle(stringResource(it)) }
            SettingsGroup {
                section.pages.forEach { d ->
                    SettingRow(stringResource(SettingsLabels.title(d)), SettingsLabels.icon(d)) { onOpen(d) }
                }
            }
        }
    }
}

/**
 * The list column of the two-column settings, a tone above the page: its own title with Back to Home, and the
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
        Modifier.fillMaxHeight().background(palette.surfaceRaised.toColor()).windowInsetsPadding(insets)
            .width(SETTINGS_LIST_WIDTH),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = Dash.space2, vertical = Dash.space1),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconAction(R.drawable.ic_back, stringResource(R.string.action_back), onClick = onExit)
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
            SettingsSection.entries.forEach { section ->
                SettingsLabels.section(section)?.let { title ->
                    Box(Modifier.padding(horizontal = Dash.space2)) { SectionTitle(stringResource(title)) }
                }
                section.pages.forEach { d ->
                    SideRow(
                        title = stringResource(SettingsLabels.title(d)),
                        icon = SettingsLabels.icon(d),
                        selected = d == selected,
                    ) { onOpen(d) }
                }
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
    Row(
        Modifier
            .fillMaxWidth()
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
    palette: Palette,
    onOpen: (SettingsPage) -> Unit,
    onBack: (() -> Unit)?,
    onRunSetup: () -> Unit,
    profilePackage: String?,
    onEditProfile: (String) -> Unit,
    license: String?,
    onLicense: (String) -> Unit,
    onHome: () -> Unit,
    onTalk: ((String) -> Unit)?,
) {
    val onIntent: (HomeIntent) -> Unit = { container.controller.onIntent(it) }
    val title = stringResource(SettingsLabels.title(page))
    val scrolling: @Composable (@Composable ColumnScope.() -> Unit) -> Unit =
        { content -> Page(title, onBack, content) }
    if (container.safeStart && SafeStart.leavesOut(page)) return scrolling { SafeStartPage(container::startNormally) }
    when (page) {
        SettingsPage.SETUP -> scrolling { SetupPage(container, onOpen, onRunSetup) }
        SettingsPage.APPEARANCE -> scrolling { AppearancePage(ui, container, onIntent) }
        SettingsPage.DASHBOARD -> scrolling { DashboardPage(ui, container, onOpen) }
        SettingsPage.RAIL_POSITION -> scrolling { RailPositionPage(ui, container, onIntent) }
        SettingsPage.LAYOUTS -> scrolling { LayoutsPage(ui, container, !ui.drive.homeRestricted, ui.drive.summary.takeIf { ui.drive.homeRestricted }, onHome, onIntent) }

        SettingsPage.BACKUP -> scrolling { BackupPage(container, ui) }
        SettingsPage.APPS -> scrolling { AppsPage(container, restricted = ui.drive.homeRestricted, onOpen) }

        SettingsPage.APP_PROFILES, SettingsPage.APP_PROFILE_EDITOR -> when {
            ui.drive.homeRestricted -> LaunchedEffect(Unit) { onOpen(SettingsPage.APPS) }
            page == SettingsPage.APP_PROFILE_EDITOR && profilePackage == null ->
                LaunchedEffect(Unit) { onOpen(SettingsPage.APP_PROFILES) }
            else -> AppProfileSettings(
                container.apps, container.images, title,
                editing = profilePackage.takeIf { page == SettingsPage.APP_PROFILE_EDITOR },
                onEdit = onEditProfile, onBack = checkNotNull(onBack),
            )
        }

        SettingsPage.NOTIFICATIONS -> scrolling {
            BannerSettings(onOpenApps = { onOpen(SettingsPage.APP_PROFILES) })
        }

        // `:windows`' own page: what the mode does, live state, the command for this install, how to turn it off.
        SettingsPage.APP_WINDOWS -> PlainPage(title, onBack) {
            val mode by container.windows.mode.collectAsState()
            val guide = remember { container.windows.guide }
            TurnOnAppWindowsPage(
                guide, mode, onTurnOff = container.windowTurnOn::turnOff, shizuku = container.windowTurnOn.shizuku,
                onAsked = container.windowTurnOn::asked,
            )
        }

        SettingsPage.CAR_SCREEN -> scrolling {
            CarScreenContent(container, ui, palette) { onOpen(SettingsPage.APP_WINDOWS) }
            MusicSettings(container.musicPreferences)
            val context = LocalContext.current
            ParkingSettings(container.parking, container.locationAccess) { SetupDevice(context).appInfo() }
        }

        // The library's own screen, with its own pages and Back; it reads the app's MaterialTheme.
        SettingsPage.ASSISTANT -> {
            val state by container.assistant.runtime.settings.collectAsState()
            AssistantSettingsScreen(
                state, container.assistant.runtime::onSettingsIntent, onBack,
                besideList = LocalPageBesideList.current, onTry = onTalk,
            )
        }

        SettingsPage.DAY -> scrolling { DayPage(container.day) }
        SettingsPage.AUTOMATIONS -> scrolling { AutomationsPage(container) { onOpen(SettingsPage.AUTOMATION_EDITOR) } }
        SettingsPage.AUTOMATION_EDITOR -> scrolling {
            AutomationEditorPage(container, ui.namedScreens) { onOpen(SettingsPage.AUTOMATIONS) }
        }

        SettingsPage.PRIVACY -> scrolling { PrivacyPage(container.developer != null) }
        SettingsPage.HEALTH -> scrolling { HealthPage(container, onOpen) }
        SettingsPage.PREVIEW -> scrolling { PreviewPage(ui, container, palette) }
        SettingsPage.DEVELOPER -> scrolling {
            container.developer?.SettingsPage() ?: Body(stringResource(R.string.developer_absent), muted = true)
        }

        SettingsPage.ABOUT -> scrolling { AboutPage(onLicenses = { onOpen(SettingsPage.LICENSES) }) }
        SettingsPage.LICENSES -> scrolling { LicensesPage(onLicense) }
        SettingsPage.LICENSE ->
            if (license == null) LaunchedEffect(Unit) { onOpen(SettingsPage.LICENSES) } else LicensePage(license, onBack)
    }
}
