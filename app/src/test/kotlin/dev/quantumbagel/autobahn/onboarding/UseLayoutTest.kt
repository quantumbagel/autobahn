// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.quantumbagel.autobahn.onboarding

import dev.quantumbagel.autobahn.core.edit.EditOp
import dev.quantumbagel.autobahn.core.edit.EditSource
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.ScreenLayout
import dev.quantumbagel.autobahn.core.screen.StarterLayout
import dev.quantumbagel.autobahn.core.screen.StarterLayouts
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.home.HomeFixture
import dev.quantumbagel.autobahn.home.IntentTranslator
import dev.quantumbagel.autobahn.home.NoticeKind
import dev.quantumbagel.autobahn.home.ShellIntent
import dev.quantumbagel.autobahn.vehicle.policy.LinkEvent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The starting layout goes through the editor like any other edit, never around it. */
class UseLayoutTest {
    /** The same windows, arrangement and tiles (the editor fills in a tile's default settings when it stores it). */
    private fun assertSameStarter(expected: ScreenLayout, actual: ScreenLayout) {
        assertEquals(expected.wide, actual.wide)
        assertEquals(expected.portrait, actual.portrait)
        assertEquals(expected.panes.map { it.id }, actual.panes.map { it.id })
        assertEquals(
            expected.panes.map { (it.content as? PaneContent.Tile)?.tileId ?: it.content },
            actual.panes.map { (it.content as? PaneContent.Tile)?.tileId ?: it.content },
        )
    }

    @Test
    fun useLayoutIsOneReplaceScreenTouchRequest() {
        val layout = StarterLayouts.layout(StarterLayout.CLOCK_MEDIA)
        val request = IntentTranslator { "id1" }.request(EditIntent.UseLayout(layout), baseRevision = 4)
        assertEquals(EditOp.ReplaceScreen(layout), request.op)
        assertEquals(EditSource.TOUCH, request.source)
        assertEquals(4L, request.baseRevision)
        assertFalse(request.temporary)
    }

    @Test
    fun theChosenStarterIsStoredThroughTheEditorAndCanBeUndone() = runTest {
        val f = HomeFixture(this)
        f.controller.start()
        runCurrent()
        val before = f.state.document!!
        val available = f.registry.all.map { it.id }.toSet()
        val layout = StarterLayouts.layout(StarterLayout.CLOCK_MEDIA, available)

        // Setup applies it without announcing: it was chosen a moment ago, and Home opens with it.
        f.send(EditIntent.UseLayout(layout, announce = false))
        runCurrent()
        val after = f.state.document!!
        assertSameStarter(layout, after.layout)
        assertTrue(after.revision > before.revision)
        assertEquals("the rail stays", before.rail, after.rail)
        assertNull("no notice over the new Home", f.state.notice)

        f.send(EditIntent.Undo)
        runCurrent()
        assertEquals(before.layout, f.state.document!!.layout)
    }

    /** The last setup step sends both at once: editing opens on the new layout, never on the one it replaces. */
    @Test
    fun theEmptyStartOpensEditingOnTheChosenLayoutAndTheOtherGoesHome() = runTest {
        for (starter in listOf(StarterLayout.ONE_APP, StarterLayout.CUSTOM)) {
            val f = HomeFixture(this)
            f.controller.start()
            runCurrent()
            val layout = StarterLayouts.layout(starter)
            f.send(EditIntent.UseLayout(layout, announce = false))
            if (starter == StarterLayout.CUSTOM) f.send(ShellIntent.EnterEdit)
            runCurrent()
            assertSameStarter(layout, f.state.document!!.layout)
            assertEquals("$starter", starter == StarterLayout.CUSTOM, f.state.editing)
        }
    }

    @Test
    fun whileParkCannotBeConfirmedTheLayoutIsStillApplied() = runTest {
        val f = HomeFixture(this)
        f.controller.start()
        runCurrent()
        f.localMonitor.onLink(LinkEvent.LinkUp("trip"))
        runCurrent()
        assertTrue(f.state.drive.restricted)

        val layout = StarterLayouts.layout(StarterLayout.CUSTOM)
        f.send(EditIntent.UseLayout(layout))
        runCurrent()
        assertSameStarter(layout, f.state.document!!.layout)
        assertEquals(NoticeKind.CHANGED, f.state.notice?.kind)
    }
}
