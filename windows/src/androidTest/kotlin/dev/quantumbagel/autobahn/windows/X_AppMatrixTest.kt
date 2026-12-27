// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows

import android.media.AudioManager
import android.os.SystemClock
import android.view.Surface
import android.view.WindowManager
import dev.quantumbagel.autobahn.windows.Harness.PROBE
import dev.quantumbagel.autobahn.windows.pane.PaneEvent
import dev.quantumbagel.autobahn.windows.pane.PaneState
import org.junit.Assume.assumeTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.internal.AssumptionViolatedException
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import org.junit.runners.Parameterized
import org.junit.runners.Parameterized.Parameters

/**
 * The hardware compatibility matrix of App windows, one parameter per package (`-e packages a,b,c`; default the probe
 * only). Every item writes one observation line `X_AppMatrix  <package> #NN <item>  <result> | <measurements>` with the
 * result `pass`, `fail`, `not observed (why)` or `skipped (why)`; a package that is not installed is reported
 * `not installed`, never failed. Needs the companion running (started with THIS test APK's path, see `tools/check.sh`)
 * and `:probe` installed.
 *
 * What this class never does to a third-party app: type, start playback, sign in, set an alarm or a timer, stop or clear
 * it, or copy its pixels anywhere (the frame check keeps a variance and a hash in memory). A tap into a third-party
 * app's content (items 5 and 12) needs `-e matrixTap true`; Back (item 10) needs `-e matrixBack true`; the pairs of
 * item 12 need `-e matrixPairs true`; rotation (item 15) can be refused with `-e allowRotation false`.
 *
 * Items 14 (the companion is stopped) and 16 (the screen is turned off) live in [X_AppMatrixDisconnectTest] and
 * [X_AppMatrixLockTest]: each needs an opt-in and changes what later tests can do.
 *
 * Item 17, behavior after an Autobahn update, cannot be observed inside one instrumentation (installing the update ends
 * the instrumentation and the companion). It is reported `not observed (manual procedure)`. The procedure:
 * 1. With the companion running from the installed test APK, run this class and keep `observations.txt` as "before".
 * 2. Install the new build of the same package over it: `adb install -r -t <new test APK>` (never uninstall; never `-g`).
 *    The companion notices within a second that its APK was replaced (`InstallCheck`) and ends itself; the app reports
 *    `Lost(CompanionOutdated)` or `Off`. Run `L_OutdatedCompanionTest` alone to record that, and the command it prints.
 * 3. Start the companion with the new command (`adb shell pm path dev.quantumbagel.autobahn.windows.test`, then
 *    `adb shell CLASSPATH=<path> app_process / dev.quantumbagel.autobahn.windows.companion.CompanionMain`).
 * 4. Run this class again and compare each item with "before": same results, same package list, timings of the same order.
 */
@RunWith(Parameterized::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class X_AppMatrixTest(private val pkg: String) {
    companion object {
        @JvmStatic
        @Parameters(name = "{0}")
        fun packages(): List<String> = Matrix.packages()

        private const val A = 1
        private const val B = 2
    }

    private val isProbe get() = pkg == PROBE
    private val variant get() = "embeddable"

    /** Runs one item: not installed and failures are recorded, the outcome is written, then judged. */
    private fun item(n: Int, title: String, body: (Rig) -> Outcome) {
        val key = "#%02d %s".format(n, title)
        if (!Matrix.isInstalled(pkg)) {
            Matrix.record(pkg, key, "not installed")
            assumeTrue("$pkg is not installed", false)
        }
        if (!Matrix.hasLauncher(pkg)) {
            Matrix.record(pkg, key, "skipped (no launcher activity, nothing the companion could open)")
            assumeTrue("$pkg has no launcher activity", false)
        }
        var rig: Rig? = null
        var result: Outcome? = null
        try {
            rig = Rig()
            result = body(rig)
        } catch (e: AssumptionViolatedException) {
            Matrix.record(pkg, key, Outcome.skipped(e.message ?: "assumption"))
            throw e
        } catch (e: Throwable) {
            Matrix.record(pkg, key, Outcome.fail("${e.javaClass.simpleName}: ${e.message?.take(400)}"))
            throw e
        } finally {
            runCatching { rig?.close() }
        }
        val outcome = result!!
        Matrix.record(pkg, key, outcome)
        if (outcome.result == "fail") org.junit.Assert.fail("$pkg $key: ${outcome.detail}")
        if (outcome.result.startsWith("skipped")) assumeTrue(outcome.result, false)
    }

    /** The "other" app of a two-pane item: the probe's plain activity when the package is the probe, else the probe. */
    private fun companionTarget(): PaneTarget = if (isProbe) Matrix.target(PROBE, "plain") else Matrix.target(PROBE)

    private fun probeCount(v: String) = Harness.probeState(v).getInt("count")

    /** A tap at the probe's own tap-region centre in pane [paneId] (never used on a third-party app). */
    private fun tapProbe(rig: Rig, paneId: Int, v: String) {
        val s = Harness.probeState(v)
        Harness.tapDisplayPoint(rig.view(paneId)!!, s.getInt("tapCenterX").toFloat(), s.getInt("tapCenterY").toFloat())
    }

    // ------------------------------------------------------------------------------------------------------ 1

    @Test
    fun m01_launchReliability() = item(1, "launch reliability") { rig ->
        val n = Matrix.launches
        val rows = ArrayList<String>()
        val failures = ArrayList<String>()
        var ok = 0
        for (i in 1..n) {
            val t0 = rig.open(A, i, Matrix.target(pkg), rig.rect(0))
            val state = rig.awaitSettled(A, 60_000)
            val t = Matrix.timings(rig.activity, A, i, t0)
            if (state is PaneState.Interactive) ok++ else failures += "#$i ${(state as? PaneState.Failed)?.failure ?: "no state in 60 s (${state?.javaClass?.simpleName})"}"
            rows += "#$i $t"
            rig.remove(A)
            rig.awaitDisplays(0)
        }
        Outcome.of(
            ok == n,
            "interactive $ok/$n; ${rows.joinToString("; ")}${if (failures.isEmpty()) "" else "; failures $failures"}"
        )
    }

    // ------------------------------------------------------------------------------------------------------ 2

    @Test
    fun m02_independentRendering() = item(2, "independent rendering") { rig ->
        val second = companionTarget()
        rig.open(A, 1, Matrix.target(pkg), rig.rect(0))
        rig.open(B, 1, second, rig.rect(1))
        val both = rig.awaitInteractive(A) && rig.awaitInteractive(B)
        if (!both) return@item Outcome.fail("not both interactive: A ${rig.state(A)} B ${rig.state(B)}")
        if (isProbe) {
            // Two probes look alike until one is touched: count the plain one up.
            Harness.await("plain probe published") {
                Harness.probeState("plain").getInt("displayId", -1) == rig.displayId(B)
            }
            repeat(3) { tapProbe(rig, B, "plain"); SystemClock.sleep(150) }
            Harness.await("plain probe counted 3") { probeCount("plain") >= 3 }
            SystemClock.sleep(500)
        }
        val fa = Harness.copyPane(rig.view(A)!!)
        val fb = Harness.copyPane(rig.view(B)!!)
        if (fa == null || fb == null) return@item Outcome.fail("no frame could be copied from the pane's own surface (A ${fa != null}, B ${fb != null})")
        val va = Harness.variance(fa)
        val vb = Harness.variance(fb)
        val differ = Harness.hash(fa) != Harness.hash(fb)
        Outcome.of(
            va > 5.0 && vb > 5.0 && differ,
            "lumaVariance A ${Harness.fmt(va)} B ${Harness.fmt(vb)}, panes differ $differ (frames kept in memory only)"
        )
    }

    // ------------------------------------------------------------------------------------------------------ 3

    @Test
    fun m03_applicationIdentity() = item(3, "application identity") { rig ->
        rig.open(A, 1, Matrix.target(pkg), rig.rect(0))
        if (!rig.awaitInteractive(A)) return@item Outcome.fail("pane did not become interactive: ${rig.state(A)}")
        val top = rig.topPackage(A)
        val confirmed = ((rig.state(A) as? PaneState.Interactive)?.component)?.let(Matrix::packageOf)
        Outcome.of(
            top == pkg && confirmed == pkg,
            "requested $pkg, top of the pane's display $top, confirmed $confirmed (from the host's reported state)"
        )
    }

    // ------------------------------------------------------------------------------------------------------ 4

    @Test
    fun m04_firstFrameDetectionTime() = item(4, "first frame detection time") { rig ->
        val sinceAttached = ArrayList<Long>()
        val sinceBind = ArrayList<Long>()
        val variances = ArrayList<String>()
        val n = 3
        for (i in 1..n) {
            val t0 = rig.open(A, i, Matrix.target(pkg), rig.rect(0))
            rig.awaitSettled(A, 60_000)
            val t = Matrix.timings(rig.activity, A, i, t0)
            if (t.frame != null && t.attached != null) {
                sinceAttached += t.frame - t.attached
                sinceBind += t.frame
                variances += Harness.fmt(Harness.onMain { rig.view(A)!!.firstFrameVariance })
            }
            rig.remove(A)
            rig.awaitDisplays(0)
        }
        Outcome.of(
            sinceBind.size == n,
            "frames seen $n of ${sinceBind.size}; attached to FrameSeen median ${Matrix.median(sinceAttached)}ms $sinceAttached; " +
                    "bind to FrameSeen median ${Matrix.median(sinceBind)}ms $sinceBind; first-frame luma variance $variances"
        )
    }

    // ------------------------------------------------------------------------------------------------------ 5

    @Test
    fun m05_touchAccuracy() = item(5, "touch accuracy") { rig ->
        rig.open(A, 1, Matrix.target(pkg), rig.rect(0))
        if (!rig.awaitInteractive(A)) return@item Outcome.fail("pane did not become interactive: ${rig.state(A)}")
        val v = rig.view(A)!!
        if (!isProbe) {
            if (!ThirdParty.tapsAllowed()) return@item Outcome.skipped("a tap in a real app can start playback or navigation: needs -e matrixTap true")
            // Only "the picture changed after a tap at the centre", compared as an in-memory hash.
            var before = Harness.hash(Harness.copyPane(v) ?: return@item Outcome.fail("no frame"))
            val still = SystemClock.uptimeMillis() + 6_000
            while (SystemClock.uptimeMillis() < still) {
                SystemClock.sleep(700)
                val again = Harness.hash(Harness.copyPane(v) ?: break)
                if (again == before) break
                before = again
            }
            val g = Harness.geometry(v)
            Harness.tapDisplayPoint(v, g.displayWidth / 2f, g.displayHeight / 2f)
            var changedAfter: Long? = null
            val t0 = SystemClock.uptimeMillis()
            while (SystemClock.uptimeMillis() - t0 < 3_000 && changedAfter == null) {
                SystemClock.sleep(150)
                if (Harness.copyPane(v)?.let { Harness.hash(it) } != before) changedAfter =
                    SystemClock.uptimeMillis() - t0
            }
            return@item if (changedAfter != null) Outcome.pass("picture changed ${changedAfter}ms after a tap at the centre") else Outcome.notObserved(
                "picture unchanged 3 s after a tap at the centre"
            )
        }
        Harness.await("probe published on the pane's display") {
            Harness.probeState(variant).getInt("displayId", -1) == rig.displayId(A)
        }
        val s0 = Harness.probeState(variant)
        val cx = s0.getInt("tapCenterX").toFloat()
        val cy = s0.getInt("tapCenterY").toFloat()
        val errors = ArrayList<String>()
        fun tapAndCheck(label: String, x: Float, y: Float): Boolean {
            val before = probeCount(variant)
            Harness.tapDisplayPoint(v, x, y)
            val counted = rig.waitFor(5_000) { probeCount(variant) >= before + 1 }
            SystemClock.sleep(400)
            val s = Harness.probeState(variant)
            val dx = s.getFloat("lastRawX") - x
            val dy = s.getFloat("lastRawY") - y
            val exact =
                counted && s.getInt("count") == before + 1 && kotlin.math.abs(dx) <= 1.5f && kotlin.math.abs(dy) <= 1.5f
            errors += "$label ${if (exact) "ok" else "WRONG"} (count ${before}->${s.getInt("count")}, dx ${
                Harness.fmt(
                    dx.toDouble()
                )
            } dy ${Harness.fmt(dy.toDouble())})"
            return exact
        }

        var ok = tapAndCheck("center", cx, cy)
        val after = Harness.probeState(variant)
        val left = after.getFloat("lastRawX") - after.getFloat("lastX")
        val top = after.getFloat("lastRawY") - after.getFloat("lastY")
        val right = left + 2 * (cx - left)
        val bottom = top + 2 * (cy - top)
        val m = 6f
        ok = tapAndCheck("top-left", left + m, top + m) && ok
        ok = tapAndCheck("top-right", right - m, top + m) && ok
        ok = tapAndCheck("bottom-left", left + m, bottom - m) && ok
        ok = tapAndCheck("bottom-right", right - m, bottom - m) && ok
        Outcome.of(ok, errors.joinToString("; "))
    }

    // ------------------------------------------------------------------------------------------------------ 6

    @Test
    fun m06_keyboardAndFocus() = item(6, "keyboard and focus") { rig ->
        rig.open(A, 1, Matrix.target(pkg), rig.rect(0))
        if (!rig.awaitInteractive(A)) return@item Outcome.fail("pane did not become interactive: ${rig.state(A)}")
        val v = rig.view(A)!!
        val displayId = rig.displayId(A)
        if (!isProbe) {
            // Only whether focus can be given to the pane: no typing, no tap.
            val since = SystemClock.uptimeMillis()
            Harness.onMain { v.focusApp() }
            SystemClock.sleep(2_000)
            val errors = rig.eventsSince(A, since).map { it.second }.filterIsInstance<PaneEvent.Error>()
            val windows = A11y.windows(displayId).size
            val interactive = rig.state(A) is PaneState.Interactive
            return@item Outcome.of(
                errors.isEmpty() && interactive,
                "focus request without error ${errors.isEmpty()}, pane still interactive $interactive, windows listed on the pane's display $windows (no typing)"
            )
        }
        Harness.await("probe published on the pane's display") {
            Harness.probeState(variant).getInt("displayId", -1) == displayId
        }
        var edit: android.graphics.Rect? = null
        Harness.await("the probe's text field is visible to accessibility") {
            edit = A11y.find(displayId, "android.widget.EditText")?.first
            edit != null
        }
        Harness.tapDisplayPoint(v, edit!!.exactCenterX(), edit!!.exactCenterY())
        val focus = rig.waitFor(8_000) { Harness.probeState(variant).getBoolean("imeFocus") }
        val ime = rig.waitFor(8_000) {
            Harness.probeState(variant).let { it.getBoolean("imeVisible") && it.getBoolean("imeActive") }
        }
        val onPane = A11y.hasInputMethodWindow(displayId)
        Harness.shell("input -d $displayId text matrix")
        val typed =
            rig.waitFor(5_000) { A11y.find(displayId, "android.widget.EditText")?.second?.toString() == "matrix" }
        Harness.onMain { v.back() } // the first Back closes the keyboard
        rig.waitFor(5_000) { !Harness.probeState(variant).getBoolean("imeVisible") }
        Outcome.of(
            focus && ime && typed,
            "textFieldFocus $focus, imeActive+visible $ime, imeWindowListedOnPaneDisplay $onPane, typedTextArrived $typed"
        )
    }

    // ------------------------------------------------------------------------------------------------------ 7

    private class Step(val label: String, val wDp: Float, val hDp: Float)

    @Test
    fun m07_resizeBehavior() = item(7, "resize behavior") { rig ->
        val sizes = listOf(Step("480x478dp", 480f, 478f), Step("400x360dp", 400f, 360f), Step("480x480dp", 480f, 480f))
        rig.open(A, 1, Matrix.target(pkg), rig.rect(0, 480f, 480f))
        if (!rig.awaitInteractive(A)) return@item Outcome.fail("pane did not become interactive: ${rig.state(A)}")
        val display = rig.displayId(A)
        val pidsBefore = Matrix.pids(pkg)
        val taskBefore = if (isProbe) Harness.probeState(variant).getString("x.taskId") else null
        val rows = ArrayList<String>()
        var ok = true
        for (step in sizes) {
            val t0 = SystemClock.uptimeMillis()
            rig.setRect(A, rig.rect(0, step.wDp, step.hDp))
            val resized = rig.waitFor(10_000) { rig.eventsSince(A, t0).any { it.second is PaneEvent.Resized } }
            val resizedAt = rig.eventsSince(A, t0).firstOrNull { it.second is PaneEvent.Resized }?.first?.minus(t0)
            val interactive = rig.waitFor(15_000) { rig.state(A) is PaneState.Interactive }
            val interactiveMs = SystemClock.uptimeMillis() - t0
            val sameDisplay = rig.displayId(A) == display
            val pids = Matrix.pids(pkg)
            val samePid = pidsBefore == "unknown" || pids == pidsBefore
            val sameTask = taskBefore == null || Harness.probeState(variant).getString("x.taskId") == taskBefore
            val boundsOk = !isProbe || rig.waitFor(5_000) {
                kotlin.math.abs(Harness.probeState(variant).getFloat("boundsHeightDp") - step.hDp) <= 0.5f
            }
            ok = ok && resized && interactive && sameDisplay && samePid && sameTask && boundsOk
            rows += "${step.label}: resizedEvent ${if (resized) "${resizedAt}ms" else "none"}, interactive ${if (interactive) "${interactiveMs}ms" else "NOT"}, " +
                    "sameDisplay $sameDisplay samePid $samePid sameTask $sameTask${if (isProbe) " probeReportsSize $boundsOk" else ""}"
        }
        Outcome.of(ok, rows.joinToString("; "))
    }

    // ------------------------------------------------------------------------------------------------------ 8

    @Test
    fun m08_statePreservation() = item(8, "state preservation") { rig ->
        rig.open(A, 1, Matrix.target(pkg), rig.rect(0, 480f, 480f))
        if (!rig.awaitInteractive(A)) return@item Outcome.fail("pane did not become interactive: ${rig.state(A)}")
        val pid0 = if (isProbe) Harness.probeState(variant).getInt("pid").toString() else Matrix.pids(pkg)
        fun pidNow() = if (isProbe) Harness.probeState(variant).getInt("pid").toString() else Matrix.pids(pkg)
        var count0 = 0
        if (isProbe) {
            Harness.await("probe published on the pane's display") {
                Harness.probeState(variant).getInt("displayId", -1) == rig.displayId(A)
            }
            repeat(3) { tapProbe(rig, A, variant); SystemClock.sleep(150) }
            Harness.await("probe counted 3") { probeCount(variant) >= 3 }
            count0 = probeCount(variant)
        }
        // Across a resize.
        rig.setRect(A, rig.rect(0, 480f, 478f))
        val interactive = rig.waitFor(15_000) { rig.state(A) is PaneState.Interactive }
        SystemClock.sleep(800)
        val pidResize = pidNow()
        val countResize = if (isProbe) probeCount(variant) else -1
        val resizeKept = interactive && pidResize == pid0 && (!isProbe || countResize == count0)
        // Close and reopen as a new generation: the product closes the pane's task (windows/README, closePane), so the
        // app is started again; whether its process or counter survived is recorded, not judged.
        rig.remove(A)
        rig.awaitDisplays(0)
        val tasksGone =
            rig.waitFor(8_000) { Harness.counts().let { it.tasksOnDisplays == 0 && it.launchedTasksAlive == 0 } }
        rig.open(A, 2, Matrix.target(pkg), rig.rect(0, 480f, 480f))
        val reopened = rig.awaitInteractive(A)
        if (isProbe) Harness.await("probe republished") {
            Harness.probeState(variant).getInt("displayId", -1) == rig.displayId(A)
        }
        val pidReopen = pidNow()
        val countReopen = if (isProbe) probeCount(variant) else -1
        val restored = if (isProbe) Harness.probeState(variant).getBoolean("restored") else false
        // Host activity recreation: the host window is destroyed and made again; its panes close with it.
        Harness.onMain { rig.activity.specs.clear() }
        rig.scenario.recreate()
        rig.reacquire()
        SystemClock.sleep(800)
        Harness.await("new host window focused", 10_000) { Harness.onMain { rig.activity.hasWindowFocus() } }
        rig.awaitDisplays(0)
        rig.open(A, 3, Matrix.target(pkg), rig.rect(0, 480f, 480f))
        val afterRecreate = rig.awaitInteractive(A)
        if (isProbe) Harness.await("probe republished again") {
            Harness.probeState(variant).getInt("displayId", -1) == rig.displayId(A)
        }
        val pidRecreate = pidNow()
        val countRecreate = if (isProbe) probeCount(variant) else -1
        val samePids = pidResize == pid0 && pidReopen == pid0 && pidRecreate == pid0
        val detail =
            "after resize: interactive $interactive samePid ${pidResize == pid0}${if (isProbe) " counter $count0->$countResize" else ""}; " +
                    "closed pane's task removed $tasksGone; reopened interactive $reopened samePid ${pidReopen == pid0}${if (isProbe) " counter $countReopen restoredFlag $restored (not retained is the documented behavior)" else ""}; " +
                    "after host recreation: interactive $afterRecreate samePid ${pidRecreate == pid0}${if (isProbe) " counter $countRecreate" else ""}"
        if (isProbe) Outcome.of(resizeKept && tasksGone && reopened && afterRecreate, detail)
        else Outcome.of(
            pid0 != "unknown" && samePids && interactive && reopened && afterRecreate,
            "process ids compared as numbers only; $detail"
        )
    }

    // ------------------------------------------------------------------------------------------------------ 9

    @Test
    fun m09_audioBehavior() = item(9, "audio behavior") { rig ->
        val audio = Harness.context.getSystemService(AudioManager::class.java)
        fun playing() = audio.activePlaybackConfigurations.size
        val before = playing()
        val musicBefore = audio.isMusicActive
        rig.open(A, 1, Matrix.target(pkg), rig.rect(0))
        if (!rig.awaitInteractive(A)) return@item Outcome.fail("pane did not become interactive: ${rig.state(A)}")
        SystemClock.sleep(3_000)
        val after = playing()
        val outputs = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.type }.sorted()
        val facts =
            "playback streams in the system $before->$after, musicActive $musicBefore->${audio.isMusicActive}, audioMode ${audio.mode}, outputDeviceTypes $outputs"
        if (!isProbe) {
            // Nothing is played or touched: only whether merely opening the app started a stream.
            return@item Outcome.of(
                after <= before,
                "no playback is started by this test; $facts; route not observed (by design)"
            )
        }
        Harness.await("probe published") { Harness.probeState(variant).getInt("displayId", -1) == rig.displayId(A) }
        Harness.probe("play_tone", variant)
        val routed = rig.waitFor(5_000) {
            Harness.probeState(variant).getString("audioRoute").orEmpty().startsWith("routedDevice=")
        }
        Outcome.of(routed, "$facts; probe tone route ${Harness.probeState(variant).getString("audioRoute")}")
    }

    // ------------------------------------------------------------------------------------------------------ 10

    @Test
    fun m10_backNavigation() = item(10, "back navigation") { rig ->
        if (!isProbe && !ThirdParty.backAllowed()) return@item Outcome.skipped("Back into a real app can leave or change it: needs -e matrixBack true")
        rig.open(A, 1, Matrix.target(pkg), rig.rect(0))
        if (!rig.awaitInteractive(A)) return@item Outcome.fail("pane did not become interactive: ${rig.state(A)}")
        val since = SystemClock.uptimeMillis()
        Harness.onMain { rig.view(A)!!.back() }
        SystemClock.sleep(2_500)
        val events = rig.eventsSince(A, since).map { it.second }
        val left = events.filterIsInstance<PaneEvent.AppLeft>().firstOrNull()
        val errors = events.filterIsInstance<PaneEvent.Error>()
        val state = rig.state(A)
        val failed = state is PaneState.Failed
        if (isProbe) {
            Outcome.of(
                left != null && errors.isEmpty() && !failed,
                "Back left the probe: AppLeft ${left?.reason}, errors ${errors.size}, pane ${state?.javaClass?.simpleName}"
            )
        } else {
            Outcome.of(
                errors.isEmpty() && !failed,
                "AppLeft ${left?.reason ?: "none (stayed in the app)"}, errors ${errors.size}, pane ${state?.javaClass?.simpleName}"
            )
        }
    }

    // ------------------------------------------------------------------------------------------------------ 11

    @Test
    fun m11_fullscreenAndRestore() = item(11, "fullscreen and restore") { rig ->
        val small = rig.rect(0, 480f, 480f)
        rig.open(A, 1, Matrix.target(pkg), small)
        if (!rig.awaitInteractive(A)) return@item Outcome.fail("pane did not become interactive: ${rig.state(A)}")
        val display = rig.displayId(A)
        val pid0 = Matrix.pids(pkg)
        val task0 = if (isProbe) Harness.probeState(variant).getString("x.taskId") else null
        val full = Harness.onMain { rig.activity.window.decorView.let { Harness.rect(0, 0, it.width, it.height) } }
        fun step(label: String, r: android.graphics.Rect): String? {
            rig.setRect(A, r)
            val t0 = SystemClock.uptimeMillis()
            val ok =
                rig.waitFor(15_000) { rig.state(A) is PaneState.Interactive && Harness.onMain { rig.view(A)!!.width } == r.width() }
            val ms = SystemClock.uptimeMillis() - t0
            val same = rig.displayId(A) == display && (pid0 == "unknown" || Matrix.pids(pkg) == pid0) &&
                    (task0 == null || Harness.probeState(variant).getString("x.taskId") == task0)
            return if (ok && same) null else "$label failed (interactive $ok, same display/process/task $same) after ${ms}ms"
        }

        val t0 = SystemClock.uptimeMillis()
        val problem = step("fullscreen", full) ?: step("restore", small)
        Outcome.of(
            problem == null,
            "pane rect = whole host window (${full.width()}x${full.height()} px) and back, ${SystemClock.uptimeMillis() - t0}ms, same display/process${if (isProbe) "/task" else ""}; " +
                    "the dashboard's own Fullscreen intent is not exercised here" + (problem?.let { "; $it" } ?: "")
        )
    }

    // ------------------------------------------------------------------------------------------------------ 12

    /** Opens [first] and [second] side by side; true results only if both are interactive and a tap in one does not reach the other. */
    private fun twoApps(
        rig: Rig,
        first: PaneTarget,
        second: PaneTarget,
        firstIsProbe: String?,
        secondIsProbe: String?
    ): Outcome {
        rig.open(A, 1, first, rig.rect(0))
        rig.open(B, 1, second, rig.rect(1))
        val both = rig.awaitInteractive(A) && rig.awaitInteractive(B)
        if (!both) return Outcome.fail("not both interactive: A ${rig.state(A)} B ${rig.state(B)}")
        val distinct = rig.displayId(A) != rig.displayId(B)
        val tops = rig.topPackage(A) == first.packageName && rig.topPackage(B) == second.packageName
        val notes = ArrayList<String>()
        var leaked = false
        for (v in listOfNotNull(firstIsProbe, secondIsProbe)) {
            Harness.await("probe $v published") {
                Harness.probeState(v).getInt("displayId", -1) in listOf(
                    rig.displayId(
                        A
                    ), rig.displayId(B)
                )
            }
        }
        // A tap in a probe pane must reach only that probe.
        fun tapIn(paneId: Int, v: String, other: String?) {
            val c0 = probeCount(v)
            val o0 = other?.let { probeCount(it) }
            tapProbe(rig, paneId, v)
            val counted = rig.waitFor(5_000) { probeCount(v) == c0 + 1 }
            SystemClock.sleep(500)
            val reached = other != null && probeCount(other) != o0
            if (!counted || reached) leaked = true
            notes += "tap in $v pane: counted $counted, reached the other app ${if (other == null) "n/a (no counter)" else reached.toString()}"
        }
        if (firstIsProbe != null) tapIn(A, firstIsProbe, secondIsProbe)
        if (secondIsProbe != null) tapIn(B, secondIsProbe, firstIsProbe)
        // A tap into a third-party pane only with -e matrixTap true: then the probe's counter must not move.
        val third = listOf(A to firstIsProbe, B to secondIsProbe).firstOrNull { it.second == null }
        val probeV = listOfNotNull(firstIsProbe, secondIsProbe).firstOrNull()
        if (third != null && probeV != null) {
            if (ThirdParty.tapsAllowed()) {
                val c0 = probeCount(probeV)
                val g = Harness.geometry(rig.view(third.first)!!)
                Harness.tapDisplayPoint(rig.view(third.first)!!, g.displayWidth / 2f, g.displayHeight / 2f)
                SystemClock.sleep(1_200)
                val moved = probeCount(probeV) != c0
                if (moved) leaked = true
                notes += "tap in the third-party pane reached the probe $moved"
            } else {
                notes += "tap into the third-party pane skipped (needs -e matrixTap true)"
            }
        }
        return Outcome.of(
            distinct && tops && !leaked,
            "both interactive, distinct displays $distinct, right apps on top $tops; ${notes.joinToString("; ")}"
        )
    }

    @Test
    fun m12_twoSimultaneousApps() {
        val key = "#12 two simultaneous apps"
        item(12, "two simultaneous apps (beside the probe)") { rig ->
            if (isProbe) twoApps(rig, Matrix.target(PROBE), Matrix.target(PROBE, "plain"), "embeddable", "plain")
            else twoApps(rig, Matrix.target(pkg), Matrix.target(PROBE), null, "embeddable")
        }
        if (!Args.flag("matrixPairs")) {
            Matrix.record(pkg, "$key (ordered pairs)", "skipped (needs -e matrixPairs true)")
            return
        }
        // Each ordered pair (this package first, the other second); the other parameter runs the reverse order.
        for (other in Matrix.packages().filter { it != pkg && it != PROBE }) {
            val pairKey = "$key (pair $pkg then $other)"
            if (!Matrix.isInstalled(other) || !Matrix.hasLauncher(other)) {
                Matrix.record(pkg, pairKey, "not installed")
                continue
            }
            if (!Matrix.isInstalled(pkg)) continue
            val rig = Rig()
            try {
                val o = if (isProbe) twoApps(rig, Matrix.target(PROBE), Matrix.target(other), "embeddable", null)
                else twoApps(rig, Matrix.target(pkg), Matrix.target(other), null, null)
                Matrix.record(pkg, pairKey, o)
            } catch (e: Throwable) {
                Matrix.record(pkg, pairKey, Outcome.fail("${e.javaClass.simpleName}: ${e.message?.take(300)}"))
            } finally {
                runCatching { rig.close() }
            }
        }
    }

    // ------------------------------------------------------------------------------------------------------ 13

    @Test
    fun m13_appCrashRecovery() = item(13, "recovery from an app crash") { rig ->
        if (!isProbe) return@item Outcome.skipped("probe only: a third-party app is never crashed")
        rig.open(A, 1, Matrix.target(PROBE), rig.rect(0))
        if (!rig.awaitInteractive(A)) return@item Outcome.fail("pane did not become interactive: ${rig.state(A)}")
        Harness.await("probe published") { Harness.probeState(variant).getInt("displayId", -1) == rig.displayId(A) }
        val pid0 = Harness.probeState(variant).getInt("pid")
        val since = SystemClock.uptimeMillis()
        val asked = Harness.probe("crash_now", variant).getBoolean("done")
        val left = rig.waitFor(20_000) {
            rig.state(A) !is PaneState.Interactive || rig.eventsSince(A, since).any { it.second is PaneEvent.AppLeft }
        }
        val reportedAt = SystemClock.uptimeMillis() - since
        SystemClock.sleep(1_000)
        val events = rig.eventsSince(A, since)
        val outcome = events.map { it.second }.firstNotNullOfOrNull {
            when {
                it is PaneEvent.AppLeft -> "AppLeft(${it.reason})"
                it is PaneEvent.StateChanged && it.state is PaneState.Failed -> "Failed(${(it.state as PaneState.Failed).failure})"
                it is PaneEvent.StateChanged && it.state !is PaneState.Interactive -> "State(${it.state.javaClass.simpleName})"
                else -> null
            }
        }
        val stateAfter = rig.state(A)
        // Reopen: a new generation of the same pane.
        val t0 = SystemClock.uptimeMillis()
        rig.nextGeneration(A, 2)
        val reopened = rig.awaitInteractive(A, 60_000)
        val reopenMs = SystemClock.uptimeMillis() - t0
        Harness.await("probe republished") { Harness.probeState(variant).getInt("displayId", -1) == rig.displayId(A) }
        val pid1 = Harness.probeState(variant).getInt("pid")
        Outcome.of(
            asked && left && outcome != null && reopened && pid1 != pid0,
            "crash requested $asked; pane reported its outcome after ${reportedAt}ms: $outcome (state then ${stateAfter?.javaClass?.simpleName}); " +
                    "reopened as a new generation, interactive $reopened in ${reopenMs}ms, new process ${pid1 != pid0}"
        )
    }

    // ------------------------------------------------------------------------------------------------------ 15

    @Test
    fun m15_rotation() = item(15, "rotation") { rig ->
        val rotation = RotationSession()
        try {
            rig.open(A, 1, Matrix.target(pkg), rig.rect(0, 480f, 480f))
            if (!rig.awaitInteractive(A)) return@item Outcome.fail("pane did not become interactive: ${rig.state(A)}")
            val display = rig.displayId(A)
            val pid0 = Matrix.pids(pkg)
            val task0 = if (isProbe) Harness.probeState(variant).getString("x.taskId") else null
            fun size() = Harness.onMain { rig.activity.window.decorView.let { it.width to it.height } }
            val wm = Harness.context.getSystemService(WindowManager::class.java)

            @Suppress("DEPRECATION")
            val current = Harness.onMain { wm.defaultDisplay.rotation }
            val size0 = size()
            val rows = ArrayList<String>()
            var ok = true
            fun check(label: String, expectSwap: Boolean): Boolean {
                val t0 = SystemClock.uptimeMillis()
                val turned = rig.waitFor(10_000) { (size() != size0) == expectSwap }
                val interactive = rig.waitFor(20_000) { rig.state(A) is PaneState.Interactive }
                val same = rig.displayId(A) == display && (pid0 == "unknown" || Matrix.pids(pkg) == pid0) &&
                        (task0 == null || Harness.probeState(variant).getString("x.taskId") == task0)
                rows += "$label: window turned $turned (${size()} from $size0), interactive $interactive after ${SystemClock.uptimeMillis() - t0}ms, same display/process/task $same"
                return turned && interactive && same
            }

            val target =
                if (current == Surface.ROTATION_0 || current == Surface.ROTATION_180) Surface.ROTATION_90 else Surface.ROTATION_0
            rotation.set(target)
            ok = check("rotated", true) && ok
            rotation.restore()
            ok = check("restored", false) && ok
            Outcome.of(ok, "original ${rotation.describeOriginal} restored and verified; ${rows.joinToString("; ")}")
        } finally {
            rotation.restore()
        }
    }

    // ------------------------------------------------------------------------------------------------------ 17

    @Test
    fun m17_behaviorAfterAAutobahnUpdate() {
        val key = "#17 behavior after an Autobahn update"
        if (!Matrix.isInstalled(pkg)) {
            Matrix.record(pkg, key, "not installed")
            assumeTrue("$pkg is not installed", false)
        }
        Matrix.record(
            pkg,
            key,
            Outcome.notObserved(
                "manual procedure",
                "cannot be tested inside one instrumentation; see the KDoc of X_AppMatrixTest"
            )
        )
    }
}
