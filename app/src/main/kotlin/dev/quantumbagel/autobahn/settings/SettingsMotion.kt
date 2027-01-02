// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.settings

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.prefs.SettingsPage

private const val FORWARD_MILLIS = 220
private const val BACK_MILLIS = 180
private val SETTLE = CubicBezierEasing(0.2f, 0f, 0f, 1f)
private val SHIFT = 20.dp
private const val LIST_KEY = "list"

/** Which way [to] arrives (null is the list): 1 going in or across, -1 going back, 0 when nothing changes. */
internal fun settingsStep(from: SettingsPage?, to: SettingsPage?): Int = when {
    from == to -> 0
    to == null || to == from?.parent -> -1
    else -> 1
}

/** The page shown and the way back from it (null is the list): the ones whose scroll position is kept. */
internal fun settingsTrail(page: SettingsPage?): Set<SettingsPage?> = buildSet {
    add(null)
    addAll(generateSequence(page) { it.parent })
}

/** What the last finished composition showed. Not a snapshot state: writing it must not draw again. */
private class Drawn<T>(var value: T)

/** 0 to 1 after [key] changes; always 1 for the first thing drawn and when [still]. Read it while drawing. */
@Composable
internal fun arrival(key: Any?, still: Boolean, millis: Int): () -> Float {
    val drawn = remember { Drawn(key) }
    val progress = remember(key) { Animatable(if (still || drawn.value == key) 1f else 0f) }
    SideEffect { drawn.value = key }
    LaunchedEffect(progress, still) {
        if (still) progress.snapTo(1f)
        else if (progress.value < 1f) progress.animateTo(1f, tween(millis, easing = SETTLE))
    }
    return { if (still) 1f else progress.value }
}

/**
 * The place where the list and the pages take turns ([page] null: the list), or the right column beside the list. Only
 * the arriving page moves; the one it replaces is gone at once, so nothing is composed twice and every control works
 * from the first frame. Going back finds the parent scrolled as it was; a page opened anew starts at its top.
 */
@Composable
internal fun SettingsPane(
    page: SettingsPage?,
    history: List<SettingsPage>,
    twoPane: Boolean,
    still: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val holder = rememberSaveableStateHolder()
    val from = remember { Drawn(page) }
    val origins = remember { Drawn(history) }
    val columns = remember { Drawn(twoPane) }
    // Turning the device can swap the list for a page: that is a new layout, not a step.
    val resized = columns.value != twoPane
    val step = remember(page) { if (page != null && page in origins.value) -1 else settingsStep(from.value, page) }
    SideEffect {
        from.value = page
        origins.value = history
        columns.value = twoPane
    }
    val progress = arrival(page, still || resized, if (step < 0) BACK_MILLIS else FORWARD_MILLIS)
    val side = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -step else step
    LaunchedEffect(page, history) {
        val trail = settingsTrail(page) + history.flatMap { settingsTrail(it) }
        SettingsPage.entries.filter { it !in trail }.forEach { holder.removeState(it.name) }
    }
    Box(modifier.clipToBounds()) {
        Box(
            Modifier.fillMaxSize().graphicsLayer {
                val p = progress()
                alpha = 0.4f + 0.6f * p
                translationX = (1f - p) * side * SHIFT.toPx()
            },
        ) { holder.SaveableStateProvider(page?.name ?: LIST_KEY) { content() } }
    }
}
