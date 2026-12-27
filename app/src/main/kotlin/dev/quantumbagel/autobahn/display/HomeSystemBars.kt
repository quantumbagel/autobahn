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

/** Only the resumed local Home owns the host window. Leave the IME and caption bar alone. */
@Composable
internal fun HomeSystemBars(chrome: ChromeSettings) {
    if (LocalDashSurface.current != DashSurface.PHONE) return
    val window = LocalActivity.current?.window ?: return
    val status = Type.statusBars()
    val navigation = Type.navigationBars()
    // Capture once, not after a change of settings or a transient reveal. Before first layout the
    // activity has no root insets yet and starts with both bars visible.
    val original = remember(window) { ViewCompat.getRootWindowInsets(window.decorView) }
    LifecycleResumeEffect(window, chrome.hideStatus, chrome.hideNavigation) {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        val behavior = controller.systemBarsBehavior
        if (chrome.hideStatus || chrome.hideNavigation) {
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        controller.setHidden(status, chrome.hideStatus)
        controller.setHidden(navigation, chrome.hideNavigation)
        onPauseOrDispose {
            controller.systemBarsBehavior = behavior
            controller.setHidden(status, original?.isVisible(status) == false)
            controller.setHidden(navigation, original?.isVisible(navigation) == false)
        }
    }
}

private fun WindowInsetsControllerCompat.setHidden(type: Int, hidden: Boolean) {
    if (hidden) hide(type) else show(type)
}
