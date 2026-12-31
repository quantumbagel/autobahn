// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.display

import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat.Type
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.quantumbagel.autobahn.ui.DashSurface
import dev.quantumbagel.autobahn.ui.LocalDashSurface

/**
 * Home without Android's two bars; a swipe from the edge brings them back for a moment. Only the resumed local Home owns the
 * host window. Leave the IME and caption bar alone.
 */
@Composable
internal fun HidesSystemBars() {
    if (LocalDashSurface.current != DashSurface.PHONE) return
    val window = LocalActivity.current?.window ?: return
    // Capture once, not after a transient reveal. Before first layout the activity has no root insets yet and starts with both
    // bars visible.
    val original = remember(window) { ViewCompat.getRootWindowInsets(window.decorView) }
    LifecycleResumeEffect(window) {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        val behavior = controller.systemBarsBehavior
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        for (bar in BARS) controller.hide(bar)
        onPauseOrDispose {
            controller.systemBarsBehavior = behavior
            for (bar in BARS) if (original?.isVisible(bar) != false) controller.show(bar)
        }
    }
}

private val BARS = listOf(Type.statusBars(), Type.navigationBars())
