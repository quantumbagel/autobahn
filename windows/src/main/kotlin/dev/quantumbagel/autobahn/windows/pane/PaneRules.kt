// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.pane

/** Why a pane ended in [PaneState.Failed]: the type behind [PaneState.Failed.reason]. */
enum class PaneFailure {
    /** The pane's view was on screen and laid out, but its drawing surface never appeared, so nothing was requested. */
    NO_SURFACE,

    /** The request went to the companion, but it never reported the pane's display. */
    NOT_ATTACHED,

    /** The pane's display exists, but no real (not blank) frame reached the pane's surface. */
    NO_FRAME,

    /** Frames arrive, but the intended app was never confirmed on top of the pane's display. */
    NOT_CONFIRMED,

    /** The companion refused or could not carry out the request (bad request, too many panes, launch refused). */
    REQUEST_FAILED,

    /** The companion stopped, or App windows were turned off. */
    COMPANION_GONE,

    /** After a resize or a task move, the app's window never settled on the new size (see [PaneState.Settling]). */
    NOT_SETTLED,

    /** The app forbids being shown outside a secure display (its window is marked secure): Android draws black instead. */
    PROTECTED,

    /**
     * Before it showed anything of its own the app asked for something on a screen that is left to the person (a permission, say). It can't be
     * answered here, so there is nothing to wait for.
     */
    ASKS_FIRST,

    /** Anything else. */
    OTHER,
}

/** A stage of a pane's start that has a deadline, and the failure it ends in when the deadline passes. */
enum class PaneStage(val failure: PaneFailure) {
    /** On screen and laid out, waiting for the view's own drawing surface (the request needs it). */
    SURFACE(PaneFailure.NO_SURFACE),

    /** Requested from the companion, waiting for its display ([PaneState.Attached]). */
    ATTACH(PaneFailure.NOT_ATTACHED),

    /** Attached, waiting for a real frame ([PaneState.FrameSeen]). */
    FRAME(PaneFailure.NO_FRAME),

    /** A frame is there, waiting for the intended app on top (only before it was ever confirmed). */
    CONFIRM(PaneFailure.NOT_CONFIRMED),

    /** The display was resized or got a task, waiting for the app's window to settle ([PaneState.Settling]). */
    SETTLE(PaneFailure.NOT_SETTLED),
}

/**
 * How long each stage of a pane may take (`WindowHost.paneDeadlines`). When one passes the pane makes at most
 * [automaticRetries] (0 or 1) automatic retry per generation, then ends in [PaneState.Failed] with the stage's
 * [PaneFailure]. So no pane is left in Requested, Attached or FrameSeen: what lasts is [PaneState.Interactive],
 * [PaneState.Suspended] (no surface: off screen, screen off) and FrameSeen after the user left the app (another app on
 * top). A pane whose view is not on screen has not been asked for yet and has no deadline.
 */
data class PaneDeadlines(
    val surfaceMillis: Long = 5_000,
    val attachMillis: Long = 5_000,
    val frameMillis: Long = 8_000,
    val confirmMillis: Long = 10_000,
    val automaticRetries: Int = 1,
    /** [PaneStage.SETTLE]: how long a pane may stay [PaneState.Settling] (twice, with the one retry, then it fails). */
    val settleMillis: Long = 5_000,
    /**
     * How long a pane whose view went away because its activity is being recreated (rotation, a resize, dark mode)
     * waits, suspended with its app's task kept, for the new activity's view to take it back; then it is closed.
     */
    val reattachMillis: Long = 5_000,
    /**
     * How long a pane that no view shows but the host still has a place for (`AppPane(keepWhenReleased = …)`: settings
     * are open, the car display went away) waits the same way; then it is closed. Its display has no surface meanwhile,
     * so its app is stopped like one in the background.
     */
    val keepMillis: Long = 10 * 60_000,
) {
    init {
        require(surfaceMillis > 0 && attachMillis > 0 && frameMillis > 0 && confirmMillis > 0) { "deadlines must be > 0" }
        require(settleMillis > 0 && reattachMillis > 0 && keepMillis > 0) { "deadlines must be > 0" }
        require(automaticRetries in 0..1) { "at most one automatic retry" }
    }

    fun millis(stage: PaneStage): Long = when (stage) {
        PaneStage.SURFACE -> surfaceMillis
        PaneStage.ATTACH -> attachMillis
        PaneStage.FRAME -> frameMillis
        PaneStage.CONFIRM -> confirmMillis
        PaneStage.SETTLE -> settleMillis
    }
}

/** What happens when a stage's deadline passed. */
internal enum class MissedAction {
    /** Ask again from the start: a new display, the app started on it again. Only before the app was ever confirmed. */
    NEW_ATTEMPT,

    /** Point the existing display at the pane's surface again (the app keeps its task and its state). */
    RESEND_SURFACE,

    /** Make the view create its drawing surface again. */
    RENEW_SURFACE,

    /** Give up: [PaneState.Failed] with the stage's failure. */
    FAIL,
}

/** The pane's deadlines as pure rules (no Android types), unit-tested on the JVM. */
internal object StageRules {
    /**
     * The stage a pane in [state] waits on, or null when nothing has a deadline: interactive, suspended, finished, a
     * pane whose view is not on screen ([surfaceExpected] false), and a pane whose app was confirmed once and is not on
     * top now (the user opened something else in it, which is not a stall).
     */
    fun pending(state: PaneState, requestSent: Boolean, surfaceExpected: Boolean, everConfirmed: Boolean): PaneStage? =
        when (state) {
            PaneState.Requested -> when {
                requestSent -> PaneStage.ATTACH
                surfaceExpected -> PaneStage.SURFACE
                else -> null
            }

            is PaneState.Attached -> PaneStage.FRAME
            is PaneState.FrameSeen -> if (everConfirmed) null else PaneStage.CONFIRM
            is PaneState.Settling -> PaneStage.SETTLE
            else -> null
        }

    /**
     * What to do when [stage]'s deadline passed with [retriesLeft] automatic retries left. Before the app was ever
     * confirmed a retry is a new attempt. After that it never starts the app again (its state would be lost): a
     * missing frame re-sends the surface, anything else fails.
     */
    fun onMissed(stage: PaneStage, retriesLeft: Int, everConfirmed: Boolean): MissedAction = when {
        retriesLeft <= 0 -> MissedAction.FAIL
        stage == PaneStage.SURFACE -> MissedAction.RENEW_SURFACE
        everConfirmed -> if (stage == PaneStage.FRAME || stage == PaneStage.SETTLE) MissedAction.RESEND_SURFACE else MissedAction.FAIL
        else -> MissedAction.NEW_ATTEMPT
    }

    fun sentence(stage: PaneStage, millis: Long, packageName: String, onTop: String?): String {
        val s = if (millis < 1000) "$millis ms" else "${(millis + 999) / 1000} s"
        return when (stage) {
            PaneStage.SURFACE -> "the pane's drawing surface did not appear within $s"
            PaneStage.ATTACH -> "the companion did not make the pane's display within $s"
            PaneStage.FRAME -> "no picture of $packageName reached the pane within $s"
            PaneStage.CONFIRM -> "$packageName was not confirmed on top within $s (on top: ${onTop ?: "nothing"})"
            PaneStage.SETTLE -> "$packageName did not settle on the pane's new size within $s"
        }
    }
}

/**
 * The generation number the companion sees. The app's generation `g` is sent as `2g` for its first attempt and
 * `2g + 1` for its one automatic retry, so to the companion a retry is newer (it replaces the first attempt's display,
 * and the first attempt's late events are dropped), and `g + 1` is newer than both. Everything the app sees
 * ([PaneEvent], [PaneState]) carries the app's own generation.
 */
internal object WireGeneration {
    /** The largest app generation that fits. */
    const val MAX_GENERATION: Int = (Int.MAX_VALUE - 1) / 2

    fun of(generation: Int, attempt: Int): Int {
        require(generation in 0..MAX_GENERATION) { "generation $generation" }
        require(attempt in 0..1) { "attempt $attempt" }
        return generation * 2 + attempt
    }
}

/**
 * Something about a pane that is not one of its states: which view shows it, a misuse that was ignored instead of
 * thrown, an automatic retry. Delivered to the `onNotice` of the views concerned (`AppPaneView`, the `AppPane`
 * composable) and on `WindowHost.notices`. Main thread.
 */
sealed interface PaneNotice {
    val paneId: Int
    val generation: Int

    /**
     * Another view (another host: the phone's window, a `Presentation` on the car's display) bound the same pane id and
     * generation and shows it now: the app's display moved there and the app was **not** started again. The view that
     * showed it before shows "Showing on another display" and gets the pane back when the newer view lets go of it.
     */
    data class HandedOver(override val paneId: Int, override val generation: Int) : PaneNotice

    /** The view that had taken the pane over let go of it; it came back to the view that showed it before. */
    data class HandedBack(override val paneId: Int, override val generation: Int) : PaneNotice

    /**
     * A newer generation of this pane id was bound in another view: [generation] was closed, and its view shows
     * "Showing on another display" until it is bound again.
     */
    data class Replaced(override val paneId: Int, override val generation: Int, val newerGeneration: Int) : PaneNotice

    /**
     * Misuse, ignored: a view bound [generation] while [currentGeneration], a newer one, is shown. Nothing was opened
     * or thrown; the view shows "Showing on another display". Counted in `WindowHost.olderGenerationsIgnored`.
     */
    data class OlderGenerationIgnored(
        override val paneId: Int,
        override val generation: Int,
        val currentGeneration: Int,
    ) : PaneNotice

    /** Misuse, ignored: a negative pane id, or a generation outside 0..1073741823. Nothing was opened or thrown. */
    data class InvalidBinding(override val paneId: Int, override val generation: Int, val reason: String) : PaneNotice

    /**
     * The first touch-down of this generation was injected into the pane's display; [report] is what the platform showed
     * at that moment, so a first touch that does not reach the app explains itself ([TouchReport.problem]).
     */
    data class FirstTouch(override val paneId: Int, override val generation: Int, val report: TouchReport) : PaneNotice

    /**
     * Input to the hosted app was not delivered, and why, so the caller can say why a tap did nothing. [input] is
     * `touch`, `back`, `focus` or `move`; [reason] is the first thing that stopped it. Rate-limited per pane id: at most
     * one notice a second; [suppressed] counts the further declines of this pane folded into this notice since the
     * previous one (so every decline is counted once: the notices plus their `suppressed` add up to all of them). Also on
     * `WindowHost.notices`.
     */
    data class InputDeclined(
        override val paneId: Int,
        override val generation: Int,
        val input: String,
        val reason: DeclineReason = DeclineReason.INTERACTION_GATE,
        val suppressed: Int = 0,
    ) : PaneNotice

    /**
     * The pane's view went away while its activity was being recreated (rotation, a window resize, dark mode), and a
     * view of the new activity took the pane back within `PaneDeadlines.reattachMillis`: the app kept its task and its
     * state; its display got the new view's surface. The same for a pane the host kept while no view showed it.
     */
    data class Reattached(override val paneId: Int, override val generation: Int) : PaneNotice

    /** A stage's deadline passed and the pane retried once by itself; [reason] says what had not happened. */
    data class Retrying(
        override val paneId: Int,
        override val generation: Int,
        val failure: PaneFailure,
        val reason: String,
    ) : PaneNotice
}

/**
 * Which view ([O]) holds each pane id: pure bookkeeping, unit-tested on the JVM, applied by `WindowHost`. Per pane id:
 *
 * - a **newer generation** replaces the older one, whoever holds it; the older one's views are displaced;
 * - the **same generation from another view** is a **handover**: the newer view holds the pane, the earlier one waits
 *   and gets it back when the newer one lets go (views hand it back in the reverse order they took it);
 * - the same generation from the same view changes nothing;
 * - an **older generation** is ignored and counted (it is late: something newer is shown).
 *
 * A generation whose pane ended by itself (failed, closed by the companion) may be bound again by anyone.
 *
 * A **park** ([park]) has its own token and its own grace timer: only that timer may expire it ([expireParked]), and
 * whatever else ends the park (taken back, replaced, discarded, released, the pane ended) cancels the timer. So the
 * timer of an earlier park of the same pane id and generation never ends a later one.
 */
internal class PaneOwnership<O : Any> {
    private class Entry<O>(val generation: Int, var holder: O) {
        val waiting = ArrayList<O>()
        var finished = false

        /** The holder's view went away with its activity being recreated; the next view to bind takes it ([park]). */
        var park = 0
        var timer: Cancel? = null

        /** Parked because the host has a place for it, not for a view that is about to come back. */
        var kept = false
        val parked: Boolean get() = park != 0
    }

    /** Cancels a task scheduled for later (a park's grace timer). */
    fun interface Cancel {
        fun cancel()
    }

    private val entries = HashMap<Int, Entry<O>>()
    private var parks = 0

    var olderIgnored: Int = 0
        private set
    var handovers: Int = 0
        private set
    var handbacks: Int = 0
        private set
    var reattached: Int = 0
        private set

    sealed interface Attach<out O> {
        /** A new session for the caller. [replaced]: the generation whose session must be closed; [displaced]: its views. */
        data class Open<O>(val replaced: Int?, val displaced: List<O>) : Attach<O>

        data object AlreadyHeld : Attach<Nothing>

        /** The caller holds the existing session now; [from] held it and waits for it. */
        data class HandOver<O>(val from: O) : Attach<O>

        data class IgnoreOlder(val current: Int) : Attach<Nothing>

        /** The pane was parked ([park]) and [from], the view that went away, held it: the caller takes it over. */
        data class Resume<O>(val from: O) : Attach<O>
    }

    fun attach(paneId: Int, generation: Int, view: O): Attach<O> {
        val e = entries[paneId]
        if (e == null || e.finished) {
            e?.let(::endPark)
            entries[paneId] = Entry(generation, view)
            return Attach.Open(null, emptyList())
        }
        return when {
            generation > e.generation -> {
                endPark(e)
                val displaced = (listOf(e.holder) + e.waiting).filter { it !== view }
                entries[paneId] = Entry(generation, view)
                Attach.Open(e.generation, displaced)
            }

            generation == e.generation && e.parked -> {
                val from = e.holder
                e.holder = view
                endPark(e)
                reattached++
                Attach.Resume(from)
            }

            generation == e.generation -> if (e.holder === view) Attach.AlreadyHeld else {
                val from = e.holder
                e.waiting.remove(view)
                e.waiting.add(from)
                e.holder = view
                handovers++
                Attach.HandOver(from)
            }

            else -> {
                olderIgnored++
                Attach.IgnoreOlder(e.generation)
            }
        }
    }

    sealed interface Release<out O> {
        /** The pane goes back to [to], which held it before. */
        data class HandBack<O>(val to: O) : Release<O>

        /** Nobody else wants it: close it. */
        data object Close : Release<Nothing>

        /** The caller only waited for it, and no longer does. */
        data object StopWaiting : Release<Nothing>

        /** Not tracked (any more): a pane that ended, or a generation that was replaced. */
        data object Unknown : Release<Nothing>
    }

    /** [view] lets go of [generation] of [paneId] (released, or bound to something else). */
    fun release(paneId: Int, generation: Int, view: O): Release<O> {
        val e = entries[paneId]?.takeIf { it.generation == generation } ?: return Release.Unknown
        if (e.finished) {
            if (e.holder === view) remove(paneId, e)
            return Release.Unknown
        }
        if (e.holder !== view) return if (e.waiting.remove(view)) Release.StopWaiting else Release.Unknown
        if (e.waiting.isNotEmpty()) {
            val next = e.waiting.removeAt(e.waiting.lastIndex)
            e.holder = next
            handbacks++
            return Release.HandBack(next)
        }
        remove(paneId, e)
        return Release.Close
    }

    sealed interface Park {
        /** Kept now, as park [token]: only the timer armed with this token may expire it. */
        data class Kept(val token: Int) : Park

        /** [park] by the same view again: the first park and its deadline stand; nothing more is armed. */
        data object AlreadyKept : Park

        /** The view does not hold it alone, or it ended: the caller lets go of it as [release] does. */
        data object NotKept : Park
    }

    /**
     * [view], the sole holder, goes away only because its activity is being recreated: the pane is kept (not closed)
     * for the next view that binds the same generation. [arm] schedules this park's grace timer with its token (the
     * timer calls [expireParked] with it) and returns how to cancel it; it is cancelled when the park ends another way.
     */
    fun park(paneId: Int, generation: Int, view: O, arm: (token: Int) -> Cancel): Park =
        parkWith(paneId, generation, view, view, false, arm)

    /**
     * [park], with [stand] holding the pane meanwhile, so the view itself can go. With [kept] the host keeps the pane
     * for its own sake and can end that early ([keptParks]).
     */
    fun parkWith(
        paneId: Int, generation: Int, view: O, stand: O, kept: Boolean, arm: (token: Int) -> Cancel,
    ): Park {
        val e = entries[paneId]?.takeIf { it.generation == generation } ?: return Park.NotKept
        if (e.finished || e.holder !== view || e.waiting.isNotEmpty()) return Park.NotKept
        if (e.parked) return Park.AlreadyKept
        val token = ++parks
        e.park = token
        e.holder = stand
        e.kept = kept
        e.timer = arm(token)
        return Park.Kept(token)
    }

    /** The panes parked for the host's sake, id to generation. */
    fun keptParks(): Map<Int, Int> = entries.filterValues { it.parked && it.kept }.mapValues { it.value.generation }

    /**
     * The grace timer of park [token] fired. True only when that park is still the pane's (not taken back, replaced,
     * discarded or ended, and no later park): it is forgotten and the caller closes it. Any other timer is a no-op.
     */
    fun expireParked(paneId: Int, generation: Int, token: Int): Boolean {
        val e = entries[paneId]?.takeIf { it.generation == generation && !it.finished && it.park == token }
            ?: return false
        e.timer = null // it is the one firing
        remove(paneId, e)
        return true
    }

    fun isParked(paneId: Int, generation: Int): Boolean =
        entries[paneId]?.takeIf { it.generation == generation }?.parked == true

    /** The pane is closed for good by its holder: forgotten. Returns the views that were waiting for it. */
    fun discard(paneId: Int, generation: Int): List<O> {
        val e = entries[paneId]?.takeIf { it.generation == generation } ?: return emptyList()
        remove(paneId, e)
        return e.waiting.toList()
    }

    /**
     * The pane ended by itself. Returns the views that were waiting for it; they wait no more. A parked pane that ended
     * (lost with the companion, failed) is forgotten at once: its view went away, so nobody will release it.
     */
    fun finished(paneId: Int, generation: Int): List<O> {
        val e = entries[paneId]?.takeIf { it.generation == generation } ?: return emptyList()
        if (e.parked) {
            remove(paneId, e)
            return emptyList()
        }
        e.finished = true
        return e.waiting.toList().also { e.waiting.clear() }
    }

    private fun remove(paneId: Int, e: Entry<O>) {
        endPark(e)
        if (entries[paneId] === e) entries.remove(paneId)
    }

    private fun endPark(e: Entry<O>) {
        e.timer?.cancel()
        e.timer = null
        e.park = 0
        e.kept = false
    }

    fun holderOf(paneId: Int, generation: Int): O? = entries[paneId]?.takeIf { it.generation == generation }?.holder

    fun waitingFor(paneId: Int, generation: Int): List<O> =
        entries[paneId]?.takeIf { it.generation == generation }?.waiting?.toList().orEmpty()
}

/**
 * The platform's state when a pane's first touch-down was injected, as the companion read it (all of it read-only):
 * whether the input dispatcher found a target, the task on top and whether it is focused and running, the window the
 * dispatcher had focused on the pane's display and the last focus request's result, how the dispatcher saw the app's
 * own window (input configuration and frame), and a starting window (splash) still on the display. Null fields were
 * not available on this Android version or could not be read ([diagnosed] false: the dispatcher's state was not read).
 */
data class TouchReport(
    val delivered: Boolean,
    /** From [PaneState.Interactive] to the forwarded touch-down, in this process (ms), -1 if unknown. */
    val msAfterInteractive: Long,
    val topComponent: String?,
    val topVisible: Boolean,
    val taskFocused: Boolean?,
    val taskRunning: Boolean?,
    val inputFocus: String?,
    val focusRequest: String?,
    val appWindow: String?,
    val startingWindow: String?,
    val diagnosed: Boolean,
) {
    /**
     * Why this touch may not have reached the intended app, or null when everything said it would. The first matching
     * reason: no target, a starting window still shown, the app's window not yet visible or touchable to input, input
     * focus elsewhere or not granted, the task not focused. Names packages only, never an activity (it is logged).
     */
    fun problem(intendedPackage: String): String? = when {
        !delivered -> "the input dispatcher found no window for it"
        startingWindow != null -> "a starting window was still on the display ($startingWindow)"
        appWindow != null && (appWindow.contains("NOT_VISIBLE") || appWindow.contains("NOT_TOUCHABLE")) ->
            "the app's window was not yet visible to input ($appWindow)"

        diagnosed && appWindow == null -> "the input dispatcher listed no window of $intendedPackage"
        diagnosed && inputFocus?.startsWith("$intendedPackage/") != true ->
            "input focus on the display was ${inputFocus?.let { "on a window of ${it.substringBefore('/')}" } ?: "on no window"} (request: ${focusRequest ?: "none"})"

        taskFocused == false -> "the app's task was not focused"
        else -> null
    }
}

/** Why input did not reach the hosted app ([PaneNotice.InputDeclined]). */
enum class DeclineReason {
    /** The caller's interaction gate said no at that moment (for example the car is moving). */
    INTERACTION_GATE,

    /** The pane is not interactive yet or any more (starting, no surface, failed). */
    NOT_INTERACTIVE,

    /** The intended app left the pane (covered by another screen, or gone); input waits until it is back. */
    APP_LEFT,

    /** The companion refused input into a denied surface on the pane's display (Settings, a permission dialog). */
    DENIED_SURFACE,

    /**
     * The pane's display was just resized (or a task moved onto it) and the app's window has not settled on the new
     * size yet ([PaneState.Settling]): the touch was declined, not held back and delivered late.
     */
    SETTLING,

    /** The input dispatcher found no window for the touch-down; the rest of that gesture was dropped. */
    NO_TARGET,

    /**
     * The pane's input queue was full, or the touch-down was already too old to be delivered on time (more than
     * [GestureRules.MAX_DOWN_LAG_MS]); the whole gesture was dropped.
     */
    BACKLOG,
}

/**
 * At most one [PaneNotice.InputDeclined] per pane id per [windowMs]; the declines in between are folded into the next
 * notice's `suppressed` count, or into a trailing notice from [flush] once the window has passed. Pure: the caller
 * passes the time (main thread in `WindowHost`).
 */
class DeclineLimiter(private val windowMs: Long = 1_000) {
    private class Pane(var lastEmitAt: Long) {
        var pending: PaneNotice.InputDeclined? = null
        var folded = 0
    }

    private val panes = HashMap<Int, Pane>()

    /** The notice to emit now for [n], or null when it is folded (then call [flush] at [flushDueAt]). */
    fun offer(n: PaneNotice.InputDeclined, nowMs: Long): PaneNotice.InputDeclined? {
        val p = panes[n.paneId]
        if (p == null || nowMs - p.lastEmitAt >= windowMs) {
            val folded = p?.folded ?: 0
            panes[n.paneId] = Pane(nowMs)
            return n.copy(suppressed = folded)
        }
        p.pending = n
        p.folded++
        return null
    }

    /** When the folded declines of [paneId] may be reported, or null when nothing is folded. */
    fun flushDueAt(paneId: Int): Long? = panes[paneId]?.takeIf { it.pending != null }?.let { it.lastEmitAt + windowMs }

    /** The latest folded decline of [paneId], carrying the others as `suppressed`, once its window has passed. */
    fun flush(paneId: Int, nowMs: Long): PaneNotice.InputDeclined? {
        val p = panes[paneId] ?: return null
        val pending = p.pending ?: return null
        if (nowMs - p.lastEmitAt < windowMs) return null
        val out = pending.copy(suppressed = p.folded - 1)
        panes[paneId] = Pane(nowMs)
        return out
    }
}
