// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.headless

import dev.quantumbagel.autobahn.core.compat.CompatProfiles
import dev.quantumbagel.autobahn.core.edit.ScreenEditor
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.DividerRef
import dev.quantumbagel.autobahn.core.geometry.HitTarget
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.geometry.SolvedLayout
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.RailItem
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.store.ScreenStore
import dev.quantumbagel.autobahn.core.tile.TapEffect
import dev.quantumbagel.autobahn.core.tile.TileRegistry
import dev.quantumbagel.autobahn.core.tile.TileTap

/** What a tap did. */
sealed interface TapResult {
    data class Rail(val item: RailItem) : TapResult

    /** A tile pane: its registered tap handler ran and returned [effect]. */
    data class Tile(val pane: PaneId, val tileId: String, val effect: TapEffect) : TapResult

    /** A pane that is not a tile (app, widget, empty); the host decides, e.g. after checking its input permit. */
    data class OtherPane(val pane: PaneId, val content: PaneContent) : TapResult

    data class Divider(val ref: DividerRef) : TapResult

    data object RailBackground : TapResult

    data object Outside : TapResult
}

/**
 * The dashboard without a renderer: a document solved on [profile], and taps in display pixels resolved to a rail item
 * or a pane, running tile tap handlers from the [registry]. The Android renderer and the car link feed their touches
 * through this same path, so a test here proves what a tap on the car does.
 *
 * **Which document it hit-tests** depends on how it is built; the document is read again on every call, so it follows
 * edits:
 *
 * | Constructor                                | Document                                                                      |
 * | ------------------------------------------ | ----------------------------------------------------------------------------- |
 * | `HeadlessDashboard(editor, registry, profile)`       | the editor's **live** screen: saved, plus any temporary (mid-edit, unsaved) changes |
 * | `HeadlessDashboard(store, registry, profile)`        | the store's **saved** head only; temporary changes are invisible to it        |
 * | `HeadlessDashboard({ document }, registry, profile)` | whatever the lambda returns (a presented or transformed copy, a test document) |
 *
 * What is drawn while a person is editing is the live screen, so a renderer or a car link that must hit-test what the
 * person sees uses the editor form.
 */
class HeadlessDashboard(
    private val document: () -> ScreenDocument,
    private val registry: TileRegistry,
    private val profile: DisplayProfile,
    compat: CompatProfiles = CompatProfiles.builtIn(),
) {
    /** The **saved** head of [store] (temporary changes are not in a store). See the table on the class. */
    constructor(store: ScreenStore, registry: TileRegistry, profile: DisplayProfile) :
            this({ store.read().head.document }, registry, profile)

    /** The **live** screen of [editor], temporary changes included. See the table on the class. */
    constructor(
        editor: ScreenEditor,
        registry: TileRegistry,
        profile: DisplayProfile,
        compat: CompatProfiles = CompatProfiles.builtIn(),
    ) : this({ editor.live }, registry, profile, compat)

    private val solver = LayoutSolver(compat)

    /** The document as it is now, solved on this dashboard's display. */
    fun layout(): SolvedLayout = solver.solve(document(), profile)

    fun tap(xPx: Int, yPx: Int): TapResult {
        val solved = layout()
        return when (val hit = solved.hitTest(xPx, yPx)) {
            is HitTarget.Rail -> TapResult.Rail(hit.item)
            HitTarget.RailBackground -> TapResult.RailBackground
            is HitTarget.Divider -> TapResult.Divider(hit.ref)
            HitTarget.Outside -> TapResult.Outside
            is HitTarget.Pane -> {
                val content = hit.content
                if (content is PaneContent.Tile) {
                    val size = solved.pane(hit.id)?.boundsDp
                    val tap = TileTap(
                        hit.id, content.config, hit.xDp, hit.yDp,
                        widthDp = size?.width ?: 0.0, heightDp = size?.height ?: 0.0,
                    )
                    val effect = registry[content.tileId]?.onTap(tap) ?: TapEffect.None
                    TapResult.Tile(hit.id, content.tileId, effect)
                } else {
                    TapResult.OtherPane(hit.id, content)
                }
            }
        }
    }
}
