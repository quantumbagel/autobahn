// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** The identity page's passphrase field (security review L4): copied out as characters, then emptied with its history. */
class SecretFieldTest {
    @OptIn(ExperimentalFoundationApi::class)
    @Test
    fun thePassphraseLeavesAsACharArrayAndTheFieldKeepsNothing() {
        val state = TextFieldState()
        state.setTextAndPlaceCursorAtEnd("correct")
        state.setTextAndPlaceCursorAtEnd("correct horse")
        val chars = state.toCharArray()
        assertArrayEquals("correct horse".toCharArray(), chars)
        state.wipe()
        assertEquals(0, state.text.length)
        assertFalse("no undo step brings an earlier version back", state.undoState.canUndo)
    }
}
