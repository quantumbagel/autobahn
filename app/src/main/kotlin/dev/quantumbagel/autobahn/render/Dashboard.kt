// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.render

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.geometry.RectDp
import dev.quantumbagel.autobahn.core.screen.DpSize
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.home.SurfaceIntent
import dev.quantumbagel.autobahn.panes.AppPaneContext
import dev.quantumbagel.autobahn.panes.AppPaneRender
import dev.quantumbagel.autobahn.panes.AppPaneShow
import dev.quantumbagel.autobahn.theme.Palette
import dev.quantumbagel.autobahn.theme.TextScaling
import dev.quantumbagel.autobahn.tiles.ExplainedPane
import dev.quantumbagel.autobahn.tiles.TileRenderers
import dev.quantumbagel.autobahn.windows.pane.AppPaneController

/** Microphone status shown inside Home. */
enum class RailTalk {
    IDLE,

    /** The microphone is open. */
    LISTENING,

    /** The assistant is working or speaking. */
    BUSY,
}

/** What the dashboard renderer needs about the moment, all immutable. Any host builds one. */
@Immutable
data class DashboardState(
    val document: ScreenDocument,
    val palette: Palette,
    /** App panes: their runtime slots, the mode, the driving gate, and whether this host runs them live. */
    val apps: AppPaneContext = AppPaneContext(),
    /**
     * Windows may be drawn moving to a new place. The live dashboards say so; pictures do not. Turning false ends a movement in the same
     * frame, and the change that comes with it, or with turning true, is simply there. Android's own animation switch counts too.
     */
    val motionAllowed: Boolean = false,
)

/**
 * How an app pane is drawn when it runs ([AppPaneShow.LIVE]) or shows `:windows`' "App windows is off" placeholder
 * ([AppPaneShow.OFF]). The app passes `:windows`' `AppPane`; [STATIC] (tests, hosts without App windows) explains.
 */
interface AppPaneRenderer {
    @Composable
    fun Content(render: AppPaneRender, pane: PaneModel, profile: DisplayProfile, send: (SurfaceIntent) -> Unit)

    companion object {
        val STATIC: AppPaneRenderer = object : AppPaneRenderer {
            @Composable
            override fun Content(
                render: AppPaneRender,
                pane: PaneModel,
                profile: DisplayProfile,
                send: (SurfaceIntent) -> Unit
            ) {
                ExplainedPane(render.label, stringResource(R.string.app_pane_preview), R.drawable.ic_window)
            }
        }
    }
}

/** The long-lived parts the renderer uses: `:core`'s solver (through the mapper), the tile and app pane renderers. */
class DashboardEnvironment(
    val mapper: RenderModelMapper,
    val tiles: TileRenderers,
    val appPanes: AppPaneRenderer = AppPaneRenderer.STATIC,
    /** A picked wallpaper and pinned apps' icons, loaded on demand. */
    val images: DashboardImages = DashboardImages.NONE,
    /** What the microphone is doing, read where Home is drawn. */
    val railTalk: @Composable () -> RailTalk = { RailTalk.IDLE },
    /** The rules for windows, with the editor's own solver and minimums. */
    val plans: DeskPlans = DeskPlans(LayoutSolver(), null),
    /** The least room a tile can be read in at text size 1, by its id. */
    val tileRoom: (String) -> DpSize? = { null },
)

/** Controllers only for this picture, not the other display showing the same pane id. */
internal val LocalResizeViews = staticCompositionLocalOf<MutableMap<PaneId, AppPaneController>?> { null }

/** Tap and long-press with an immediate pressed state (visible within a frame of touching down). */
internal fun Modifier.pressable(
    key: Any,
    interaction: MutableInteractionSource,
    onTap: (Offset) -> Unit,
    onLongPress: (() -> Unit)? = null,
): Modifier = pointerInput(key, onLongPress != null) {
    detectTapGestures(
        onPress = { offset ->
            val press = PressInteraction.Press(offset)
            interaction.emit(press)
            val released = tryAwaitRelease()
            interaction.emit(if (released) PressInteraction.Release(press) else PressInteraction.Cancel(press))
        },
        onLongPress = onLongPress?.let { action -> { _: Offset -> action() } },
        onTap = { onTap(it) },
    )
}

@Composable
internal fun tileDensity(least: DpSize?, pane: PaneModel, documentScale: Double): Density {
    val here = LocalDensity.current
    val scale = if (least == null) here.fontScale
    else TextScaling.inWindow(here.fontScale, documentScale, pane.bounds.width, pane.bounds.height, least)
    return remember(here, scale) { if (scale == here.fontScale) here else Density(here.density, scale) }
}

@Composable
internal fun paneTitle(pane: PaneModel, environment: DashboardEnvironment): String = kindTitle(pane.kind, environment)

@Composable
private fun kindTitle(kind: PaneKind, environment: DashboardEnvironment): String = when (kind) {
    is PaneKind.Tile -> stringResource(environment.tiles[kind.tileId].title)
    is PaneKind.App -> kind.label
    is PaneKind.External -> kind.label
    PaneKind.Empty -> stringResource(R.string.pane_empty)
}

/** What [cell] leaves free around this surface, on the sides `:core` means in every language. */
internal fun RectDp.insetIn(cell: RectDp): PaddingValues = PaddingValues.Absolute(
    left = (x - cell.x).coerceAtLeast(0.0).toFloat().dp,
    top = (y - cell.y).coerceAtLeast(0.0).toFloat().dp,
    right = (cell.right - right).coerceAtLeast(0.0).toFloat().dp,
    bottom = (cell.bottom - bottom).coerceAtLeast(0.0).toFloat().dp,
)
