// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.arrange

import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.RectDp
import dev.quantumbagel.autobahn.core.screen.Axis
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.core.screen.LayoutNode
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.Side
import dev.quantumbagel.autobahn.core.screen.leaves
import kotlin.math.abs
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The rules for windows against the design prototype they were worked out in. `still.json` holds what that answered for arrangements on
 * each display: where every window stands, where each line can rest and which place a throw reaches, where a tapped app goes, and what
 * letting go over a window does.
 */
class ArrangerTest {
    private val wrong = mutableListOf<String>()

    @Test
    fun answersAsTheDesignDoes() {
        val text = checkNotNull(javaClass.getResource("/arrange/still.json")).readText()
        var answers = 0
        for (d in Json.parseToJsonElement(text).jsonArray.map { it.jsonObject }) {
            val room = room(d)
            val rules = Arranger(room)
            val apps = d["apps"]!!.jsonArray.map { PaneId(it.text) }
            for (case in d["cases"]!!.jsonArray.map { it.jsonObject }) {
                val written = case["now"]!!.text
                val (tree, ground) = written.split(' ')
                // In the design any app that is open and not on screen was behind the edge, and only beside a window by itself.
                val now = parse(tree).let { t -> rules.standing(t, PaneId(ground), if (t is LayoutNode.Leaf) apps.filter { it != t.pane }.map { Tuck(listOf(it)) } else emptyList()) }
                val where = "${d["display"]!!.text} ${d["edge"]!!.text} $written"
                fun same(what: String, expected: String, actual: String) {
                    answers++
                    if (!alike(expected, actual)) wrong += "$where\n    $what\n    design: $expected\n    here:   $actual"
                }
                rules.places(now).forEach { (id, r) ->
                    same("place of $id", case["rects"]!!.jsonObject[id.value]!!.jsonArray.joinToString(" ") { it.text }, "${r.x} ${r.y} ${r.width} ${r.height}")
                }
                val lines = rules.lines(now)
                val expected = case["lines"]!!.jsonArray.map { it.jsonObject }
                assertEquals("$where: lines", expected.size, lines.size)
                for ((e, line) in expected.zip(lines)) {
                    val key = line.ref?.let { (it.splitPath + it.index).joinToString(".") } ?: "edge"
                    same("line $key", "${e["key"]!!.text} ${e["d"]!!.text} ${e["main"]!!.text} ${ids(e["A"])} / ${ids(e["B"])}",
                        "$key ${line.at} ${line.main} ${line.before.joinToString()} / ${line.after.joinToString()}")
                    val rests = rules.rests(now, line)
                    same("rests of $key",
                        e["aims"]!!.jsonArray.joinToString("\n            ") { a -> a.jsonArray.let { "${it[0].text} ${it[1].text} ${it[3].text} ${it[2].text}" } },
                        rests.joinToString("\n            ") { "${it.at} ${it.brink} ${it.next.written()} ${it.outcome.words()}" })
                    for (p in e["picks"]!!.jsonArray.map { it.jsonArray }) {
                        val (at, speed) = p[0].jsonPrimitive.double to p[1].jsonPrimitive.double
                        same("$key let go at $at with $speed", p[2].text, "${rules.choose(rests, at, speed).at}")
                    }
                    val still = rules.pulled(now, line, line.at)
                    if (line.ref != null) rules.places(now).forEach { (id, r) -> assertTrue("$where: $id moved at rest", r.approximately(still.getValue(id), 0.5)) }
                }
                for (s in case["seats"]!!.jsonArray.map { it.jsonArray }) {
                    val seat = rules.seat(now, PaneId(s[0].text))
                    same("tapped ${s[0].text}", "${s[2].text} ${s[1].text}", "${seat.next.written()} ${seat.outcome.words()}")
                }
                for (p in case["drops"]!!.jsonArray.map { it.jsonArray }) {
                    val drop = checkNotNull(rules.take(now, PaneId(p[0].text))).over(p[1].jsonPrimitive.double, p[2].jsonPrimitive.double)
                    same("${p[0].text} let go at ${p[1].text}, ${p[2].text}", "${p[5].text} ${p[3].text}, ${p[4].text}",
                        "${drop.next.written()} ${drop.outcome.words()}, ${drop.lack?.words()}")
                }
            }
        }
        assertTrue("nothing was compared", answers > 500)
        assertEquals("${wrong.size} of $answers answers differ:\n${wrong.take(12).joinToString("\n")}\n", 0, wrong.size)
    }

    /** The design was drawn for four displays. On those, the resting places worked out for a real display are the ones that were drawn. */
    @Test
    fun realDisplaysGetTheRestingPlacesThatWereDrawn() {
        val text = checkNotNull(javaClass.getResource("/arrange/still.json")).readText()
        val sizes = mapOf("wide" to (1163 to 480), "compact" to (800 to 480), "tablet" to (1280 to 800), "phone" to (390 to 844))
        for (d in Json.parseToJsonElement(text).jsonArray.map { it.jsonObject }) {
            val drawn = room(d)
            val (w, h) = sizes.getValue(d["display"]!!.text)
            val dock = when (drawn.edge) {
                Side.START -> DockPosition.START
                Side.END -> DockPosition.END
                else -> DockPosition.BOTTOM
            }
            val real = ArrangeRooms.of(DisplayProfile("d", w, h, 160), dock, drawn.area)
            assertEquals("${d["display"]}", drawn.stops.size, real.stops.size)
            drawn.stops.zip(real.stops).forEach { (a, b) -> assertEquals("${d["display"]}", a, b, 8.5) }
            assertEquals("${d["display"]}", drawn.home, real.home, 1.0)
            assertEquals("${d["display"]}", drawn.most, real.most)
        }
    }

    /** "Bigger", "as small as it goes" and "even" end where a line rests, and what was put away comes back where it was. */
    @Test
    fun sizesInWordsAreThePlacesWhereLinesRest() {
        val profile = DisplayProfile("d", 1163, 480, 160)
        val rules = Arranger(ArrangeRooms.of(profile, DockPosition.START, RectDp(112.0, 8.0, 1043.0, 464.0)))
        val (a, b, c) = listOf("a", "b", "c").map(::PaneId)
        fun width(s: Standing, id: PaneId) = rules.places(s).getValue(id).width
        val two = rules.seat(rules.standing(LayoutNode.Leaf(a)), b).next
        val rests = rules.rests(two, rules.lines(two).single()).filter { it.brink == null }.map { width(it.next, b) }.sorted()
        assertEquals("narrow, even and wide", 3, rests.size)
        assertEquals(rests[1], width(rules.sized(two, b, WindowSize.BIGGER)!!, b), 0.01)
        assertEquals(rests[2], width(rules.sized(two, b, WindowSize.BIGGEST)!!, b), 0.01)
        assertEquals(null, rules.sized(two, b, WindowSize.SMALLER))
        val even = rules.evened(two)
        assertEquals(width(even, a), width(even, b), 0.01)
        assertEquals("as the line's own even", rests[1], width(rules.sized(two, b, WindowSize.EVEN)!!, b), 0.01)
        assertEquals(null, rules.sized(even, b, WindowSize.EVEN))

        val left = rules.putAway(two, b)!!
        assertEquals(listOf(a), left.tree.leaves())
        assertEquals(two.tree, rules.broughtBack(left)!!.tree)
        assertEquals("nothing goes with the last window", null, rules.putAway(left, a))
        val three = rules.evened(rules.standing(LayoutNode.Split(Axis.ROW, listOf(a, b, c).map { LayoutNode.Leaf(it) })))
        assertEquals(1, listOf(a, b, c).map { Math.round(width(three, it)) }.distinct().size)
        assertTrue("both of its lines count", width(rules.sized(three, b, WindowSize.BIGGEST)!!, b) > width(three, b))
    }

    /** A tablet on its side with three beside each other: any of them can be taken by hand, go under another, or into the edge and back. */
    @Test
    fun anyWindowCanBePutUnderAnotherOrTuckedAndComesBackWhereItWas() {
        val profile = DisplayProfile("d", 2560, 1600, 340)
        val rules = Arranger(ArrangeRooms.of(profile, DockPosition.START, RectDp(112.0, 0.0, 1092.7, 752.9)))
        val (a, b, c) = listOf("a", "b", "c").map(::PaneId)
        val three = rules.evened(rules.standing(LayoutNode.Split(Axis.ROW, listOf(a, b, c).map { LayoutNode.Leaf(it) })))

        val hand = rules.take(three, a, inPlace = true)!!
        val under = hand.over(950.0, 700.0)
        assertEquals(Outcome.Beside(Side.BOTTOM, listOf(c)), under.outcome)
        assertEquals("b|(c/a)", under.next.tree.shape())
        assertTrue("taken up it is over its own place, which changes nothing", !hand.changes(hand.over(130.0, 380.0)) && hand.changes(under))
        assertEquals("beside the next, on the side that was aimed at", "b|a|c", hand.over(780.0, 380.0).next.tree.shape())
        assertEquals(Outcome.Swap(b), hand.over(650.0, 380.0).outcome)
        val places = hand.elsewhere().map { it.next.tree.shape() }
        assertTrue("$places", "b|(c/a)" in places && "a|b|c" !in places && places.size == places.toSet().size)

        val two = rules.putAway(three, b)!!
        assertEquals("a|c", two.tree.shape())
        val edge = rules.lines(two).single { it.ref == null }
        assertEquals("pulled, it is there or not", listOf("a|c", "a|b|c"), rules.rests(two, edge).map { it.next.tree.shape() }.distinct())
        assertEquals("a short pull is enough", three.tree, rules.choose(rules.rests(two, edge), 200.0, 0.0).next.tree)
        val one = rules.putAway(two, a)!!
        assertEquals("the latest first", two.tree, rules.broughtBack(one)!!.tree)
        assertEquals("and then the one before", three.tree, rules.broughtBack(rules.broughtBack(one)!!)!!.tree)
        assertEquals("the other one, where it was beside what is there", "b|c", rules.broughtBack(one, b)!!.tree.shape())
        assertEquals(listOf(a), rules.broughtBack(one, b)!!.tucked.single().ids)

        // Full without it: it comes back all the same, and nobody is lost.
        val full = listOf("d", "e", "f").fold(two) { now, id -> rules.seat(now, PaneId(id)).next }
        val again = rules.broughtBack(full)!!
        assertEquals(6, again.tree.leaves().size + again.tucked.sumOf { it.ids.size })
        assertTrue(b in again.tree.leaves() && rules.fits(again))

        // A press on a line takes it from one place to the next and round, and nobody goes.
        var now = rules.standing(LayoutNode.Split(Axis.ROW, listOf(a, b).map { LayoutNode.Leaf(it) }))
        val start = now.tree
        val seen = (1..3).map { now = rules.further(now, rules.lines(now).single())!!.next; Math.round(rules.places(now).getValue(a).width) }
        assertEquals(3, seen.distinct().size)
        assertTrue("$seen", start.leaves() == now.tree.leaves() && Math.round(rules.places(rules.standing(start)).getValue(a).width) == seen.last())
    }

    private fun LayoutNode.shape(top: Boolean = true): String = when (this) {
        is LayoutNode.Leaf -> pane.value
        is LayoutNode.Split -> children.joinToString(if (axis == Axis.ROW) "|" else "/") { it.shape(false) }.let { if (top) it else "($it)" }
    }

    private fun room(d: JsonObject): ArrangeRoom {
        val (x, y, w, h) = d["area"]!!.jsonArray.map { it.jsonPrimitive.double }
        val edge = when (d["edge"]!!.text) {
            "left" -> Side.START
            "right" -> Side.END
            else -> Side.BOTTOM
        }
        return ArrangeRoom(
            RectDp(x, y, w, h), edge, d["stops"]!!.jsonArray.map { it.jsonPrimitive.double }, d["home"]!!.jsonPrimitive.double,
            d["most"]!!.jsonPrimitive.int,
        )
    }

    private val JsonElement.text: String get() = if (this is JsonNull) "null" else jsonPrimitive.content

    private fun ids(list: JsonElement?): String = (list as JsonArray).joinToString { it.text }

    /** Equal, apart from the last decimals of the numbers in them. */
    private fun alike(a: String, b: String): Boolean {
        val (x, y) = NUMBER.findAll(a).map { it.value.toDouble() }.toList() to NUMBER.findAll(b).map { it.value.toDouble() }.toList()
        return NUMBER.replace(a, "#") == NUMBER.replace(b, "#") && x.size == y.size && x.indices.all { abs(x[it] - y[it]) < 0.02 }
    }

    private fun Standing.written() = "${tree.written(top = true)} $ground $work"

    private fun LayoutNode.written(top: Boolean = false): String {
        val own = when (this) {
            is LayoutNode.Leaf -> pane.value
            is LayoutNode.Split -> children.joinToString(if (axis == Axis.ROW) "|" else "/") { it.written() }.let { if (top) it else "($it)" }
        }
        return if (top) own else "$own:$weight"
    }

    private fun both(ids: List<PaneId>) = if (ids.size > 2) "the others" else ids.joinToString(" & ")

    private fun Outcome.words(): String = when (this) {
        Outcome.Here -> "On screen"
        Outcome.Even -> "Even"
        is Outcome.Beside -> "${mapOf(Side.START to "Left of", Side.END to "Right of", Side.TOP to "Above", Side.BOTTOM to "Under")[side]} ${both(on)}"
        is Outcome.Instead -> "Instead of $of"
        is Outcome.Swap -> "Swap with $with"
        is Outcome.Only -> "Only ${both(left)}"
        is Outcome.Without -> "Without ${both(gone)}"
        is Outcome.More -> "More ${both(of)}"
        is Outcome.Less -> "Less $of"
    }

    private fun Lack.words(): String = when (this) {
        is Lack.Full -> "Only room for $most windows"
        is Lack.NoRoom -> {
            val place = mapOf(Side.START to "beside", Side.END to "beside", Side.TOP to "above", Side.BOTTOM to "under")[side]
            "No room $place $on${if (another) " for one more" else ""}"
        }
    }

    /** "(music/messages):376|maps:667": | beside, / under. */
    private fun parse(text: String): LayoutNode {
        var i = 0
        fun list(): LayoutNode {
            val parts = mutableListOf<LayoutNode>()
            var axis = Axis.ROW
            while (true) {
                val node = if (text[i] == '(') {
                    i++
                    list().also { i++ }
                } else {
                    val end = (i..text.length).first { it == text.length || text[it] in "|/():" }
                    LayoutNode.Leaf(PaneId(text.substring(i, end))).also { i = end }
                }
                val weight = Regex(":([0-9.]+)").matchAt(text, i)
                if (weight != null) i += weight.value.length
                parts += node.withWeight(weight?.groupValues?.get(1)?.toDouble() ?: 1.0)
                if (i == text.length || text[i] == ')') return if (parts.size == 1) parts[0] else LayoutNode.Split(axis, parts)
                axis = if (text[i++] == '|') Axis.ROW else Axis.COLUMN
            }
        }
        return list().also { check(it.leaves().isNotEmpty()) }
    }

    private companion object {
        val NUMBER = Regex("-?\\d+(\\.\\d+)?(E-?\\d+)?")
    }
}
