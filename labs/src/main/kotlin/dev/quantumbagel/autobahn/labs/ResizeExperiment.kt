// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.labs

import android.annotation.TargetApi
import android.content.Context
import android.os.Build
import java.util.Locale

/**
 * E2b: resize and density of the app-owned display, observed from inside the probe.
 *
 * 1280x720 at 240 dpi is 480 dp tall; 1280x717 at 240 dpi is 478 dp. That pair is the owner's Amazon Music regression,
 * here used on the probe to prove the mechanism end to end.
 *
 * Two routes are tried. The desk research's route (the probe's own opted-in *activity* on our display) is attempted
 * first and recorded; if the platform refuses to place it, the cooperating SurfaceControlViewHost route is resized
 * instead: the host passes its density to the probe, the probe lays out in whatever pixel size the host gives it.
 */
@TargetApi(Build.VERSION_CODES.R)
class ResizeExperiment :
    BaseExperiment("E2b", "Resize and density of an app-owned display, seen by the embedded probe") {
    private data class Step(val label: String, val w: Int, val h: Int, val dpi: Int)

    private val steps = listOf(
        Step("initial 1280x720@240 (480 dp tall)", 1280, 720, 240),
        Step("height 717 px at 240 dpi (478 dp tall)", 1280, 717, 240),
        Step("back to 720 px (480 dp tall)", 1280, 720, 240),
    )

    override fun execute(context: Context, b: ResultBuilder) {
        val probe = Targets.probeEmbeddable(context)
        b.targetPackage = probe.packageName
        b.api =
            "VirtualDisplay.resize(width, height, densityDpi) ; VirtualDisplay.setSurface(newImageReader.surface) ; " +
                    "probe reports its window bounds and density through ProbeStateProvider"
        if (!probe.installed) {
            b.outcome = Outcome.TARGET_NOT_INSTALLED
            return
        }
        // Route 1: the probe's activity on our display (expected refused, see E2).
        val activityRoute = ResultBuilder("E2b/probe-activity", "Resize with the probe's activity on our display")
        activityRoute.targetPackage = probe.packageName
        activityRoute.api = "startActivity(EmbeddableActivity, setLaunchDisplayId) then VirtualDisplay.resize"
        withProbeSurface(context, ProbeSurface.VIRTUAL_DISPLAY_ACTIVITY, activityRoute) { variant ->
            activityRoute.observe("probePlaced", variant != null)
            activityRoute.outcome = if (variant == null) Outcome.BLOCKED else Outcome.INCONCLUSIVE
        }
        b.children += activityRoute.build()

        // Route 2: the probe's SurfaceControlViewHost pane in a Presentation of ours.
        ProbeClient.reset(context)
        ScvhRig(context).use { rig ->
            if (!rig.start()) {
                b.observe("scvhRoute", "pane did not attach: ${rig.error ?: rig.pane?.error ?: rig.pane?.status}")
                return
            }
            var allMatched = true
            for ((index, step) in steps.withIndex()) {
                if (index > 0) rig.harness.resize(step.w, step.h, step.dpi)
                val state = ProbeClient.await(context, "scvh", 6000) {
                    it["boundsWidthPx"]?.toIntOrNull() == step.w && it["boundsHeightPx"]?.toIntOrNull() == step.h
                }
                val matched = state != null && state["boundsHeightPx"]?.toIntOrNull() == step.h
                allMatched = allMatched && matched
                b.records += mapOf(
                    "step" to step.label,
                    "requestedDisplay" to "${step.w}x${step.h}@${step.dpi}",
                    "hostPaneSizePx" to rig.pane?.surfaceSize()?.joinToString("x").orEmpty(),
                    "probeBoundsPx" to "${state?.get("boundsWidthPx")}x${state?.get("boundsHeightPx")}",
                    "probeBoundsDp" to "${state?.dp("boundsWidthDp")}x${state?.dp("boundsHeightDp")}",
                    "probeDensityDpi" to state?.get("densityDpi").toString(),
                    "probeHostDensityDpi" to state?.get("x.hostDensityDpi").toString(),
                    "matchedRequest" to matched.toString(),
                )
            }
            val heights = b.records.map { it["probeBoundsDp"]!!.substringAfter('x') }
            b.observe("heightsDpSeenByProbe", heights.joinToString(" -> "))
            b.observe("distinguishes480from478", heights.getOrNull(0) != heights.getOrNull(1))
            b.outcome = if (allMatched) Outcome.COOPERATING_ONLY else Outcome.INCONCLUSIVE
        }
    }

    private fun Map<String, String>.dp(key: String): String =
        this[key]?.toDoubleOrNull()?.let { String.format(Locale.ROOT, "%.1f", it) } ?: "?"
}
