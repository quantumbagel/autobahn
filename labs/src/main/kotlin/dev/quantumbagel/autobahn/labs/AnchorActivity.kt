// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.labs

import android.app.Activity
import android.graphics.Color
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import java.lang.ref.WeakReference

/** Tells experiments when an [AnchorActivity] is resumed and on which display. */
object AnchorSignal {
    @Volatile
    var resumedDisplayId: Int = -1

    @Volatile
    var current: WeakReference<AnchorActivity>? = null
}

/**
 * A deliberately empty, uniformly dark activity of ours. It is the first window on an app-owned display
 * (the platform lets another app's opted-in activity join a display only once the display owner has one),
 * and, being uniform, it never counts as "real frames" in the experiments. On the default display it is
 * the "launcher app" for the adjacent-launch experiment.
 */
class AnchorActivity : Activity() {
    private var configChanges = 0
    private var multiWindowChanges = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        setContentView(View(this).apply { setBackgroundColor(Color.rgb(16, 16, 16)) })
    }

    override fun onResume() {
        super.onResume()
        AnchorSignal.current = WeakReference(this)
        AnchorSignal.resumedDisplayId = displayIdNow()
    }

    override fun onDestroy() {
        if (AnchorSignal.current?.get() === this) AnchorSignal.current = null
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        configChanges++
    }

    override fun onMultiWindowModeChanged(isInMultiWindowMode: Boolean, newConfig: android.content.res.Configuration) {
        super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig)
        multiWindowChanges++
    }

    fun displayIdNow(): Int = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) display.displayId else 0

    fun boundsNow(): Rect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        windowManager.currentWindowMetrics.bounds
    } else {
        Rect(0, 0, resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels)
    }

    /** What an ordinary launcher-like app can see about its own window. */
    fun snapshot(): Map<String, String> {
        val bounds = boundsNow()
        return mapOf(
            "displayId" to displayIdNow().toString(),
            "bounds" to "${bounds.left},${bounds.top},${bounds.right},${bounds.bottom}",
            "boundsSizePx" to "${bounds.width()}x${bounds.height()}",
            "isInMultiWindowMode" to isInMultiWindowMode.toString(),
            "configurationChanges" to configChanges.toString(),
            "multiWindowModeChanges" to multiWindowChanges.toString(),
        )
    }
}
