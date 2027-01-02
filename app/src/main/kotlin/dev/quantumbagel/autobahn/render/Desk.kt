// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.render

import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.quantumbagel.autobahn.core.arrange.Arranger
import dev.quantumbagel.autobahn.core.arrange.Line
import dev.quantumbagel.autobahn.core.arrange.Rest
import dev.quantumbagel.autobahn.core.arrange.SetMemory
import dev.quantumbagel.autobahn.core.arrange.Standing
import dev.quantumbagel.autobahn.core.geometry.RectDp
import dev.quantumbagel.autobahn.core.screen.LayoutNode
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.leaves

/** Where one window is drawn. It is laid out once, at its place in the document, and only drawn on its way there. */
@Stable
internal class WindowPose(all: Glides, at: RectDp) {
    private val x = Glide(all, at.x)
    private val y = Glide(all, at.y)
    private val w = Glide(all, at.width)
    private val h = Glide(all, at.height)

    val rect: RectDp get() = RectDp(x.value, y.value, w.value, h.value)
    val target: RectDp get() = RectDp(x.target, y.target, w.target, h.target)
    val moving: Boolean get() = x.moving || y.moving || w.moving || h.moving

    fun set(to: RectDp) {
        x.set(to.x)
        y.set(to.y)
        w.set(to.width)
        h.set(to.height)
    }

    fun to(to: RectDp) {
        x.to(to.x)
        y.to(to.y)
        w.to(to.width)
        h.to(to.height)
    }
}

/**
 * A line that is held, or on its way after it was let go. It has one number, how far it stands from where it is measured, and every
 * window it touches follows from that. So it can be caught and turned round at any moment.
 */
@Stable
internal class LineRun(all: Glides, val rules: Arranger, val from: Standing, val line: Line) {
    val rests: List<Rest> = rules.rests(from, line)
    val at = Glide(all, line.at)
    var held by mutableStateOf(true)
        internal set
    var aim by mutableStateOf(rules.choose(rests, line.at, 0.0))
        internal set
    internal var grabbedAt = line.at
    internal var committedAt = line.at

    /** The windows this line brings back that aren't on screen yet. */
    val coming: List<PaneId> = from.tree.leaves().let { here -> rests.flatMap { it.next.tree.leaves() }.distinct().filter { it !in here } }

    val range: ClosedFloatingPointRange<Double> get() = rests.first().at..rests.last().at

    // Every divider and window reads the same frame of this drag.
    private val positions by derivedStateOf { rules.pulled(from, line, at.value) }
    fun poses(): Map<PaneId, RectDp> = positions

    /** Who goes when it is let go here, and how near to that it is, 0 to 1. */
    fun leaving(): Map<PaneId, Float> = buildMap {
        for (r in rests) {
            val brink = r.brink ?: continue
            val near = ((at.value - brink) / ((r.at - brink) / 2)).coerceIn(0.0, 1.0).toFloat()
            val stay = r.next.tree.leaves()
            from.tree.leaves().filter { it !in stay }.forEach { put(it, if (r === aim) 1f else maxOf(near * 0.45f, this[it] ?: 0f)) }
        }
    }
}

/** [SetMemory] of one display, with the last [pictures] of its windows, which belong to the main thread. */
class DeskMemory : SetMemory() {
    internal val pictures = Pictures()
}

/**
 * The windows of one display while they move: where each is drawn now, and the line in the hand. There is one for as long as the display
 * is shown, whatever changes in the document, because a movement goes on through a change. Main thread.
 */
@Stable
internal class Desk(val glides: Glides = Glides(), private val memory: DeskMemory = DeskMemory()) {
    private val poses = mutableStateMapOf<PaneId, WindowPose>()

    var run by mutableStateOf<LineRun?>(null)
        private set

    /** A down that hasn't crossed the drag threshold yet also belongs to the old layout. */
    var dividerGeneration = 0L
        private set

    /** Even two releases at the same stop are separate gestures. */
    class Release(val run: LineRun, val rest: Rest) {
        internal var revision: Long? = null
    }

    var pending by mutableStateOf<Release?>(null)
        private set

    /** An edit already handed to the editor. A second release waits for its result. */
    var submitted by mutableStateOf<Release?>(null)
        private set

    val arranging = Arranging(glides)

    /** Windows on their way into the edge that the document has put away already. */
    val leaving = mutableStateMapOf<PaneId, WindowPose>()
    private var gone: PaneId? = null

    /** Where each window was laid out when the picture was taken that covers its app now. */
    val pictured = HashMap<PaneId, RectDp>()

    fun pose(id: PaneId): RectDp? = run?.poses()?.get(id) ?: poses[id]?.rect ?: leaving[id]?.rect

    fun moving(id: PaneId): Boolean = run != null || poses[id]?.moving == true

    /** It has shown something, so what changes from now on is seen changing. */
    var ready = false
        private set

    val still: Boolean get() = run == null && poses.values.none { it.moving }

    fun standing(id: Int, now: Standing): Standing = memory.standing(id, now)

    fun remember(id: Int, standing: Standing) = memory.remember(id, standing)

    fun forget(sets: Collection<Int>) = memory.forget(sets)

    /** The windows of the document are at [places]. Those that were there move, and new ones come in from [start]. */
    fun settle(
        places: Map<PaneId, RectDp>, animate: Boolean, committed: LayoutNode? = null, revision: Long? = null,
        start: (PaneId, RectDp) -> RectDp = { _, r -> r },
    ) {
        // A catch may outlive the release it overtook. An unrelated edit invalidates even a
        // held line: it would otherwise replace the new document with its original tree.
        val sent = submitted
        if (sent != null && sent.run === run && sent.rest.next.tree == committed && sent.revision?.plus(1) == revision) {
            sent.run.committedAt = sent.rest.at
            if (pending === sent) pending = null
        } else {
            dividerGeneration++
            arrive()
            pending = null
        }
        submitted = null
        for (id in poses.keys.filter { it !in places }) poses.remove(id)?.let { if (id == gone && animate && it.moving) leaving[id] = it }
        gone = null
        val live = run
        for ((id, r) in places) {
            val pose = poses.getOrPut(id) { leaving.remove(id) ?: WindowPose(glides, if (animate) start(id, r) else r) }
            when {
                // The line carries them. They take over from it when it has arrived.
                live != null -> Unit
                !animate -> pose.set(r)
                !pose.target.approximately(r, 0.01) || pose.moving -> pose.to(r)
            }
        }
        arranging.sent = null
        ready = true
    }

    /**
     * The windows are drawn at [places] before the document has them there, or instead. [into]: one that goes into the edge, and where that
     * ends. No app gets another size for it.
     */
    fun show(places: Map<PaneId, RectDp>, into: Pair<PaneId, RectDp>? = null) {
        arrive()
        gone = into?.first
        for ((id, r) in places + listOfNotNull(into)) poses[id]?.takeIf { !it.target.approximately(r, 0.01) }?.to(r)
    }

    /** Taken by a finger. Taken again on its way, it stops there and goes on from there. */
    fun grab(rules: Arranger, standing: Standing, line: Line): LineRun? {
        val going = run
        if (going != null && going.line.ref == line.ref && going.from.tree.leaves() == standing.tree.leaves()) {
            pending = null
            going.at.set(going.at.value)
            going.grabbedAt = going.at.value
            going.held = true
            return going
        }
        if (going != null) arrive()
        val next = LineRun(glides, rules, standing, line)
        if (next.rests.isEmpty()) return null
        run = next
        return next
    }

    /** [by] dp since it was taken, away from the edge or down. True when it would come to rest somewhere else now. */
    fun drag(by: Double): Boolean {
        val r = run?.takeIf { it.held } ?: return false
        r.at.set((r.grabbedAt + by).coerceIn(r.range))
        val aim = r.rules.choose(r.rests, r.at.value, 0.0)
        return (aim !== r.aim).also { if (it) r.aim = aim }
    }

    /** Let go at [speed]. Where it goes, which is what the document should say from now on. */
    fun release(speed: Double): Rest? {
        val r = run?.takeIf { it.held } ?: return null
        val aim = r.rules.choose(r.rests, r.at.value, speed)
        r.aim = aim
        r.held = false
        r.at.to(aim.at.coerceIn(r.range), speed, Glide.arrival(r.at.value, aim.at, speed))
        pending = Release(r, aim)
        return aim
    }

    /** Check again after copying the windows, even if the finger has chosen the same stop twice. */
    fun submit(release: Release, revision: Long): Boolean {
        if (pending !== release || run !== release.run || release.run.held || submitted != null) return false
        release.revision = revision
        submitted = release
        return true
    }

    /** The editor refused the edit, or the line is already at the chosen position. */
    fun finish(release: Release) {
        if (pending === release) pending = null
        if (submitted === release) submitted = null
    }

    /** A cancelled gesture changes nothing. */
    fun cancel() {
        val r = run?.takeIf { it.held } ?: return
        r.held = false
        r.at.to(r.committedAt, 0.0)
        r.aim = r.rests.minBy { kotlin.math.abs(it.at - r.committedAt) }
        pending = null
    }

    /** The line is where it was going, or something else needs the windows: each goes on by itself from where it is. */
    fun arrive(places: Map<PaneId, RectDp> = emptyMap()) {
        val r = run ?: return
        val now = r.poses()
        run = null
        pending = null
        for ((id, rect) in now) poses[id]?.let { pose ->
            pose.set(rect)
            places[id]?.takeIf { !it.approximately(rect, 0.01) }?.let(pose::to)
        }
    }
}
