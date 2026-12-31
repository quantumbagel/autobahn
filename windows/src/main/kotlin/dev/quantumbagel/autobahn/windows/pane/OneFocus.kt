// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.pane

import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.view.MotionEvent
import android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE

/**
 * A finger on a key of the keyboard in an app's window is first of all one on Autobahn's own, which takes the focus with it. On Android 13 and 14 the
 * keyboard then closed after every letter; on 15 it stayed, but a letter was lost once; 17 needs none of this. So Autobahn's window takes no focus while an
 * app has it, and has it back with the next touch on something of its own. The car's display isn't touched through a window. Main thread only.
 */
object OneFocus {
    private val needed = Build.VERSION.SDK_INT < Build.VERSION_CODES.CINNAMON_BUN
    private var app: AppPaneView? = null

    /** An app's window took a touch-down, and gets the focus. */
    internal fun give(view: AppPaneView) {
        if (!needed) return
        val activity = activityOf(view.context) ?: return
        app = view
        activity.window.addFlags(FLAG_NOT_FOCUSABLE)
    }

    /** That window is gone, and the focus with it. */
    internal fun gone(view: AppPaneView) {
        if (app !== view) return
        app = null
        activityOf(view.context)?.window?.clearFlags(FLAG_NOT_FOCUSABLE)
    }

    /** Every touch of [activity], which [deliver] hands on. Only then is it known whether an app's window took it. */
    fun touch(activity: Activity, event: MotionEvent, deliver: () -> Boolean): Boolean {
        if (app == null || event.actionMasked != MotionEvent.ACTION_DOWN) return deliver()
        app = null
        val handled = deliver()
        if (app == null) {
            activity.window.clearFlags(FLAG_NOT_FOCUSABLE)
            // Android moves the focus at the touch itself, when the window still took none.
            activity.getSystemService(ActivityManager::class.java)?.appTasks?.firstOrNull { it.taskInfo?.taskId == activity.taskId }?.moveToFront()
        }
        return handled
    }

    private tailrec fun activityOf(context: Context?): Activity? = when (context) {
        is Activity -> context
        is ContextWrapper -> activityOf(context.baseContext)
        else -> null
    }
}
