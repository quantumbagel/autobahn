// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.stringResource
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.screen.DisplayShape
import dev.quantumbagel.autobahn.core.screen.ScreenNames
import dev.quantumbagel.autobahn.core.screen.formatDp
import dev.quantumbagel.autobahn.display.CarDisplays
import dev.quantumbagel.autobahn.display.ChromeSettings
import dev.quantumbagel.autobahn.display.DisplayPreferences
import dev.quantumbagel.autobahn.display.KeepScreenOnSetting
import dev.quantumbagel.autobahn.display.KnownCarDisplay
import dev.quantumbagel.autobahn.display.UnitChoice
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.home.CarScreenIntent
import dev.quantumbagel.autobahn.home.HomeIntent
import dev.quantumbagel.autobahn.home.HomeUiState
import dev.quantumbagel.autobahn.mounted.MountedSection
import dev.quantumbagel.autobahn.prefs.SettingsPage
import dev.quantumbagel.autobahn.prefs.StartChoice
import dev.quantumbagel.autobahn.profiles.LayoutFileCodec
import dev.quantumbagel.autobahn.profiles.LayoutSharing
import dev.quantumbagel.autobahn.profiles.ProfileFiles
import dev.quantumbagel.autobahn.profiles.SharedStage
import dev.quantumbagel.autobahn.render.DashboardState
import dev.quantumbagel.autobahn.render.DashboardSurface
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.Palette
import dev.quantumbagel.autobahn.theme.toColor
import dev.quantumbagel.autobahn.ui.Body
import dev.quantumbagel.autobahn.ui.IconAction
import dev.quantumbagel.autobahn.ui.LayoutPreview
import dev.quantumbagel.autobahn.ui.ListRow
import dev.quantumbagel.autobahn.ui.PrimaryButton
import dev.quantumbagel.autobahn.ui.SecondaryButton
import dev.quantumbagel.autobahn.ui.SectionTitle
import dev.quantumbagel.autobahn.ui.SheetEnvironment
import dev.quantumbagel.autobahn.vehicle.signals.UnitSystem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The layouts, the rail and the units, then what is about this device and not the dashboard: each of those is one row with
 * its present value, and opens in place.
 */
@Composable
internal fun DashboardPage(ui: HomeUiState, container: AppContainer, onOpen: (SettingsPage) -> Unit) {
    val context = LocalContext.current
    val display = remember(context) { DisplayPreferences.get(context) }
    val chrome by display.chrome.collectAsState()
    var choice by remember { mutableStateOf(container.prefs.startChoice) }
    fun use(on: StartChoice) {
        container.prefs.startChoice = on
        choice = on
    }
    SettingsGroup {
        SettingRow(
            stringResource(R.string.dashboard_layouts),
            value = ui.changedLayout?.let { stringResource(R.string.layout_changed, it) }
                ?: savedLayoutName(ui.document?.activeScreen, ui.namedScreens),
        ) { onOpen(SettingsPage.LAYOUTS) }
        ui.document?.let { doc ->
            SettingRow(
                stringResource(R.string.settings_rail_position),
                value = stringResource(railPositionLabel(doc.rail.position)),
            ) { onOpen(SettingsPage.RAIL_POSITION) }
        }
        SwitchRow(
            stringResource(R.string.settings_rail_hide), chrome.autoHideRail,
            detail = stringResource(R.string.settings_rail_hide_detail),
        ) { hide ->
            display.updateChrome { it.copy(autoHideRail = hide) }
        }
    }
    UnitSettings(display)
    // A safe start leaves saved layouts alone, so it cannot remove a car's either.
    if (!container.safeStart) {
        val onCar by container.controller.carState.collectAsState()
        KnownCars(container.carDisplays, connected = onCar.carKey) {
            container.controller.onIntent(CarScreenIntent.Forget(it))
        }
    }

    SectionTitle(stringResource(R.string.start_device))
    FoldGroup(
        stringResource(R.string.dashboard_use_on), Modifier.selectableGroup(),
        value = choice?.let {
            stringResource(if (it == StartChoice.CAR_SCREEN) R.string.start_car else R.string.start_device)
        },
    ) {
        ChoiceRow(
            stringResource(R.string.start_device),
            selected = choice == StartChoice.THIS_DEVICE,
            detail = stringResource(R.string.start_device_note),
        ) { use(StartChoice.THIS_DEVICE) }
        ChoiceRow(
            stringResource(R.string.start_car),
            selected = choice == StartChoice.CAR_SCREEN,
        ) { use(StartChoice.CAR_SCREEN) }
    }

    KeepScreenOnSetting(display, usedOn = choice)
    MountedSection(container.homeApp, container.openOnPower)

    FoldGroup(stringResource(R.string.display_home_bars), value = stringResource(barsLabel(chrome))) {
        SwitchRow(stringResource(R.string.display_hide_status), chrome.hideStatus) { hide ->
            display.updateChrome { it.copy(hideStatus = hide) }
        }
        SwitchRow(
            stringResource(R.string.display_hide_navigation), chrome.hideNavigation,
            detail = stringResource(R.string.display_home_swipe),
        ) { hide ->
            display.updateChrome { it.copy(hideNavigation = hide) }
        }
    }
}

/** What Home does with Android's two bars, in a word. */
@StringRes
internal fun barsLabel(chrome: ChromeSettings): Int = when {
    chrome.hideStatus && chrome.hideNavigation -> R.string.display_bars_hidden
    chrome.hideStatus || chrome.hideNavigation -> R.string.display_bars_one_hidden
    else -> R.string.display_bars_shown
}

@StringRes
private fun unitLabel(choice: UnitChoice): Int = when (choice) {
    UnitChoice.AUTOMATIC -> R.string.units_automatic
    UnitChoice.METRIC -> R.string.units_metric
    UnitChoice.US -> R.string.units_us
    UnitChoice.UK -> R.string.units_uk
}

/** One choice for every speed, distance and temperature: tiles, automations and the assistant. */
@Composable
private fun UnitSettings(display: DisplayPreferences) {
    val chosen by display.units.collectAsState()
    val region = UnitChoice.AUTOMATIC.units(LocalLocale.current.platformLocale).system
    FoldGroup(
        stringResource(R.string.units_title), Modifier.selectableGroup(), value = stringResource(unitLabel(chosen)),
    ) {
        UnitChoice.entries.forEach { choice ->
            ChoiceRow(
                stringResource(unitLabel(choice)),
                selected = choice == chosen,
                detail = stringResource(
                    when (choice) {
                        UnitChoice.AUTOMATIC -> when (region) {
                            UnitSystem.METRIC -> R.string.units_automatic_metric
                            UnitSystem.US -> R.string.units_automatic_us
                            UnitSystem.UK -> R.string.units_automatic_uk
                        }

                        UnitChoice.METRIC -> R.string.units_metric_detail
                        UnitChoice.US -> R.string.units_us_detail
                        UnitChoice.UK -> R.string.units_uk_detail
                    },
                ),
            ) { display.setUnits(choice) }
        }
    }
}

/** The car that may be removed: the one [asked] about, while it is known and does not run on this layout right now. */
internal fun removableCar(cars: List<KnownCarDisplay>, asked: String?, connected: String?): KnownCarDisplay? =
    cars.firstOrNull { it.key == asked && it.key != connected }

/**
 * The cars whose displays every layout must fit, each with a way to stop that. It deletes the car's own layout for good, so
 * it asks first, and not for the [connected] car, which is using it. Nothing before a car has connected.
 */
@Composable
private fun KnownCars(displays: CarDisplays, connected: String?, onForget: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var cars by remember { mutableStateOf(emptyList<KnownCarDisplay>()) }
    var asked by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(displays, connected) {
        // A car that connected meanwhile is not asked about again when it leaves.
        if (asked == connected) asked = null
        cars = withContext(Dispatchers.IO) { displays.cars() }
    }
    if (cars.isEmpty()) return
    SectionTitle(stringResource(R.string.known_displays))
    SettingsGroup {
        cars.forEach { car ->
            ListRow(
                title = car.display.name,
                detail = if (car.key == connected) stringResource(R.string.known_displays_connected) else stringResource(
                    R.string.known_displays_size, formatDp(car.display.widthDp), formatDp(car.display.heightDp),
                ),
                icon = R.drawable.ic_car,
                trailing = if (car.key == connected) null else {
                    {
                        IconAction(
                            R.drawable.ic_trash, stringResource(R.string.known_displays_forget, car.display.name),
                        ) { asked = car.key }
                    }
                },
            )
        }
    }
    Body(stringResource(R.string.known_displays_detail), muted = true)

    val car = removableCar(cars, asked, connected) ?: return
    AlertDialog(
        onDismissRequest = { asked = null },
        title = { Text(stringResource(R.string.known_displays_forget_title, car.display.name)) },
        text = { Text(stringResource(R.string.known_displays_forget_body)) },
        confirmButton = {
            TextButton(onClick = {
                asked = null
                onForget(car.key)
                scope.launch {
                    cars = withContext(Dispatchers.IO) { displays.forget(car.key); displays.cars() }
                }
            }) { Text(stringResource(R.string.known_displays_forget_confirm)) }
        },
        dismissButton = { TextButton(onClick = { asked = null }) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/** The saved layout on Home, by its saved name; null when what is on Home was never saved, or its copy was deleted. */
internal fun savedLayoutName(active: String?, saved: List<String>): String? =
    active?.let { name -> saved.firstOrNull { ScreenNames.same(it, name) } }

/**
 * Apps: how each one opens, App windows with its state in a word (opening `:windows`' own page), and the controls every
 * temporary window has. [restricted]: apps are not set up while driving.
 */
@Composable
internal fun AppsPage(container: AppContainer, restricted: Boolean, onOpen: (SettingsPage) -> Unit) {
    val context = LocalContext.current
    val display = remember(context) { DisplayPreferences.get(context) }
    val chrome by display.chrome.collectAsState()
    val mode by container.windows.mode.collectAsState()
    SettingsGroup {
        SettingRow(
            stringResource(R.string.display_app_profiles),
            detail = stringResource(if (restricted) R.string.display_profiles_park else R.string.display_profiles_detail),
            enabled = !restricted,
        ) { onOpen(SettingsPage.APP_PROFILES) }
        SettingRow(
            stringResource(R.string.settings_app_windows),
            value = stringResource(SettingsLabels.appWindowsState(mode)),
            detail = stringResource(R.string.apps_windows_detail),
        ) { onOpen(SettingsPage.APP_WINDOWS) }
        SwitchRow(
            stringResource(R.string.display_hide_headers), chrome.hideHeaders,
            detail = stringResource(R.string.display_hide_headers_detail),
        ) { hide ->
            display.updateChrome { it.copy(hideHeaders = hide) }
        }
    }
}

/** Each `:core` display preset, drawn by the same renderer, with exact sizes and the layout's fit problems there. */
@Composable
internal fun PreviewPage(ui: HomeUiState, container: AppContainer, palette: Palette) {
    val doc = ui.document ?: return
    DisplayProfiles.ALL.forEach { profile ->
        val problems = remember(doc, profile) { container.fitValidator.validate(doc, listOf(profile)) }
        SectionTitle(stringResource(profileLabel(profile)))
        Body(
            stringResource(
                R.string.preview_dimensions,
                profile.widthPx,
                profile.heightPx,
                profile.densityDpi,
                formatDp(profile.widthDp),
                formatDp(profile.heightDp),
            ),
            muted = true,
        )
        val portrait = profile.shape == DisplayShape.PORTRAIT
        val frame = RoundedCornerShape(Dash.windowCorner)
        // The display's edge is told by tone: the surface around it, not an outline.
        Box(
            Modifier
                .fillMaxWidth(if (portrait) 0.5f else 1f)
                .clip(frame)
                .background(palette.surface.toColor())
                .padding(Dash.space2),
        ) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .aspectRatio((profile.widthDp / profile.heightDp).toFloat())
                    .clipToBounds(),
            ) {
                DashboardSurface(
                    state = DashboardState(doc, palette),
                    profile = profile,
                    environment = container.environment,
                    onIntent = {},
                    modifier = Modifier.fillMaxSize(),
                    interactive = false,
                )
            }
        }
        if (problems.isEmpty()) {
            Body(stringResource(R.string.preview_fits), muted = true)
        } else {
            problems.forEach { problem ->
                Text(
                    problem.detail,
                    style = MaterialTheme.typography.bodyLarge,
                    color = palette.warning.toColor(),
                )
            }
        }
    }
}

/** A layout from someone else: choose its file, or it came in through Android's share sheet. Seen before it is added. */
@Composable
internal fun SharedLayouts(ui: HomeUiState, sharing: LayoutSharing, env: SheetEnvironment, onIntent: (HomeIntent) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val stage by sharing.stage.collectAsState()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val bytes = withContext(Dispatchers.IO) {
                runCatching { ProfileFiles.readCapped(context.contentResolver, uri, LayoutFileCodec.MAX_BYTES) }.getOrNull()
            }
            sharing.open(bytes)
        }
    }
    when (val s = stage) {
        SharedStage.Idle -> SettingsGroup {
            SettingRow(
                stringResource(R.string.layout_import), icon = R.drawable.ic_add,
                detail = stringResource(R.string.layout_import_detail), end = {},
            ) { pick.launch(OPEN_TYPES) }
        }

        is SharedStage.Refused -> {
            SectionTitle(stringResource(R.string.layout_shared_refused))
            Body(s.reason)
            SecondaryButton(stringResource(R.string.action_ok), onClick = sharing::dismiss)
        }

        is SharedStage.Ready -> {
            SectionTitle(stringResource(R.string.layout_shared_title, s.shared.name))
            LayoutPreview(ui, s.shared.layout, env)
            s.shared.notes.forEach { note ->
                Body(
                    note.instead?.let { stringResource(R.string.layout_shared_instead, note.label, it) }
                        ?: stringResource(R.string.layout_shared_missing, note.label),
                )
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Dash.space3)) {
                PrimaryButton(stringResource(R.string.layout_shared_add), sharing::add, Modifier.weight(1f))
                SecondaryButton(stringResource(R.string.action_cancel), sharing::dismiss, Modifier.weight(1f))
            }
        }

        is SharedStage.Added -> {
            SectionTitle(stringResource(R.string.layout_shared_added, s.name))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Dash.space3)) {
                PrimaryButton(
                    stringResource(R.string.layout_shared_show),
                    { onIntent(EditIntent.SwitchTo(s.name)); sharing.dismiss() }, Modifier.weight(1f),
                )
                SecondaryButton(stringResource(R.string.action_done), sharing::dismiss, Modifier.weight(1f))
            }
        }
    }
}
