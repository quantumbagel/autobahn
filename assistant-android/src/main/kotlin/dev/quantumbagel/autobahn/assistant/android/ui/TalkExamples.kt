// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.assistant.android.R

/** Nothing was said yet, nothing is being said and nothing is wrong: then there is room for what could be said. */
fun showsExamples(s: TalkUiState): Boolean =
    s.availability == TalkAvailability.READY && s.examples.isNotEmpty() && s.entries.isEmpty() && s.hearing == null && !s.busy &&
            s.confirmation == null && s.clarification == null && s.failure == null

/** On the phone: the way to all that can be said ([onMore]) and a few sentences to press, in one row that goes on to the side as far as the page does. */
@Composable
internal fun Examples(state: TalkUiState, onIntent: (TalkIntent) -> Unit, modifier: Modifier, onMore: (() -> Unit)?) = Row(
    modifier.fillMaxWidth().outset(PAGE_PADDING, 0.dp).horizontalScroll(rememberScrollState()).padding(horizontal = PAGE_PADDING),
    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
) {
    onMore?.let { Chip(stringResource(R.string.assistant_sayings_title), Color.Transparent, it) }
    state.examples.forEach { words -> Chip(words, MaterialTheme.colorScheme.surfaceVariant) { onIntent(TalkIntent.Send(words)) } }
}

/** Smaller than the finger's target around it, which is what keeps two rows apart. */
@Composable
private fun Chip(words: String, ground: Color, onClick: () -> Unit) = Box(
    Modifier.heightIn(min = PHONE_TARGET).widthIn(max = 300.dp).clip(RoundedCornerShape(CONTROL_CORNER)).clickable(role = Role.Button, onClick = onClick), contentAlignment = Alignment.Center,
) {
    Text(
        words, Modifier.padding(vertical = 6.dp).clip(RoundedCornerShape(CONTROL_CORNER)).background(ground).padding(horizontal = 14.dp, vertical = 12.dp),
        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface,
    )
}

/** In the car: as many as fit as a whole, because nobody scrolls there while driving. A press is as good as saying it. */
@Composable
internal fun CarExamples(state: TalkUiState, onIntent: (TalkIntent) -> Unit, modifier: Modifier) = Layout(
    {
        Caption(stringResource(R.string.assistant_examples), car = true)
        state.examples.take(MOST_IN_CAR).forEach { words ->
            BigButton(words, { onIntent(TalkIntent.Send(words, aloud = true)) }, Modifier.fillMaxWidth(), minHeight = 76)
        }
    },
    modifier.fillMaxWidth(),
) { all, constraints ->
    val gap = 8.dp.roundToPx()
    val rows = all.map { it.measure(constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity)) }
    val ends = rows.runningFold(-gap) { y, row -> y + gap + row.height }.drop(1)
    // The words above them are nothing by themselves.
    val fit = ends.count { it <= constraints.maxHeight }.takeIf { it > 1 } ?: 0
    layout(constraints.maxWidth, if (fit == 0) 0 else ends[fit - 1]) {
        for (i in 0 until fit) rows[i].place(0, ends[i] - rows[i].height)
    }
}

private const val MOST_IN_CAR = 3
