// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.render

import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.geometry.PaneSlot
import dev.quantumbagel.autobahn.core.geometry.RectDp
import dev.quantumbagel.autobahn.core.geometry.SolvedLayout
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.ScreenLayout
import dev.quantumbagel.autobahn.core.screen.lastSet
import dev.quantumbagel.autobahn.panes.AppPaneRender
import dev.quantumbagel.autobahn.panes.AppPaneShow


/** What a pane draws, decided once here so the renderer never inspects documents. */
sealed interface PaneKind {
    data class Tile(val tileId: String) : PaneKind

    /** An app that runs in the pane through App windows (`HostingMode.EMBEDDED`). */
    data class App(val packageName: String, val label: String) : PaneKind

    /** An app hosted some way this build does not have (from an import, say): the pane says so. */
    data class External(val label: String) : PaneKind

    data object Empty : PaneKind
}

data class RailModel(val dock: DockPosition, val bounds: RectDp) {
    val vertical: Boolean get() = dock == DockPosition.START || dock == DockPosition.END
}

/**
 * One pane: its cell [bounds] (hit-testing and fit), the [surface] its content is drawn in after `:core`'s per-app
 * compat profile, and the density that content sees ([densityDpi], the profile's unless a compat profile changes it).
 */
data class PaneModel(
    val id: PaneId,
    val bounds: RectDp,
    val surface: RectDp,
    val kind: PaneKind,
    val densityDpi: Int = 160,
)

/**
 * Everything one host draws: exact rectangles in the profile's dp, straight from `:core`'s [SolvedLayout]. Compose
 * places children at these rectangles (rounded to pixels by `:core`'s own `RectDp.toPx`), so the phone, the car output
 * and the preview show the same geometry the car's taps are hit-tested against.
 */
data class SurfaceModel(
    val profile: DisplayProfile,
    val document: ScreenDocument,
    val rail: RailModel,
    val content: RectDp,
    val panes: List<PaneModel>,
) {
    val widthDp: Double get() = profile.widthDp
    val heightDp: Double get() = profile.heightDp

    fun pane(id: PaneId): PaneModel? = panes.firstOrNull { it.id == id }
}

/**
 * The same attempt for a view nobody sees: it stays bound, so the app keeps running, and nothing it could offer is
 * offered. A pane drawn as anything but [AppPaneShow.LIVE] gets no touch, Back or focus ([AppPaneRenderer]'s host asks
 * at every event), whichever app Home still remembers as focused.
 */
internal fun AppPaneRender.withoutInput(): AppPaneRender = copy(
    show = if (show == AppPaneShow.LIVE) AppPaneShow.OFF else show,
    interactionAllowed = false, offerOpenOnPhone = false, covered = null,
)

/**
 * Solved layout to [SurfaceModel]. Nothing about geometry is decided here: `:core`'s solver picks the arrangement and
 * the rail edge from the display's shape (an automatic rail sits at the bottom on portrait), and that is what is
 * drawn and hit-tested.
 */
class RenderModelMapper(private val solver: LayoutSolver) {

    fun build(doc: ScreenDocument, profile: DisplayProfile): SurfaceModel = map(doc, solver.solve(doc, profile))

    /**
     * Every app that is open and not on screen, as it is laid out in the set that has it, or as it was [seen] last. One that rests in no set
     * keeps its size too: an app that isn't looked at has no reason to be laid out again.
     */
    internal fun outOfSight(doc: ScreenDocument, profile: DisplayProfile, seen: Map<PaneId, PaneModel> = emptyMap()): List<PaneModel> {
        val shown = build(doc, profile).panes.map { it.id }.toMutableSet()
        val sets = listOf(doc.layout) + (listOfNotNull(doc.lastSet) + doc.sets.others).map { it.layout }.distinct()
        val inSets = sets.flatMap { build(doc.copy(layout = it, fullscreen = null), profile).panes }
        val resting = doc.sets.resting.mapNotNull { pane ->
            seen[pane.id] ?: build(doc.copy(layout = ScreenLayout.single(pane), fullscreen = null), profile).panes.singleOrNull()
        }
        return (inSets + resting).filter { it.kind is PaneKind.App && shown.add(it.id) }
    }

    fun map(doc: ScreenDocument, solved: SolvedLayout): SurfaceModel = SurfaceModel(
        profile = solved.profile,
        document = doc,
        rail = RailModel(solved.rail.dock, solved.rail.boundsDp),
        content = solved.contentDp,
        panes = solved.panes.map(::paneOf),
    )

    private fun paneOf(slot: PaneSlot) =
        PaneModel(slot.id, slot.boundsDp, slot.surfaceDp, kindOf(slot.content), slot.densityDpi)

    companion object {
        fun kindOf(content: PaneContent): PaneKind = when (content) {
            is PaneContent.Tile -> PaneKind.Tile(content.tileId)
            is PaneContent.App ->
                if (content.mode == HostingMode.EMBEDDED) PaneKind.App(
                    content.packageName,
                    content.label ?: content.packageName
                )
                else PaneKind.External(content.label ?: content.packageName)

            PaneContent.Empty -> PaneKind.Empty
        }
    }
}
