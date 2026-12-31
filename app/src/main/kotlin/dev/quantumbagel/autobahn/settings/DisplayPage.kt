// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.core.screen.ThemeMode
import dev.quantumbagel.autobahn.display.DisplayPreferences
import dev.quantumbagel.autobahn.display.UnitChoice
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.home.HomeIntent
import dev.quantumbagel.autobahn.home.HomeUiState
import dev.quantumbagel.autobahn.mounted.HomeAppRows
import dev.quantumbagel.autobahn.prefs.SettingsPage
import dev.quantumbagel.autobahn.theme.PersonalTextSize
import dev.quantumbagel.autobahn.ui.Body
import dev.quantumbagel.autobahn.ui.SectionTitle
import dev.quantumbagel.autobahn.vehicle.signals.UnitSystem
import kotlin.math.abs

/**
 * How Autobahn looks, here and in every car, then what is chosen once for this device, and the layouts below. The theme, the text
 * size and the position are edits through the pipeline; the page itself has the new look at once.
 */
@Composable
internal fun DisplayPage(ui: HomeUiState, container: AppContainer, onOpen: (SettingsPage) -> Unit, onIntent: (HomeIntent) -> Unit) {
    val doc = ui.document ?: return
    val theme = doc.theme
    val context = LocalContext.current
    val display = remember(context) { DisplayPreferences.get(context) }
    if (container.safeStart) Body(stringResource(R.string.settings_safe_start_temporary))

    SectionTitle(stringResource(R.string.display_theme))
    StepGrid(ThemeMode.entries.map { stringResource(themeLabel(it)) }, theme.mode.ordinal, STEP) {
        onIntent(EditIntent.SetTheme(theme.copy(mode = ThemeMode.entries[it])))
    }
    if (theme.mode == ThemeMode.AUTO) Note(stringResource(R.string.theme_auto_detail))

    SectionTitle(stringResource(R.string.display_text_size))
    StepGrid(TEXT_SCALES.map { stringResource(it.second) }, TEXT_SCALES.indexOfFirst { abs(it.first - theme.textScale) < 0.001 }, STEP) {
        onIntent(EditIntent.SetTheme(theme.copy(textScale = TEXT_SCALES[it].first)))
    }
    // The sample is the sentence that explains it: the other pages follow Android's size alone.
    PersonalTextSize(theme) { Note(stringResource(R.string.display_text_size_detail)) }

    SectionTitle(stringResource(R.string.display_dock))
    StepGrid(DOCKS.map { stringResource(it.second) }, DOCKS.indexOfFirst { it.first == doc.rail.dock.takeUnless { doc.rail.autoDock } }, STEP) {
        onIntent(DOCKS[it].first?.let(EditIntent::SetDock) ?: EditIntent.UseDefaultDock)
    }
    Note(stringResource(R.string.display_dock_detail))

    val screenOn by display.keepScreenOn.collectAsState()
    SettingsGroup {
        SettingRow(stringResource(R.string.dashboard_layouts), value = ui.namedScreens.size.takeIf { it > 0 }?.toString()) {
            onOpen(SettingsPage.LAYOUTS)
        }
        UnitSettings(display)
        SwitchRow(
            stringResource(R.string.keep_screen_title), screenOn,
            detail = stringResource(if (screenOn) R.string.keep_screen_on_detail else R.string.keep_screen_off_detail),
            onChange = display::setKeepScreenOn,
        )
        HomeAppRows(container.homeApp)
    }
}

/** Four of these stand side by side on an ordinary phone, with two words under each other. */
private val STEP = 84.dp

/** One choice for every speed, distance and temperature: automations and the assistant. */
@Composable
private fun UnitSettings(display: DisplayPreferences) {
    val chosen by display.units.collectAsState()
    val region = UnitChoice.AUTOMATIC.units(LocalLocale.current.platformLocale).system
    FoldRow(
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

/** In the order of the assistant's words for them. */
internal val TEXT_SCALES = listOf(
    1.0 to R.string.size_standard,
    1.15 to R.string.size_large,
    1.3 to R.string.size_larger,
    1.5 to R.string.size_largest,
)

/** Null is Automatic: each display's shape decides, and in a car the driver's side. Only that puts the edge along the bottom. */
private val DOCKS: List<Pair<DockPosition?, Int>> = listOf(
    null to R.string.dock_auto,
    DockPosition.START to R.string.dock_start,
    DockPosition.END to R.string.dock_end,
)

@StringRes
private fun themeLabel(mode: ThemeMode): Int = when (mode) {
    ThemeMode.AUTO -> R.string.theme_auto
    ThemeMode.DAY -> R.string.theme_day
    ThemeMode.NIGHT -> R.string.theme_night
    ThemeMode.HIGH_CONTRAST -> R.string.theme_high_contrast
}

@StringRes
private fun unitLabel(choice: UnitChoice): Int = when (choice) {
    UnitChoice.AUTOMATIC -> R.string.units_automatic
    UnitChoice.METRIC -> R.string.units_metric
    UnitChoice.US -> R.string.units_us
    UnitChoice.UK -> R.string.units_uk
}

/** The name of a reference display, as the developer page shows it. */
fun profileLabel(profile: DisplayProfile): Int = when (profile) {
    DisplayProfiles.WIDE_CAR -> R.string.profile_wide_car
    DisplayProfiles.COMPACT -> R.string.profile_compact_car
    DisplayProfiles.TABLET -> R.string.profile_tablet
    DisplayProfiles.PORTRAIT_PHONE -> R.string.profile_portrait_phone
    else -> R.string.profile_this_device
}
