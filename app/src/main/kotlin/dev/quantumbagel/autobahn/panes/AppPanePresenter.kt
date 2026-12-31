// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.panes

import dev.quantumbagel.autobahn.core.pane.PaneState
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.windows.pane.AppLeftReason
import dev.quantumbagel.autobahn.windows.pane.PaneFailure
import kotlin.math.roundToInt

/** What a host knows about app panes when it draws: the same for the phone, the car picture and the preview. */
data class AppPaneContext(
    val slots: Map<PaneId, AppPaneSlot> = emptyMap(),
    /** App windows mode is on. */
    val modeOn: Boolean = false,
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

/** Turns a pane, its runtime slot and the host's situation into how it is drawn. Pure. */
object AppPanePresenter {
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
