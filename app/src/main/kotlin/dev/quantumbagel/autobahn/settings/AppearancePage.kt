// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.screen.ThemeMode
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.home.HomeIntent
import dev.quantumbagel.autobahn.home.HomeUiState
import dev.quantumbagel.autobahn.prefs.StartChoice
import dev.quantumbagel.autobahn.render.DashboardImages
import dev.quantumbagel.autobahn.render.DashboardPreview
import dev.quantumbagel.autobahn.render.PreviewContent
import dev.quantumbagel.autobahn.render.SurfaceModel
import dev.quantumbagel.autobahn.render.previewContent
import dev.quantumbagel.autobahn.render.previewScale
import dev.quantumbagel.autobahn.theme.AccentChoice
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor
import dev.quantumbagel.autobahn.ui.Body
import dev.quantumbagel.autobahn.ui.IconAction
import dev.quantumbagel.autobahn.ui.SectionTitle
import kotlin.math.abs

/** Theme, text size, icon size, accent colour and background. Every choice is a theme edit through the pipeline. */
@Composable
internal fun AppearancePage(ui: HomeUiState, container: AppContainer, onIntent: (HomeIntent) -> Unit) {
    val doc = ui.document ?: return
    val theme = doc.theme

    // The look is for every display, the layout is not: a connected car's own at its own size, else this device's.
    val status by container.car.state.collectAsState()
    val onCar by container.controller.carState.collectAsState()
    val carDoc = onCar.document.takeIf { status.projecting }
    val shown = carDoc ?: doc
    val profile = miniatureProfile(car = carDoc != null, device = ui.profile, connected = status.profile)
    val name = if (carDoc != null) status.carName ?: stringResource(R.string.start_car)
    else stringResource(profileLabel(profile))
    val model = remember(shown, profile) { container.environment.mapper.build(shown, profile) }
    val content = previewContent(shown.rail, container.clockService.reading, container.images, container.tiles)
    val short = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() < 560.dp }
    val modes: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(Dash.space2)) {
            SectionTitle(stringResource(R.string.display_theme))
            StepGrid(ThemeMode.entries.map { stringResource(themeLabel(it)) }, theme.mode.ordinal, 136.dp) {
                onIntent(EditIntent.SetTheme(theme.copy(mode = ThemeMode.entries[it])))
            }
        }
    }
    if (container.safeStart) Body(stringResource(R.string.settings_safe_start_temporary))
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val font = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val beside = if (profile.isPortrait) maxWidth >= 304.dp * font else short && maxWidth >= 536.dp * font
        val height = when {
            profile.isPortrait -> 248.dp
            short -> 144.dp
            else -> 232.dp
        }
        if (beside) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Dash.space4)) {
                val share = if (profile.isPortrait) 0.42f else 0.5f
                AppearancePreview(model, name, content, container.images, height, Modifier.weight(share))
                Box(Modifier.weight(1f - share)) { modes() }
            }
        } else {
            Column(Modifier.fillMaxWidth()) {
                AppearancePreview(model, name, content, container.images, height, Modifier.fillMaxWidth())
                modes()
            }
        }
    }

    if (theme.mode == ThemeMode.AUTO && container.prefs.startChoice == StartChoice.CAR_SCREEN) {
        Body(stringResource(R.string.theme_auto_detail), muted = true)
    }

    SectionTitle(stringResource(R.string.display_text_size))
    ScaleSteps(TEXT_SCALES, theme.textScale) { onIntent(EditIntent.SetTheme(theme.copy(textScale = it))) }
    Body(stringResource(R.string.display_text_size_detail), muted = true)

    SectionTitle(stringResource(R.string.display_icon_size))
    ScaleSteps(ICON_SCALES, theme.iconScale) { onIntent(EditIntent.SetTheme(theme.copy(iconScale = it))) }

    // The circles have no words of their own, and some are close to each other: the title names the chosen one.
    val chosenAccent = AccentChoice.of(theme.accent)
    SectionTitle(
        if (chosenAccent == null) stringResource(R.string.display_accent)
        else stringResource(R.string.display_accent_chosen, stringResource(accentLabel(chosenAccent))),
    )
    FlowRow(
        modifier = Modifier.selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(Dash.space3),
        verticalArrangement = Arrangement.spacedBy(Dash.space3),
    ) {
        AccentChoice.entries.forEach { accent ->
            Swatch(accent, stringResource(accentLabel(accent)), chosenAccent == accent) {
                onIntent(EditIntent.SetTheme(theme.copy(accent = accent.hex)))
            }
        }
    }

    if (container.safeStart) {
        // The document is a stand-in without the person's photo, so nothing may be picked over it.
        SectionTitle(stringResource(R.string.display_background))
        Body(stringResource(R.string.background_safe_start), muted = true)
    } else BackgroundSection(container, theme, onIntent)
}

/** The preview follows the applied document, not a second set of pending theme values. [name] is the display it draws. */
@Composable
private fun AppearancePreview(
    model: SurfaceModel,
    name: String,
    content: PreviewContent,
    images: DashboardImages,
    height: Dp,
    modifier: Modifier,
) {
    val palette = LocalPalette.current
    var expanded by rememberSaveable { mutableStateOf(false) }
    val title = stringResource(R.string.appearance_preview)
    val expand = stringResource(R.string.appearance_preview_expand)
    Column(
        modifier.clip(Dash.control).background(palette.surfaceRaised.toColor())
            .clickable(role = Role.Button, onClickLabel = expand) { expanded = true }
            .padding(horizontal = Dash.space3),
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = Dash.TARGET),
            horizontalArrangement = Arrangement.spacedBy(Dash.space2), verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                title,
                Modifier.weight(1f),
                color = palette.onSurface.toColor(),
                style = MaterialTheme.typography.titleSmall
            )
            Icon(painterResource(R.drawable.ic_fullscreen), null, Modifier.size(24.dp), palette.onSurface.toColor())
        }
        BoxWithConstraints(Modifier.fillMaxWidth().padding(bottom = Dash.space3), contentAlignment = Alignment.Center) {
            val scale = model.profile.previewScale(maxWidth, height)
            // Keep the scroll position without loading the wallpaper in two places.
            if (expanded) Spacer(Modifier.height((model.heightDp * scale).toFloat().dp))
            else DashboardPreview(model, content, scale, backdrop = images)
        }
    }
    if (expanded) {
        Dialog(
            onDismissRequest = { expanded = false },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {

            Column(
                Modifier.fillMaxSize().background(palette.surfaceRaised.toColor()).safeDrawingPadding()
                    .padding(Dash.space3).semantics { paneTitle = name }
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        name,
                        Modifier.weight(1f),
                        color = palette.onSurface.toColor(),
                        style = MaterialTheme.typography.titleLarge
                    )
                    IconAction(
                        R.drawable.ic_close,
                        stringResource(R.string.action_close),
                        onClick = { expanded = false })
                }
                BoxWithConstraints(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    DashboardPreview(model, content, model.profile.previewScale(maxWidth, maxHeight), backdrop = images)
                }
            }
        }
    }
}


@Composable
private fun ScaleSteps(options: List<Pair<Double, Int>>, current: Double, onSelect: (Double) -> Unit) {
    StepGrid(
        labels = options.map { stringResource(it.second) },
        selected = options.indexOfFirst { abs(it.first - current) < 0.001 },
        minimum = 96.dp,
        onSelect = { onSelect(options[it].first) },
    )
}

private val TEXT_SCALES = listOf(
    1.0 to R.string.size_standard,
    1.15 to R.string.size_large,
    1.3 to R.string.size_larger,
    1.5 to R.string.size_largest,
)

private val ICON_SCALES = listOf(
    0.75 to R.string.size_small,
    1.0 to R.string.size_standard,
    1.25 to R.string.size_large,
    1.5 to R.string.size_largest,
)

private fun themeLabel(mode: ThemeMode): Int = when (mode) {
    ThemeMode.AUTO -> R.string.theme_auto
    ThemeMode.DAY -> R.string.theme_day
    ThemeMode.NIGHT -> R.string.theme_night
    ThemeMode.HIGH_CONTRAST -> R.string.theme_high_contrast
}

private fun accentLabel(accent: AccentChoice): Int = when (accent) {
    AccentChoice.SIGNAL -> R.string.accent_signal
    AccentChoice.BLUE -> R.string.accent_blue
    AccentChoice.TEAL -> R.string.accent_teal
    AccentChoice.GREEN -> R.string.accent_green
    AccentChoice.AMBER -> R.string.accent_amber
    AccentChoice.ORANGE -> R.string.accent_orange
    AccentChoice.MAGENTA -> R.string.accent_magenta
}

/** The name of a reference display, as settings and the developer page show it. */
fun profileLabel(profile: DisplayProfile): Int = when (profile) {
    DisplayProfiles.WIDE_CAR -> R.string.profile_wide_car
    DisplayProfiles.COMPACT -> R.string.profile_compact_car
    DisplayProfiles.TABLET -> R.string.profile_tablet
    DisplayProfiles.PORTRAIT_PHONE -> R.string.profile_portrait_phone
    else -> R.string.profile_this_device
}
