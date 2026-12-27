// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.probe

import android.app.Activity
import android.content.res.Configuration
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.WindowManager

/** Shared behaviour of the two probe activities; they differ only in their manifest opt-ins. */
abstract class ProbeActivityBase : Activity() {
    /** Key under which this activity publishes its state ("embeddable" or "plain"). */
    abstract val variant: String

    private lateinit var panel: ProbePanel
    private var configChangeCount = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        panel = ProbePanel(this, variant, displayId = { currentDisplayId() }, windowBounds = { currentBounds() })
        panel.restoreFrom(savedInstanceState)
        panel.extras["lifecycle"] = "created"
        panel.extras["configChanges"] = "0"
        setContentView(panel.root)
        ProbeStateStore.register(variant, this)
        panel.refresh()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        panel.saveInto(outState)
    }

    override fun onResume() {
        super.onResume()
        mark("lifecycle", "resumed")
    }

    override fun onPause() {
        mark("lifecycle", "paused")
        super.onPause()
    }

    override fun onDestroy() {
        mark("lifecycle", "destroyed")
        super.onDestroy()
    }

    override fun onTopResumedActivityChanged(isTopResumedActivity: Boolean) {
        super.onTopResumedActivityChanged(isTopResumedActivity)
        mark("topResumed", isTopResumedActivity.toString())
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        configChangeCount++
        panel.extras["configChanges"] = configChangeCount.toString()
        panel.refresh()
    }

    override fun onMultiWindowModeChanged(isInMultiWindowMode: Boolean, newConfig: Configuration) {
        super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig)
        mark("multiWindow", isInMultiWindowMode.toString())
    }


    private fun mark(key: String, value: String) {
        if (!::panel.isInitialized) return
        panel.extras[key] = value
        panel.extras["taskId"] = taskId.toString()
        panel.extras["inMultiWindow"] = isInMultiWindowMode.toString()
        panel.refresh()
    }

    private fun currentDisplayId(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            display.displayId
        } else {
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.displayId
        }

    private fun currentBounds(): Rect =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            windowManager.currentWindowMetrics.bounds
        } else {
            Rect(0, 0, resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels)
        }
}
