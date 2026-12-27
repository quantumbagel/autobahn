// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows

import android.os.SystemClock
import dev.quantumbagel.autobahn.windows.Harness.PROBE
import dev.quantumbagel.autobahn.windows.pane.PaneState
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Matrix item 16, lock. Skipped unless `-e allowScreenOff true`. It turns the screen off (`KEYCODE_SLEEP`) and on again
 * with the instrumentation's shell, and records each pane's reported state while the screen is off, and after waking.
 * On a device with a secure keyguard it then stays locked: **run it alone and last**, nothing after it can run. No PIN is
 * entered and no lock setting is touched; `-e matrixUnlockWaitSec N` (default 0) waits for the owner to unlock by hand,
 * and then the time to Interactive is recorded; otherwise recovery is `not observed (device left locked)`.
 */
class X_AppMatrixLockTest {
    @Test
    fun m16_lock() {
        val packages = (listOf(PROBE) + Matrix.packages()).distinct()
        if (!Args.flag("allowScreenOff")) {
            for (p in packages) Matrix.record(
                p,
                "#16 lock",
                "skipped (turns the screen off and leaves a secure device locked: needs -e allowScreenOff true)"
            )
            assumeTrue("needs -e allowScreenOff true", false)
        }
        val shown = packages.filter { Matrix.isInstalled(it) && Matrix.hasLauncher(it) }.take(4)
        for (p in packages - shown.toSet()) Matrix.record(p, "#16 lock", "not installed")
        val rig = Rig()
        try {
            shown.forEachIndexed { i, p ->
                val r = rig.rect(i % 2).let { base ->
                    if (i < 2) base else android.graphics.Rect(base).apply { offset(0, base.height() + 20) }
                }
                rig.open(10 + i, 1, Matrix.target(p), r)
            }
            for (i in shown.indices) rig.awaitInteractive(10 + i)
            fun states() = shown.indices.map { rig.state(10 + it)?.javaClass?.simpleName }
            val before = states()
            Harness.shell("input keyevent KEYCODE_SLEEP")
            SystemClock.sleep(3_000)
            val off = states()
            Harness.shell("input keyevent KEYCODE_WAKEUP")
            SystemClock.sleep(3_000)
            val woke = states()
            val locked =
                DeviceLock.isSecure && Harness.context.getSystemService(android.app.KeyguardManager::class.java).isDeviceLocked
            val wait = Args.int("matrixUnlockWaitSec", 0)
            val unlocked =
                wait > 0 && rig.waitFor(wait * 1_000L) { !Harness.context.getSystemService(android.app.KeyguardManager::class.java).isDeviceLocked }
            shown.forEachIndexed { i, p ->
                val interactive =
                    if (unlocked) rig.waitFor(30_000) { rig.state(10 + i) is PaneState.Interactive } else null
                val failedAnywhere = listOf(off[i], woke[i]).any { it == "Failed" }
                val detail = "before ${before[i]}, screen off ${off[i]}, after wake ${woke[i]} (device locked $locked)"
                Matrix.record(
                    p, "#16 lock",
                    when {
                        failedAnywhere -> Outcome.fail(detail)
                        interactive == true -> Outcome.pass("$detail; interactive again after the owner unlocked")
                        interactive == false -> Outcome.fail("$detail; not interactive 30 s after the owner unlocked")
                        else -> Outcome.notObserved("device left locked", detail)
                    }
                )
            }
        } finally {
            runCatching { rig.close() }
        }
    }
}
