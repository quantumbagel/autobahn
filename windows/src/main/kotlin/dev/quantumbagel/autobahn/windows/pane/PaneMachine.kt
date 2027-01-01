// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.pane

/** What a pane is doing. Exposed through [PaneEvent.StateChanged]. */
sealed interface PaneState {
    /** Asked for; the companion has not made the display yet. */
    data object Requested : PaneState

    /** The display exists and renders into the pane's surface; no real frame seen yet. */
    data class Attached(val displayId: Int) : PaneState

    /** A real (not blank) frame reached the pane's surface. The app shown may still be the wrong one. */
    data class FrameSeen(val displayId: Int) : PaneState

    /** The companion reported the intended app on top of the pane's display. Transient: next is [Interactive]. */
    data class AppConfirmed(val displayId: Int, val component: String) : PaneState

    /** Real frame and intended app: touches are forwarded (when the caller allows interaction). */
    data class Interactive(val displayId: Int, val component: String) : PaneState

    /**
     * Transient, after [Interactive]: the pane's display was resized (or a task moved onto it) and the app's window has
     * not settled on the new size yet. Touches are declined with `DeclineReason.SETTLING` (never held and delivered
     * late); the pane returns to [Interactive] by itself once the companion sees the window settled, or fails with
     * `PaneFailure.NOT_SETTLED` after `PaneDeadlines.settleMillis` (twice, with the one retry). The app keeps its task.
     */
    data class Settling(val displayId: Int, val component: String) : PaneState

    /** The pane has no surface (off screen, host window hidden); the app keeps its task. */
    data class Suspended(val displayId: Int) : PaneState

    /** Terminal. [reason] is the sentence; [failure] its type ([PaneFailure.NOT_ATTACHED] and so on). */
    data class Failed(val reason: String, val failure: PaneFailure = PaneFailure.OTHER) : PaneState

    data object Closed : PaneState

    val isTerminal: Boolean get() = this is Failed || this is Closed
}

/** Everything a pane reports to its caller. Every event names the pane and its generation. */
/** Why [PaneEvent.AppLeft] fired. */
enum class AppLeftReason {
    /** The intended app is gone from the pane: nothing of it is on the display any more. */
    CLOSED,

    /** The intended app is covered by another screen (its own or another app's); Back returns to it. */
    COVERED,

    /**
     * The intended app is covered by a surface the companion denies (Settings, a permission dialog, the installer):
     * input into it is refused; Back is let through and returns to the app.
     */
    DENIED_SURFACE,

    /** The phone sleeps or is locked, or woke a moment ago, and Android shows no app in a pane then. The app is still there. */
    PHONE_HIDES,
}

sealed interface PaneEvent {
    val paneId: Int
    val generation: Int

    data class StateChanged(override val paneId: Int, override val generation: Int, val state: PaneState) : PaneEvent

    /** The activity on top of the pane's display changed (null: nothing visible). */
    data class TopChanged(
        override val paneId: Int,
        override val generation: Int,
        val component: String?,
        val visible: Boolean,
    ) : PaneEvent

    /**
     * The intended app is no longer on top. [reason] says whether it is gone ([AppLeftReason.CLOSED]: left with Back,
     * finished, or replaced; reopening it is the caller's choice) or only covered (it opened another of its own or
     * another app's screens, or a denied surface such as Settings or a permission dialog): then its task is still
     * there, Back returns to it and the pane becomes interactive again by itself, so it must **not** be relaunched.
     */
    data class AppLeft(
        override val paneId: Int,
        override val generation: Int,
        val nowOnTop: String?,
        val reason: AppLeftReason = AppLeftReason.CLOSED,
    ) : PaneEvent

    /**
     * The app, which was confirmed before, now shows a screen that forbids being shown here ([on]), so the pane is black;
     * or it shows something again. Its task goes on and Back can leave that screen. An app that forbids it from the
     * start fails with [PaneFailure.PROTECTED] instead.
     */
    data class Protected(override val paneId: Int, override val generation: Int, val on: Boolean) : PaneEvent

    data class Resized(
        override val paneId: Int,
        override val generation: Int,
        val width: Int,
        val height: Int,
        val densityDpi: Int,
    ) : PaneEvent

    /**
     * A companion call failed (for example Back or focus; before the app was confirmed, a failed open also ends the
     * pane). [code] is a `Wire.ERR_*` status; with `Wire.ERR_REFUSED`, [refusal] names what the companion's target
     * policy refused (`DENIED_SURFACE`, `NOT_EXPORTED`, `NOT_FOUND`, `NO_LAUNCHER_ACTIVITY`, `PERMISSION_REQUIRED`).
     */
    data class Error(
        override val paneId: Int,
        override val generation: Int,
        val code: Int,
        val message: String,
        val refusal: String? = null,
    ) : PaneEvent
}

/**
 * One generation of one pane, as a pure state machine (no Android types; main thread in the app).
 *
 * The companion's facts (display made, frame seen, app on top) can arrive in any order; the states are always reported
 * in the order requested, attached, frame seen, app confirmed, interactive. Touches are forwarded only in
 * [PaneState.Interactive]: after a real frame **and** the intended app confirmed on top.
 */
class PaneMachine(
    val paneId: Int,
    val generation: Int,
    intendedPackage: String,
) {
    var intendedPackage: String = intendedPackage
        private set

    var state: PaneState = PaneState.Requested
        private set

    private var displayId = -1
    private var frameSeen = false
    private var topComponent: String? = null
    private var topVisible = false
    private var topInputReady = true

    /** The companion said the display changed size and the app's window has not settled on it yet. */
    private var settling = false

    /** Why the app on top does not take touches yet (from the companion), or null. */
    var inputNotReadyReason: String? = null
        private set
    private var suspended = false
    private var everConfirmed = false

    /** The app was on top once, and what was last said about it being away since. */
    private var wasThere = false
    private var saidAway: AppLeftReason? = null

    /**
     * The pane lost its surface, and Android hides an app whose display has none: until it is seen again after the
     * surface came back, not being visible says nothing about the app.
     */
    private var outOfSight = false

    /** The pane has a surface again and its app, which ran before, is still on its way back into sight. */
    val isReturning: Boolean get() = everConfirmed && outOfSight && !suspended && !state.isTerminal

    val forwardsTouch: Boolean get() = state is PaneState.Interactive
    val currentDisplayId: Int get() = displayId

    /**
     * The intended app is on top. A window that is only settling on a new size counts as there: a resize is not the app
     * leaving.
     */
    private val confirmed: Boolean
        get() = topVisible && (topInputReady || settling) && topComponent?.substringBefore('/') == intendedPackage

    private var topDenied = false

    /**
     * A screen that is left to the person, such as Android's question for a permission, takes the touches in front of an app that
     * never showed anything of its own. On top alone says nothing: some apps ask at every start for what was decided long ago,
     * and that screen is then there for a moment, longer on a busy phone, without a window.
     */
    val asksFirst: Boolean get() = !everConfirmed && topDenied && topVisible && topInputReady

    /** True while [PaneState.Settling] (touches are declined as settling). */
    val isSettling: Boolean get() = state is PaneState.Settling

    /** The initial event. */
    fun start(): List<PaneEvent> = listOf(PaneEvent.StateChanged(paneId, generation, state))

    fun attached(displayId: Int): List<PaneEvent> {
        if (state.isTerminal) return emptyList()
        this.displayId = displayId
        return settle()
    }

    fun frameSeen(): List<PaneEvent> {
        if (state.isTerminal || displayId < 0 || suspended) return emptyList()
        frameSeen = true
        return settle()
    }

    /**
     * The companion reported [component] on top of the display. [inputReady] false: its window does not take touches yet
     * (a starting window still covers it), so it is not confirmed; [notReadyReason] says why.
     */
    fun topReported(
        component: String?,
        visible: Boolean,
        inputReady: Boolean = true,
        notReadyReason: String? = null,
        /** A task of the intended app is still on the display (a companion before 1.3.1 does not say: assumed). */
        intendedTaskPresent: Boolean = true,
        /** What is on top is a surface the companion's target policy denies. */
        topDenied: Boolean = false,
        /** Not ready only because the display's size changed and the window is settling (companion 1.4.0+). */
        settling: Boolean = false,
        /** Not visible only because the phone sleeps or is locked, or has not shown the app again since. */
        phoneHides: Boolean = false,
    ): List<PaneEvent> {
        if (state.isTerminal) return emptyList()
        if (confirmed) wasThere = true
        topComponent = component
        topVisible = visible
        topInputReady = inputReady
        this.topDenied = topDenied
        this.settling = settling && !inputReady
        inputNotReadyReason = if (inputReady) null else notReadyReason
        val out = mutableListOf<PaneEvent>(PaneEvent.TopChanged(paneId, generation, component, visible))
        val away = when {
            confirmed -> null
            component == null || !intendedTaskPresent -> AppLeftReason.CLOSED
            !visible -> if (outOfSight) saidAway else if (phoneHides) AppLeftReason.PHONE_HIDES else AppLeftReason.CLOSED
            topDenied -> AppLeftReason.DENIED_SURFACE
            else -> AppLeftReason.COVERED
        }
        // Said again when it gets worse: an app that was only covered can still end underneath.
        if (wasThere && away != null && away != saidAway) {
            out += PaneEvent.AppLeft(paneId, generation, component.takeIf { visible }, away)
        }
        saidAway = away
        out += settle()
        return out
    }

    /**
     * The companion changed the display's size (a resize, a new surface of another size, a task moved here): until its
     * next report says the window settled, touches are declined. Before the app was ever confirmed nothing changes
     * (the pane is not interactive yet anyway).
     */
    fun resizing(): List<PaneEvent> {
        if (state.isTerminal) return emptyList()
        settling = true
        return settle()
    }

    /** The task on this pane now belongs to another app (it was moved here from another pane). */
    fun retarget(packageName: String): List<PaneEvent> {
        if (state.isTerminal) return emptyList()
        intendedPackage = packageName
        return settle()
    }

    fun suspended(): List<PaneEvent> {
        if (state.isTerminal) return emptyList()
        suspended = true
        outOfSight = true
        frameSeen = false
        return settle()
    }

    fun resumed(): List<PaneEvent> {
        if (state.isTerminal) return emptyList()
        suspended = false
        frameSeen = false
        return settle()
    }

    fun failed(reason: String, failure: PaneFailure = PaneFailure.OTHER): List<PaneEvent> {
        if (state.isTerminal) return emptyList()
        return move(PaneState.Failed(reason, failure))
    }

    fun closed(): List<PaneEvent> {
        if (state is PaneState.Closed) return emptyList()
        return move(PaneState.Closed)
    }

    private fun settle(): List<PaneEvent> {
        if (confirmed && !suspended) outOfSight = false
        val target = when {
            displayId < 0 -> PaneState.Requested
            suspended -> PaneState.Suspended(displayId)
            !frameSeen -> PaneState.Attached(displayId)
            !confirmed -> PaneState.FrameSeen(displayId)
            settling -> if (everConfirmed) PaneState.Settling(displayId, topComponent!!) else PaneState.FrameSeen(
                displayId
            )

            else -> PaneState.Interactive(displayId, topComponent!!)
        }
        if (target == state) return emptyList()
        val out = mutableListOf<PaneEvent>()
        if (target is PaneState.Interactive && state !is PaneState.Interactive && state !is PaneState.Settling) {
            // Walk the states in order even when the facts came in another order.
            if (state !is PaneState.FrameSeen && state !is PaneState.AppConfirmed) {
                out += move(PaneState.FrameSeen(displayId))
            }
            out += move(PaneState.AppConfirmed(displayId, target.component))
            everConfirmed = true
        }
        out += move(target)
        return out
    }

    private fun move(next: PaneState): List<PaneEvent> {
        state = next
        return listOf(PaneEvent.StateChanged(paneId, generation, next))
    }

    /** Whether the intended app was ever confirmed on top in this generation. */
    val wasEverConfirmed: Boolean get() = everConfirmed

    /** The intended app was confirmed in this pane and is not on top now (covered or gone), while the pane shows frames. */
    val appHasLeft: Boolean get() = everConfirmed && !confirmed && !suspended && !state.isTerminal
}

/**
 * Which generation of each pane is current. Events for any other generation are late (from a pane that was replaced
 * or closed) and are dropped and counted.
 */
class GenerationGate {
    private val current = HashMap<Int, Int>()

    var staleDropped = 0
        private set

    fun open(paneId: Int, generation: Int) {
        current[paneId] = generation
    }

    fun close(paneId: Int, generation: Int) {
        if (current[paneId] == generation) current.remove(paneId)
    }

    /** True if the event belongs to the current generation; false (and counted) otherwise. */
    fun admit(paneId: Int, generation: Int): Boolean {
        val ok = current[paneId] == generation
        if (!ok) staleDropped++
        return ok
    }
}
