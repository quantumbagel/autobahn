// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.panes

import dev.quantumbagel.autobahn.core.pane.PaneState
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.home.LaunchableApp
import dev.quantumbagel.autobahn.vehicle.policy.Capability
import dev.quantumbagel.autobahn.vehicle.policy.CapabilityPolicy
import dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.policy.capabilityAnswer
import dev.quantumbagel.autobahn.windows.pane.AppLeftReason
import dev.quantumbagel.autobahn.windows.pane.PaneFailure
import kotlin.math.roundToInt

/** What a host knows about app panes when it draws: the same for the phone, the car picture and the preview. */
data class AppPaneContext(
    val slots: Map<PaneId, AppPaneSlot> = emptyMap(),
    /** App windows mode is on. */
    val modeOn: Boolean = false,
    /** `:vehicle`'s gate for arbitrary app interaction. */
    val interactionAllowed: Boolean = false,
    /** This host runs app panes live, all but [elsewhere]. The settings preview never does. */
    val liveHere: Boolean = false,
    /**
     * Windows here whose app runs on the other display now. An app is never in two places: one that is in the layouts of
     * both runs on the car's while there is a car picture.
     */
    val elsewhere: Set<PaneId> = emptySet(),
    /** This host is the phone's own screen, where "Open on this phone instead" makes sense. */
    val onPhone: Boolean = true,
    /** Same host-supplied destination for a retained view and a newly composed placeholder. */
    val elsewhereLabel: String? = null,
)

/** How one app pane is drawn. */
enum class AppPaneShow {
    /** `:windows`' `AppPane`, running the app. */
    LIVE,

    /** `:windows`' `AppPane` while the mode is off: its own placeholder (icon, name, "App windows are off", a button). */
    OFF,

    /** A static, labelled placeholder: the app runs on the other host (the car screen) and this one never showed it. */
    ELSEWHERE,

    /** A static, labelled placeholder in the scaled settings preview: never a second live copy of the app. */
    PREVIEW,

    /** A static placeholder for the moment before `:core`'s pane runtime has an attempt for the pane. */
    STARTING,
}

data class AppPaneRender(
    val pane: PaneId,
    val packageName: String,
    val label: String,
    val show: AppPaneShow,
    val number: Int,
    val generation: Int,
    val interactionAllowed: Boolean,
    val offerOpenOnPhone: Boolean,
    /** The live app opened another screen over itself; the pane offers Back. Null otherwise. */
    val covered: AppLeftReason? = null,
    val elsewhereLabel: String? = null,
    /** The current attempt failed, for `:windows`' typed [failure] or, without one, for `:core`'s [reason]. */
    val failed: Boolean = false,
    val failure: PaneFailure? = null,
    val reason: String? = null,
    /** The app's present screen may not be shown here. */
    val protected: Boolean = false,
    /** Keep the live cover policy, but never forward events in transient drawing coordinates. */
    val transforming: Boolean = false,
)

/**
 * The live gate on input into a hosted app, asked by `:windows` at the moment of every forwarded touch event, Back and
 * focus request (`AppPane(interactionAllowedProvider = …)`), in every host. Allowed only with verified Park or off-trip
 * (`:vehicle`'s arbitrary-app-interaction capability). It reads the monitor's published decision **and** a fresh
 * evaluation that is not published ([DrivingMonitor.view]: a lock and in-memory reads, no I/O, no listener calls), so
 * a reading that went stale since the last tick restricts at once even when the ticker's worker is busy; either one
 * restricting wins. It never blocks on the editor's worker.
 */
class AppInteractionGate(private val monitor: () -> DrivingMonitor) {
    fun allowed(): Boolean {
        val m = monitor()
        return AppPanePresenter.interactionAllowed(m.decision.value) &&
                AppPanePresenter.interactionAllowed(m.view().decision)
    }

    /** `:vehicle`'s sentence for why a hosted app cannot be operated now; null while it can. */
    fun restrictedSentence(): String? =
        monitor().capabilityAnswer(Capability.ARBITRARY_APP_INTERACTION).takeIf { it.restricted }?.message
}

/** Turns a pane, its runtime slot and the host's situation into how it is drawn. Pure. */
object AppPanePresenter {
    /** Whether a hosted app may be operated under [decision]: only with verified Park or off-trip. */
    fun interactionAllowed(decision: DrivingDecision): Boolean =
        CapabilityPolicy.permits(decision, Capability.ARBITRARY_APP_INTERACTION)

    /**
     * [boundHere]: this host's view already shows the pane's current attempt. Such a view stays bound when the other
     * host takes the pane over (`:windows` then shows "Shown on another screen" in it, and hands the app back when the
     * other host lets go), so the pane is never closed between the two.
     */
    fun render(
        pane: PaneId,
        packageName: String,
        label: String,
        ctx: AppPaneContext,
        interactive: Boolean,
        boundHere: Boolean = false,
    ): AppPaneRender {
        val slot = ctx.slots[pane]
        val liveHere = ctx.liveHere && pane !in ctx.elsewhere
        val show = when {
            !interactive -> AppPaneShow.PREVIEW
            !liveHere && !boundHere -> AppPaneShow.ELSEWHERE
            slot == null -> AppPaneShow.STARTING
            !ctx.modeOn -> AppPaneShow.OFF
            else -> AppPaneShow.LIVE
        }
        return AppPaneRender(
            pane = pane,
            packageName = packageName,
            label = label,
            show = show,
            number = slot?.number ?: 0,
            generation = slot?.generation ?: 0,
            interactionAllowed = show == AppPaneShow.LIVE && ctx.interactionAllowed,
            offerOpenOnPhone = show == AppPaneShow.OFF && ctx.onPhone,
            covered = slot?.covered?.takeIf { show == AppPaneShow.LIVE },
            elsewhereLabel = ctx.elsewhereLabel.takeIf { ctx.onPhone && !liveHere && interactive },
            failed = slot?.state == PaneState.FAILED,
            failure = slot?.failure,
            reason = slot?.reason,
            protected = slot?.protected == true,
        )
    }

    /**
     * The density the app sees, so it gets the dp `:core` solved for it on its profile ([slotDensityDpi], which a
     * compat profile may change) even when the host draws the surface scaled ([drawnDensity] px per dp here, against
     * [profileDensityDpi] on the profile). Unscaled hosts (the phone, the car picture) give [slotDensityDpi] itself.
     */
    fun densityDpi(slotDensityDpi: Int, profileDensityDpi: Int, drawnDensity: Float): Int =
        (slotDensityDpi * drawnDensity * 160.0 / profileDensityDpi).roundToInt().coerceIn(72, 960)
}

/** What choosing an app in the content picker will do, said on its row. */
enum class AppRowAction {
    /** App windows is on: the app runs in the pane. */
    RUNS_IN_PANE,

    /** App windows is off: choosing it opens the page that says how to turn it on. */
    NEEDS_APP_WINDOWS,
}

data class AppPickerRow(val app: LaunchableApp, val action: AppRowAction)

object AppPicker {
    fun rows(apps: List<LaunchableApp>, modeOn: Boolean): List<AppPickerRow> = apps
        .sortedBy { it.label.lowercase() }
        .map { AppPickerRow(it, if (modeOn) AppRowAction.RUNS_IN_PANE else AppRowAction.NEEDS_APP_WINDOWS) }
}
