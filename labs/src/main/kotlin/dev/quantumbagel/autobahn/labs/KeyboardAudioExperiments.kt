// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.labs

import android.annotation.TargetApi
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock

/** The three places the probe can be shown for the keyboard, audio and state experiments. */
enum class ProbeSurface(val key: String, val title: String) {
    /** The probe's own activity on the default display: the control. */
    DEFAULT_DISPLAY_ACTIVITY("defaultDisplayActivity", "probe activity on the default display (control)"),

    /** The probe's opted-in activity on our virtual display: the route the desk research proposed. */
    VIRTUAL_DISPLAY_ACTIVITY("virtualDisplayActivity", "probe activity on our virtual display"),

    /** The probe's SurfaceControlViewHost content in a Presentation of ours on our virtual display. */
    VIRTUAL_DISPLAY_SCVH("virtualDisplayScvh", "probe SurfaceControlViewHost pane on our virtual display"),
}

/**
 * Shows the probe on [surface], calls [block] with the provider variant to talk to ("embeddable" or "scvh"), or null when
 * the probe could not be placed (the reason is recorded in [b]).
 */
@TargetApi(Build.VERSION_CODES.R)
internal fun withProbeSurface(
    context: Context,
    surface: ProbeSurface,
    b: ResultBuilder,
    block: (variant: String?) -> Unit
) {
    val probe = Targets.probeEmbeddable(context)
    ProbeClient.reset(context)
    when (surface) {
        ProbeSurface.DEFAULT_DISPLAY_ACTIVITY -> {
            context.startActivity(Intent(probe.launchIntent!!).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            val state = ProbeClient.await(context, "embeddable", 8000) { it["displayId"] != null }
            SystemClock.sleep(800)
            block(if (state?.get("displayId") == "0") "embeddable" else null)
            ProbeClient.call(context, "finish", "embeddable")
            SystemClock.sleep(500)
        }

        ProbeSurface.VIRTUAL_DISPLAY_ACTIVITY -> DisplayHarness(context, publicDisplay = false).use { h ->
            h.launchAnchor()
            val error = h.launch(probe.launchIntent!!)
            if (error != null) {
                b.observe("${surface.key}.placement", "refused: ${error.javaClass.simpleName}")
                block(null)
                return
            }
            val state = ProbeClient.await(context, "embeddable", 8000) { it["displayId"]?.toIntOrNull() == h.displayId }
            val placed = state?.get("displayId")?.toIntOrNull() == h.displayId
            block(if (placed) "embeddable" else null)
            ProbeClient.call(context, "finish", "embeddable")
        }

        ProbeSurface.VIRTUAL_DISPLAY_SCVH -> ScvhRig(context).use { rig ->
            val attached = rig.start()
            if (!attached) b.observe(
                "${surface.key}.placement",
                "not attached: ${rig.error ?: rig.pane?.error ?: rig.pane?.status}"
            )
            if (attached) {
                rig.awaitPixels()
                ProbeClient.await(context, "scvh", 4000) { true }
            }
            block(if (attached) "scvh" else null)
        }
    }
}

/**
 * E2d (keyboard): can the probe's EditText gain IME focus, and is a soft keyboard shown, when the probe is on our
 * virtual display? The same request is made on the default display as a control, because an emulator with a hardware
 * keyboard configured may never show a soft keyboard anywhere.
 */
class KeyboardExperiment :
    BaseExperiment("E2d-keyboard", "IME focus for the EditText of a probe on a virtual display") {
    override fun execute(context: Context, b: ResultBuilder) {
        val probe = Targets.probeEmbeddable(context)
        b.targetPackage = probe.packageName
        b.api =
            "EditText.requestFocus() + InputMethodManager.showSoftInput(view, 0) inside the probe (provider call focus_edit); " +
                    "probe reports View focus, InputMethodManager.isActive(view) and WindowInsets.isVisible(ime())"
        if (!probe.installed) {
            b.outcome = Outcome.TARGET_NOT_INSTALLED
            return
        }
        val verdicts = linkedMapOf<ProbeSurface, Boolean?>()
        for (surface in ProbeSurface.entries) {
            withProbeSurface(context, surface, b) { variant ->
                if (variant == null) {
                    verdicts[surface] = null
                    b.observe("${surface.key}.probePlaced", false)
                    return@withProbeSurface
                }
                b.observe("${surface.key}.probePlaced", true)
                ProbeClient.call(context, "focus_edit", variant)
                ProbeClient.await(context, variant, 4000) { it["imeActive"] == "true" }
                SystemClock.sleep(1500)
                val s = ProbeClient.state(context, variant)
                b.observe("${surface.key}.imeFocus", s?.get("imeFocus"))
                b.observe("${surface.key}.imeActive", s?.get("imeActive"))
                b.observe("${surface.key}.imeVisible", s?.get("imeVisible"))
                LabEnvironment.shell?.capture("dumpsys input_method")?.let {
                    b.observe(
                        "${surface.key}.dumpsysInputMethod(observation only)",
                        Dumpsys.excerpt(it, Regex("mCurTokenDisplayId|mInputShown|mCurFocusedWindow="), 6),
                    )
                }
                verdicts[surface] = s?.get("imeActive") == "true" || s?.get("imeVisible") == "true"
            }
        }
        val control = verdicts[ProbeSurface.DEFAULT_DISPLAY_ACTIVITY]
        val scvh = verdicts[ProbeSurface.VIRTUAL_DISPLAY_SCVH]
        b.outcome = when {
            control != true -> {
                b.observe(
                    "note",
                    "the control on the default display did not get an IME connection, so nothing can be attributed to the virtual display"
                )
                Outcome.INCONCLUSIVE
            }

            scvh == true -> Outcome.COOPERATING_ONLY
            scvh == false -> Outcome.BLOCKED
            else -> Outcome.INCONCLUSIVE
        }
        b.observe(
            "virtualDisplayActivityRoute",
            if (verdicts[ProbeSurface.VIRTUAL_DISPLAY_ACTIVITY] == null) "probe could not be placed" else verdicts[ProbeSurface.VIRTUAL_DISPLAY_ACTIVITY].toString()
        )
    }
}

/** E2d (audio): where does a tone played by the probe get routed, on the default display and on our virtual display? */
class AudioExperiment : BaseExperiment("E2d-audio", "Audio route of a tone played by the probe") {
    override fun execute(context: Context, b: ResultBuilder) {
        val probe = Targets.probeEmbeddable(context)
        b.targetPackage = probe.packageName
        b.api =
            "AudioTrack.Builder(USAGE_MEDIA, CONTENT_TYPE_MUSIC, PCM16 mono, MODE_STATIC) with samples generated in code ; " +
                    "AudioTrack.getRoutedDevice() (inside the probe, via provider call play_tone)"
        if (!probe.installed) {
            b.outcome = Outcome.TARGET_NOT_INSTALLED
            return
        }
        val routes = linkedMapOf<ProbeSurface, String?>()
        for (surface in ProbeSurface.entries) {
            withProbeSurface(context, surface, b) { variant ->
                if (variant == null) {
                    routes[surface] = null
                    b.observe("${surface.key}.probePlaced", false)
                    return@withProbeSurface
                }
                ProbeClient.call(context, "play_tone", variant)
                val state = ProbeClient.await(context, variant, 8000) {
                    val route = it["audioRoute"].orEmpty()
                    route != "not played" && route != "playing"
                }
                routes[surface] = state?.get("audioRoute")
                b.observe("${surface.key}.audioRoute", routes[surface])
            }
        }
        val control = routes[ProbeSurface.DEFAULT_DISPLAY_ACTIVITY]?.substringBefore(" head")
        val scvh = routes[ProbeSurface.VIRTUAL_DISPLAY_SCVH]?.substringBefore(" head")
        b.observe("scvhRouteEqualsDefaultDisplayRoute", control != null && control == scvh)
        b.outcome = if (scvh?.startsWith("routedDevice=") == true && !scvh.startsWith("routedDevice=null")) {
            Outcome.COOPERATING_ONLY
        } else {
            Outcome.INCONCLUSIVE
        }
    }
}
