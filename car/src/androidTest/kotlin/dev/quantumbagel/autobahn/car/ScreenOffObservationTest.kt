// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car

import android.os.Build
import android.os.PowerManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.quantumbagel.autobahn.car.service.Phase
import dev.quantumbagel.autobahn.headunit.FrameKind
import dev.quantumbagel.autobahn.headunit.HeadUnitProfile
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Observation, not an assertion of desired behaviour: what happens to projection when the phone's screen turns off
 * (and the insecure emulator keyguard appears), and after it turns back on. The test harness presses the power key with
 * the instrumentation's shell (a test stimulus; production code never runs a shell command). Writes
 * `car-screen-off.json`. Emulator only; with a secure lock screen on a real phone the result may differ.
 *
 * On a device with a secure keyguard (the owner's tablet) the device locks when the screen goes off and a test cannot
 * unlock it, so this test is skipped there unless `-e allowScreenOff true`; run it alone and last, it leaves the device
 * locked.
 */
@RunWith(AndroidJUnit4::class)
class ScreenOffObservationTest {
    private fun shell(cmd: String) {
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(cmd).close()
    }

    @Test
    fun observeScreenOffAndOn() = runBlocking {
        DeviceGuard.assumeScreenOffAllowed()
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val power = ctx.getSystemService(PowerManager::class.java)
        Harness(HeadUnitProfile.WIDE).use { h ->
            h.connectAndStream()
            val (cx, cy) = h.counterCentre
            delay(1_500)
            val framesOn = h.sim.record().frames.size

            shell("input keyevent KEYCODE_SLEEP")
            eventually(5_000, "screen off") { !power.isInteractive }
            delay(2_500)
            val framesAtOff = h.sim.record().frames.size
            val pausedWhileOff = h.host.state.value.video.displayPaused
            h.sim.tapFrame(cx, cy)
            delay(2_500)
            val countWhileOff = h.counter.count.intValue
            val framesAfterOffTap = h.sim.record().frames.size
            val phaseWhileOff = h.host.state.value.phase

            shell("input keyevent KEYCODE_WAKEUP")
            eventually(5_000, "screen on") { power.isInteractive }
            shell("wm dismiss-keyguard")
            delay(2_500)
            val framesAfterOn = h.sim.record().frames.size
            h.sim.tapFrame(cx, cy)
            delay(1_500)
            val countAfterOn = h.counter.count.intValue
            val keyframesAfterOn = h.sim.record().frames.drop(framesAfterOn).count { it.kind == FrameKind.KEYFRAME }
            val st = h.host.state.value

            val json = """
                |{
                |  "label": "emulator, simulated receiver, in-memory link; power key pressed by the test's shell (stimulus only); insecure emulator keyguard",
                |  "device": {"release": "${Build.VERSION.RELEASE}", "sdk": ${Build.VERSION.SDK_INT}, "type": "${Build.TYPE}", "tags": "${Build.TAGS}"},
                |  "framesReceivedBeforeScreenOff": $framesOn,
                |  "framesReceivedByScreenOffPlus2500ms": $framesAtOff,
                |  "virtualDisplayPausedWhileOff": $pausedWhileOff,
                |  "tapWhileOffReachedTheUi": ${countWhileOff == 1},
                |  "framesReceivedAfterTapWhileOff": ${framesAfterOffTap - framesAtOff},
                |  "linkPhaseWhileOff": "$phaseWhileOff",
                |  "framesReceivedInFirst2500msAfterScreenOn": ${framesAfterOn - framesAfterOffTap},
                |  "tapAfterScreenOnReachedTheUi": ${countAfterOn == countWhileOff + 1},
                |  "keyframesAfterScreenOn": $keyframesAfterOn,
                |  "displayPauses": ${st.video.displayPauses},
                |  "linkPhaseAtEnd": "${st.phase}"
                |}
                |""".trimMargin()
            File(ctx.getExternalFilesDir(null), "car-screen-off.json").writeText(json)
            assertEquals("the link survives the screen going off", Phase.PROJECTING, phaseWhileOff)
            h.bench.stop()
            h.awaitEnded()
            h.assertReleased()
        }
    }
}
