// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.unit

import dev.quantumbagel.autobahn.assistant.dashboard.PaneView
import dev.quantumbagel.autobahn.assistant.dashboard.ScreenView
import dev.quantumbagel.autobahn.assistant.fake.AssistantRig
import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.provider.Move
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.session.LocalWindows
import dev.quantumbagel.autobahn.assistant.session.UserInput
import dev.quantumbagel.autobahn.assistant.support.rig
import dev.quantumbagel.autobahn.assistant.support.say
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.core.geometry.RectDp
import dev.quantumbagel.autobahn.core.screen.Axis
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.LayoutNode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.SizeClass
import dev.quantumbagel.autobahn.core.screen.pathOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class LocalWindowsTest {
    private val revision = 7L

    /** Windows p1, p2... with these labels, side by side unless [axis] says otherwise. */
    private fun screen(
        vararg labels: String,
        axis: Axis = Axis.ROW,
        fullscreen: String? = null,
        minimized: Set<String> = emptySet(),
        content: (String) -> PaneContent = { PaneContent.Tile(it) },
    ): ScreenView {
        val ids = labels.indices.map { "p${it + 1}" }
        val leaves = ids.filter { it !in minimized }.map { LayoutNode.Leaf(PaneId(it)) }
        val arrangement = leaves.singleOrNull() ?: LayoutNode.Split(axis, leaves)
        val panes = ids.zip(labels) { id, label ->
            PaneView(
                PaneId(id), content(id), "tile:$id", label, RectDp(0.0, 0.0, 0.0, 0.0),
                arrangement.pathOf(PaneId(id)).orEmpty(), 1.0,
                visible = id !in minimized && (fullscreen == null || fullscreen == id), minimized = id in minimized,
            )
        }
        return ScreenView(revision, SizeClass.WIDE, arrangement, panes, null, fullscreen?.let(::PaneId), null, emptyList())
    }

    private val two = screen("Calculator", "Clock")

    private fun ScreenView.takes(text: String, tool: String, vararg args: Pair<String, Any?>) {
        val step = LocalWindows.exact(text, this)
        assertNotNull(text, step)
        assertEquals(text, tool, step!!.tool)
        assertEquals(text, obj(*args, "base_revision" to revision), step.args)
    }

    private fun ScreenView.leaves(vararg texts: String) {
        for (text in texts) assertNull(text, LocalWindows.exact(text, this))
    }

    @Test
    fun aSwapNamesBothWindows() {
        for (said in listOf(
            "swap the two windows", "Swap the windows.", "swap both windows", "swap windows", "Please swap two panes!",
            "swap Calculator and Clock", "Swap the calculator with the clock, please.", "  swap  calculator and  CLOCK ",
        )) two.takes(said, "layout_swap", "first" to "p1", "second" to "p2")
        two.takes("swap clock and calculator", "layout_swap", "first" to "p2", "second" to "p1")
        screen("Calculator", "Clock", "Trip").takes("swap trip and clock", "layout_swap", "first" to "p3", "second" to "p2")
    }

    @Test
    fun fullScreenIsEnteredByNameAndLeftWithout() {
        for (said in listOf("make Calculator full screen", "Make the calculator fullscreen.", "show calculator in full-screen mode")) {
            two.takes(said, "layout_fullscreen", "pane" to "p1")
        }
        val full = screen("Calculator", "Clock", fullscreen = "p1")
        for (said in listOf("exit full screen", "Leave fullscreen mode, please")) {
            full.takes(said, "layout_fullscreen", "restore" to true)
            two.leaves(said)
        }
    }

    @Test
    fun aSizeIsOneStepAlongTheSplit() {
        fun ScreenView.sizes(direction: String, vararg words: String) {
            for (w in words) takes("make Calculator $w", "layout_resize", "pane" to "p1", "direction" to direction)
        }

        val stacked = screen("Calculator", "Clock", axis = Axis.COLUMN)
        two.sizes("bigger", "bigger", "larger", "wider", "a bit bigger", "a little wider")
        two.sizes("smaller", "smaller", "narrower")
        two.leaves("make calculator taller", "make calculator shorter")
        stacked.sizes("bigger", "bigger", "taller")
        stacked.sizes("smaller", "smaller", "shorter")
        stacked.leaves("make calculator wider", "make calculator narrower")
    }

    @Test
    fun widthInANestedSplitIsThatOfItsOwnSplit() {
        val column = LayoutNode.Split(Axis.COLUMN, listOf("p2", "p3").map { LayoutNode.Leaf(PaneId(it)) })
        val nested = screen("Calculator", "Clock", "Trip")
            .copy(arrangement = LayoutNode.Split(Axis.ROW, listOf(LayoutNode.Leaf(PaneId("p1")), column)))
        nested.takes("make clock taller", "layout_resize", "pane" to "p2", "direction" to "bigger")
        nested.takes("make calculator wider", "layout_resize", "pane" to "p1", "direction" to "bigger")
        nested.leaves("make clock wider", "make calculator taller")
    }

    @Test
    fun anythingButOneWholeCommandIsLeft() = two.leaves(
        "", "swap", "swap the two", "swap calculator", "swap calculator and", "make calculator", "make bigger", "full screen",
        "don't swap the two windows", "do not make calculator bigger", "make calculator not bigger", "never exit full screen",
        "swap the two windows?", "swap calculator and clock?", "can you swap the two windows", "why swap the two windows",
        "did you make calculator bigger", "how do I make calculator full screen",
        "swap the two windows and play music", "make calculator bigger and clock smaller", "make calculator bigger then undo",
        "swap calculator and clock and trip", "make calculator and clock bigger", "swap the two windows, then stop",
        "swap calculator and clock if parked", "if parked, swap the two windows", "swap the two windows when I stop",
        "make calculator much bigger", "make calculator twice as big", "make calculator bigger than clock",
        "close calculator", "open calculator", "minimize clock", "swap calculator for clock",
    )

    @Test
    fun punctuationInsideASentenceIsNotReadOver() {
        two.leaves(
            "swap calculator, and clock", "swap: calculator and clock", "\"swap calculator and clock\"", "swap calculator and clock...",
            "swap calculator and clock\u2026", "swap calculator and clock,", "swap calculator and clock -", "make calculator bigger; clock",
            "make calculator. bigger", "swap the two windows?!",
        )
        val marked = screen("Notes (Beta)", "Driver's Log", "Who?")
        marked.takes("swap notes (beta) and driver\u2019s log", "layout_swap", "first" to "p1", "second" to "p2")
        marked.takes("make who? bigger", "layout_resize", "pane" to "p3", "direction" to "bigger")
        marked.leaves("make notes bigger", "make notes beta bigger", "swap notes (beta) and who?")
    }

    @Test
    fun onlyAWholeLabelOfOneWindowIsAName() {
        two.leaves("make calc bigger", "make calculator app bigger", "make trip bigger", "swap calculator and calculator", "make p1 bigger")

        val appAndTile = screen("Clock", "Clock", "Trip") {
            if (it == "p1") PaneContent.App("com.example.clock", HostingMode.EMBEDDED, "Clock") else PaneContent.Tile(it)
        }
        appAndTile.leaves("make clock bigger", "make clock full screen", "swap clock and trip")
        appAndTile.takes("make trip bigger", "layout_resize", "pane" to "p3", "direction" to "bigger")

        screen("The Clock", "Clock").leaves("make the clock bigger", "make clock bigger")
        screen("The Clock", "Trip").takes("make clock bigger", "layout_resize", "pane" to "p1", "direction" to "bigger")
    }

    @Test
    fun aNameWithAndInItIsDividedOnlyOneWay() {
        screen("Salt and Pepper", "Clock").takes("swap salt and pepper and clock", "layout_swap", "first" to "p1", "second" to "p2")
        screen("Salt and Pepper", "Clock", "Salt", "Pepper and Clock").leaves("swap salt and pepper and clock")
    }

    @Test
    fun pointingWordsAreNeverNames() {
        two.leaves("swap them", "make it bigger", "make this full screen", "make the other one smaller", "swap this and that")
        screen("It", "Left").leaves("make it bigger", "make the left full screen", "swap it and left")
    }

    @Test
    fun hiddenAndMinimizedWindowsAreNotActedOn() {
        val full = screen("Calculator", "Clock", fullscreen = "p1")
        full.leaves(
            "swap the two windows", "swap calculator and clock", "make clock full screen", "make calculator full screen",
            "make calculator bigger", "make clock bigger",
        )

        val away = screen("Calculator", "Clock", "Trip", minimized = setOf("p3"))
        away.takes("swap the two windows", "layout_swap", "first" to "p1", "second" to "p2")
        away.leaves("make trip bigger", "make trip full screen", "swap trip and clock")
        screen("Calculator", "Clock", "Clock", minimized = setOf("p3")).leaves("make clock bigger", "swap calculator and clock")
    }

    @Test
    fun aChangeNobodyWouldSeeIsLeft() {
        val one = screen("Calculator", "Clock", minimized = setOf("p2"))
        one.leaves("swap the two windows", "make calculator bigger")
        screen("Calculator", "Clock", "Trip").leaves("swap the two windows")
        screen("Clock", "Clock") { PaneContent.Tile("clock") }.leaves("swap the two windows")
    }

    @Test
    fun theToolsTakeWhatComesOut() = runTest {
        lateinit var r: AssistantRig
        val commands = listOf("swap the two windows", "make Tunes wider", "make Clock full screen", "exit full screen")
        r = rig(
            screen = listOf("app:com.example.tunes", "tile:clock"),
            provider = ScriptedProvider(
                commands.flatMap { said ->
                    val act = ScriptedProvider.react { _ ->
                        val step = LocalWindows.exact(said, r.dashboard.view())!!
                        listOf(Move.Call(step.tool, step.args))
                    }
                    listOf(act, say("Done."))
                },
            ),
        )
        r.park()
        val seen = commands.map { said ->
            val result = r.session.submit(UserInput.Typed(said)).executions.single().result
            assertEquals("$said: ${result.message}", ResultStatus.OK, result.status)
            r.dashboard.view()
        }
        assertEquals("swapped", listOf(1), seen[0].pane(PaneId("p1"))!!.path)
        assertEquals("wider", 1.25, seen[1].pane(PaneId("p1"))!!.weight / seen[0].pane(PaneId("p1"))!!.weight, 0.001)
        assertEquals(PaneId("p2"), seen[2].fullscreen)
        assertNull(seen[3].fullscreen)
    }
}
