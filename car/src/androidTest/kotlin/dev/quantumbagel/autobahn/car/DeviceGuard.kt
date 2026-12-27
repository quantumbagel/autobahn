// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car

import android.app.Activity
import android.app.KeyguardManager
import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue

/** A window that holds the screen on, so a retail screen timeout does not lock the device during a long run. */
class KeepAwakeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(android.view.View(this))
    }
}

/**
 * What keeps the `:car` suite safe on a retail device. Instrumentation arguments: `allowScreenOff true` runs
 * [ScreenOffObservationTest] (it turns the screen off and leaves a secure device locked: alone, last).
 * No test of this suite stops, clears or touches any other app, and none changes a setting.
 */
object DeviceGuard {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private var holder: ActivityScenario<KeepAwakeActivity>? = null

    fun arg(name: String): String? = InstrumentationRegistry.getArguments().getString(name)

    private fun keyguard() = instrumentation.targetContext.getSystemService(KeyguardManager::class.java)

    val isSecure: Boolean get() = keyguard().isDeviceSecure

    /** Fails at once, with the reason, when the device is locked; a test never enters a PIN or changes the lock. */
    fun requireUnlocked() {
        val k = keyguard()
        val end = SystemClock.uptimeMillis() + 2_000
        while (k.isKeyguardLocked && SystemClock.uptimeMillis() < end) SystemClock.sleep(100)
        if (k.isKeyguardLocked || k.isDeviceLocked) {
            fail(
                "The device is locked (isKeyguardLocked=${k.isKeyguardLocked} isDeviceLocked=${k.isDeviceLocked}). " +
                    "Unlock it by hand and start the run again; a test never enters a PIN and never changes the lock."
            )
        }
    }

    /**
     * Checks the device is unlocked and holds the screen on with a window of this test app. The window is launched
     * again whenever it is gone: the test runner finishes every activity after each test, so one launch per process
     * held the screen on for the first test only (seen on a tablet: the suite outlasted the screen timeout and the
     * device locked half-way).
     */
    @Synchronized
    fun ensure() {
        instrumentation.uiAutomation.executeShellCommand("input keyevent KEYCODE_WAKEUP").close()
        requireUnlocked()
        val gone = holder?.let { runCatching { it.state == Lifecycle.State.DESTROYED }.getOrDefault(true) } ?: true
        if (gone) holder = ActivityScenario.launch(KeepAwakeActivity::class.java)
    }

    fun assumeScreenOffAllowed() = assumeTrue(
        "turns the screen off and leaves a secure device locked: run alone, last, with -e allowScreenOff true",
        arg("allowScreenOff").equals("true", true) || !isSecure,
    )

    /** The H.264 encoder Android hands out for `video/avc` here (named in failure messages: hardware differs). */
    fun encoderName(): String = try {
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        try {
            val name = codec.name
            val hardware = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                .firstOrNull { it.name == name }?.isHardwareAccelerated
            "$name (hardwareAccelerated=$hardware)"
        } finally {
            codec.release()
        }
    } catch (e: Exception) {
        "unknown (${e.javaClass.simpleName})"
    }
}
