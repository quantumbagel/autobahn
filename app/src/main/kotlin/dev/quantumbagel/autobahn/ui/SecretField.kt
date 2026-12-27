// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText

/** The field's characters into a new array, without making a `String` of them. The caller wipes the array. */
internal fun TextFieldState.toCharArray(): CharArray {
    val t = text
    return CharArray(t.length) { t[it] }
}

/**
 * Empties the field and forgets its undo history (which would otherwise keep earlier versions of the text). The undo
 * state is an experimental foundation API; clearing it is worth the opt-in.
 */
@OptIn(ExperimentalFoundationApi::class)
internal fun TextFieldState.wipe() {
    clearText()
    undoState.clearHistory()
}
