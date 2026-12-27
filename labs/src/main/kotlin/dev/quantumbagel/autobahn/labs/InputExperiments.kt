// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.labs

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityManager

/**
 * E2c: every route open to an ordinary app for delivering a tap to a window of another app.
 *
 * Routes tried: `Instrumentation.sendPointerSync` from this process (only possible in the instrumented harness,
 * and then it runs with the shell's identity, so its result says nothing about an ordinary app), the same call
 * from the probe's own non-instrumented process (the honest ordinary-app attempt), and accessibility (needs user
 * consent, so it is only checked, never attempted). The probe's tap counter, read back through its provider, is
 * the judge of whether anything arrived.
 *
 * The probe is shown on the *default* display for this experiment, because the platform refuses to place it on our
 * own virtual display at all (see E2/own-display-presence and E2); input routes are then tried against a real window.
 */
class InputRoutesExperiment : BaseExperiment("E2c", "Delivering a tap to another app's window") {
    override fun execute(context: Context, b: ResultBuilder) {
        val target = Targets.probeEmbeddable(context)
        b.targetPackage = target.packageName
        b.api = "Instrumentation.sendPointerSync(MotionEvent) [harness process and probe's ordinary process] ; " +
                "AccessibilityManager.getEnabledAccessibilityServiceList (check only)"
        if (!target.installed) {
            b.outcome = Outcome.TARGET_NOT_INSTALLED
            return
        }
        withProbeSurface(context, ProbeSurface.DEFAULT_DISPLAY_ACTIVITY, b) { variant ->
            val displayId = variant?.let { 0 }
            b.observe("probeDisplayId", displayId)
            b.observe("probeVisibleOnDefaultDisplay", displayId == 0)
            val before = ProbeClient.state(context, "embeddable")?.get("count")
            b.observe("probeTapCountBefore", before)
            b.children += harnessInjection(context)
            b.children += ordinaryProcessInjection(context)
            b.children += accessibilityCheck(context)
            SystemClock.sleep(500)
            val after = ProbeClient.state(context, "embeddable")?.get("count")
            b.observe("probeTapCountAfterAllRoutes", after)
            b.observe(
                "noPublicApiAddressesAnotherDisplay",
                "MotionEvent has no public setDisplayId; an injected event cannot be aimed at an app-owned virtual display through public API",
            )
            b.outcome = when {
                displayId == null -> Outcome.INCONCLUSIVE
                after != before -> Outcome.INCONCLUSIVE
                else -> Outcome.BLOCKED
            }
            if (displayId != null && after != before) {
                b.observe(
                    "note",
                    "the counter changed; read the harness child before concluding anything (the harness injects with the shell's identity)"
                )
            }
        }
    }

    private fun harnessInjection(context: Context): ExperimentResult {
        val child =
            ResultBuilder("E2c/instrumentation-sendPointerSync", "Instrumentation.sendPointerSync from the lab process")
        child.api =
            "Instrumentation.sendPointerSync(MotionEvent ACTION_DOWN/ACTION_UP at the centre of the probe's tap region, default display)"
        val instrumentation = LabEnvironment.instrumentation
        if (instrumentation == null) {
            child.observe(
                "note",
                "not an instrumented run: this route does not exist for an ordinary app, nothing attempted"
            )
            child.outcome = Outcome.INCONCLUSIVE
            return child.build()
        }
        child.observe(
            "harnessCaveat",
            "under 'am instrument' this call is executed with the shell's identity, so success or failure does not describe an ordinary app",
        )
        val probe = ProbeClient.state(context, "embeddable")
        val x = probe?.get("tapCenterX")?.toFloatOrNull() ?: 2f
        val y = probe?.get("tapCenterY")?.toFloatOrNull() ?: 2f
        child.observe("injectedAtScreenPx", "$x,$y")
        val now = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, x, y, 0)
            .apply { source = InputDevice.SOURCE_TOUCHSCREEN }
        val up = MotionEvent.obtain(now, now + 40, MotionEvent.ACTION_UP, x, y, 0)
            .apply { source = InputDevice.SOURCE_TOUCHSCREEN }
        try {
            instrumentation.sendPointerSync(down)
            instrumentation.sendPointerSync(up)
            child.observe("threw", false)
        } catch (t: Throwable) {
            child.exception(t)
            child.observe("threw", true)
        } finally {
            down.recycle()
            up.recycle()
        }
        child.outcome = Outcome.INCONCLUSIVE
        return child.build()
    }

    private fun ordinaryProcessInjection(context: Context): ExperimentResult {
        val child = ResultBuilder(
            "E2c/ordinary-process-sendPointerSync",
            "Instrumentation.sendPointerSync from the probe's ordinary process"
        )
        child.targetPackage = Targets.PROBE_PACKAGE
        child.api =
            "ContentResolver.call(probe, \"injection_trial\") -> probe process runs Instrumentation().sendPointerSync(MotionEvent HOVER_MOVE)"
        val result = ProbeClient.call(context, "injection_trial")
        if (result.error != null) {
            child.exception(result.error)
            child.outcome = Outcome.INCONCLUSIVE
            return child.build()
        }
        val outcome = result.string("outcome")
        child.observe("probeProcessOutcome", outcome)
        child.observe("probeProcessException", result.string("exceptionClass"))
        child.observe("probeProcessMessage", result.string("exceptionMessage"))
        child.exceptionClass = result.string("exceptionClass")
        child.exceptionMessage = result.string("exceptionMessage")
        child.outcome = if (outcome == "threw") Outcome.BLOCKED else Outcome.INCONCLUSIVE
        return child.build()
    }

    private fun accessibilityCheck(context: Context): ExperimentResult {
        val child = ResultBuilder("E2c/accessibility", "Accessibility gestures")
        child.api = "AccessibilityManager.getEnabledAccessibilityServiceList(FEEDBACK_ALL_MASK) (check only)"
        val manager = context.getSystemService(AccessibilityManager::class.java)
        val enabled = manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
        val ours = enabled.filter { it.resolveInfo?.serviceInfo?.packageName == context.packageName }
        child.observe("enabledServicesTotal", enabled.size)
        child.observe("ourEnabledServices", ours.size)
        child.observe(
            "note",
            "dispatchGesture needs an AccessibilityService the user enabled in Settings; nothing was attempted and no setting was changed"
        )
        child.outcome = Outcome.CONSENT_REQUIRED
        return child.build()
    }
}
