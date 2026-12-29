// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.render

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.DividerRef
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.geometry.PaneSlot
import dev.quantumbagel.autobahn.core.geometry.RailLayout
import dev.quantumbagel.autobahn.core.geometry.RectDp
import dev.quantumbagel.autobahn.core.geometry.SolvedLayout
import dev.quantumbagel.autobahn.core.screen.Axis
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.Pane
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.RailItem
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.ScreenLayout
import dev.quantumbagel.autobahn.core.screen.lastSet
import dev.quantumbagel.autobahn.home.minimizedSlots
import dev.quantumbagel.autobahn.panes.AppPaneRender
import dev.quantumbagel.autobahn.panes.AppPaneShow
import dev.quantumbagel.autobahn.theme.Dash


/** What a pane draws, decided once here so the renderer never inspects documents. */
sealed interface PaneKind {
    data class Tile(val tileId: String, val config: Map<String, String>) : PaneKind

    /** An app that runs in the pane through App windows (`HostingMode.EMBEDDED`). */
    data class App(val packageName: String, val label: String) : PaneKind

    /** A widget, or an app hosted some way this build does not have (from an import, say): the pane says so. */
    data class External(val label: String) : PaneKind

    data object Empty : PaneKind
}

data class RailItemModel(val item: RailItem, val bounds: RectDp) {
    val id: String get() = item.id
}

data class RailModel(
    val dock: DockPosition,
    val bounds: RectDp,
    val items: List<RailItemModel>,
    /** The leading status/notifications target, even when a clock tile is visible. */
    val clock: RectDp,
) {
    val vertical: Boolean get() = dock == DockPosition.START || dock == DockPosition.END

    /** Between status and Back: the pins, or the edit tools. */
    val middle: RectDp get() = between(vertical, bounds, clock, items.first { it.item == RailItem.Back }.bounds)
}

private fun between(vertical: Boolean, rail: RectDp, status: RectDp, back: RectDp): RectDp =
    if (vertical) RectDp(rail.x, status.bottom, rail.width, (back.y - status.bottom).coerceAtLeast(0.0))
    else RectDp(status.right, rail.y, (back.x - status.right).coerceAtLeast(0.0), rail.height)

/**
 * The room for edit tools in the rail, between status and Back, in the host's own dp (a control of [Dash.TARGET] in it is
 * that size to a finger). [vertical] is a side rail: stack the tools; otherwise put them in a row.
 */
@Immutable
data class RailToolArea(val vertical: Boolean, val width: Dp, val height: Dp)

/**
 * The room [rail] has for edit tools when the surface is drawn at [scale], or null when two touch targets do not fit: a
 * car preset letterboxed on a phone. The host then keeps its tools outside the rail, and the pins stay.
 */
fun railToolArea(rail: RailLayout, scale: Float = 1f): RailToolArea? {
    val vertical = rail.dock == DockPosition.START || rail.dock == DockPosition.END
    val back = rail.items.first { it.item == RailItem.Back }.boundsDp
    return toolArea(vertical, between(vertical, rail.boundsDp, rail.clockDp, back), scale)
}

internal fun toolArea(vertical: Boolean, middle: RectDp, scale: Float): RailToolArea? {
    val area = RailToolArea(vertical, (middle.width * scale).toFloat().dp, (middle.height * scale).toFloat().dp)
    val along = if (vertical) area.height else area.width
    val across = if (vertical) area.width else area.height
    return area.takeIf { along >= Dash.TARGET * 2 && across >= Dash.TARGET }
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
) {
    /** Above the display: an app another one is switched in front of ([RenderModelMapper.switchTo]). */
    val offscreen: Boolean get() = bounds.bottom <= 0.0
}

data class DividerModel(val ref: DividerRef, val axis: Axis, val bounds: RectDp)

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
    val dividers: List<DividerModel>,
    val hidden: List<PaneId>,
) {
    val widthDp: Double get() = profile.widthDp
    val heightDp: Double get() = profile.heightDp

    /** The pane shown alone, when the document asks for one that exists. */
    val fullscreen: PaneId? get() = document.fullscreen?.takeIf { id -> panes.singleOrNull()?.id == id }


    fun pane(id: PaneId): PaneModel? = panes.firstOrNull { it.id == id }
}

/** The destination advertised by Home. Both faces still send the same Home command. */
internal enum class RailHome(@DrawableRes val icon: Int, @StringRes val action: Int) {
    APPS(R.drawable.ic_apps, R.string.rail_home_apps),
    DASHBOARD(R.drawable.ic_layout, R.string.rail_home_dashboard),
}

internal fun SurfaceModel.railHome(
    status: RailStatus = RailStatus(),
    editing: Boolean = false,
    overlay: Boolean = false,
    talk: RailTalk = RailTalk.IDLE,
): RailHome = if (status.homeOpen || editing || fullscreen != null || overlay || status.talkOpen || talk != RailTalk.IDLE) {
    RailHome.DASHBOARD
} else RailHome.APPS

/**
 * The same attempt for a view nobody sees: it stays bound, so the app keeps running, and nothing it could offer is
 * offered. A pane drawn as anything but [AppPaneShow.LIVE] gets no touch, Back or focus ([AppPaneRenderer]'s host asks
 * at every event), whichever app Home still remembers as focused.
 */
internal fun AppPaneRender.withoutInput(): AppPaneRender = copy(
    show = if (show == AppPaneShow.LIVE) AppPaneShow.OFF else show,
    interactionAllowed = false, offerOpenOnPhone = false, covered = null,
)

/** Only app windows own their input rectangle. Tiles and edit controls must keep the solver's hit targets. */
internal fun SurfaceModel.immersiveApp(): SurfaceModel {
    val app = panes.singleOrNull()?.takeIf { it.id == fullscreen && it.kind is PaneKind.App } ?: return this
    val full = RectDp(0.0, 0.0, widthDp, heightDp)
    // Preserve per-app compatibility insets (including the music player's 480 → 478 dp workaround).
    val surface = RectDp(
        app.surface.x - app.bounds.x, app.surface.y - app.bounds.y,
        widthDp - (app.bounds.width - app.surface.width), heightDp - (app.bounds.height - app.surface.height),
    )
    return copy(panes = listOf(app.copy(bounds = full, surface = surface)))
}

/**
 * Solved layout to [SurfaceModel]. Nothing about geometry is decided here: `:core`'s solver picks the arrangement and
 * the rail edge from the display's shape (an automatic rail sits at the bottom on portrait), and that is what is
 * drawn and hit-tested.
 */
class RenderModelMapper(private val solver: LayoutSolver) {

    fun build(doc: ScreenDocument, profile: DisplayProfile): SurfaceModel = map(doc, solver.solve(doc, profile))

    /**
     * The minimized windows that are apps, each at the cell it comes back to. They must stay composed: `:windows` closes an
     * app whose view leaves the composition. A tile keeps nothing in its view, so it is not kept.
     */
    internal fun minimizedApps(doc: ScreenDocument, profile: DisplayProfile): List<PaneModel> =
        doc.minimizedSlots(solver, profile).map(::paneOf).filter { it.kind is PaneKind.App }

    /**
     * The apps of [doc] that are open but not on screen: the minimized ones, and those behind a full screen window. Each
     * is at the cell it comes back to, so it stays composed for the same reason and is not resized either way.
     */
    internal fun parkedApps(doc: ScreenDocument, profile: DisplayProfile): List<PaneModel> {
        val behind = if (doc.fullscreen == null) emptyList() else {
            build(doc.copy(fullscreen = null), profile).panes.filter { it.id != doc.fullscreen && it.kind is PaneKind.App }
        }
        return minimizedApps(doc, profile).filter { it.id != doc.fullscreen } + behind
    }

    /**
     * The apps that are open and not in the set on screen, each at the place it comes back to, so that it stays composed and is not
     * laid out again on the way: in the last set if it is in that, else in the first that has it, else anywhere.
     */
    internal fun outOfSight(doc: ScreenDocument, profile: DisplayProfile): List<PaneModel> {
        val shown = doc.layout.shownPanes.map { it.id }.toMutableSet()
        val sets = listOfNotNull(doc.lastSet) + doc.sets.others
        return sets.distinct().flatMap { set -> build(doc.copy(layout = set.layout, fullscreen = null), profile).panes }
            .filter { it.kind is PaneKind.App && shown.add(it.id) }
    }

    /**
     * Where a temporary app [pkg] goes beside [doc]'s rail. It is solved as if the app were the only window, so it gets
     * the room `:core` keeps for hosted apps and, when it fills it ([full], or the whole display when [immersive]), that
     * app's compat insets too. A card in it is smaller than any size those insets are for.
     */
    internal fun guestRoom(
        doc: ScreenDocument, profile: DisplayProfile, pkg: String?, full: Boolean, immersive: Boolean,
    ): RectDp {
        val guest = Pane(PaneId("guest"), PaneContent.App(pkg ?: "guest", HostingMode.EMBEDDED))
        val alone = build(doc.copy(layout = ScreenLayout.single(guest), fullscreen = guest.id), profile)
        val pane = (if (immersive) alone.immersiveApp() else alone).panes.single()
        return if (full || immersive) pane.surface else pane.bounds
    }

    /** A render-only override. Keep the other bound apps measured offscreen under their original keys. */
    internal fun switchTo(base: SurfaceModel, pane: PaneId, pkg: String, immersive: Boolean): SurfaceModel {
        val document = base.document
        val content = document.layout.panes.singleOrNull { it.id == pane }?.content as? PaneContent.App
        if (content?.packageName != pkg || content.mode != HostingMode.EMBEDDED) return base
        val expanded = build(document.copy(fullscreen = pane), base.profile)
        val front = if (immersive) expanded.immersiveApp() else expanded
        val parked = base.panes.filter { it.id != pane && it.kind is PaneKind.App }.map {
            val shift = base.heightDp * 2
            it.copy(bounds = it.bounds.copy(y = it.bounds.y - shift), surface = it.surface.copy(y = it.surface.y - shift))
        }
        return front.copy(document = document, panes = parked + front.panes)
    }

    fun map(doc: ScreenDocument, solved: SolvedLayout): SurfaceModel = SurfaceModel(
        profile = solved.profile,
        document = doc,
        rail = RailModel(
            dock = solved.rail.dock,
            bounds = solved.rail.boundsDp,
            items = solved.rail.items.map { RailItemModel(it.item, it.boundsDp) },
            clock = solved.rail.clockDp,
        ),
        content = solved.contentDp,
        panes = solved.panes.map(::paneOf),
        dividers = solved.dividers.map { DividerModel(it.ref, it.axis, it.boundsDp) },
        hidden = solved.hidden,
    )

    private fun paneOf(slot: PaneSlot) =
        PaneModel(slot.id, slot.boundsDp, slot.surfaceDp, kindOf(slot.content), slot.densityDpi)

    companion object {
        fun kindOf(content: PaneContent): PaneKind = when (content) {
            is PaneContent.Tile -> PaneKind.Tile(content.tileId, content.config)
            is PaneContent.App ->
                if (content.mode == HostingMode.EMBEDDED) PaneKind.App(
                    content.packageName,
                    content.label ?: content.packageName
                )
                else PaneKind.External(content.label ?: content.packageName)

            is PaneContent.Widget -> PaneKind.External(content.label ?: content.provider.packageName)
            PaneContent.Empty -> PaneKind.Empty
        }

        /** A rail shortcut's visible name: its label, else the last part of the package name. */
        fun railLabel(item: RailItem.App): String =
            item.shortcut.label?.takeIf { it.isNotBlank() } ?: item.shortcut.packageName.substringAfterLast('.')
    }
}
