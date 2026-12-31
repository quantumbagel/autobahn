// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.control

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.telecom.TelecomManager
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.annotation.RequiresApi

/**
 * The accessibility service behind assisted control. It does nothing on its own: it reports events in apps the person
 * granted control for to [AssistedControlHub], and lets [AssistedAppControl] read and act on the phone's own display and
 * on the displays apps in windows run on.
 * Declared disabled; Autobahn enables the component only when the person opts in on its settings page, and the person
 * then turns the service on in Android's accessibility settings. Implemented but unverified on a device.
 */
class AssistedControlService : AccessibilityService() {
    override fun onServiceConnected() {
        AssistedControlHub.connected(Host(this))
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val e = event ?: return
        val signal = when (e.eventType) {
            AccessibilityEvent.TYPE_VIEW_CLICKED -> TouchSignal.CLICKED
            AccessibilityEvent.TYPE_VIEW_LONG_CLICKED -> TouchSignal.LONG_CLICKED
            AccessibilityEvent.TYPE_VIEW_SCROLLED -> TouchSignal.SCROLLED
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> TouchSignal.TEXT_CHANGED
            AccessibilityEvent.TYPE_TOUCH_INTERACTION_START -> TouchSignal.TOUCH_STARTED
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> null
            else -> return
        }
        AssistedControlHub.event(A11yEvent(e.packageName?.toString(), signal, e.windowId.takeIf { it >= 0 }))
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        AssistedControlHub.connected(null)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        AssistedControlHub.connected(null)
        super.onDestroy()
    }

    private class Host(private val service: AssistedControlService) : A11yHost {
        override val dialer: String? get() = service.getSystemService(TelecomManager::class.java)?.defaultDialerPackage

        override val seesOtherDisplays: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

        // getWindows() covers the phone's own display only.
        override fun windows(displayId: Int): List<A11yWindow>? = when {
            displayId == Display.DEFAULT_DISPLAY -> service.windows
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> listed(displayId) ?: if (forgets()) listed(displayId) else null

            else -> null
        }?.sortedByDescending { it.layer }?.map(::Window)

        @RequiresApi(Build.VERSION_CODES.R)
        private fun listed(displayId: Int) = service.windowsOnAllDisplays.get(displayId)?.takeIf { it.isNotEmpty() }

        private var forgotAt = 0L

        /**
         * Android keeps a copy of that list in this process, and right after an update it went on without the window of an app that was there and
         * drawn, for as long as anybody looked. The system had it all the time. Telling the service what it listens to, even if that is as
         * before, drops the copy. Not at every look, for the copies of all controls go with it.
         */
        private fun forgets(): Boolean {
            val now = SystemClock.uptimeMillis()
            if (now - forgotAt < FORGETS_EVERY_MS) return false
            forgotAt = now
            service.serviceInfo = service.serviceInfo ?: return false
            return true
        }

        override fun displayOf(windowId: Int): Int? {
            if (service.windows.any { it.id == windowId }) return Display.DEFAULT_DISPLAY
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
            val all = service.windowsOnAllDisplays
            return (0 until all.size()).firstOrNull { i -> all.valueAt(i).any { it.id == windowId } }?.let(all::keyAt)
        }

        override fun globalBack(): Boolean = service.performGlobalAction(GLOBAL_ACTION_BACK)

        override fun restrictEventsTo(packages: Set<String>) {
            val info = service.serviceInfo ?: return
            // An empty set would mean "every app"; a package that cannot exist keeps the service deaf instead.
            info.packageNames = if (packages.isEmpty()) arrayOf(NO_PACKAGE) else packages.toTypedArray()
            service.serviceInfo = info
        }

        override fun followScreen(on: Boolean) {
            val info = service.serviceInfo ?: return
            val types = if (on) info.eventTypes or SCREEN_EVENTS else info.eventTypes and SCREEN_EVENTS.inv()
            if (types == info.eventTypes) return
            info.eventTypes = types
            service.serviceInfo = info
        }
    }

    private class Window(private val w: AccessibilityWindowInfo) : A11yWindow {
        override val id: Int get() = w.id
        override val packageName: String? get() = w.root?.packageName?.toString()
        override val system: Boolean get() = w.type != AccessibilityWindowInfo.TYPE_APPLICATION
        override val focused: Boolean get() = w.isFocused
        override val box: Box? get() = Rect().also(w::getBoundsInScreen).box()
        override val root: A11yNode? get() = w.root?.let(::Node)
    }

    private class Node(private val n: AccessibilityNodeInfo) : A11yNode {
        override val className: String? get() = n.className?.toString()
        override val text: String? get() = n.text?.toString()
        override val contentDescription: String? get() = n.contentDescription?.toString()
        override val hint: String? get() = n.hintText?.toString()
        override val showsHint: Boolean get() = n.isShowingHintText
        override val viewId: String? get() = n.viewIdResourceName
        override val isPassword: Boolean get() = n.isPassword
        override val inputType: Int get() = n.inputType
        override val clickable: Boolean get() = n.isClickable
        override val focusable: Boolean get() = n.isFocusable
        override val focused: Boolean get() = n.isFocused
        override val box: Box? get() = Rect().also(n::getBoundsInScreen).box()
        override val editable: Boolean get() = n.isEditable
        override val multiLine: Boolean get() = n.isMultiLine
        override val takesText: Boolean get() = AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_TEXT in n.actionList
        override val submittable: Boolean
            get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                    AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER in n.actionList
        override val scrollable: Boolean get() = n.isScrollable
        override val scrollsOn: Boolean get() = scrollable && AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD in n.actionList
        override val scrollsBack: Boolean get() = scrollable && AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD in n.actionList
        override val item: Boolean get() = n.collectionItemInfo != null
        override val checkable: Boolean get() = n.isCheckable

        @Suppress("DEPRECATION")
        override val checked: Boolean get() = n.isChecked
        override val selected: Boolean get() = n.isSelected
        override val expanded: Boolean?
            get() = when {
                AccessibilityNodeInfo.AccessibilityAction.ACTION_COLLAPSE in n.actionList -> true
                AccessibilityNodeInfo.AccessibilityAction.ACTION_EXPAND in n.actionList -> false
                else -> null
            }
        override val state: String? get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) n.stateDescription?.toString() else null
        override val tooltip: String? get() = n.tooltipText?.toString()
        override val heading: Boolean get() = n.isHeading
        override val paneTitle: String? get() = n.paneTitle?.toString()
        override val span: Span?
            get() = n.rangeInfo?.let {
                Span(it.min, it.max, it.current, AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS in n.actionList)
            }
        override val busy: Boolean get() = n.className?.endsWith("ProgressBar") == true && n.rangeInfo == null

        // Chromium's own, the same in every browser made from it and in every WebView.
        override val webRole: String?
            get() = n.extras?.getCharSequence("AccessibilityNodeInfo.chromeRole")?.toString()?.takeIf { it.isNotEmpty() }

        // Where AndroidX keeps it; the platform has had no getter of its own for most of its life.
        override val roleDescription: String?
            get() = n.extras?.getCharSequence("AccessibilityNodeInfo.roleDescription")?.toString()
        override val longClickable: Boolean get() = n.isLongClickable
        override val enabled: Boolean get() = n.isEnabled
        override val visible: Boolean get() = n.isVisibleToUser
        override val childCount: Int get() = n.childCount

        // The app can take one away between counting and asking.
        override fun child(index: Int): A11yNode? = try {
            n.getChild(index)?.let(::Node)
        } catch (_: IndexOutOfBoundsException) {
            null
        }

        override fun perform(action: NodeAction, text: String?): Boolean = when (action) {
            NodeAction.CLICK -> n.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            NodeAction.SUBMIT -> submit()
            NodeAction.LONG_CLICK -> n.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)
            NodeAction.SET_PROGRESS -> text?.toFloatOrNull()?.let { value ->
                n.performAction(
                    AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id,
                    Bundle().apply { putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, value) },
                )
            } == true
            NodeAction.SCROLL_FORWARD -> n.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
            NodeAction.SCROLL_BACKWARD -> n.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
            NodeAction.SET_TEXT -> n.performAction(
                AccessibilityNodeInfo.ACTION_SET_TEXT,
                Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) },
            )
        }

        /** A text field takes Enter only while it has focus, which entering text through the service does not give it. */
        private fun submit(): Boolean {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
            if (!n.isFocused) n.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            return n.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        }
    }

    companion object {
        private const val FORGETS_EVERY_MS = 500L
        private const val NO_PACKAGE = "dev.quantumbagel.autobahn.none"

        /** Asked for only while an app is being operated: an app such as a map sends them without end. */
        private const val SCREEN_EVENTS =
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED

        /** Enables or disables the service component (Autobahn's own opt-in, before Android's switch). */
        fun setComponentEnabled(context: Context, on: Boolean) {
            context.packageManager.setComponentEnabledSetting(
                ComponentName(context, AssistedControlService::class.java),
                if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP,
            )
        }
    }
}

/** Where the running service meets the control port. Main thread only (accessibility callbacks arrive there). */
object AssistedControlHub {
    @Volatile
    var host: A11yHost? = null
        private set

    @Volatile
    private var listener: ((A11yEvent) -> Unit)? = null

    /** The packages the person allowed control for: the service's event filter, kept across connections. */
    @Volatile
    private var watched: Set<String> = emptySet()

    /**
     * The service connected (or went away). It starts deaf (its XML names no app), and the person usually turns it on
     * in Android's settings after choosing the apps in Autobahn, so the remembered filter is applied now (F-09).
     */
    internal fun connected(h: A11yHost?) {
        host = h
        h?.restrictEventsTo(watched)
    }

    internal fun event(event: A11yEvent) {
        listener?.invoke(event)
    }

    /** Sets the event filter: remembered for the next connection, and applied to the service if it is connected. */
    fun watch(packages: Set<String>) {
        watched = packages.toSet()
        host?.restrictEventsTo(watched)
    }

    fun listen(l: ((A11yEvent) -> Unit)?) {
        listener = l
    }
}

private fun Rect.box(): Box? = if (isEmpty) null else Box(left, top, right, bottom)
