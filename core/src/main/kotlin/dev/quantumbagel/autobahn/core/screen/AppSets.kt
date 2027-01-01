// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.screen

import kotlinx.serialization.Serializable

/**
 * Windows that stand together. [ground] is the one that stays put while others come and go. [tucked] is what was pushed into the edge, the
 * latest last: it is out of sight and still of this set. There is always a window that isn't.
 */
@Serializable
data class AppSet(val id: Int, val layout: ScreenLayout, val ground: PaneId? = null, val tucked: List<Tucked> = emptyList()) {
    /** Every window of the set, those that are tucked last. */
    val members: List<Pane> get() = layout.panes + tucked.flatMap { it.panes }
}

/** Windows that went into the edge together. [was] is the whole set as it stood before, so they come back to the place and size they had. */
@Serializable
data class Tucked(val ids: List<PaneId>, val was: ScreenLayout) {
    val panes: List<Pane> get() = was.panes.filter { it.id in ids }
}

/** Without [gone]. What is left empty is no longer there. */
internal fun List<Tucked>.less(gone: Collection<PaneId>): List<Tucked> =
    if (none { t -> t.ids.any { it in gone } }) this else map { it.copy(ids = it.ids - gone.toSet()) }.filter { it.ids.isNotEmpty() }

/**
 * The sets of a display besides the one on screen, which is [ScreenDocument.layout]. They keep themselves: leaving a set is all it
 * takes to have it saved.
 *
 * An app is one app, whichever sets it is in: it has the same [PaneId] in all of them, and a set only remembers where it stands.
 *
 * @param current the id of the set on screen, and [at] its place among all of them.
 * @param ground [AppSet.ground] of the set on screen, and [tucked] its [AppSet.tucked].
 * @param previous the set that was on screen before.
 * @param resting apps that are open and in no set, the latest last.
 */
@Serializable
data class SetShelf(
    val current: Int = 1,
    val at: Int = 0,
    val others: List<AppSet> = emptyList(),
    val previous: Int? = null,
    val ground: PaneId? = null,
    val resting: List<Pane> = emptyList(),
    val tucked: List<Tucked> = emptyList(),
)

/** A set where nothing is open yet: one empty window stands for that, as a layout always has a window. */
val ScreenLayout.isBare: Boolean get() = panes.all { it.content == PaneContent.Empty }

/** Every set in its order, the one on screen among them. */
val ScreenDocument.allSets: List<AppSet>
    get() = sets.others.toMutableList().apply { add(sets.at.coerceIn(0, size), AppSet(sets.current, layout, sets.ground, sets.tucked)) }

/** Everything that is open, each once: on screen, in another set, tucked, or resting. */
val ScreenDocument.openPanes: List<Pane>
    get() = (layout.panes + sets.others.flatMap { it.layout.panes } + (listOf(sets.tucked) + sets.others.map { it.tucked }).flatMap { all -> all.flatMap { it.panes } } + sets.resting)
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
        current = set.id, at = at.coerceIn(0, others.size), others = others, ground = set.ground, tucked = set.tucked,
        previous = previous?.takeIf { id -> others.any { it.id == id } } ?: others.firstOrNull()?.id,
    ),
).rested()

/** Apps that fell out of every set rest, and those that are in one don't. The oldest are let go of when there are too many. */
internal fun ScreenDocument.rested(gone: List<Pane> = emptyList()): ScreenDocument {
    val inSets = allSets.flatMap { set -> set.members.map { it.id } }.toSet()
    val apps = (sets.resting + gone.filter { it.content is PaneContent.App }).filter { it.id !in inSets }
        .asReversed().distinctBy { it.id }.asReversed()
    return copy(sets = sets.copy(resting = apps.takeLast(ScreenLimits.MAX_RESTING), tucked = sets.tucked.less(layout.ids)))
}

/**
 * What another display starts with: the sets that have room there ([fits]), and the one on screen here if it is among them. Apps that rest
 * here have no part in it. Null when no set has room.
 */
fun ScreenDocument.forDisplay(fits: (ScreenLayout) -> Boolean): ScreenDocument? =
    keeping(allSets.filter { fits(it.layout) })?.let { it.copy(fullscreen = null, sets = it.sets.copy(resting = emptyList())) }

/** This document with only [all] of its sets, as they are now. The one on screen gives way to the one before it when it is gone. */
private fun ScreenDocument.keeping(all: List<AppSet>): ScreenDocument? {
    val first = all.firstOrNull { it.id == sets.current } ?: all.firstOrNull { it.id == sets.previous } ?: all.firstOrNull() ?: return null
    val stays = first.id == sets.current
    return copy(
        layout = first.layout, fullscreen = fullscreen?.takeIf { stays && it in first.layout.ids },
        sets = sets.copy(
            current = first.id, at = all.indexOf(first), others = all - first,
            previous = sets.previous?.takeIf { p -> p != first.id && all.any { it.id == p } }, ground = first.ground, tucked = first.tucked,
        ),
    )
}

/** Another set on screen. One that is left with nothing in it is gone. */
internal fun ScreenDocument.visiting(id: Int): ScreenDocument? {
    val target = sets.others.firstOrNull { it.id == id } ?: return null
    val left = allSets.filter { it.id != sets.current || !it.layout.isBare }
    val others = left.filter { it.id != id }
    return showing(target, others, left.indexOfFirst { it.id == id }, previous = sets.current)
}

/** [layout] as a set of its own, after the one on screen, or last when it isn't [shown]. */
internal fun ScreenDocument.withSet(layout: ScreenLayout, ground: PaneId?, shown: Boolean): ScreenDocument {
    val set = AppSet((allSets.maxOfOrNull { it.id } ?: 0) + 1, layout, ground)
    // Nothing is open here yet, so the new one takes this place.
    if (this.layout.isBare) return showing(set.copy(id = sets.current), sets.others, sets.at, sets.previous)
    if (!shown) return copy(sets = sets.copy(others = sets.others + set)).rested()
    return showing(set, allSets, sets.at + 1, previous = sets.current)
}

/** Without set [id]. Its apps go on. Null when it is the only one. */
internal fun ScreenDocument.withoutSet(id: Int): ScreenDocument? {
    val all = allSets
    val i = all.indexOfFirst { it.id == id }
    if (i < 0 || all.size < 2) return null
    val gone = all[i].members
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

/** Without [id], which may be tucked. When only tucked windows are left the latest of them is back. Null when nothing is. */
private fun AppSet.leaving(id: PaneId): AppSet? {
    val rest = tucked.less(listOf(id))
    val stays = ground?.takeIf { it != id }
    layout.leaving(id)?.let { return copy(layout = it, ground = stays, tucked = rest) }
    val back = rest.lastOrNull() ?: return null
    return copy(layout = back.was.keeping(back.ids)!!, ground = null, tucked = rest.dropLast(1))
}

/** [id] out of set [from], and open still. A set it was alone in goes with it. Null when that is the only one, or doesn't have it. */
internal fun ScreenDocument.takenOut(id: PaneId, from: Int): ScreenDocument? {
    val set = allSets.firstOrNull { it.id == from } ?: return null
    val pane = set.members.firstOrNull { it.id == id } ?: return null
    val left = set.leaving(id) ?: return withoutSet(from)
    return (if (from == sets.current) copy(layout = left.layout, fullscreen = fullscreen?.takeIf { it != id }, sets = sets.copy(ground = left.ground, tucked = left.tucked))
    else copy(sets = sets.copy(others = sets.others.map { if (it.id == from) left else it }))).rested(listOf(pane))
}

/** Closed everywhere. A set it was alone in goes with it, unless that is the only one. */
internal fun ScreenDocument.closing(id: PaneId): ScreenDocument {
    val before = sets.current
    val others = sets.others.mapNotNull { it.leaving(id) }
    val here = AppSet(before, layout, sets.ground, sets.tucked).leaving(id)
    val ahead = allSets.takeWhile { it.id != before }.count { set -> others.any { it.id == set.id } }
    val next = copy(
        fullscreen = fullscreen?.takeIf { it != id },
        sets = sets.copy(
            others = others, at = ahead, previous = sets.previous?.takeIf { p -> others.any { it.id == p } },
            ground = here?.ground, tucked = here?.tucked.orEmpty(), resting = sets.resting.filterNot { it.id == id },
        ),
    )
    if (here != null) return next.copy(layout = here.layout)
    val bare = next.copy(layout = ScreenLayout.single(Pane(freeId(next.sets.others.flatMap { set -> set.members.map { it.id } } + id), PaneContent.Empty)))
    return if (others.isEmpty()) bare else bare.visiting(next.lastSet!!.id)!!
}

/**
 * The windows of [root], and only those, in set [id] on displays of [shape]. What goes is tucked if it is in [tuck], and else leaves the set
 * and rests; [new] is what its new windows show. The arrangement for the other way up follows when windows came or went, and is the one
 * there was when they only came back.
 */
internal fun ScreenDocument.arranged(
    id: Int, root: LayoutNode, new: Map<PaneId, PaneContent>, ground: PaneId?, shape: DisplayShape, tuck: Collection<PaneId> = emptyList(),
): ScreenDocument? {
    val set = allSets.firstOrNull { it.id == id } ?: return null
    val ids = root.leaves()
    val open = openPanes.associate { it.id to it.content }
    val panes = ids.map { Pane(it, set.layout.content(it) ?: open[it] ?: new[it] ?: return null) }
    val same = ids.toSet() == set.layout.ids.toSet()
    val old = set.layout.copy(panes = panes)
    val upright = shape == DisplayShape.PORTRAIT
    val layout = when {
        same && (!upright || old.portrait != null) -> old.withArrangementFor(shape, root)
        same -> old.copy(portrait = root)
        else -> set.tucked.lastOrNull { t -> t.ids.any { it in ids } }?.was?.keeping(ids)?.takeIf { it.panes.size == ids.size && it.portrait != null }?.copy(panes = panes)?.withArrangementFor(shape, root)
            ?: ScreenLayout(panes, wide = root).bothWays(shape, ground)
    }
    val away = set.layout.ids.filter { it in tuck && it !in ids }
    val tucked = set.tucked.less(ids + away) + listOfNotNull(Tucked(away, set.layout).takeIf { away.isNotEmpty() })
    val stays = ground?.takeIf { it in ids } ?: set.ground?.takeIf { it in ids }
    val next = if (id == sets.current) copy(layout = layout, fullscreen = null, sets = sets.copy(ground = stays, tucked = tucked))
    else copy(sets = sets.copy(others = sets.others.map { if (it.id == id) AppSet(id, layout, stays, tucked) else it }))
    return next.rested(set.layout.panes.filter { it.id !in ids })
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
