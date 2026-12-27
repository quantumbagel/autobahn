// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.render

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.absoluteOffset

import androidx.compose.foundation.layout.size

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.clock.ClockReading
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.RectDp

import dev.quantumbagel.autobahn.core.screen.RailConfig
import dev.quantumbagel.autobahn.core.screen.RailItem
import dev.quantumbagel.autobahn.core.tile.BuiltInTiles
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.TextScaling
import dev.quantumbagel.autobahn.theme.androidFontScale
import dev.quantumbagel.autobahn.theme.toColor
import dev.quantumbagel.autobahn.tiles.TileRenderers
import dev.quantumbagel.autobahn.ui.RailStatusMark
import dev.quantumbagel.autobahn.ui.tileIcon
import kotlinx.coroutines.flow.StateFlow

/** Read once per page, not once per candidate. No app host, tile Content, microphone or input handlers. */
internal class PreviewContent(
    val clock: ClockReading,
    val icons: Map<String, ImageBitmap?>,
    val tiles: TileRenderers,
)

@Composable
internal fun previewContent(
    rail: RailConfig,
    clock: StateFlow<ClockReading>,
    images: DashboardImages,
    tiles: TileRenderers,
): PreviewContent {
    val reading by clock.collectAsStateWithLifecycle()
    val icons by produceState<Map<String, ImageBitmap?>>(emptyMap(), rail.shortcuts, images) {
        value = rail.shortcuts.associate { it.packageName to images.appIcon(it.packageName) }
    }
    return PreviewContent(reading, icons, tiles)
}

internal fun DisplayProfile.previewScale(width: Dp, height: Dp): Float =
    minOf(width.value / widthDp, height.value / heightDp).toFloat().coerceAtLeast(0f)

/** The dashboard is Home unless a pinned app actually occupies the whole content area. */
internal fun SurfaceModel.previewActiveItem(): RailItem {
    val front = fullscreen?.let { pane(it)?.kind as? PaneKind.App } ?: return RailItem.Home
    return rail.items.firstOrNull { (it.item as? RailItem.App)?.shortcut?.packageName == front.packageName }?.item
        ?: RailItem.Home
}

/**
 * Use DashboardSurface's solved rectangles, not a second layout algorithm. Unlike its non-interactive mode this
 * drawing never composes the live tiles or installs child gestures. Only the enclosing choice is a touch target.
 * Scale geometry, but keep the marks legible and drop a label rather than shrinking or truncating it.
 */
@Composable
internal fun DashboardPreview(
    model: SurfaceModel,
    content: PreviewContent,
    scale: Float,
    active: Boolean = true,
    backdrop: DashboardImages? = null,
) {
    val palette = LocalPalette.current
    val theme = model.document.theme
    val density = LocalDensity.current
    val textScale = TextScaling.effective(theme.textScale, androidFontScale())
    val iconScale = theme.iconScale.toFloat()
    val wallpaper = theme.wallpaper.takeIf { backdrop != null }
    val alpha = if (wallpaperShows(wallpaper, palette)) 0.9f else 1f
    val index = if (active) model.previewActiveItem() else null
    fun Double.scaled() = (this * scale).toFloat().dp
    fun RectDp.frame() = Modifier.absoluteOffset(x.scaled(), y.scaled()).size(width.scaled(), height.scaled())
    Box(
        Modifier.size(model.widthDp.scaled(), model.heightDp.scaled())
            .clearAndSetSemantics { }
            .clip(RoundedCornerShape(Dash.windowCorner))
            .background(palette.background.toColor()),
        contentAlignment = AbsoluteAlignment.TopLeft,
    ) {
        if (backdrop != null) BackdropLayer(wallpaper, palette, backdrop)
        Box(model.rail.bounds.frame().background(palette.rail.toColor()))
        val clock = model.rail.clock
        val room = minOf(clock.width, clock.height).scaled()
        Box(clock.frame(), contentAlignment = Alignment.Center) {
            CompositionLocalProvider(LocalDensity provides Density(density.density, textScale)) {
                RailStatusMark(
                    time = content.clock.time.takeIf { room >= 44.dp * textScale },
                    iconSize = minOf(room * 0.65f, 22.dp * maxOf(scale, 0.4f)),
                )
            }
        }
        model.rail.items.forEach { slot ->
            val item = slot.item
            val app = item as? RailItem.App
            val icon = app?.let { content.icons[it.shortcut.packageName] }
            val side = minOf(slot.bounds.width, slot.bounds.height).scaled()
            val glyph = minOf(side * 0.75f, (if (app == null) 30.dp else 44.dp) * maxOf(scale, 0.4f) * iconScale)
            Box(slot.bounds.frame(), contentAlignment = Alignment.Center) {
                if (icon != null) {
                    Image(icon, contentDescription = null, modifier = Modifier.size(glyph))
                } else {
                    val mark = when (item) {
                        RailItem.Home -> model.railHome().icon
                        RailItem.Back -> R.drawable.ic_back
                        RailItem.Talk -> return@Box
                        is RailItem.App -> R.drawable.ic_window
                    }
                    val dim = item == RailItem.Back && model.fullscreen == null
                    Icon(
                        painterResource(mark),
                        null,
                        Modifier.size(glyph),
                        palette.onRail.toColor().copy(alpha = if (dim) 0.32f else 1f)
                    )
                }
                if (item == index) RailIndex(model.rail, primary = true)
            }
        }
        CompositionLocalProvider(LocalDensity provides Density(density.density, textScale)) {
            val shape = RoundedCornerShape(Dash.windowCorner * scale)
            model.panes.forEach { pane ->
                Box(pane.bounds.frame().clip(shape).background(palette.surface.toColor().copy(alpha = alpha))) {
                    val room = minOf(pane.bounds.width, pane.bounds.height).scaled()
                    PaneMark(pane.kind, content, iconScale, large = room >= 160.dp)
                }
            }
        }
    }
}

@Composable
private fun PaneMark(kind: PaneKind, content: PreviewContent, iconScale: Float, large: Boolean) {
    val palette = LocalPalette.current
    val tile = kind as? PaneKind.Tile
    val clock = tile?.tileId == BuiltInTiles.CLOCK
    val icon = when (kind) {
        is PaneKind.Tile -> tileIcon(kind.tileId)
        PaneKind.Empty -> R.drawable.ic_add
        else -> R.drawable.ic_window
    }
    val label = when (kind) {
        is PaneKind.Tile -> stringResource(content.tiles[kind.tileId].title)
        is PaneKind.App -> kind.label
        is PaneKind.External -> kind.label
        PaneKind.Empty -> stringResource(R.string.pane_empty)
    }
    val time = content.clock
    val type = MaterialTheme.typography
    val style = when {
        clock && large -> type.displayMedium
        clock -> type.headlineSmall
        large -> type.titleLarge
        else -> type.labelMedium
    }
    val markSize = if (large) 32.dp else 24.dp
    Layout(content = {
        Icon(painterResource(icon), null, Modifier.size(markSize * iconScale), palette.onSurface.toColor())
        Text(
            if (clock) listOfNotNull(time.time, time.dayPeriod).joinToString(" ") else label,
            style = style,
            color = palette.onSurface.toColor(), maxLines = 1,
        )
    }) { children, constraints ->
        val w = constraints.maxWidth
        val h = constraints.maxHeight
        val gap = Dash.space1.roundToPx()
        val mark = children.first().measure(Constraints(maxWidth = minOf(w, h), maxHeight = minOf(w, h)))
        val text = children.last().measure(Constraints())
        val fits = text.width + 2 * gap <= w && text.height + 2 * gap <= h
        val both = fits && !clock && mark.height + text.height + 3 * gap <= h
        layout(w, h) {
            when {
                clock && fits -> text.place((w - text.width) / 2, (h - text.height) / 2)
                both -> {
                    val top = (h - mark.height - gap - text.height) / 2
                    mark.place((w - mark.width) / 2, top)
                    text.place((w - text.width) / 2, top + mark.height + gap)
                }

                else -> mark.place((w - mark.width) / 2, (h - mark.height) / 2)
            }
        }
    }
}
