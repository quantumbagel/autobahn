// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.labs

import android.app.Activity
import android.graphics.Typeface
import android.os.Bundle
import android.util.Log
import android.view.WindowManager
import android.widget.ScrollView
import android.widget.TextView

/**
 * A normal-launch screen that runs the whole suite as an ordinary, non-instrumented app and writes
 * `labs-ordinary.json`. This is what the main app's debug screen will do on a real phone: no ADB, no harness
 * identity, no shell observer (so no dumpsys observations and no simulated finger).
 */
class LabsRunnerActivity : Activity() {
    private lateinit var log: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        log = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 11f
            text =
                "Starting. Keep the screen on and unlocked. When a blue counter fills the screen, tap it once.\n"
            setPadding(24, 48, 24, 24)
        }
        setContentView(ScrollView(this).apply { addView(log) })
        if (savedInstanceState == null) {
            Thread({ runSuite() }, "labs-suite").start()
        }
    }

    private fun runSuite() {
        LabEnvironment.instrumentation = null
        LabEnvironment.shell = null
        val run = SuiteRunner.run(applicationContext, "ordinary") { line ->
            runOnUiThread { log.append(line + "\n") }
        }
        val file = SuiteRunner.write(applicationContext, run, "labs-ordinary.json")
        Log.i(LABS_TAG, "ordinary run written to ${file.absolutePath}")
        runOnUiThread { log.append("done: ${file.absolutePath}\n") }
    }
}
