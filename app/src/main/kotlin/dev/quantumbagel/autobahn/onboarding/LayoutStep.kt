// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.onboarding

import android.content.Context
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.assistant.android.ports.AndroidIntentLauncher
import dev.quantumbagel.autobahn.assistant.android.ports.DisplayMode
import dev.quantumbagel.autobahn.assistant.android.ports.IntentNavigation
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.screen.DisplayShape
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.ScreenLayout
import dev.quantumbagel.autobahn.core.screen.StarterLayout
import dev.quantumbagel.autobahn.core.tile.BuiltInTiles
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.home.HomeUiState
import dev.quantumbagel.autobahn.prefs.Route
import dev.quantumbagel.autobahn.prefs.SettingsPage
import dev.quantumbagel.autobahn.render.DashboardPreview
import dev.quantumbagel.autobahn.render.previewContent
import dev.quantumbagel.autobahn.render.previewScale
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor

import dev.quantumbagel.autobahn.ui.PrimaryButton
import dev.quantumbagel.autobahn.ui.SetupFrame
import dev.quantumbagel.autobahn.ui.SetupLink
import dev.quantumbagel.autobahn.ui.starterDetail
import dev.quantumbagel.autobahn.ui.starterTitle
import dev.quantumbagel.autobahn.windows.ModeState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** This is the width inside SetupFrame, after insets, page padding and any side action column. */
internal fun previewColumns(width: Dp, fontScale: Float, count: Int): Int {
    val minimum = 240.dp * fontScale.coerceAtLeast(1f)
    val gap = Dash.space3
    return when {
        count >= 3 && count != 4 && width >= minimum * 3 + gap * 2 -> 3
        count >= 2 && width >= minimum * 2 + gap -> 2
        else -> 1
    }
}

/** A no-op (including Keep) retains the current fullscreen window, just like Continue. */
internal fun ScreenDocument.previewOf(candidate: ScreenLayout?): ScreenDocument =
    if (candidate == null || LayoutChoices.same(layout, candidate)) this
    else copy(layout = candidate, activeScreen = null, fullscreen = null)

/**
 * Pick a starting layout. The choice goes through the editor like any other edit ([EditIntent.UseLayout]), so it is
 * checked, saved and can be undone; "Keep my current layout" leaves an existing layout alone. Nothing is applied before
 * the main action: until then the choice is in [step] ([onPick]), also while an optional page is open ([onOpen]).
 */
@Composable
internal fun LayoutStep(
    step: Route.PickLayout,
    container: AppContainer,
    ui: HomeUiState,
    position: StepPosition?,
    onBack: () -> Unit,
    onPick: (key: String) -> Unit,
    onOpen: (SettingsPage) -> Unit,
    onDone: (custom: Boolean) -> Unit,
) {
    val context = LocalContext.current.applicationContext
    // The same question the Places tile asks (does any app open map locations?), off the main thread.
    val navigation by produceState<Boolean?>(null) {
        value = withContext(Dispatchers.IO) { opensMapLocations(context) }
    }
    val windows by container.windows.mode.collectAsStateWithLifecycle()
    val available = remember(container) {
        container.tileRegistry.all.map { it.id }.filter { container.tiles.isReady(it) }.toSet()
    }
    val fresh = remember(container) { container.defaultScreen().layout }
    val document = ui.document?.takeIf { ui.ready }
    val current = document?.layout
    val nav = navigation
    val appWindowsOn = windows is ModeState.On
    val offer = remember(nav, step.car, appWindowsOn, current, available) {
        if (nav == null || current == null) null
        else LayoutChoices.offer(LayoutChoices.capabilities(nav, step.car, appWindowsOn), current, fresh, available)
    }
    val selected = offer?.let { o -> o.choices.firstOrNull { it.key == step.picked } ?: o.preselected }
    // Drawn in the proportions of the display it is for: a car's wide picture, or this device as it is now.
    val shown: DisplayProfile = if (step.car) DisplayProfiles.WIDE_CAR else ui.profile

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val short = maxHeight < 560.dp
        SetupFrame(
            title = stringResource(R.string.layout_step_title),
            position = position,
            onBack = onBack,
            columnWidth = 1080.dp,
            bottom = {
                PrimaryButton(
                    stringResource(R.string.layout_step_home),
                    onClick = {
                        val choice = selected ?: return@PrimaryButton
                        val layout = LayoutChoices.layoutOf(choice, available)
                        // Nothing to do when it is already in place (these steps again from Settings).
                        if (layout != null && (current == null || !LayoutChoices.same(layout, current))) {
                            container.controller.onIntent(EditIntent.UseLayout(layout, announce = false))
                        }
                        onDone((choice as? LayoutChoice.Starter)?.starter == StarterLayout.CUSTOM)
                    },
                    enabled = selected != null,
                    modifier = Modifier.fillMaxWidth().testTag(SetupTags.PRIMARY),
                )
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    SetupLink(stringResource(R.string.layout_step_assistant), SetupTags.EXTRA_ASSISTANT) {
                        onOpen(SettingsPage.ASSISTANT)
                    }
                    SetupLink(stringResource(R.string.layout_step_more), SetupTags.MORE_SETUP) { onOpen(SettingsPage.SETUP) }
                }
            },
        ) {
            if (offer == null || document == null) return@SetupFrame
            val content =
                previewContent(document.rail, container.clockService.reading, container.images, container.tiles)
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val font = LocalDensity.current.fontScale
                val columns = previewColumns(maxWidth, font, offer.choices.size)
                val gap = Dash.space3
                val cell = (maxWidth - gap * (columns - 1)) / columns
                val beside = cell >= (if (shown.isPortrait) 280.dp else 440.dp) * font.coerceAtLeast(1f)
                val width = when {
                    !beside -> cell - gap * 2
                    shown.isPortrait -> cell * 0.32f
                    else -> cell * 0.45f
                }
                val height = when {
                    shown.isPortrait -> 216.dp
                    short -> 120.dp
                    else -> 176.dp
                }
                val scale = shown.previewScale(width, height)
                Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(gap)) {
                    offer.choices.chunked(columns).forEach { row ->
                        Row(
                            Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                            horizontalArrangement = Arrangement.spacedBy(gap)
                        ) {
                            row.forEach { choice ->
                                val model = remember(document, shown, choice, available) {
                                    val candidate = LayoutChoices.layoutOf(choice, available)
                                    container.environment.mapper.build(document.previewOf(candidate), shown)
                                }
                                LayoutOption(
                                    choice, choice == selected, beside, { onPick(choice.key) },
                                    Modifier.weight(1f).fillMaxHeight(),
                                ) { DashboardPreview(model, content, scale, active = choice == selected) }
                            }
                            repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LayoutOption(
    choice: LayoutChoice,
    selected: Boolean,
    beside: Boolean,
    onClick: () -> Unit,
    modifier: Modifier,
    preview: @Composable () -> Unit,
) {
    val palette = LocalPalette.current
    Box(
        modifier.heightIn(min = Dash.TARGET).clip(Dash.control)
            .background(palette.surfaceRaised.toColor())
            .testTag(SetupTags.layout(choice.key))
            .selectable(selected, role = Role.RadioButton, onClick = onClick),
    ) {
        val padding = Modifier.fillMaxWidth().padding(Dash.space3)
        if (beside) {
            Row(padding.align(Alignment.Center), verticalAlignment = Alignment.CenterVertically) {
                preview()
                Spacer(Modifier.width(Dash.space4))
                ChoiceLabel(choice, selected)
            }
        } else {
            Column(padding, verticalArrangement = Arrangement.spacedBy(Dash.space3)) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { preview() }
                ChoiceLabel(choice, selected)
            }
        }
    }
}

@Composable
private fun ChoiceLabel(choice: LayoutChoice, selected: Boolean) {
    val palette = LocalPalette.current
    Column(verticalArrangement = Arrangement.spacedBy(Dash.space1)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(titleOf(choice)), Modifier.weight(1f),
                style = MaterialTheme.typography.titleMedium, color = palette.onSurface.toColor(),
            )
            // Keep the same measure when the check moves, including for wrapped titles.
            Box(Modifier.width(Dash.space8), contentAlignment = Alignment.CenterEnd) {
                if (selected) Icon(
                    painterResource(R.drawable.ic_check), null, Modifier.size(24.dp), palette.accent.toColor(),
                )
            }
        }
        detailOf(choice)?.let {
            Text(
                stringResource(it), style = MaterialTheme.typography.bodyMedium,
                color = palette.onSurfaceMuted.toColor(),
            )
        }
    }
}

/** Compact leading graphic for the Home sheet's existing list rows. */
@Composable
internal fun LayoutPreview(layout: ScreenLayout, display: DisplayProfile) {
    val palette = LocalPalette.current
    val shape = display.shape
    val portrait = shape == DisplayShape.PORTRAIT
    val width = if (portrait) 96.dp else 120.dp
    val ratio = (display.widthDp / display.heightDp).toFloat().takeIf { it.isFinite() && it > 0f } ?: 1f
    val height = width / ratio.coerceIn(0.8f, 2.6f)
    val blocks = remember(layout, shape) { LayoutBlocks.of(layout, shape) }
    val rail = 8.dp
    val gap = Dash.space1
    Box(
        Modifier
            .size(width, height)
            .clip(RoundedCornerShape(Dash.windowCorner))
            .background(palette.background.toColor()),
    ) {
        Box(
            (if (portrait) Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(rail)
            else Modifier.align(Alignment.CenterStart).fillMaxHeight().width(rail))
                .background(palette.rail.toColor()),
        )
        BoxWithConstraints(
            Modifier
                .fillMaxSize()
                .padding(start = if (portrait) 0.dp else rail, bottom = if (portrait) rail else 0.dp)
                .padding(gap / 2),
        ) {
            val w = maxWidth
            val h = maxHeight
            blocks.forEach { b ->
                val bw = (w * b.width.toFloat() - gap).coerceAtLeast(0.dp)
                val bh = (h * b.height.toFloat() - gap).coerceAtLeast(0.dp)
                Box(
                    Modifier
                        .offset(x = w * b.x.toFloat() + gap / 2, y = h * b.y.toFloat() + gap / 2)
                        .size(bw, bh)
                        .background(palette.surface.toColor()),
                    contentAlignment = Alignment.Center,
                ) {
                    if (minOf(bw, bh) >= ICON + gap) {
                        Icon(
                            painterResource(iconOf(b.content)), contentDescription = null,
                            tint = palette.onSurfaceMuted.toColor(), modifier = Modifier.size(ICON),
                        )
                    }
                }
            }
        }
    }
}

private val ICON: Dp = 16.dp

@DrawableRes
private fun iconOf(content: PaneContent?): Int = when (content) {
    is PaneContent.Tile -> when (content.tileId) {
        BuiltInTiles.PLACES -> R.drawable.ic_navigation
        BuiltInTiles.MEDIA -> R.drawable.ic_music
        BuiltInTiles.CLOCK -> R.drawable.ic_clock
        BuiltInTiles.VEHICLE -> R.drawable.ic_speed
        BuiltInTiles.TRIP -> R.drawable.ic_trip
        else -> R.drawable.ic_layout
    }

    else -> R.drawable.ic_window
}

@StringRes
private fun titleOf(choice: LayoutChoice): Int = when (choice) {
    LayoutChoice.Keep -> R.string.layout_keep
    is LayoutChoice.Starter -> starterTitle(choice.starter)
}

/** Null where the title and the preview already say it all. */
@StringRes
private fun detailOf(choice: LayoutChoice): Int? = when (choice) {
    LayoutChoice.Keep -> null
    is LayoutChoice.Starter -> when (choice.starter) {
        StarterLayout.CUSTOM -> R.string.starter_custom_detail
        else -> starterDetail(choice.starter)
    }
}

/** Whether an installed app opens map locations: the check the Places tile uses (`IntentNavigation.available`). */
private fun opensMapLocations(context: Context): Boolean = try {
    IntentNavigation(AndroidIntentLauncher(context)) { DisplayMode.LOCAL }.available
} catch (e: RuntimeException) {
    // The platform refused to answer (a package-visibility or binder failure): as the Places tile, no app to offer.
    false
}
