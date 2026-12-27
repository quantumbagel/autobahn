// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.home

import dev.quantumbagel.autobahn.core.edit.EditOp
import dev.quantumbagel.autobahn.core.screen.DefaultScreens
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.tile.BuiltInTiles
import dev.quantumbagel.autobahn.vehicle.replay.TimelineParse
import dev.quantumbagel.autobahn.vehicle.replay.TimelineParser
import dev.quantumbagel.autobahn.vehicle.replay.TimelinePlayer
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The developer page's "Use the test layout": one edit through the pipeline, parked or driving, undoable. */
@OptIn(ExperimentalCoroutinesApi::class)
class ReplaceLayoutTest {
    private val test = DefaultScreens.builtIn(setOf(BuiltInTiles.CLOCK, BuiltInTiles.COUNTER, BuiltInTiles.VEHICLE))

    @Test
    fun itTranslatesToTheImportersReplaceKeepingRailAndTheme() {
        val op = IntentTranslator { "r1" }.op(EditIntent.UseLayout(test.layout))
        assertEquals(EditOp.ReplaceScreen(test.layout, null, null), op)
    }

    @Test
    fun itReplacesTheLiveLayoutAndUndoBringsTheOldOneBack() = runTest {
        val f = HomeFixture(this)
        f.controller.start()
        runCurrent()
        f.send(EditIntent.ChooseContent(PaneId("p1"), PaneContent.Empty))
        runCurrent()
        val before = f.state.document!!
        assertNotEquals(test.layout, before.layout)

        f.send(EditIntent.UseLayout(test.layout))
        runCurrent()
        val after = f.state.document!!
        assertEquals(test.layout, after.layout)
        assertEquals(before.rail, after.rail)
        assertEquals(before.theme, after.theme)
        assertEquals(NoticeKind.CHANGED, f.state.notice!!.kind)
        assertTrue(after.layout.panes.any { (it.content as? PaneContent.Tile)?.tileId == BuiltInTiles.COUNTER })

        f.send(EditIntent.Undo)
        runCurrent()
        assertEquals(before.layout, f.state.document!!.layout)
    }

    @Test
    fun whileDrivingItReplacesTheLiveLayoutJustTheSame() = runTest {
        val timeline = (TimelineParser.parse(
            """
            @format autobahn-timeline 1
            @name drive
            @source sim trusted simulated
            0 link up t1
            0-5000/500 gear drive sim
            0-5000/500 speed 40 sim
            3000 mark driving
            """.trimIndent(),
        ) as TimelineParse.Parsed).timeline
        val f = HomeFixture(this)
        f.controller.start()
        runCurrent()
        f.send(EditIntent.ChooseContent(PaneId("p1"), PaneContent.Empty))
        runCurrent()
        assertNotEquals(test.layout, f.state.document!!.layout)
        TimelinePlayer(timeline, f.vehicleClock, f.localMonitor).runTo("driving")
        runCurrent()
        assertTrue(f.state.drive.restricted)

        f.send(EditIntent.UseLayout(test.layout))
        runCurrent()
        assertEquals(test.layout, f.state.document!!.layout)
        assertEquals(NoticeKind.CHANGED, f.state.notice!!.kind)
    }
}
