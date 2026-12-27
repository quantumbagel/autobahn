// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car

import android.app.Activity
import android.app.ActivityOptions
import android.app.Presentation
import android.content.Intent
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.View
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** A plain activity of this (unrelated) app, for the launch attempt below. */
class ForeignProbeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(View(this).apply { setBackgroundColor(0xFFFF00FF.toInt()) })
        landedOn = display?.displayId ?: -1
        current = this
    }

    override fun onDestroy() {
        if (current === this) current = null
        super.onDestroy()
    }

    companion object {
        @Volatile
        var landedOn = -2

        @Volatile
        var current: Activity? = null
    }
}

/**
 * Security review M2, from an app that is **not** the one the App windows companion serves (this test APK has a uid of
 * its own): can it see an Autobahn pane's display, launch onto it, or put a window on it? Observation only (it records,
 * it asserts nothing); run by hand with `-e paneDisplayId N` while `:windows`' `U_ForeignAppAccessTest` holds a pane
 * open, and skipped otherwise (so it is a by-design skip in the full `:car` suite).
 */
@RunWith(AndroidJUnit4::class)
class ForeignDisplayAccessTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private fun observe(key: String, value: Any?) {
        val line = "ForeignDisplayAccess\t$key\t$value"
        Log.i("AutobahnCarTest", line)
        instrumentation.sendStatus(2, Bundle().apply { putString("observation", line) })
    }

    @Test
    fun whatAnUnrelatedAppCanDoWithAPaneDisplay() {
        val target = InstrumentationRegistry.getArguments().getString("paneDisplayId")?.toIntOrNull()
        assumeTrue("run with -e paneDisplayId N while a pane is open", target != null)
        val id = target!!
        val dm = context.getSystemService(DisplayManager::class.java)
        val all = dm.displays.map { "${it.displayId}:${it.name}:flags=0x${Integer.toHexString(it.flags)}" }
        observe("uid", android.os.Process.myUid())
        observe("displaysVisible", all)
        observe("paneDisplayListed", dm.displays.any { it.displayId == id || it.name.startsWith("autobahn-pane") })
        val display = dm.getDisplay(id)
        observe("getDisplay($id)", display?.let { "${it.name} flags=0x${Integer.toHexString(it.flags)}" })

        ForeignProbeActivity.landedOn = -2
        val launch = try {
            val intent = Intent(context, ForeignProbeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent, ActivityOptions.makeBasic().setLaunchDisplayId(id).toBundle())
            val until = SystemClock.uptimeMillis() + 3_000
            while (ForeignProbeActivity.landedOn == -2 && SystemClock.uptimeMillis() < until) SystemClock.sleep(50)
            when (val on = ForeignProbeActivity.landedOn) {
                -2 -> "no exception, but the activity did not start within 3 s"
                id -> "LAUNCHED onto the pane display $id"
                else -> "started, but on display $on (not the pane's)"
            }
        } catch (e: SecurityException) {
            "refused: SecurityException: ${e.message}"
        } catch (e: Exception) {
            "failed: $e"
        }
        observe("launchOntoPaneDisplay", launch)
        SystemClock.sleep(1_500) // the :windows side looks at what is on its display meanwhile
        instrumentation.runOnMainSync { ForeignProbeActivity.current?.finish() }

        val window = if (display == null) "no Display object: nothing to put a window on" else try {
            var shown = "not attempted"
            instrumentation.runOnMainSync {
                shown = try {
                    val p = Presentation(context, display)
                    p.setContentView(View(context).apply { setBackgroundColor(0xFF00FFFF.toInt()) })
                    p.show()
                    SystemClock.sleep(500)
                    p.dismiss()
                    "SHOWN a Presentation on the pane display"
                } catch (e: Exception) {
                    "refused: $e"
                }
            }
            shown
        } catch (e: Exception) {
            "failed: $e"
        }
        observe("presentationOnPaneDisplay", window)
    }
}
