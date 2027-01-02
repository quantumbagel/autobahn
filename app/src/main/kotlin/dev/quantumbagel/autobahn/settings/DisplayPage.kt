// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.stringResource
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.core.screen.ThemeMode
import dev.quantumbagel.autobahn.display.DisplayPreferences
import dev.quantumbagel.autobahn.display.UnitChoice
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.home.HomeIntent
import dev.quantumbagel.autobahn.home.HomeUiState
import dev.quantumbagel.autobahn.home.OnDisplay
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.ThemeResolver
import dev.quantumbagel.autobahn.ui.Body
import dev.quantumbagel.autobahn.ui.SectionTitle
import dev.quantumbagel.autobahn.vehicle.signals.UnitSystem
import kotlin.math.abs

/**
 * How Autobahn looks, here and in every car, then what is chosen once for this device. The theme, the text
 * size and the position are edits through the pipeline; the page itself has the new look at once.
 */
@Composable
internal fun DisplayPage(ui: HomeUiState, container: AppContainer, onIntent: (HomeIntent) -> Unit) {
    val doc = ui.document ?: return
    val theme = doc.theme
    val context = LocalContext.current
    val display = remember(context) { DisplayPreferences.get(context) }
    if (container.safeStart) Body(stringResource(R.string.settings_safe_start_temporary))

    SectionTitle(stringResource(R.string.display_theme))
    PictureChoices(
        ThemeMode.entries.map { stringResource(themeLabel(it)) }, theme.mode.ordinal, { onIntent(EditIntent.SetTheme(theme.copy(mode = ThemeMode.entries[it]))) },
    ) { i -> HomePicture(ThemeMode.entries[i].takeIf { it != ThemeMode.AUTO }?.let { ThemeResolver.appearance(it, hostDark = false) }) }
    if (theme.mode == ThemeMode.AUTO) Note(stringResource(R.string.theme_auto_detail))

    SectionTitle(stringResource(R.string.display_text_size))
    PictureChoices(
        TEXT_SCALES.map { stringResource(it.second) }, TEXT_SCALES.indexOfFirst { abs(it.first - theme.textScale) < 0.001 },
        { onIntent(EditIntent.SetTheme(theme.copy(textScale = TEXT_SCALES[it].first))) },
    ) { LettersPicture(TEXT_SCALES[it].first) }
    Note(stringResource(R.string.display_text_size_detail))

    val car by container.controller.carState.collectAsState()
    if (car.document != null) {
        SectionTitle(stringResource(R.string.display_dock_car))
        DockChoices(car) { onIntent(OnDisplay(car.profile, it)) }
    }
    SectionTitle(stringResource(if (car.document == null) R.string.display_dock else R.string.display_dock_phone))
    DockChoices(ui, onIntent)
    Note(stringResource(R.string.display_dock_detail))

    val screenOn by display.keepScreenOn.collectAsState()
    val prefs by container.prefs.state.collectAsState()
    SettingsGroup {
        UnitSettings(display)
        SwitchRow(
            stringResource(R.string.keep_screen_title), screenOn,
            detail = stringResource(if (screenOn) R.string.keep_screen_on_detail else R.string.keep_screen_off_detail),
            onChange = display::setKeepScreenOn,
        )
        prefs?.let { current ->
            SwitchRow(
                stringResource(R.string.start_in_dashboard), current.startInDashboard,
                detail = stringResource(R.string.start_in_dashboard_detail),
            ) { on -> container.prefs.update { it.copy(startInDashboard = on) } }
        }
        HomeAppRows(container.homeApp)
    }
}

/** One choice for every speed, distance and temperature: automations and the assistant. */
@Composable
private fun UnitSettings(display: DisplayPreferences) {
    val chosen by display.units.collectAsState()
    val region = UnitChoice.AUTOMATIC.units(LocalLocale.current.platformLocale).system
    var found by remember { mutableStateOf(chosen == UnitChoice.FREEDOM) }
    FoldRow(
        stringResource(R.string.units_title), Modifier.selectableGroup(), value = stringResource(unitLabel(chosen)),
        onTripleTap = { found = true },
    ) {
        UnitChoice.entries.filter { it != UnitChoice.FREEDOM || found || chosen == it }.forEach { choice ->
            ChoiceRow(
                stringResource(unitLabel(choice)),
                selected = choice == chosen,
                detail = stringResource(
                    when (choice) {
                        UnitChoice.AUTOMATIC -> when (region) {
                            UnitSystem.METRIC, UnitSystem.FREEDOM -> R.string.units_automatic_metric
                            UnitSystem.US -> R.string.units_automatic_us
                            UnitSystem.UK -> R.string.units_automatic_uk
                        }

                        UnitChoice.METRIC -> R.string.units_metric_detail
                        UnitChoice.US -> R.string.units_us_detail
                        UnitChoice.UK -> R.string.units_uk_detail
                        UnitChoice.FREEDOM -> R.string.units_freedom_detail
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

@Composable
private fun DockChoices(ui: HomeUiState, choose: (EditIntent) -> Unit) {
    val rail = ui.document?.rail ?: return
    val look = LocalPalette.current.appearance
    val automatic = DockPosition.defaultFor(ui.profile.shape, ui.profile.driverOnRight)
    PictureChoices(
        DOCKS.map { stringResource(it.second) }, DOCKS.indexOfFirst { it.first == rail.dock.takeUnless { rail.autoDock } },
        { choose(DOCKS[it].first?.let(EditIntent::SetDock) ?: EditIntent.UseDefaultDock) },
    ) { HomePicture(look, DOCKS[it].first ?: automatic) }
}

private val DOCKS: List<Pair<DockPosition?, Int>> = listOf(
    null to R.string.dock_auto,
    DockPosition.START to R.string.dock_start,
    DockPosition.END to R.string.dock_end,
    DockPosition.BOTTOM to R.string.dock_bottom,
)

@StringRes
internal fun themeLabel(mode: ThemeMode): Int = when (mode) {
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
    UnitChoice.FREEDOM -> R.string.units_freedom
}
