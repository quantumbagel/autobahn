// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.labs

import android.content.Context

/**
 * E6: does the probe keep its tap counter across Activity recreation (the saved-instance-state path)? Tried on the
 * default display and, if the platform allows the placement, on an app-owned virtual display. This is recreation,
 * not process death: killing another app's process needs privileges, so process-death restoration is not tested here.
 */
class StateRestorationExperiment : BaseExperiment("E6", "State restoration of the probe across Activity recreation") {
    override fun execute(context: Context, b: ResultBuilder) {
        val probe = Targets.probeEmbeddable(context)
        b.targetPackage = probe.packageName
        b.api =
            "Activity.recreate() (inside the probe, via provider call recreate) ; onSaveInstanceState / onCreate(savedInstanceState)"
        if (!probe.installed) {
            b.outcome = Outcome.TARGET_NOT_INSTALLED
            return
        }
        val restored = linkedMapOf<ProbeSurface, Boolean?>()
        for (surface in listOf(ProbeSurface.DEFAULT_DISPLAY_ACTIVITY, ProbeSurface.VIRTUAL_DISPLAY_ACTIVITY)) {
            withProbeSurface(context, surface, b) { variant ->
                if (variant == null) {
                    restored[surface] = null
                    b.observe("${surface.key}.probePlaced", false)
                    return@withProbeSurface
                }
                repeat(3) { ProbeClient.call(context, "tap", variant) }
                ProbeClient.await(context, variant, 4000) { it["count"] == "3" }
                ProbeClient.call(context, "recreate", variant)
                val state = ProbeClient.await(context, variant, 8000) { it["restored"] == "true" }
                restored[surface] = state?.get("restored") == "true" && state["count"] == "3"
                b.observe("${surface.key}.countBeforeRecreate", 3)
                b.observe("${surface.key}.countAfterRecreate", state?.get("count"))
                b.observe("${surface.key}.restoredMarker", state?.get("restored"))
            }
        }
        b.observe(
            "processDeathNotTested",
            "killing another app's process needs privileges an ordinary app does not have"
        )
        b.outcome = when (restored[ProbeSurface.DEFAULT_DISPLAY_ACTIVITY]) {
            true -> Outcome.COOPERATING_ONLY
            else -> Outcome.INCONCLUSIVE
        }
    }
}
