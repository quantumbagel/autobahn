// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows

import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import dev.quantumbagel.autobahn.windows.pane.AppPaneView
import dev.quantumbagel.autobahn.windows.pane.PaneEvent
import dev.quantumbagel.autobahn.windows.pane.PaneFailure
import dev.quantumbagel.autobahn.windows.pane.PaneState

/** One line of the compatibility matrix: `pass`, `fail`, `not observed (…)` or `skipped (…)`, and what was measured. */
class Outcome(val result: String, val detail: String) {
    companion object {
        fun pass(detail: String) = Outcome("pass", detail)
        fun fail(detail: String) = Outcome("fail", detail)
        fun skipped(reason: String) = Outcome("skipped ($reason)", "")
        fun notObserved(reason: String, detail: String = "") = Outcome("not observed ($reason)", detail)
        fun of(ok: Boolean, detail: String) = if (ok) pass(detail) else fail(detail)
    }
}

/**
 * Shared by the hardware compatibility-matrix tests ([X_AppMatrixTest], [X_AppMatrixDisconnectTest],
 * [X_AppMatrixLockTest]). Instrumentation arguments: `packages a,b,c` (default: the probe only), `matrixLaunches N`
 * (5), `matrixTap`, `matrixBack`, `matrixPairs`, `matrixDisconnect`, `matrixRestartWaitSec`, `allowScreenOff`,
 * `allowRotation`. Output goes through [Harness.observe] (logcat, `observations.txt`): package names, states, counts and
 * timings only, never a window title, text, account, media title or location of a third-party app.
 */
object Matrix {
    const val TEST = "X_AppMatrix"

    fun packages(): List<String> =
        (Args.string("packages")?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() } ?: listOf(Harness.PROBE))
            .distinct()

    val launches: Int get() = Args.int("matrixLaunches", 5).coerceAtLeast(1)

    fun isInstalled(pkg: String): Boolean = try {
        Harness.context.packageManager.getPackageInfo(pkg, 0)
        true
    } catch (e: PackageManager.NameNotFoundException) {
        false
    }

    fun hasLauncher(pkg: String): Boolean = Harness.context.packageManager.getLaunchIntentForPackage(pkg) != null

    /** The probe has two activities; any other package is shown through its launcher activity. */
    fun target(pkg: String, variant: String = "embeddable"): PaneTarget =
        if (pkg == Harness.PROBE) {
            PaneTarget(Harness.PROBE, if (variant == "plain") Harness.PROBE_PLAIN else Harness.PROBE_EMBEDDABLE)
        } else {
            PaneTarget(pkg)
        }

    fun record(pkg: String, item: String, outcome: Outcome) =
        Harness.observe(
            TEST,
            "$pkg $item",
            if (outcome.detail.isEmpty()) outcome.result else "${outcome.result} | ${outcome.detail}"
        )

    fun record(pkg: String, item: String, result: String) = record(pkg, item, Outcome(result, ""))

    /** The process ids of [pkg] as a sorted list, or `unknown` (only numbers are read). */
    fun pids(pkg: String): String = try {
        Harness.shell("pidof $pkg").trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.sorted()
            .joinToString(",").ifEmpty { "unknown" }
    } catch (e: Exception) {
        "unknown"
    }

    fun packageOf(component: String?): String? = component?.substringBefore('/')

    fun median(values: List<Long>): Long? =
        values.sorted().let { if (it.isEmpty()) null else it[it.size / 2] }

    /** Milliseconds from the moment the pane was composed to each state; null when the state never came. */
    class Timings(
        val attached: Long?,
        val frame: Long?,
        val confirmed: Long?,
        val interactive: Long?,
        val failure: PaneFailure?
    ) {
        override fun toString() =
            "attached=${attached}ms frameSeen=${frame}ms appConfirmed=${confirmed}ms interactive=${interactive}ms" +
                    (failure?.let { " failure=$it" } ?: "")
    }

    fun timings(activity: PaneTestActivity, paneId: Int, generation: Int, t0: Long): Timings {
        val events = activity.timedEvents.filter { it.second.paneId == paneId && it.second.generation == generation }
        fun first(pred: (PaneState) -> Boolean): Long? = events.firstOrNull {
            val e = it.second
            e is PaneEvent.StateChanged && pred(e.state)
        }?.first?.minus(t0)

        val failed = events.mapNotNull { ((it.second as? PaneEvent.StateChanged)?.state as? PaneState.Failed)?.failure }
        return Timings(
            first { it is PaneState.Attached },
            first { it is PaneState.FrameSeen },
            first { it is PaneState.AppConfirmed },
            first { it is PaneState.Interactive },
            failed.firstOrNull(),
        )
    }
}

/** A test activity with panes, driven through the public `AppPane` composable (`PaneSpec`). */
class Rig : AutoCloseable {
    val scenario: ActivityScenario<PaneTestActivity>

    init {
        Harness.awaitOn()
        scenario = Harness.launch()
    }

    /** The host activity; read from the main thread too, so it is cached ([reacquire] after a recreation). */
    var activity: PaneTestActivity = Harness.activity(scenario)
        private set

    fun reacquire() {
        activity = Harness.activity(scenario)
    }

    /** Both panes of a two-pane test fit side by side in the real window: at most 480 dp each, from the display metrics. */
    val paneDp: Float
        get() {
            val m = Harness.context.resources.displayMetrics
            val widthDp = m.widthPixels * 160f / m.densityDpi
            return minOf(480f, (widthDp - 120f) / 2f)
        }

    fun rect(slot: Int, wDp: Float = paneDp, hDp: Float = paneDp): Rect {
        val w = Harness.dpToPx(wDp)
        return Harness.rect(40 + slot * (Harness.dpToPx(paneDp) + 40), 0, w, Harness.dpToPx(hDp))
    }

    fun open(paneId: Int, generation: Int, target: PaneTarget, rect: Rect): Long {
        val t0 = SystemClock.uptimeMillis()
        Harness.onMain { activity.specs += PaneSpec(paneId, generation, target, rect) }
        return t0
    }

    fun view(paneId: Int): AppPaneView? = activity.paneView(paneId)

    fun state(paneId: Int): PaneState? = Harness.onMain { view(paneId)?.paneState }

    fun displayId(paneId: Int): Int = Harness.onMain { view(paneId)?.displayId ?: -1 }

    fun topPackage(paneId: Int): String? = Matrix.packageOf(Harness.onMain { view(paneId)?.topComponent })

    /** Interactive or Failed within [timeoutMs]; the state it ended in (null: neither). Never throws. */
    fun awaitSettled(paneId: Int, timeoutMs: Long = 45_000): PaneState? {
        try {
            Harness.await("pane $paneId interactive or failed", timeoutMs) {
                val s = state(paneId)
                s is PaneState.Interactive || s is PaneState.Failed
            }
        } catch (_: AssertionError) {
            // The caller records what state it is in.
        }
        return state(paneId)
    }

    fun awaitInteractive(paneId: Int, timeoutMs: Long = 45_000): Boolean =
        awaitSettled(paneId, timeoutMs) is PaneState.Interactive

    fun setRect(paneId: Int, rect: Rect) = Harness.onMain {
        val i = activity.specs.indexOfFirst { it.paneId == paneId }
        activity.specs[i] = activity.specs[i].copy(rect = rect)
    }

    fun nextGeneration(paneId: Int, generation: Int, target: PaneTarget? = null) = Harness.onMain {
        val i = activity.specs.indexOfFirst { it.paneId == paneId }
        val s = activity.specs[i]
        activity.specs[i] = s.copy(generation = generation, target = target ?: s.target)
    }

    fun remove(paneId: Int) = Harness.onMain { activity.specs.removeAll { it.paneId == paneId } }

    fun awaitDisplays(n: Int, timeoutMs: Long = 10_000) =
        Harness.await("$n pane displays left", timeoutMs) { Harness.counts().displays == n }

    /** Events of one pane that arrived after [since] (uptime ms). */
    fun eventsSince(paneId: Int, since: Long): List<Pair<Long, PaneEvent>> =
        activity.timedEvents.filter { it.second.paneId == paneId && it.first >= since }

    fun waitFor(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val end = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < end) {
            if (condition()) return true
            SystemClock.sleep(50)
        }
        return condition()
    }

    override fun close() {
        try {
            Harness.onMain { activity.specs.clear() }
            runCatching { awaitDisplays(0, 10_000) }
        } finally {
            scenario.close()
        }
    }
}
