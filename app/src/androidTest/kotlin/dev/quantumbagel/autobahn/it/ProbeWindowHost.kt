// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.it

import android.accessibilityservice.AccessibilityServiceInfo
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.annotation.RequiresApi
import dev.quantumbagel.autobahn.assistant.android.control.A11yHost
import dev.quantumbagel.autobahn.assistant.android.control.A11yNode
import dev.quantumbagel.autobahn.assistant.android.control.A11yWindow
import dev.quantumbagel.autobahn.assistant.android.control.NodeAction

/** The test runner's connection for the public probe only; instrumentation can unbind the app's own service. */
@RequiresApi(30)
internal object ProbeWindowHost : A11yHost {
    override val seesOtherDisplays = true
    override fun restrictEventsTo(packages: Set<String>) = Unit
    override fun globalBack() = false
    override fun displayOf(windowId: Int): Int? = display()?.takeIf { d -> windows(d)?.any { it.id == windowId } == true }
    private fun display() = Device.onMain { Device.container.appPaneControls.displayFor(Probe.PACKAGE) }

    override fun windows(displayId: Int): List<A11yWindow>? {
        if (displayId <= 0 || displayId != display()) return null
        val ui = Device.ui
        val info = ui.serviceInfo
        if (info.flags and AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS == 0) {
            info.flags = info.flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            ui.serviceInfo = info
        }
        if (Build.VERSION.SDK_INT >= 34) ui.clearCache()
        return ui.windowsOnAllDisplays.get(displayId)?.sortedByDescending { it.layer }?.map { w ->
            object : A11yWindow {
                override val id = w.id
                override val packageName = w.root?.packageName?.toString()
                override val system = w.type != AccessibilityWindowInfo.TYPE_APPLICATION
                override val focused = w.isFocused
                override val root get() = w.root?.takeIf { it.packageName?.toString() == Probe.PACKAGE }?.let(::Node)
            }
        }
    }

    private class Node(val n: AccessibilityNodeInfo) : A11yNode {
        override val className get() = n.className?.toString()
        override val text get() = n.text?.toString()
        override val contentDescription get() = n.contentDescription?.toString()
        override val hint get() = n.hintText?.toString()
        override val viewId get() = n.viewIdResourceName
        override val isPassword get() = n.isPassword
        override val inputType get() = n.inputType
        override val clickable get() = n.isClickable
        override val editable get() = n.isEditable
        override val scrollable get() = n.isScrollable
        override val enabled get() = n.isEnabled
        override val visible get() = n.isVisibleToUser
        override val childCount get() = n.childCount
        override fun child(index: Int): A11yNode? = n.getChild(index)?.takeIf { it.packageName?.toString() == Probe.PACKAGE }?.let(::Node)
        override fun perform(action: NodeAction, text: String?) = action == NodeAction.SET_TEXT && editable && !isPassword &&
            n.packageName?.toString() == Probe.PACKAGE && n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            })
    }
}
