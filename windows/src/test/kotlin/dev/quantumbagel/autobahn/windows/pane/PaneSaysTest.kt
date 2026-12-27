// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.pane

import org.junit.Assert.assertEquals
import org.junit.Test

/** Whose words a pane shows while its app is not on screen. */
class PaneSaysTest {
    private fun says(
        state: PaneState? = PaneState.Interactive(7, "dev.example.app/.Main"),
        elsewhere: Boolean = false,
        covered: Boolean = false,
        on: Boolean = true,
        failed: Boolean = false,
        everConfirmed: Boolean = false,
    ) = PaneSays.of(elsewhere, covered, on, failed, state, everConfirmed)

    @Test
    fun aStartingAppSaysSoUntilItsFirstPicture() {
        for (state in listOf(null, PaneState.Requested, PaneState.Attached(7), PaneState.Suspended(7))) {
            assertEquals("$state", PaneSays.STARTING, says(state))
        }
        assertEquals(PaneSays.NOTHING, says(PaneState.FrameSeen(7)))
        assertEquals(PaneSays.NOTHING, says())
    }

    @Test
    fun anAppThatRanAndGetsItsPictureBackIsNotStarting() {
        for (state in listOf(PaneState.Suspended(7), PaneState.Attached(7), PaneState.Settling(7, "a/b"))) {
            assertEquals("$state", PaneSays.NOTHING, says(state, everConfirmed = true))
        }
    }

    @Test
    fun aFailureStaysAndTheHostsWordsGoFirst() {
        assertEquals(PaneSays.FAILED, says(PaneState.Failed("x"), failed = true))
        assertEquals("the view waited for it elsewhere", PaneSays.FAILED, says(null, failed = true))
        assertEquals(PaneSays.COVER, says(PaneState.Failed("x"), failed = true, covered = true))
        assertEquals("over a running app too", PaneSays.COVER, says(covered = true, everConfirmed = true))
    }

    @Test
    fun withTheModeOffItIsTheModeUnlessTheHostSaysMore() {
        assertEquals(PaneSays.MODE, says(null, on = false))
        assertEquals("not the failure the mode caused", PaneSays.MODE, says(null, on = false, failed = true))
        assertEquals(PaneSays.COVER, says(null, on = false, covered = true))
    }

    @Test
    fun aPaneOnAnotherDisplayOnlySaysThat() {
        assertEquals(PaneSays.ELSEWHERE, says(elsewhere = true, covered = true, failed = true, on = false))
    }
}
