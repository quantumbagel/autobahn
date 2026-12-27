// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows

import android.os.SystemClock
import dev.quantumbagel.autobahn.windows.Harness.PROBE
import dev.quantumbagel.autobahn.windows.pane.PaneState
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Matrix item 14, recovery from companion disconnection. Opt-in (`-e matrixDisconnect true`) and run alone, last:
 * it stops the companion through Autobahn's own Turn off API (`WindowHost.stopCompanion`), which ends the process you
 * started, so nothing after it in the same run has a companion.
 *
 * Panes: the probe and every installed package of `-e packages` (at most four panes). It records each pane's reported
 * state after the companion is stopped, then prints `AWAITING_COMPANION_RESTART` with the exact command (logcat tag
 * `AutobahnWindowsTest`, and the observation file) and waits up to `-e matrixRestartWaitSec` (default 180) for you
 * to start the companion again: the marker is the host reporting `ModeState.On`. Without a restart the
 * recovery is `not observed (no restart within N s)`; with one, each pane's time to Interactive again is recorded.
 */
class X_AppMatrixDisconnectTest {
    @Test
    fun m14_companionDisconnectionAndRecovery() {
        val packages = (listOf(PROBE) + Matrix.packages()).distinct()
        if (!Args.flag("matrixDisconnect")) {
            for (p in packages) Matrix.record(
                p,
                "#14 recovery from companion disconnection",
                "skipped (stops the companion: needs -e matrixDisconnect true)"
            )
            assumeTrue("needs -e matrixDisconnect true", false)
        }
        val shown = packages.filter { Matrix.isInstalled(it) && Matrix.hasLauncher(it) }.take(4)
        for (p in packages - shown.toSet()) Matrix.record(
            p,
            "#14 recovery from companion disconnection",
            "not installed"
        )
        val rig = Rig()
        try {
            shown.forEachIndexed { i, p ->
                // Two rows of two so that every pane has a real surface in a portrait or landscape window.
                val r = rig.rect(i % 2).let { base ->
                    if (i < 2) base else android.graphics.Rect(base).apply { offset(0, base.height() + 20) }
                }
                rig.open(10 + i, 1, Matrix.target(p), r)
            }
            for (i in shown.indices) rig.awaitInteractive(10 + i)
            Harness.host.stopCompanion()
            Harness.await("the host reports Off after Turn off", 10_000) { Harness.host.mode.value == ModeState.Off }
            SystemClock.sleep(3_000)
            val afterStop = shown.mapIndexed { i, p ->
                val s = rig.state(10 + i)
                val msg = Harness.onMain { rig.view(10 + i)?.placeholderMessage?.toString() }
                Matrix.record(
                    p,
                    "#14 pane after the companion was stopped",
                    Outcome.pass("mode ${Harness.host.mode.value}, pane ${s?.javaClass?.simpleName}${(s as? PaneState.Failed)?.let { " failure=${it.failure}" } ?: ""}, placeholder \"$msg\""))
                s
            }
            val wait = Args.int("matrixRestartWaitSec", 180)
            Harness.observe(
                Matrix.TEST,
                "AWAITING_COMPANION_RESTART",
                "within $wait s run: ${Harness.host.guide.command}"
            )
            val t0 = SystemClock.uptimeMillis()
            val back = rig.waitFor(wait * 1_000L) { Harness.host.mode.value is ModeState.On }
            if (!back) {
                for (p in shown) Matrix.record(
                    p,
                    "#14 recovery from companion disconnection",
                    Outcome.notObserved(
                        "no restart within $wait s",
                        "states after the stop: ${afterStop.map { it?.javaClass?.simpleName }}"
                    )
                )
                return
            }
            val onAfter = SystemClock.uptimeMillis() - t0
            shown.forEachIndexed { i, p ->
                val recovered = rig.waitFor(60_000) { rig.state(10 + i) is PaneState.Interactive }
                val ms = SystemClock.uptimeMillis() - t0 - onAfter
                Matrix.record(
                    p, "#14 recovery from companion disconnection",
                    Outcome.of(
                        recovered,
                        "mode On ${onAfter}ms after the stop; pane interactive again $recovered ${ms}ms after the mode returned; final state ${
                            rig.state(10 + i)?.javaClass?.simpleName
                        }"
                    )
                )
            }
        } finally {
            runCatching { rig.close() }
        }
    }
}
