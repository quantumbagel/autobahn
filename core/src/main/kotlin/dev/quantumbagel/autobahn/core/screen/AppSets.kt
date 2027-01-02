// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.screen

import kotlinx.serialization.Serializable

/** Only the windows in the layout belong to the set. The old tucked field is read during upgrades. */
@Serializable
data class AppSet(
    val id: Int, val layout: ScreenLayout, val ground: PaneId? = null, val tucked: List<Tucked> = emptyList(),
) {
    val members: List<Pane> get() = layout.panes
}

/** Geometry for a particular group of windows. It never keeps an app open. */
@Serializable
data class SavedSplit(val id: Int, val layout: ScreenLayout, val ground: PaneId? = null)

/** Earlier versions kept hidden windows in a set. Only the file reader needs these. */
@Serializable
data class Tucked(
    val ids: List<PaneId>, val was: ScreenLayout, val ground: PaneId? = null, val fullscreen: PaneId? = null,
)

/** One display's sets, the apps still open outside them, and recent sizes to use when the same windows meet again. */
@Serializable
data class SetShelf(
    val current: Int = 1,
    val at: Int = 0,
    val others: List<AppSet> = emptyList(),
    val previous: Int? = null,
    val ground: PaneId? = null,
    val resting: List<Pane> = emptyList(),
    val tucked: List<Tucked> = emptyList(),
    val splits: List<SavedSplit> = emptyList(),
)

/** A set where nothing is open yet: one empty window stands for that, as a layout always has a window. */
val ScreenLayout.isBare: Boolean get() = panes.all { it.content == PaneContent.Empty }

/** Every set in its order, the one on screen among them. */
val ScreenDocument.allSets: List<AppSet>
    get() = sets.others.toMutableList().apply { add(sets.at.coerceIn(0, size), AppSet(sets.current, layout, sets.ground, sets.tucked)) }

/** Each running app has one identity even if several sets show it. */
val ScreenDocument.openPanes: List<Pane>
    get() = (layout.panes + sets.others.flatMap { it.members } + sets.resting)
        .filter { it.content != PaneContent.Empty }.distinctBy { it.id }

/** The set that "last set" goes to: the one before this, or else any other. */
val ScreenDocument.lastSet: AppSet?
    get() = sets.others.firstOrNull { it.id == sets.previous } ?: sets.others.firstOrNull()

private fun PaneContent.sameThingAs(other: PaneContent): Boolean = when (this) {
    is PaneContent.App -> other is PaneContent.App && other.packageName == packageName
    is PaneContent.Tile -> other is PaneContent.Tile && other.tileId == tileId
    else -> this == other
}

/** The id [content] has or would get: the one it is open under, else a free one. */
fun ScreenDocument.paneIdFor(content: PaneContent): PaneId =
    openPanes.firstOrNull { it.content.sameThingAs(content) }?.id ?: freshId()

/** An id that nothing open has, in this set or another. */
internal fun ScreenDocument.freshId(): PaneId = freeId(openPanes.map { it.id } + layout.ids)

private fun freeId(taken: Collection<PaneId>): PaneId = generateSequence(1) { it + 1 }.map { PaneId("p$it") }.first { it !in taken }

/** This document with [layout] on screen as set [id], whatever was there. */
private fun ScreenDocument.showing(set: AppSet, others: List<AppSet>, at: Int, previous: Int?): ScreenDocument = copy(
    layout = set.layout, fullscreen = null,
    sets = sets.copy(
        current = set.id, at = at.coerceIn(0, others.size), others = others, ground = set.ground,
        previous = previous?.takeIf { id -> others.any { it.id == id } } ?: others.firstOrNull()?.id,
    ),
).rested()

/** Apps that fell out of every set rest, and those that are in one don't. The oldest are let go of when there are too many. */
internal fun ScreenDocument.rested(gone: List<Pane> = emptyList()): ScreenDocument {
    val inSets = allSets.flatMap { set -> set.members.map { it.id } }.toSet()
    val apps = (sets.resting + gone.filter { it.content is PaneContent.App }).filter { it.id !in inSets }
        .asReversed().distinctBy { it.id }.asReversed()
    return copy(sets = sets.copy(resting = apps.takeLast(ScreenLimits.MAX_RESTING)))
}

/**
 * What another display starts with: the sets that have room there ([fits]), and the one on screen here if it is among them. Apps that rest
 * here have no part in it. Null when no set has room.
 */
fun ScreenDocument.forDisplay(fits: (ScreenLayout) -> Boolean): ScreenDocument? {
    return keeping(allSets.filter { fits(it.layout) })?.let { it.copy(
        fullscreen = null, sets = it.sets.copy(resting = emptyList(), splits = emptyList()),
    ) }
}

/** This document with only [all] of its sets, as they are now. The one on screen gives way to the one before it when it is gone. */
private fun ScreenDocument.keeping(all: List<AppSet>): ScreenDocument? {
    val first = all.firstOrNull { it.id == sets.current } ?: all.firstOrNull { it.id == sets.previous } ?: all.firstOrNull() ?: return null
    val stays = first.id == sets.current
    return copy(
        layout = first.layout, fullscreen = fullscreen?.takeIf { stays && it in first.layout.ids },
        sets = sets.copy(
            current = first.id, at = all.indexOf(first), others = all - first,
            previous = sets.previous?.takeIf { p -> p != first.id && all.any { it.id == p } }, ground = first.ground,
        ),
    )
}

/** Match both id and content. Android can reuse a closed app's slot for a different app. */
internal fun SetShelf.splitFor(set: Int, panes: List<Pane>): SavedSplit? =
    splits.lastOrNull { it.id == set && it.layout.panes.size == panes.size && it.layout.panes.containsAll(panes) }

/** Remember a split when membership changes. No history entry can bring back a closed app or a deleted set. */
internal fun ScreenDocument.rememberSplits(before: ScreenDocument): ScreenDocument {
    val now = allSets.associateBy { it.id }
    val changed = before.allSets.filter { old ->
        val set = now[old.id]
        set != null && old.members.size > 1 && old.layout.ids.toSet() != set.layout.ids.toSet()
    }
    val open = openPanes.toSet()
    val keep = (sets.splits + changed.map { SavedSplit(it.id, it.layout, it.ground) })
        .filter { it.id in now && open.containsAll(it.layout.panes) }
        .asReversed().distinctBy { it.id to it.layout.ids.toSet() }.take(ScreenLimits.MAX_SETS).asReversed()
    return if (keep == sets.splits) this else copy(sets = sets.copy(splits = keep))
}

/** Another set on screen. One that is left with nothing in it is gone. */
internal fun ScreenDocument.visiting(id: Int): ScreenDocument? {
    val target = sets.others.firstOrNull { it.id == id } ?: return null
    val left = allSets.filter { it.id != sets.current || !it.layout.isBare }
    val others = left.filter { it.id != id }
    return showing(target, others, left.indexOfFirst { it.id == id }, previous = sets.current)
}

/** Insert relative to a stable neighbour so a scrolled strip and a reordered strip agree. */
internal fun ScreenDocument.withSet(layout: ScreenLayout, ground: PaneId?, shown: Boolean, before: Int?): ScreenDocument? {
    val all = allSets
    val at = when {
        before != null -> all.indexOfFirst { it.id == before }.takeIf { it >= 0 } ?: return null
        shown -> sets.at + 1
        else -> all.size
    }
    val set = AppSet((all.maxOfOrNull { it.id } ?: 0) + 1, layout, ground)
    if (this.layout.isBare) return showing(set.copy(id = sets.current), sets.others, sets.at, sets.previous)
    if (shown) return showing(set, all, at, previous = sets.current)
    val order = all.toMutableList().apply { add(at, set) }
    return copy(sets = sets.copy(
        at = order.indexOfFirst { it.id == sets.current }, others = order.filter { it.id != sets.current },
    )).rested()
}

/** Without set [id]. Its apps go on. A lone window on an otherwise empty dashboard has only Close app. */
internal fun ScreenDocument.withoutSet(id: Int): ScreenDocument? {
    val all = allSets
    val i = all.indexOfFirst { it.id == id }
    if (i < 0) return null
    val gone = all[i].members
    if (all.size == 1) {
        if (gone.size < 2) return null
        return copy(
            layout = ScreenLayout.single(Pane(freshId(), PaneContent.Empty)), fullscreen = null,
            sets = sets.copy(ground = null, splits = emptyList()),
        ).rested(gone)
    }
    val left = all - all[i]
    if (id != sets.current) {
        return copy(sets = sets.copy(
            others = sets.others.filter { it.id != id }, at = left.indexOfFirst { it.id == sets.current },
            previous = sets.previous?.takeIf { it != id },
        )).rested(gone)
    }
    val next = left.firstOrNull { it.id == sets.previous } ?: left[i.coerceAtMost(left.lastIndex)]
    return showing(next, left - next, left.indexOf(next), previous = null).rested(gone)
}

internal fun ScreenDocument.movingSet(id: Int, to: Int): ScreenDocument? {
    val all = allSets.toMutableList()
    val from = all.indexOfFirst { it.id == id }
    if (from < 0) return null
    all.add(to.coerceIn(0, all.lastIndex), all.removeAt(from))
    return copy(sets = sets.copy(others = all.filter { it.id != sets.current }, at = all.indexOfFirst { it.id == sets.current }))
}

/**
 * [content] in the window [id] of the set on screen. The window stays the one it is, unless another set knows it, or already knows
 * [content], by another: an app has one id wherever it is.
 */
internal fun ScreenDocument.replacing(id: PaneId, content: PaneContent): ScreenDocument {
    val there = layout.content(id)
    val open = openPanes.firstOrNull { it.content.sameThingAs(content) }?.id?.takeIf { it !in layout.ids }
    val now = if (there?.sameThingAs(content) == true) id else open ?: if (sets.others.any { set -> set.members.any { it.id == id } }) freshId() else id
    if (now == id) return copy(layout = layout.withContent(id, content))
    fun rename(node: LayoutNode): LayoutNode = when (node) {
        is LayoutNode.Leaf -> if (node.pane == id) node.copy(pane = now) else node
        is LayoutNode.Split -> node.copy(children = node.children.map(::rename))
    }
    return copy(
        layout = layout.copy(panes = layout.panes.map { if (it.id == id) Pane(now, content) else it }).mapArrangements(::rename),
        fullscreen = fullscreen?.let { if (it == id) now else it }, sets = sets.copy(ground = sets.ground?.let { if (it == id) now else it }),
    ).rested()
}

private fun ScreenLayout.leaving(id: PaneId): ScreenLayout? =
    if (id !in ids) this else if (panes.size == 1) null
    else copy(panes = panes.filterNot { it.id == id }).mapArrangements { it.without(id) ?: it }

/** What is left of each arrangement with only [ids], or null for nothing. */
internal fun ScreenLayout.keeping(ids: Collection<PaneId>): ScreenLayout? {
    val left = panes.filter { it.id in ids }
    if (left.isEmpty()) return null
    return (panes - left.toSet()).fold(this) { all, gone -> all.leaving(gone.id)!! }
}

/** Removing the same window always restores the same remaining group, however the window arrived. */
private fun SetShelf.without(set: AppSet, id: PaneId): AppSet? {
    if (id !in set.layout.ids) return set
    val left = set.layout.leaving(id) ?: return null
    if (left.panes.size == 1) {
        val only = left.panes.single()
        return AppSet(set.id, ScreenLayout.single(only), only.id)
    }
    val previous = splitFor(set.id, left.panes)
    return AppSet(set.id, previous?.layout ?: left, previous?.ground ?: set.ground?.takeUnless { it == id })
}

/** Remove one membership. The app stays open, including when the last window goes. */
internal fun ScreenDocument.takenOut(id: PaneId, from: Int): ScreenDocument? {
    val set = allSets.firstOrNull { it.id == from } ?: return null
    val pane = set.members.firstOrNull { it.id == id } ?: return null
    val left = sets.without(set, id)
    if (left == null) {
        if (sets.others.isNotEmpty()) return withoutSet(from)
        return copy(layout = ScreenLayout.single(Pane(freshId(), PaneContent.Empty)), fullscreen = null,
            sets = sets.copy(ground = null, splits = emptyList())).rested(listOf(pane))
    }
    return (if (from == sets.current) copy(layout = left.layout, fullscreen = fullscreen?.takeIf { it != id }, sets = sets.copy(ground = left.ground))
    else copy(sets = sets.copy(others = sets.others.map { if (it.id == from) left else it }))).rested(listOf(pane))
}

/** Closed everywhere. A set it was alone in goes with it, unless that is the only one. */
internal fun ScreenDocument.closing(id: PaneId): ScreenDocument {
    val before = sets.current
    val others = sets.others.mapNotNull { sets.without(it, id) }
    val here = sets.without(AppSet(before, layout, sets.ground), id)
    val ahead = allSets.takeWhile { it.id != before }.count { set -> others.any { it.id == set.id } }
    val next = copy(
        fullscreen = fullscreen?.takeIf { it != id },
        sets = sets.copy(
            others = others, at = ahead, previous = sets.previous?.takeIf { p -> others.any { it.id == p } },
            ground = here?.ground, resting = sets.resting.filterNot { it.id == id },
        ),
    )
    if (here != null) return next.copy(layout = here.layout)
    val bare = next.copy(layout = ScreenLayout.single(Pane(freeId(next.sets.others.flatMap { set -> set.members.map { it.id } } + id), PaneContent.Empty)))
    if (others.isEmpty()) return bare
    // As when the set itself is closed, stay next to its old position if the previous set has gone.
    val target = next.sets.previous ?: others[ahead.coerceAtMost(others.lastIndex)].id
    return bare.visiting(target)!!
}

/** The previewed tree becomes the set. Windows outside it keep running under Open. */
internal fun ScreenDocument.arranged(
    id: Int, root: LayoutNode, new: Map<PaneId, PaneContent>, ground: PaneId?, shape: DisplayShape,
): ScreenDocument? {
    val set = allSets.firstOrNull { it.id == id } ?: return null
    val ids = root.leaves()
    val open = openPanes.associateBy { it.id }
    val panes = ids.map { key -> set.members.firstOrNull { it.id == key } ?: open[key] ?: Pane(key, new[key] ?: return null) }
    val removed = set.members.filter { it.id !in ids }
    if (removed.size == 1 && ids.size + 1 == set.members.size && ids.toSet() == set.layout.ids.toSet() - removed.single().id) {
        return takenOut(removed.single().id, id)
    }
    val same = ids.toSet() == set.layout.ids.toSet()
    val old = set.layout.copy(panes = panes)
    val layout = when {
        same && (shape != DisplayShape.PORTRAIT || old.portrait != null) -> old.withArrangementFor(shape, root)
        same -> old.copy(portrait = root)
        else -> sets.splitFor(id, panes)?.layout?.takeIf { it.arrangementFor(shape) == root }
            ?: ScreenLayout(panes, wide = root).bothWays(shape, ground)
    }
    val stays = ground?.takeIf { it in ids } ?: set.ground?.takeIf { it in ids }
    val next = if (id == sets.current) copy(layout = layout, fullscreen = null, sets = sets.copy(ground = stays))
    else copy(sets = sets.copy(others = sets.others.map { if (it.id == id) AppSet(id, layout, stays) else it }))
    return next.rested(removed)
}

/** As it is on displays of [shape], and for the other way up what stands well there: two beside each other are too narrow on a phone that is turned. */
internal fun ScreenLayout.bothWays(shape: DisplayShape, ground: PaneId?): ScreenLayout {
    val root = arrangementFor(shape)
    return if (shape == DisplayShape.PORTRAIT) ScreenLayout(panes, wide = root.laidOut(ground), portrait = root)
    else ScreenLayout(panes, wide = root, portrait = root.stacked(ground))
}

/** For a display that is taller than wide: under each other, the ground first and what came to it nearest the lower edge. */
private fun LayoutNode.stacked(ground: PaneId?): LayoutNode {
    val ids = leaves()
    if (ids.size == 1) return withWeight(1.0)
    return LayoutNode.Split(Axis.COLUMN, ids.sortedBy { it != ground }.map { LayoutNode.Leaf(it) })
}

/** And for a wide one: the ground at the far side, the others in a column at the near one. */
private fun LayoutNode.laidOut(ground: PaneId?): LayoutNode {
    val ids = leaves()
    if (ids.size == 1) return withWeight(1.0)
    val far = ground?.takeIf { it in ids } ?: ids.first()
    val near = (ids - far).map { LayoutNode.Leaf(it) }
    return LayoutNode.Split(Axis.ROW, listOf(near.singleOrNull() ?: LayoutNode.Split(Axis.COLUMN, near), LayoutNode.Leaf(far, 1.5)))
}
