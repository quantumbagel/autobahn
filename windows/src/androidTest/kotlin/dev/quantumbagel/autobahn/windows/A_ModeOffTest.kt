// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows

import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.windows.Harness.CLOCK
import dev.quantumbagel.autobahn.windows.Harness.observe
import dev.quantumbagel.autobahn.windows.wire.Wire
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Run with **no** companion running: the default, App windows off. */
@RunWith(AndroidJUnit4::class)
class A_ModeOffTest {
    private val name = "A_ModeOff"

    @Test
    fun offShowsThePlaceholderAndStartsNothing() {
        SystemClock.sleep(3000) // A running companion would have connected by now.
        assertEquals(ModeState.Off, Harness.host.mode.value)
        val scenario = Harness.launch()
        try {
            val activity = Harness.activity(scenario)
            Harness.onMain {
                activity.specs += PaneSpec(
                    1,
                    1,
                    PaneTarget(CLOCK),
                    Harness.rect(40, 0, Harness.dpToPx(400f), Harness.dpToPx(300f))
                )
            }
            Harness.await("pane composed") { Harness.onMain { activity.paneView(1) } != null }
            SystemClock.sleep(1000)
            val view = activity.paneView(1)!!
            val message = Harness.onMain { view.placeholderMessage?.toString() }
            observe(name, "placeholderMessage", message)
            assertEquals(Harness.context.getString(R.string.windows_pane_off), message)
            assertEquals("App windows is off", message)
            assertNull("no pane is opened while off", Harness.onMain { view.paneState })
            assertEquals("no launch attempted", 0, Harness.host.launchRequests)
            val button = Harness.onMain { findButton(view) }!!
            observe(name, "placeholderButton", Harness.onMain { button.text })
            Harness.onMain { button.performClick() }
            assertEquals("the button opens the turn-on page", 1, activity.guideOpened)
            Harness.onMain { activity.showGuide.value = true }
            SystemClock.sleep(800)
            assertTrue("the page composes", !activity.isFinishing)
        } finally {
            scenario.close()
        }
    }

    @Test
    fun guideHasThisInstallsCommand() {
        val guide = Harness.host.guide
        val apk = Harness.context.applicationInfo.sourceDir
        observe(name, "guideCommand", guide.command)
        observe(name, "guideStopCommand", guide.stopCommand)
        guide.steps.forEachIndexed { i, s -> observe(name, "guideStep${i + 1}", s.replace('\n', ' ')) }
        assertEquals("adb shell CLASSPATH=$apk app_process / ${Wire.MAIN_CLASS}", guide.command)
        assertTrue("the APK exists", File(apk).exists())
        assertEquals(5, guide.steps.size)
        assertTrue(guide.steps[3].contains(guide.command))
    }

    private fun findButton(v: View): Button? {
        if (v is Button) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) findButton(v.getChildAt(i))?.let { return it }
        return null
    }
}
