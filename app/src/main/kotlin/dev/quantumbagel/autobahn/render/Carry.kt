// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.render

import android.content.res.Resources
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.core.arrange.Arranger
import dev.quantumbagel.autobahn.core.arrange.Drop
import dev.quantumbagel.autobahn.core.arrange.Lack
import dev.quantumbagel.autobahn.core.arrange.Outcome
import dev.quantumbagel.autobahn.core.arrange.Standing
import dev.quantumbagel.autobahn.core.geometry.RectDp
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.Side
import dev.quantumbagel.autobahn.core.screen.leaves
import kotlin.math.hypot

/** Where an app in the hand would go. [set] null is a new set, and [next] null means nothing would change, unless it goes [out] of that set. */
internal data class Aim(
    val set: Int?, val next: Standing? = null, val outcome: Outcome? = null, val lack: Lack? = null, val drop: Drop? = null, val out: Boolean = false,
    val before: Int? = null,
) {
    fun sameAs(other: Aim?): Boolean = other != null && before == other.before && set == other.set && out == other.out && lack == other.lack && (next == null) == (other.next == null) &&
            (next == null || (next.tree == other.next?.tree && outcome == other.outcome))
}

/**
 * An app taken up in the set view. A set's picture is the set itself, only smaller: the same places, judged by the same rules as at full
 * size, and its windows give way in the picture. Everything is in dp of the display.
 */
@Stable
internal class Carry(
    glides: Glides, val content: PaneContent, val id: PaneId, private val rules: Arranger, private val standings: Map<Int, Standing?>,
    x: Double, y: Double, /** It was taken from further along, so the sets came to it, not it to them. */ private val far: Boolean,
    /** The set it is taken out of. The only remaining icon is dragged with its set. */
    val from: Int? = null,
) {
    private val fromX = x
    private val fromY = y

    /** The finger, and the icon, which swings up beside it. */
    var fingerX = x
        private set
    var fingerY = y
        private set
    val x = Glide(glides, x)
    val y = Glide(glides, y)
    val on = Glide(glides, 1.0, 0.2, 0.004)
    var held by mutableStateOf(true)
    var aim by mutableStateOf<Aim?>(null)
    private var armed = false

    /** Each set without it, once it was over one. */
    private inner class Within(val now: Standing) {
        val moved = id in now.tree.leaves()
        val base: Standing? = if (moved) rules.without(now, id) else now
        val hand: Arranger.Hand? = rules.take(now, id)
    }

    private val pictures = HashMap<Int, Within?>()

    fun move(x: Double, y: Double) {
        fingerX = x
        fingerY = y
        if (this.x.moving) this.x.to(x - ASIDE) else this.x.set(x - ASIDE)
        if (this.y.moving) this.y.to(y - ABOVE) else this.y.set(y - ABOVE)
    }

    /** What letting go here would do. [fresh] includes the New set button. */
    fun over(strip: Strip, plan: FarPlan, fresh: List<RectDp>): Aim? {
        // Once the picker closes only the expanded set can receive the drop. The grid and
        // neighbouring previews may still be passing under the finger on their way out.
        strip.placingIn?.let { key ->
            if (!plan.content.holds(fingerX, fingerY)) return null
            return inPicture(key, strip.spot(key, plan), plan)
        }
        if (!strip.open) return null
        val moved = hypot(fingerX - fromX, fingerY - fromY)
        if ((far || from != null) && !armed && moved < if (far) 40 else 24) return null
        armed = true
        if (fresh.any { fingerX in it.x..it.right && fingerY in it.y..it.bottom }) return Aim(null)
        // Gaps take precedence over the padded edges of both neighbouring pictures.
        for (key in strip.order) {
            if (strip.gapBefore(key, plan)?.holds(fingerX, fingerY) == true) return Aim(null, before = key)
        }
        val beside = if (plan.upright) AppRun.ICONS + AppRun.SHUT + 24 else 64.0
        for (key in strip.order) {
            val spot = strip.spot(key, plan)
            val picture = RectDp(spot.x, spot.y, plan.content.width * spot.scale, plan.content.height * spot.scale)
            if (picture.out(8.0).holds(fingerX, fingerY)) return inPicture(key, spot, plan)
            if (!picture.inwards(plan, beside).holds(fingerX, fingerY)) continue
            // On the icons beside it: wherever there is room. Back among those it came from, it stays.
            if (key == from) return null
            val base = within(key)?.base ?: return Aim(key)
            val seat = rules.seat(base, id)
            if (seat.outcome is Outcome.Instead) return Aim(key, lack = Lack.Full(base.tree.leaves().size))
            return Aim(key, seat.next, seat.outcome)
        }
        if (strip.emptyTail(plan)?.holds(fingerX, fingerY) == true) return Aim(null)
        // Out of its set, and into none.
        return if (from == null) null else Aim(from, standings[from]?.let { if (id in it.tree.leaves()) rules.without(it, id) else it }, out = true)
    }

    private fun within(key: Int): Within? = pictures.getOrPut(key) { standings[key]?.let(::Within) }

    private fun inPicture(key: Int, spot: Spot, plan: FarPlan): Aim {
        val here = within(key) ?: return Aim(key)
        if (here.base == null) return Aim(key)
        val hand = here.hand ?: return Aim(key)
        val drop = hand.over(
            plan.content.x + ((fingerX - spot.x) / spot.scale).coerceIn(1.0, plan.content.width - 1),
            plan.content.y + ((fingerY - spot.y) / spot.scale).coerceIn(1.0, plan.content.height - 1),
            aim?.takeIf { it.set == key }?.drop,
        )
        // A deliberate drop on the centre can replace a window. A failed attempt to split it cannot.
        if (drop.outcome is Outcome.Instead && drop.lack != null) return Aim(key, lack = drop.lack)
        return Aim(key, drop.next, drop.outcome, drop.lack, drop)
    }

    private fun RectDp.holds(px: Double, py: Double) = px in x..right && py in y..bottom
    private fun RectDp.out(by: Double) = RectDp(x - by, y - by, width + 2 * by, height + 2 * by)

    /** The strip beside a picture, on the side away from the edge, where its icons are. */
    private fun RectDp.inwards(plan: FarPlan, by: Double): RectDp = when (plan.dock) {
        DockPosition.START -> copy(x = right, width = by)
        DockPosition.END -> copy(x = x - by, width = by)
        DockPosition.BOTTOM -> copy(y = y - by, height = by)
    }

    internal companion object {
        const val ASIDE = 0.0
        const val ABOVE = 30.0
    }
}

/** In words what a change comes down to. [name] is what a window is called. */
internal fun Outcome.words(res: Resources, name: (PaneId) -> String): String {
    fun all(ids: List<PaneId>) = if (ids.size == 2) res.getString(R.string.desk_both, name(ids[0]), name(ids[1])) else ids.joinToString { name(it) }
    return when (this) {
        is Outcome.Beside -> res.getString(
            when (side) {
                Side.START -> R.string.desk_left_of
                Side.END -> R.string.desk_right_of
                Side.TOP -> R.string.desk_above
                Side.BOTTOM -> R.string.desk_under
            },
            all(on),
        )

        is Outcome.Instead -> res.getString(R.string.desk_instead, name(of))
        is Outcome.Swap -> res.getString(R.string.desk_swap, name(with))
        is Outcome.Only -> res.getString(R.string.desk_only, all(left))
        is Outcome.Without -> res.getString(R.string.desk_without, all(gone))
        is Outcome.More -> res.getString(R.string.desk_more, all(of))
        is Outcome.Less -> res.getString(R.string.desk_less, name(of))
        Outcome.Even -> res.getString(R.string.desk_even)
        Outcome.Here -> res.getString(R.string.desk_here)
    }
}

internal fun Lack.words(res: Resources, name: (PaneId) -> String): String = when (this) {
    is Lack.Full -> res.getQuantityString(R.plurals.desk_full, most, most)
    is Lack.NoRoom -> res.getString(
        when (side) {
            Side.START -> if (another) R.string.desk_no_more_left else R.string.desk_no_room_left
            Side.END -> if (another) R.string.desk_no_more_right else R.string.desk_no_room_right
            Side.TOP -> if (another) R.string.desk_no_more_above else R.string.desk_no_room_above
            Side.BOTTOM -> if (another) R.string.desk_no_more_under else R.string.desk_no_room_under
        },
        name(on),
    )
}
