// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.labs

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock


/**
 * E2: launch onto an app-owned virtual display.
 *
 * Creates a VirtualDisplay backed by an ImageReader (the encoder stand-in) with ordinary-app flags, puts one
 * of our own activities on it (the "anchor"), then calls `startActivity` with `setLaunchDisplayId` for [target].
 * Records: whether the call threw, whether the activity ended up on the display (asked of the probe through its
 * provider; for third-party apps only frames are observable to an ordinary app, with dumpsys noted separately
 * when a shell observer is attached), and whether real, non-uniform frames arrived.
 */
class VirtualDisplayLaunchExperiment(
    private val target: Target,
    private val publicDisplay: Boolean,
    private val anchorFirst: Boolean = true,
) : BaseExperiment(
    "E2/${target.key}/${if (publicDisplay) "public" else "private"}${if (anchorFirst) "" else "/no-anchor"}",
    "Launch ${target.label} onto an app-owned virtual display",
) {
    override fun execute(context: Context, b: ResultBuilder) {
        b.targetPackage = target.packageName
        b.api = "DisplayManager.createVirtualDisplay(\"autobahn-lab\", 1280, 720, 240, ImageReader.surface, " +
                "VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY${if (publicDisplay) " | VIRTUAL_DISPLAY_FLAG_PUBLIC" else ""}) ; " +
                "Context.startActivity(intent, ActivityOptions.makeBasic().setLaunchDisplayId(displayId).toBundle())"
        b.observe("resolvedBy", target.resolvedBy)
        b.observe("displayKind", if (publicDisplay) "PUBLIC|OWN_CONTENT_ONLY" else "private OWN_CONTENT_ONLY")
        b.observe("ownPresentationWindowShownFirst", anchorFirst)
        if (!target.installed) {
            b.outcome = Outcome.TARGET_NOT_INSTALLED
            return
        }
        val isProbe = target.packageName == Targets.PROBE_PACKAGE
        val variant = when (target.key) {
            "probe-embeddable" -> "embeddable"
            "probe-plain" -> "plain"
            else -> null
        }
        if (isProbe) ProbeClient.reset(context)

        val harness = try {
            DisplayHarness(context, publicDisplay)
        } catch (t: Throwable) {
            b.exception(t)
            b.observe("displayCreated", false)
            b.outcome = if (t is SecurityException) Outcome.BLOCKED else Outcome.INCONCLUSIVE
            return
        }
        harness.use { h ->
            b.observe("displayCreated", true)
            b.observe("virtualDisplayId", h.displayId)
            if (anchorFirst) {
                b.observe("presentationShownFirst", h.launchAnchor())
                h.anchorError?.let {
                    b.observe(
                        "presentationException",
                        "${it.javaClass.name}: ${it.message?.take(300)}"
                    )
                }
                h.awaitFrames(1, 3000)
            }
            h.sink.resetCounters()
            val launchError = h.launch(target.launchIntent!!)
            b.observe("startActivityThrew", launchError != null)
            if (launchError != null) b.exception(launchError)

            // Let the app start, then observe what an ordinary app can: probe state via its provider, frames via our sink.
            var probeState: Map<String, String>? = null
            if (launchError == null) {
                if (variant != null) {
                    probeState = ProbeClient.await(context, variant, 8000) { it["displayId"] != null }
                    h.awaitFrames(1, 3000)
                    SystemClock.sleep(1000)
                } else {
                    val deadline = SystemClock.uptimeMillis() + 8000
                    while (SystemClock.uptimeMillis() < deadline && h.sink.nonUniformFrames == 0) SystemClock.sleep(100)
                    SystemClock.sleep(500)
                }
            }
            h.frameFacts(b)

            var placement = "unobservable to an ordinary app (frames only)"
            if (variant != null) {
                val reported = probeState?.get("displayId")
                b.observe("probeReportedDisplayId", reported ?: "probe never reported (not started)")
                placement = when {
                    reported == null -> "not started"
                    reported.toInt() == h.displayId -> "virtual display"
                    else -> "other display ${reported}"
                }
                probeState?.let { s ->
                    b.observe("probeBoundsPx", "${s["boundsWidthPx"]}x${s["boundsHeightPx"]}")
                    b.observe("probeBoundsDp", "${s["boundsWidthDp"]}x${s["boundsHeightDp"]}")
                }
            }
            // Read-only system observation, instrumented runs only; never used for the outcome of the app-level call.
            Dumpsys.activities()?.let { dump ->
                val displays = Dumpsys.activityDisplays(dump, target.packageName!!)
                b.observe("dumpsysActivityDisplays(observation only)", displays.ifEmpty { "no ActivityRecord" })
                b.observe(
                    "dumpsysExcerpt(observation only)",
                    Dumpsys.excerpt(dump, Regex("ActivityRecord\\{.*${Regex.escape(target.packageName)}/"), 4)
                )
            }
            b.observe("placementSeenByApp", placement)
            if (variant != null) ProbeClient.call(context, "finish", variant)

            val realFrames = h.sink.nonUniformFrames > 0
            val onVirtualDisplay = placement == "virtual display" || (variant == null && realFrames)
            b.outcome = when {
                launchError is SecurityException -> Outcome.BLOCKED
                launchError != null -> Outcome.INCONCLUSIVE
                target.key == "probe-embeddable" && onVirtualDisplay && realFrames -> Outcome.COOPERATING_ONLY
                target.key == "probe-embeddable" -> Outcome.INCONCLUSIVE
                onVirtualDisplay && realFrames -> {
                    b.observe(
                        "contradictsDeskResearch",
                        "an activity without an embedding opt-in rendered on an app-owned display"
                    )
                    Outcome.SUPPORTED
                }

                else -> {
                    b.observe(
                        "silentNonPlacement",
                        "no exception, but no real frames on our display and (if known) not placed there"
                    )
                    Outcome.BLOCKED
                }
            }
        }
    }
}

/**
 * E2e: privileged display flags requested by an ordinary app. Negative controls for the report's B2: each
 * is expected to be refused with a SecurityException that names the missing permission.
 */
class DisplayFlagsExperiment : BaseExperiment("E2e", "Privileged virtual-display flags requested by an ordinary app") {
    override fun execute(context: Context, b: ResultBuilder) {
        b.api =
            "DisplayManager.createVirtualDisplay(name, 1280, 720, 240, surface, <flags>) with flags that need ADD_TRUSTED_DISPLAY, " +
                    "ADD_ALWAYS_UNLOCKED_DISPLAY, CAPTURE_VIDEO_OUTPUT or ADD_MIRROR_DISPLAY (hidden flag values passed as plain ints; no hidden method is called)"
        val thread = HandlerThread("lab-flags").also { it.start() }
        try {
            val own = DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
            val cases = listOf(
                "PUBLIC|OWN_CONTENT_ONLY (control: no permission expected)" to (own or DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC),
                "PUBLIC alone (implies AUTO_MIRROR)" to DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC,
                "AUTO_MIRROR|OWN_CONTENT_ONLY" to (own or DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR),
                "SECURE|OWN_CONTENT_ONLY" to (own or DisplayManager.VIRTUAL_DISPLAY_FLAG_SECURE),
                "TRUSTED (1<<10)|OWN_CONTENT_ONLY" to (own or (1 shl 10)),
                "OWN_DISPLAY_GROUP (1<<11)|OWN_CONTENT_ONLY" to (own or (1 shl 11)),
                "ALWAYS_UNLOCKED (1<<12)|OWN_CONTENT_ONLY" to (own or (1 shl 12)),
            )
            for ((label, flags) in cases) {
                val child = ResultBuilder("E2e/$label", "createVirtualDisplay with $label")
                child.api = "createVirtualDisplay(..., flags=0x${flags.toString(16)})"
                child.observe("flags", "0x${flags.toString(16)}")
                try {
                    FrameSink(320, 180, Handler(thread.looper)).use { sink ->
                        val display = context.getSystemService(DisplayManager::class.java)
                            .createVirtualDisplay("autobahn-lab-flags", 320, 180, 160, sink.reader.surface, flags)
                        child.observe("created", display != null)
                        child.observe("publicDisplayFlags", "0x${display.display.flags.toString(16)}")

                        LabEnvironment.shell?.capture("dumpsys display")?.let {
                            child.observe(
                                "dumpsysDisplay(observation only)",
                                Dumpsys.flagTokens(it, "autobahn-lab-flags")
                            )
                        }
                        display.release()
                        child.outcome = Outcome.SUPPORTED
                        if (label.startsWith("ALWAYS_UNLOCKED") || label.startsWith("AUTO_MIRROR")) {
                            child.observe(
                                "note",
                                "accepted without any permission; the AOSP-main source the desk research read throws for ALWAYS_UNLOCKED, so either the bit value differs on this build or the flag is dropped. Not verified which.",
                            )
                        }
                    }
                } catch (t: Throwable) {
                    child.exception(t)
                    child.outcome = if (t is SecurityException) Outcome.BLOCKED else Outcome.INCONCLUSIVE
                }
                b.children += child.build()
            }
            val privileged = b.children.filter { !it.title.contains("control") }
            b.observe("privilegedFlagsRefused", privileged.count { it.outcome == Outcome.BLOCKED })
            b.observe("privilegedFlagsTotal", privileged.size)
            b.outcome =
                if (b.children.any { it.title.contains("TRUSTED") && it.outcome == Outcome.BLOCKED }) Outcome.BLOCKED else Outcome.INCONCLUSIVE
        } finally {
            thread.quitSafely()
        }
    }
}
