// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.labs

import android.annotation.TargetApi
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock


/**
 * E2c-scvh: the legitimate cooperating route. The probe, in its own process, renders into a SurfaceControlViewHost
 * and hands us the SurfacePackage over its bound service; we parent it under a SurfaceView of our own window.
 *
 * [Mode.DIRECT_ON_DEFAULT_DISPLAY]: a finger (stood in for by `input tap` issued through the harness shell, the way a
 * person's finger would arrive) touches our window over the embedded surface; the framework delivers the touch to the
 * embedded window, and the probe's counter increments with no forwarding by us.
 *
 * [Mode.FORWARDED_ON_VIRTUAL_DISPLAY]: our window (a Presentation) is on our own virtual display, which receives no
 * system input; we forward our own touches to the probe over the same service, and the probe's pixels arrive in our
 * ImageReader (the encoder stand-in).
 */
@TargetApi(Build.VERSION_CODES.R)
class ScvhExperiment(private val mode: Mode) :
    BaseExperiment("E2c-scvh/${mode.id}", "SurfaceControlViewHost pane: ${mode.title}") {
    enum class Mode(val id: String, val title: String) {
        DIRECT_ON_DEFAULT_DISPLAY("direct-default-display", "framework-routed touch on the default display"),
        FORWARDED_ON_VIRTUAL_DISPLAY("forwarded-virtual-display", "forwarded touch and pixels on a virtual display"),
    }

    override fun execute(context: Context, b: ResultBuilder) {
        val probe = Targets.probeEmbeddable(context)
        b.targetPackage = probe.packageName
        b.api =
            "SurfaceView.getHostToken ; bindService(probe EmbedService) ; SurfaceControlViewHost(...).setView / getSurfacePackage (in probe) ; " +
                    "SurfaceView.setChildSurfacePackage (here)" +
                    if (mode == Mode.DIRECT_ON_DEFAULT_DISPLAY) " ; finger stand-in: shell `input tap`" else " ; Messenger MSG_TOUCH (host-forwarded touch)"
        if (!probe.installed) {
            b.outcome = Outcome.TARGET_NOT_INSTALLED
            return
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            b.observe("note", "SurfaceControlViewHost needs API 30")
            return
        }
        ProbeClient.reset(context)
        when (mode) {
            Mode.DIRECT_ON_DEFAULT_DISPLAY -> direct(context, b)
            Mode.FORWARDED_ON_VIRTUAL_DISPLAY -> forwarded(context, b)
        }
    }

    private fun direct(context: Context, b: ResultBuilder) {
        context.startActivity(Intent(context, ScvhHostActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val host = awaitHost(8000)
        if (host == null) {
            b.observe("note", "host activity did not start")
            return
        }
        val attached = awaitAttached(host.pane, 8000)
        b.observe("hostStatus", host.pane.status)
        b.observe("hostError", host.pane.error)
        b.observe("hostDisplayId", host.displayId)
        val state = ProbeClient.await(context, "scvh", 6000) { true }
        recordProbe(b, state)
        if (!attached) {
            b.outcome = Outcome.INCONCLUSIVE
            finish(host)
            return
        }
        val shell = LabEnvironment.shell
        if (shell == null) {
            // No harness: a person is the finger. The probe's panel fills the screen; one tap anywhere on it counts.
            b.observe(
                "fingerStandIn",
                "none: waited up to ${HUMAN_TAP_WAIT_MS / 1000} s for a person to tap the embedded panel"
            )
            val tapped =
                ProbeClient.await(context, "scvh", HUMAN_TAP_WAIT_MS) { (it["count"]?.toIntOrNull() ?: 0) >= 1 }
            recordProbe(b, tapped, "afterTap.")
            b.observe("hostWindowSawTouchDowns", host.hostTouchDowns)
            val taps = tapped?.get("count")?.toIntOrNull() ?: 0
            if (taps == 0) b.observe("note", "no touch arrived in time")
            b.outcome = if (taps >= 1) Outcome.COOPERATING_ONLY else Outcome.INCONCLUSIVE
            recordIme(context, b)
            finish(host)
            return
        }
        SystemClock.sleep(1500)
        val centre = host.pane.surfaceCentreOnScreen()
        b.observe("tapAtScreenPx", "${centre[0]},${centre[1]}")
        b.observe(
            "fingerStandIn",
            "shell `input tap` through the harness (a person's finger would arrive the same way); the routing into the embedded surface is the framework's",
        )
        shell.capture("input tap ${centre[0]} ${centre[1]}")
        val after = ProbeClient.await(context, "scvh", 5000) { (it["count"]?.toIntOrNull() ?: 0) >= 1 }
        recordProbe(b, after, "afterTap.")
        b.observe("hostWindowSawTouchDowns", host.hostTouchDowns)
        val size = host.pane.surfaceSize()
        b.observe("embeddedSurfaceSizePx", "${size[0]}x${size[1]}")
        val count = after?.get("count")?.toIntOrNull() ?: 0
        b.outcome = if (count >= 1) Outcome.COOPERATING_ONLY else Outcome.INCONCLUSIVE
        recordIme(context, b)
        finish(host)
    }

    /** Observation only: does the embedded EditText get an IME connection when the pane sits in our window on the default display? */
    private fun recordIme(context: Context, b: ResultBuilder) {
        ProbeClient.call(context, "focus_edit", "scvh")
        ProbeClient.await(context, "scvh", 3000) { it["imeActive"] == "true" }
        SystemClock.sleep(1500)
        val s = ProbeClient.state(context, "scvh")
        b.observe("embeddedKeyboard.imeFocus", s?.get("imeFocus"))
        b.observe("embeddedKeyboard.imeActive", s?.get("imeActive"))
        b.observe("embeddedKeyboard.imeVisible", s?.get("imeVisible"))
    }

    private fun forwarded(context: Context, b: ResultBuilder) {
        ScvhRig(context).use { rig ->
            b.observe("virtualDisplayId", rig.harness.displayId)
            val attached = rig.start()
            rig.error?.let { b.exception(it) }
            val pane = rig.pane
            b.observe("hostStatus", pane?.status)
            b.observe("hostError", pane?.error)
            val state = ProbeClient.await(context, "scvh", 6000) { true }
            recordProbe(b, state)
            if (!attached || pane == null) {
                b.outcome = Outcome.INCONCLUSIVE
                return
            }
            rig.awaitPixels()
            rig.harness.frameFacts(b, "beforeTap.")
            val hashBefore = rig.harness.sink.lastHash
            val size = pane.surfaceSize()
            b.observe("embeddedSurfaceSizePx", "${size[0]}x${size[1]}")
            pane.forwardTap(size[0] / 2f, size[1] / 2f)
            val after = ProbeClient.await(context, "scvh", 5000) { (it["count"]?.toIntOrNull() ?: 0) >= 1 }
            SystemClock.sleep(800)
            recordProbe(b, after, "afterTap.")
            rig.harness.frameFacts(b, "afterTap.")
            b.observe("frameChangedAfterTap", rig.harness.sink.lastHash != hashBefore)
            val count = after?.get("count")?.toIntOrNull() ?: 0
            val realPixels = rig.harness.sink.nonUniformFrames > 0
            b.observe("probePixelsReachedImageReader", realPixels)
            b.outcome = if (count >= 1 && realPixels) Outcome.COOPERATING_ONLY else Outcome.INCONCLUSIVE
        }
    }

    private companion object {
        const val HUMAN_TAP_WAIT_MS = 25_000L
    }

    private fun recordProbe(b: ResultBuilder, state: Map<String, String>?, prefix: String = "") {
        if (state == null) {
            b.observe("${prefix}probeState", "not published")
            return
        }
        b.observe("${prefix}probePid", state["pid"])
        b.observe("${prefix}probeIsSeparateProcess", state["pid"]?.toIntOrNull()?.let { it != Process.myPid() })
        b.observe("${prefix}probeTapCount", state["count"])
        b.observe("${prefix}probeLastTouch", "${state["lastX"]},${state["lastY"]} (${state["lastAction"]})")
        b.observe("${prefix}probeBoundsPx", "${state["boundsWidthPx"]}x${state["boundsHeightPx"]}")
        b.observe("${prefix}probeDensityDpi", state["densityDpi"])
        b.observe("${prefix}probeHostDisplayVisibleToProbe", state["x.hostDisplayVisibleToProbe"])
    }

    private fun awaitHost(timeoutMs: Long): ScvhHostActivity? {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            ScvhHostActivity.current?.get()?.let { return it }
            SystemClock.sleep(50)
        }
        return null
    }

    private fun awaitAttached(pane: ScvhPane, timeoutMs: Long): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (pane.status == "attached") return true
            if (pane.status.endsWith("failed")) return false
            SystemClock.sleep(50)
        }
        return pane.status == "attached"
    }

    private fun finish(host: ScvhHostActivity) {
        Handler(Looper.getMainLooper()).post { host.finish() }
        SystemClock.sleep(500)
    }
}
