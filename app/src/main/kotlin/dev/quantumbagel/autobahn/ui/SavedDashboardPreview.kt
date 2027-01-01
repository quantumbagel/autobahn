// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import android.content.Context
import android.icu.text.ListFormatter
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.geometry.RectDp
import dev.quantumbagel.autobahn.core.geometry.SolvedLayout
import dev.quantumbagel.autobahn.core.screen.Axis
import dev.quantumbagel.autobahn.core.screen.DefaultScreens
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.ThemeRef
import dev.quantumbagel.autobahn.core.screen.isBare
import dev.quantumbagel.autobahn.core.store.FileCarScreenStores
import dev.quantumbagel.autobahn.home.HomeUiState
import dev.quantumbagel.autobahn.render.ContentIcon
import dev.quantumbagel.autobahn.render.DashboardImages
import dev.quantumbagel.autobahn.render.Desktop
import dev.quantumbagel.autobahn.render.EdgePlace
import dev.quantumbagel.autobahn.render.NamedAppFace
import dev.quantumbagel.autobahn.render.WINDOW_CORNER
import dev.quantumbagel.autobahn.render.Words
import dev.quantumbagel.autobahn.render.corners
import dev.quantumbagel.autobahn.render.edgePlaces
import dev.quantumbagel.autobahn.theme.Appearance
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.ThemeResolver
import dev.quantumbagel.autobahn.theme.toColor
import dev.quantumbagel.autobahn.vehicle.signals.Signals
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/** What one car shows. [document] is null if nothing was saved for it yet. [live]: it is connected, and this is on its display now. */
@Immutable
private data class CarDesk(val document: ScreenDocument?, val profile: DisplayProfile, val live: Boolean)

/**
 * The windows of a car as they were left, in a small picture of its display. [carKey] is the key its layout is kept under
 * (`KnownCarDisplay.key`, `HomeUiState.carKey`).
 *
 * The rectangles are `LayoutSolver`'s for that car's own display, so this is the car's layout made smaller. Each window has its
 * app's icon and name only: no app runs for it, and none of its content is shown. Nothing in here can be pressed or focused. It is
 * one thing to a screen reader, so it can lie in a button.
 *
 * It is as wide as it may be, and [TALLEST] at most.
 */
@Composable
internal fun SavedDashboardPreview(container: AppContainer, carKey: String, modifier: Modifier = Modifier) = key(container, carKey) {
    val context = LocalContext.current.applicationContext
    // A connected car is there in the first frame.
    val now = remember { container.controller.carState.value.deskOf(carKey) }
    val desk by produceState(now) {
        container.controller.carState.map { it.deskOf(carKey) }.distinctUntilChanged().collectLatest { live ->
            value = live ?: savedDesk(context, container, carKey)
        }
    }
    val profile = desk?.profile ?: DisplayProfiles.WIDE_CAR
    val document = desk?.document ?: remember { DefaultScreens.empty() }
    // The look is the phone's on every display, and what a car's own file says of it may be old.
    val looks = remember { container.controller.state.map { it.document?.theme ?: ThemeRef() }.distinctUntilChanged() }
    val look by looks.collectAsStateWithLifecycle(remember { container.controller.state.value.document?.theme ?: ThemeRef() })
    val dark = (if (desk?.live == true) carNight(container) else null) ?: isSystemInDarkTheme()
    val palette = remember(look.mode, dark) { ThemeResolver.resolve(look, dark) }
    val solved = remember(document, profile) { container.solver.solve(document, profile) }

    val resources = LocalResources.current
    val installed by container.apps.apps.collectAsStateWithLifecycle()
    fun nameOf(content: PaneContent): String =
        (content as? PaneContent.App)?.let { app -> installed?.firstOrNull { it.packageName == app.packageName }?.label }
            ?: container.contentName(content, resources)

    val names = solved.panes.map { nameOf(it.content) }.filter { it.isNotBlank() }
    val said = when {
        desk == null -> null
        names.isEmpty() -> stringResource(R.string.saved_dashboard_empty)
        else -> stringResource(R.string.saved_dashboard_windows, ListFormatter.getInstance(resources.configuration.locales[0]).format(names))
    }
    val rim = LocalPalette.current.outline.toColor()
    BoxWithConstraints(
        modifier.fillMaxWidth().clearAndSetSemantics {
            if (said != null) {
                contentDescription = said
                role = Role.Image
            }
        },
        contentAlignment = Alignment.Center,
    ) {
        val scale = minOf(
            (maxWidth - BEZEL * 2).value / profile.widthDp.toFloat(),
            (minOf(maxHeight, TALLEST) - BEZEL * 2).value / profile.heightDp.toFloat(),
        )
        if (scale <= 0f) return@BoxWithConstraints
        val outer = LocalDensity.current
        // One dp in there is one of the car's. The letters get their size from the room they have.
        val inner = remember(outer.density, scale) { Density(outer.density * scale, 1f) }
        Box(
            // The frame of a display is dark by day too. The line around it is for a page that is as dark.
            Modifier.clip(FRAME).background(FRAME_COLOR).border(1.dp, rim, FRAME).padding(BEZEL)
                .size((profile.widthDp * scale).dp, (profile.heightDp * scale).dp).clip(GLASS).background(palette.background.toColor()),
        ) {
            if (desk != null) CompositionLocalProvider(LocalPalette provides palette, LocalDensity provides inner) {
                Desktop(Modifier.fillMaxSize()) {
                    if (document.layout.isBare) NothingOpen(solved.contentDp, outer)
                    else Windows(solved, container.images, outer) { nameOf(it) }
                    Edge(container, solved)
                }
            }
        }
    }
}

/** The car's own word on day or night, while it is connected. */
@Composable
private fun carNight(container: AppContainer): Boolean? {
    val frames = container.vehicleFeed.frames
    val nights = remember(frames) { frames.map { it.view.signals.reading(Signals.NIGHT).flag }.distinctUntilChanged() }
    val first = remember(frames) { frames.value.view.signals.reading(Signals.NIGHT).flag }
    return nights.collectAsStateWithLifecycle(first).value
}

@Composable
private fun Windows(solved: SolvedLayout, images: DashboardImages, outer: Density, nameOf: (PaneContent) -> String) {
    val palette = LocalPalette.current
    val paper = palette.surface.toColor()
    // In high contrast paper has the color of what it lies on.
    val line = palette.outline.toColor().takeIf { palette.appearance == Appearance.HIGH_CONTRAST }
    val mark = palette.control.toColor()
    for (pane in solved.panes) key(pane.id.value) {
        val at = pane.boundsDp
        Box(
            Modifier.layoutId(at).drawBehind {
                val shape = corners(at, solved.profile.widthDp, solved.profile.heightDp, WINDOW_CORNER.toPx())
                val window = Path().apply { addRoundRect(shape.copy(left = 0f, top = 0f, right = size.width, bottom = size.height)) }
                drawPath(window, paper)
                if (line != null) drawPath(window, line, style = Stroke(4.dp.toPx()))
            },
        ) {
            // Icons and names are for whoever holds the phone, so they have the phone's sizes.
            CompositionLocalProvider(LocalDensity provides outer) { WindowFace(pane.content, nameOf(pane.content), images) }
        }
    }
    for (divider in solved.dividers) key(divider.ref.splitPath, divider.ref.index) {
        Box(
            Modifier.layoutId(divider.boundsDp).drawBehind {
                val long = MARK_LONG.toPx()
                val thick = MARK_THICK.toPx()
                val mine = if (divider.axis == Axis.ROW) Size(thick, minOf(long, size.height)) else Size(minOf(long, size.width), thick)
                drawRoundRect(mark, Offset((size.width - mine.width) / 2, (size.height - mine.height) / 2), mine, CornerRadius(thick / 2))
            },
        )
    }
}

/** An app's icon, and its name where there is room for it. */
@Composable
private fun WindowFace(content: PaneContent, name: String, images: DashboardImages) {
    if (content == PaneContent.Empty) return
    BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 4.dp), contentAlignment = Alignment.Center) {
        val icon = (minOf(maxWidth, maxHeight) * 0.44f).coerceAtMost(LARGEST_ICON)
        val line = (NAME_SIZE * 1.25f * LocalDensity.current.fontScale).dp
        val room = maxHeight - icon - 20.dp
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (content is PaneContent.App) NamedAppFace(content.packageName, name, images, icon) else ContentIcon(content, images, icon)
            if (room >= line && this@BoxWithConstraints.maxWidth >= NAME_ROOM) Words(
                name, NAME_SIZE, FontWeight.Medium, LocalPalette.current.onSurface.toColor(), least = NAME_LEAST, lines = if (room >= line * 2) 2 else 1,
            )
        }
    }
}

@Composable
private fun NothingOpen(at: RectDp, outer: Density) {
    Box(Modifier.layoutId(at)) {
        CompositionLocalProvider(LocalDensity provides outer) {
            Box(Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
                Words(
                    stringResource(R.string.saved_dashboard_empty), 16f, FontWeight.Medium, LocalPalette.current.onSurfaceMuted.toColor(),
                    least = NAME_LEAST, lines = 4,
                )
            }
        }
    }
}

/** The places of the edge that are always there, where the car has them. What a message, a turn or a song would say isn't saved. */
@Composable
private fun Edge(container: AppContainer, solved: SolvedLayout) {
    val time by container.clockService.reading.collectAsStateWithLifecycle()
    // A safe start leaves the assistant out, and asking would make it.
    val talk = if (container.safeStart) false else container.assistant.enabled.collectAsStateWithLifecycle().value
    val bounds = solved.rail.boundsDp
    val places = remember(solved) { edgePlaces(bounds, vertical = solved.rail.dock != DockPosition.BOTTOM) }
    Box(Modifier.layoutId(places.getValue(EdgePlace.NOW)).padding(horizontal = 4.dp), contentAlignment = Alignment.Center) {
        Words(time, 40f, FontWeight.Bold, LocalPalette.current.onSurface.toColor(), least = 16f)
    }
    EdgeMark(R.drawable.ic_back, places.getValue(EdgePlace.LAST))
    if (talk) EdgeMark(R.drawable.ic_mic, places.getValue(EdgePlace.TALK))
    EdgeMark(R.drawable.ic_apps, places.getValue(EdgePlace.APPS))
}

/** Larger than on the real edge, or it would be a dot. */
@Composable
private fun EdgeMark(@DrawableRes icon: Int, at: RectDp) {
    Box(Modifier.layoutId(at), contentAlignment = Alignment.Center) {
        Icon(painterResource(icon), null, Modifier.size((minOf(at.width, at.height) * 0.58).dp), LocalPalette.current.onSurface.toColor())
    }
}

private fun HomeUiState.deskOf(car: String): CarDesk? = document?.takeIf { carKey == car }?.let { CarDesk(it, profile, live = true) }

/** Only reads. On the editors' own worker, so that it never meets a car that is just connecting or an edit that is being saved. */
private suspend fun savedDesk(context: Context, container: AppContainer, car: String): CarDesk {
    val display = withContext(Dispatchers.IO) { container.carDisplays.cars().firstOrNull { it.key == car }?.display }
    val document = withContext(container.controller.editorDispatcher) {
        FileCarScreenStores(context.filesDir.toPath().resolve(AppContainer.SCREENS_DIR), container.clock).peek(car)
    }
    return CarDesk(document, display ?: DisplayProfiles.WIDE_CAR, live = false)
}

/** So that an upright display leaves room for the rest of the page. */
private val TALLEST = 320.dp
private val BEZEL = 6.dp
private val FRAME = RoundedCornerShape(16.dp)
private val GLASS = RoundedCornerShape(10.dp)
private val FRAME_COLOR = ThemeResolver.palette(Appearance.NIGHT).background.toColor()

private val LARGEST_ICON = 48.dp
private val NAME_ROOM = 56.dp
private const val NAME_SIZE = 14f
private const val NAME_LEAST = 11f

/** The mark on the line between two windows, as it rests on the car's display. */
private val MARK_LONG = 56.dp
private val MARK_THICK = 4.dp
