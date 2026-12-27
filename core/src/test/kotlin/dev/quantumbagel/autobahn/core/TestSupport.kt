// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core

import dev.quantumbagel.autobahn.core.screen.Axis
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.LayoutNode
import dev.quantumbagel.autobahn.core.screen.Pane
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.RailConfig
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.ScreenLayout
import dev.quantumbagel.autobahn.core.screen.ThemeRef

/** A clock tests move by hand. */
class FakeClock(var now: Long = 1_000_000L) : Clock {
    override fun nowMillis(): Long = now

    fun advance(millis: Long) {
        now += millis
    }
}

fun id(value: String): PaneId = PaneId(value)

fun tile(tileId: String, config: Map<String, String> = emptyMap()): PaneContent = PaneContent.Tile(tileId, config)

fun app(pkg: String, mode: HostingMode = HostingMode.EMBEDDED, label: String? = null): PaneContent =
    PaneContent.App(pkg, mode, label)

fun pane(paneId: String, content: PaneContent): Pane = Pane(PaneId(paneId), content)

fun leaf(paneId: String, weight: Double = 1.0): LayoutNode = LayoutNode.Leaf(PaneId(paneId), weight)

fun row(vararg children: LayoutNode, weight: Double = 1.0): LayoutNode =
    LayoutNode.Split(Axis.ROW, children.toList(), weight)

fun column(vararg children: LayoutNode, weight: Double = 1.0): LayoutNode =
    LayoutNode.Split(Axis.COLUMN, children.toList(), weight)

fun doc(
    panes: List<Pane>,
    wide: LayoutNode,
    compact: LayoutNode? = null,
    revision: Long = 1,
    rail: RailConfig = RailConfig(),
    theme: ThemeRef = ThemeRef(),
): ScreenDocument =
    ScreenDocument(revision = revision, layout = ScreenLayout(panes, wide, compact), rail = rail, theme = theme)

/** Pane ids `a`, `b`, … side by side with the given contents. */
fun rowDoc(vararg contents: PaneContent, revision: Long = 1): ScreenDocument {
    val panes = contents.mapIndexed { i, c -> pane(('a' + i).toString(), c) }
    val wide = if (panes.size == 1) leaf("a") else LayoutNode.Split(Axis.ROW, panes.map { LayoutNode.Leaf(it.id) })
    return doc(panes, wide, revision = revision)
}
