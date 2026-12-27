// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.labs

import android.app.ActivityManager
import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock

/**
 * E4: adjacent launch on the default display, from a foreground activity of ours (the "launcher app").
 *
 * Calls `startActivity` with `FLAG_ACTIVITY_LAUNCH_ADJACENT | FLAG_ACTIVITY_NEW_TASK`, then records what our own
 * window can see (multi-window mode, bounds), what the target reports about itself (probe only), and what the
 * app can still control afterwards: its own tasks, and whether a second launch with `setLaunchBounds` changes
 * anything. Whether the system split is something an ordinary app can read about *another* app's window is
 * exactly what this shows.
 */
class AdjacentLaunchExperiment(private val target: Target) :
    BaseExperiment("E4/${target.key}", "Adjacent launch of ${target.label} on the default display") {
    override fun execute(context: Context, b: ResultBuilder) {
        b.targetPackage = target.packageName
        b.api = "Activity.startActivity(intent.addFlags(FLAG_ACTIVITY_LAUNCH_ADJACENT | FLAG_ACTIVITY_NEW_TASK)) ; " +
                "ActivityOptions.setLaunchBounds(Rect) ; ActivityManager.getAppTasks()"
        b.observe("resolvedBy", target.resolvedBy)
        if (!target.installed) {
            b.outcome = Outcome.TARGET_NOT_INSTALLED
            return
        }
        val isProbe = target.packageName == Targets.PROBE_PACKAGE
        if (isProbe) ProbeClient.reset(context)

        AnchorSignal.resumedDisplayId = -1
        context.startActivity(
            Intent(
                context,
                AnchorActivity::class.java
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        )
        val anchor = awaitAnchor(6000)
        if (anchor == null) {
            b.observe("note", "our foreground activity never resumed on the default display (screen off or locked?)")
            return
        }
        SystemClock.sleep(500)
        val before = anchor.snapshot()
        before.forEach { (k, v) -> b.observe("before.$k", v) }

        var launchError: Throwable? = null
        val launched = java.util.concurrent.CountDownLatch(1)
        anchor.runOnUiThread {
            try {
                anchor.startActivity(Intent(target.launchIntent!!).addFlags(Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT or Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (t: Throwable) {
                launchError = t
            }
            launched.countDown()
        }
        launched.await(5, java.util.concurrent.TimeUnit.SECONDS)
        launchError?.let { b.exception(it) }
        b.observe("startActivityThrew", launchError != null)

        val variant = if (isProbe) "plain" else null
        val probeState =
            if (variant != null) ProbeClient.await(context, variant, 8000) { it["displayId"] != null } else null
        SystemClock.sleep(2500)
        val after = anchor.snapshot()
        after.forEach { (k, v) -> b.observe("after.$k", v) }
        b.observe(
            "ourWindowChanged",
            before["boundsSizePx"] != after["boundsSizePx"] || before["isInMultiWindowMode"] != after["isInMultiWindowMode"]
        )
        probeState?.let { s ->
            b.observe("target.reportedBoundsPx", "${s["boundsWidthPx"]}x${s["boundsHeightPx"]}")
            b.observe("target.reportedDisplayId", s["displayId"])
            b.observe("target.reportedInMultiWindow", s["x.inMultiWindow"])
        }

        // What can this app still control? Only its own tasks are visible to it.
        val activityManager = context.getSystemService(ActivityManager::class.java)
        val ownTasks = activityManager.appTasks.mapNotNull { it.taskInfo?.baseActivity?.packageName }
        b.observe("appTasksVisibleToUs", ownTasks.joinToString().ifEmpty { "none" })
        b.observe("canSeeOrResizeTargetTask", ownTasks.contains(target.packageName) && !isProbe)

        if (isProbe && probeState != null) {
            // A second launch asking for explicit bounds: honoured only on freeform-capable displays.
            val options = ActivityOptions.makeBasic().setLaunchBounds(Rect(40, 200, 640, 800))
            try {
                anchor.runOnUiThread {
                    anchor.startActivity(
                        Intent(target.launchIntent!!).addFlags(Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT or Intent.FLAG_ACTIVITY_NEW_TASK),
                        options.toBundle()
                    )
                }
                SystemClock.sleep(2000)
                val s = ProbeClient.state(context, "plain")
                b.observe(
                    "afterSetLaunchBounds.reportedBoundsPx",
                    "${s?.get("boundsWidthPx")}x${s?.get("boundsHeightPx")}"
                )
                b.observe("setLaunchBoundsRequestedPx", "600x600")
            } catch (t: Throwable) {
                b.observe("setLaunchBoundsThrew", t.javaClass.name)
            }
        }
        LabEnvironment.shell?.let { shell ->
            val dump = shell.capture("dumpsys activity activities")
            val pkg = target.packageName!!
            b.observe(
                "dumpsysTasks(observation only)",
                Dumpsys.excerpt(
                    dump,
                    Regex("Task\\{.*(${Regex.escape(pkg)}|${Regex.escape(context.packageName)}).*mode="),
                    6
                )
            )
            b.observe(
                "dumpsysDisplays(observation only)",
                Dumpsys.activityDisplays(dump, pkg).ifEmpty { "no ActivityRecord" })
        }

        val split = after["isInMultiWindowMode"] == "true" || before["boundsSizePx"] != after["boundsSizePx"]
        b.outcome = when {
            launchError != null -> Outcome.BLOCKED
            split -> Outcome.SUPPORTED
            else -> {
                b.observe(
                    "note",
                    "no split observed from our window's point of view; the target may have opened full-screen on top"
                )
                Outcome.BLOCKED
            }
        }

        if (isProbe) ProbeClient.call(context, "finish", "plain")
        anchor.runOnUiThread { anchor.finishAndRemoveTask() }
        SystemClock.sleep(500)
    }

    private fun awaitAnchor(timeoutMs: Long): AnchorActivity? {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (AnchorSignal.resumedDisplayId == 0) AnchorSignal.current?.get()?.let { return it }
            SystemClock.sleep(50)
        }
        return null
    }
}
