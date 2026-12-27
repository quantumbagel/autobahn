// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.panes

import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.windows.R as WindowsR
import dev.quantumbagel.autobahn.windows.pane.AppLeftReason
import dev.quantumbagel.autobahn.windows.pane.DeclineReason
import dev.quantumbagel.autobahn.windows.pane.PaneCover
import dev.quantumbagel.autobahn.windows.pane.PaneFailure
import dev.quantumbagel.autobahn.windows.pane.PaneNotice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeclineHintsTest {
    private val driving = "Apps on the car screen can't be used while the car is moving. They come back at Park."

    @Test
    fun aHintStepsAsideOnlyWhereTheBannerSaysTheSame() {
        for (reason in listOf(DeclineReason.APP_LEFT, DeclineReason.DENIED_SURFACE)) {
            val hint = DeclineHints.hint(reason) { null }
            for (covered in listOf(AppLeftReason.COVERED, AppLeftReason.DENIED_SURFACE)) assertTrue(hint.repeats(covered))
            assertFalse("no banner", hint.repeats(null))
        }
        assertFalse(DeclineHints.hint(DeclineReason.SETTLING) { null }.repeats(AppLeftReason.COVERED))
        assertFalse(DeclineHint.Driving(driving).repeats(AppLeftReason.COVERED))
    }

    @Test
    fun theKnobsCoverNamesItsAppAndKeepsEveryWordAndButton() {
        val named = PaneCover("Couldn't start this app", "It didn't draw", "Try again", "Choose another").naming("Maps")
        assertEquals(PaneCover("Maps", "Couldn't start this app\nIt didn't draw", "Try again", "Choose another"), named)
        assertEquals("Unlock your phone", PaneCover("Unlock your phone").naming("Maps").detail)
    }

    @Test
    fun theInteractionGateSaysVehiclesOwnSentence() {
        assertEquals(DeclineHint.Driving(driving), DeclineHints.hint(DeclineReason.INTERACTION_GATE) { driving })
    }

    @Test
    fun theGateRefusingWhileTheCarAllowsIsNotBlamedOnTheCar() {
        assertEquals(
            DeclineHint.Plain(R.string.app_pane_declined_not_interactive),
            DeclineHints.hint(DeclineReason.INTERACTION_GATE) { null },
        )
        assertEquals(
            DeclineHint.Plain(R.string.app_pane_declined_not_interactive),
            DeclineHints.hint(DeclineReason.INTERACTION_GATE) { " " },
        )
    }

    @Test
    fun theOtherReasonsHaveShortPlainWordsAndNeverTheDrivingSentence() {
        val expected = mapOf(
            DeclineReason.NOT_INTERACTIVE to R.string.app_pane_declined_not_interactive,
            DeclineReason.APP_LEFT to R.string.app_pane_declined_app_left,
            DeclineReason.DENIED_SURFACE to R.string.app_pane_declined_denied_surface,
            DeclineReason.SETTLING to WindowsR.string.windows_input_declined_settling,
            DeclineReason.NO_TARGET to WindowsR.string.windows_input_declined_lost,
            DeclineReason.BACKLOG to WindowsR.string.windows_input_declined_lost,
        )
        expected.forEach { (reason, text) ->
            assertEquals(reason.name, DeclineHint.Plain(text), DeclineHints.hint(reason) { driving })
        }
        assertEquals(DeclineReason.entries.toSet(), expected.keys + DeclineReason.INTERACTION_GATE)
    }

    @Test
    fun onlyDeclinedInputBecomesAHint() {
        val declined = PaneNotice.InputDeclined(1, 1, "back", DeclineReason.INTERACTION_GATE, suppressed = 3)
        assertEquals(DeclineHint.Driving(driving), DeclineHints.of(declined) { driving })
        assertNull(DeclineHints.of(PaneNotice.Retrying(1, 1, PaneFailure.entries.first(), "no frame")) { driving })
    }
}
