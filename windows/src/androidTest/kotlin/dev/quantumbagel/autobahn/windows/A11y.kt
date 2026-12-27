// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows

import android.accessibilityservice.AccessibilityServiceInfo
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

/**
 * Read-only accessibility look-ups through the instrumentation, used by tests only: where the probe's text field is
 * on a pane's display, what it contains, and which windows a display has. Never used to act.
 */
object A11y {
    private fun enable() {
        val ui = Harness.ui
        val info = ui.serviceInfo
        if (info.flags and AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS == 0) {
            info.flags = info.flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            ui.serviceInfo = info
        }
    }

    fun windows(displayId: Int): List<AccessibilityWindowInfo> {
        enable()
        return Harness.ui.windowsOnAllDisplays.get(displayId).orEmpty()
    }

    /** Bounds (in the display's pixels) and text of the first node of [className] on [displayId]. */
    fun find(displayId: Int, className: String): Pair<Rect, CharSequence?>? {
        for (w in windows(displayId)) {
            val root = w.root ?: continue
            val node = search(root, className) ?: continue
            val r = Rect()
            node.getBoundsInScreen(r)
            return r to node.text
        }
        return null
    }

    fun hasInputMethodWindow(displayId: Int): Boolean =
        windows(displayId).any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }

    private fun search(node: AccessibilityNodeInfo, className: String): AccessibilityNodeInfo? {
        if (node.className?.toString() == className) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            search(child, className)?.let { return it }
        }
        return null
    }
}
