// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.pane

import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.screen.ComponentRef
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.Presentation

/**
 * The life of one pane on screen.
 *
 * - [REQUESTED]: the host was asked to show the content; nothing yet.
 * - [ATTACHED]: the host has a surface/window for this generation, no frame yet.
 * - [VISIBLE]: a real frame was observed, but the content's identity is not yet verified.
 * - [INTERACTIVE]: a frame was observed **and** the intended content was verified; only now may input be directed to
 *   the pane or success be reported.
 * - [SUSPENDED]: released to save memory; a new request (new generation) brings it back.
 * - [FAILED]: the attempt failed, the wrong content appeared, or the app kept leaving; Retry is a new request.
 * - [CLOSED]: the pane left the screen.
 */
enum class PaneState { REQUESTED, ATTACHED, VISIBLE, INTERACTIVE, SUSPENDED, FAILED, CLOSED }

/** One attach attempt. Every host callback carries the generation it belongs to. */
@JvmInline
value class Generation(val value: Long)

/**
 * What the host observed in a pane, to compare with what was asked for. A shortcut or mirror has its own identity,
 * so a host cannot pass one off as an app running in the pane.
 */
sealed interface ContentIdentity {
    data class OwnTile(val tileId: String) : ContentIdentity

    data class Widget(val provider: ComponentRef) : ContentIdentity

    /** The app itself, running in the pane or in Android's split screen. */
    data class RunningApp(val packageName: String) : ContentIdentity

    data class Mirror(val packageName: String) : ContentIdentity

    data class Shortcut(val packageName: String) : ContentIdentity

    data object Empty : ContentIdentity

    companion object {
        /** The identity a host must observe for [content]. */
        fun expectedFor(content: PaneContent): ContentIdentity = when (content) {
            is PaneContent.Tile -> OwnTile(content.tileId)
            is PaneContent.Widget -> Widget(content.provider)
            is PaneContent.App -> when (content.mode) {
                HostingMode.EMBEDDED, HostingMode.SYSTEM_SPLIT -> RunningApp(content.packageName)
                HostingMode.MIRROR -> Mirror(content.packageName)
                HostingMode.SHORTCUT -> Shortcut(content.packageName)
            }

            PaneContent.Empty -> Empty
        }
    }
}

/** The answer to a host callback. */
sealed interface CallbackResult {
    data class Applied(val state: PaneState) : CallbackResult

    /** From a replaced, suspended, failed or closed generation, or for an unknown pane: dropped and counted. */
    data class Ignored(val why: String) : CallbackResult
}

/** Whether input may go to a pane now. */
sealed interface InputPermit {
    data class Granted(val pane: PaneId, val generation: Generation) : InputPermit

    data class Denied(val reason: String) : InputPermit
}

/** What became of a pane, for the edit pipeline's observed outcome. */
sealed interface PaneObservation {
    data object Appeared : PaneObservation

    data class Failed(val reason: String) : PaneObservation
}

/** What the host should do when an app leaves its pane by itself. */
enum class LeaveVerdict { RELAUNCH, STOPPED, IGNORED }

/** A read-only view of one pane's runtime state. */
data class PaneStatus(
    val pane: PaneId,
    val state: PaneState,
    val generation: Generation,
    val expected: PaneContent,
    val reason: String?,
    val identityVerified: Boolean,
    val frameSeen: Boolean,
) {
    /** What the user is really looking at; a shortcut or mirror is never an independent app. */
    val presentation: Presentation get() = expected.presentation
}

/**
 * Runtime state of every pane, keyed by [PaneId]: generations, the frame-and-identity gate on input, keyboard focus
 * (at most one pane), full screen, and memory-pressure suspension. Not thread-safe: call it from one thread (the
 * renderer's), as hosts post their callbacks there.
 *
 * The rules it keeps: input and success only after a real frame on the
 * current surface; replies from an old session or generation are dropped; an app leaving by itself
 * [leavesBeforeStop] times within [leaveWindowMillis] is stopped until the user retries.
 */
class PaneRuntime(
    private val clock: Clock,
    private val leavesBeforeStop: Int = 3,
    private val leaveWindowMillis: Long = 5 * 60_000L,
) {
    private class Record(
        val generation: Generation,
        val expected: PaneContent,
        var state: PaneState,
        var attached: Boolean = false,
        var frameSeen: Boolean = false,
        var identityVerified: Boolean = false,
        var reason: String? = null,
        var lastInteractiveAt: Long = Long.MIN_VALUE,
        val leaves: MutableList<Long> = mutableListOf(),
    )

    private val panes = LinkedHashMap<PaneId, Record>()
    private var nextGeneration = 1L

    /** Callbacks dropped because they belonged to a generation that is no longer current. */
    var ignoredCallbacks: Int = 0
        private set

    var focused: PaneId? = null
        private set

    var fullscreen: PaneId? = null
        private set

    fun status(pane: PaneId): PaneStatus? = panes[pane]?.let {
        PaneStatus(pane, it.state, it.generation, it.expected, it.reason, it.identityVerified, it.frameSeen)
    }

    /** Starts a new attach attempt for [pane] showing [content]; any earlier generation becomes stale. */
    fun request(pane: PaneId, content: PaneContent): Generation {
        val previousLeaves = panes[pane]?.takeIf { it.expected == content }?.leaves.orEmpty()
        val gen = Generation(nextGeneration++)
        panes[pane] = Record(gen, content, PaneState.REQUESTED).also { it.leaves += previousLeaves }
        if (focused == pane) focused = null
        return gen
    }

    fun attached(pane: PaneId, generation: Generation): CallbackResult = live(pane, generation) { r ->
        r.attached = true
        advance(r)
    }

    fun frameObserved(pane: PaneId, generation: Generation): CallbackResult = live(pane, generation) { r ->
        r.attached = true
        r.frameSeen = true
        advance(r)
    }

    /** The host's report of what is really in the pane. A mismatch fails the attempt. */
    fun identityObserved(pane: PaneId, generation: Generation, observed: ContentIdentity): CallbackResult =
        live(pane, generation) { r ->
            val expected = ContentIdentity.expectedFor(r.expected)
            if (observed == expected) {
                r.identityVerified = true
                advance(r)
            } else {
                fail(pane, r, "This window shows ${describe(observed)} instead of ${describe(expected)}.")
            }
        }

    fun failed(pane: PaneId, generation: Generation, reason: String): CallbackResult = live(pane, generation) { r ->
        fail(pane, r, reason)
    }

    /**
     * The app left its pane by itself (crashed or closed; not Back, not a release). The host relaunches it unless it
     * has left [leavesBeforeStop] times within [leaveWindowMillis], in which case it stays failed until a retry.
     */
    fun appLeft(pane: PaneId, generation: Generation): LeaveVerdict {
        val r = panes[pane]
        if (r == null || r.generation != generation || r.state in RETIRED) {
            ignoredCallbacks++
            return LeaveVerdict.IGNORED
        }
        val now = clock.nowMillis()
        r.leaves.removeAll { now - it >= leaveWindowMillis }
        r.leaves += now
        return if (r.leaves.size >= leavesBeforeStop) {
            fail(
                pane,
                r,
                "The app closed ${r.leaves.size} times in ${leaveWindowMillis / 60_000} minutes, so it wasn't reopened."
            )
            LeaveVerdict.STOPPED
        } else {
            r.frameSeen = false
            r.identityVerified = false
            r.state = if (r.attached) PaneState.ATTACHED else PaneState.REQUESTED
            if (focused == pane) focused = null
            LeaveVerdict.RELAUNCH
        }
    }

    fun close(pane: PaneId) {
        val r = panes[pane] ?: return
        r.state = PaneState.CLOSED
        if (focused == pane) focused = null
        if (fullscreen == pane) fullscreen = null
    }

    /** Input may go to [pane] only while it is interactive in its current generation. */
    fun inputPermit(pane: PaneId): InputPermit {
        val r = panes[pane] ?: return InputPermit.Denied("That window isn't open.")
        return when {
            r.state == PaneState.INTERACTIVE -> InputPermit.Granted(pane, r.generation)
            !r.frameSeen && r.state in LIVE -> InputPermit.Denied("That window hasn't shown anything yet.")
            !r.identityVerified && r.state in LIVE -> InputPermit.Denied("That window's app hasn't been checked yet.")
            else -> InputPermit.Denied("That window is ${r.state.name.lowercase()}.")
        }
    }

    /** Records input delivered under [permit]; false if the permit's generation is no longer current. */
    fun inputDelivered(permit: InputPermit.Granted): Boolean {
        val r = panes[permit.pane]
        if (r == null || r.generation != permit.generation || r.state != PaneState.INTERACTIVE) {
            ignoredCallbacks++
            return false
        }
        r.lastInteractiveAt = clock.nowMillis()
        return true
    }

    /** Moves keyboard focus to [pane]; only an interactive pane can hold it. */
    fun focus(pane: PaneId): Boolean {
        if (panes[pane]?.state != PaneState.INTERACTIVE) return false
        focused = pane
        panes.getValue(pane).lastInteractiveAt = clock.nowMillis()
        return true
    }

    fun clearFocus() {
        focused = null
    }

    /** Shows [pane] alone; it also takes focus when it can. */
    fun enterFullscreen(pane: PaneId): Boolean {
        val r = panes[pane] ?: return false
        if (r.state == PaneState.CLOSED) return false
        fullscreen = pane
        if (r.state == PaneState.INTERACTIVE) focus(pane)
        return true
    }

    /** Back to the arrangement; focus stays where it was. */
    fun exitFullscreen() {
        fullscreen = null
    }

    /**
     * Suspends up to [count] live panes to free memory and returns them, in order: panes hidden behind a full-screen
     * pane first, then the least recently interactive. The focused pane and the full-screen pane are never suspended.
     */
    fun onMemoryPressure(count: Int): List<PaneId> {
        val candidates = panes.entries
            .filter { (id, r) -> r.state in LIVE && id != focused && id != fullscreen }
            .sortedWith(
                compareBy<Map.Entry<PaneId, Record>> { (id, _) -> if (fullscreen != null && id != fullscreen) 0 else 1 }
                    .thenBy { it.value.lastInteractiveAt }
                    .thenBy { it.key.value },
            )
            .take(maxOf(0, count))
        candidates.forEach { (_, r) ->
            r.state = PaneState.SUSPENDED
            r.reason = "Suspended to free memory."
        }
        return candidates.map { it.key }
    }

    /** What became of [pane] so far: appeared, failed, or null while still pending. */
    fun observation(pane: PaneId): PaneObservation? {
        val r = panes[pane] ?: return null
        return when (r.state) {
            PaneState.INTERACTIVE -> PaneObservation.Appeared
            PaneState.FAILED -> PaneObservation.Failed(r.reason ?: "The window stopped working.")
            else -> null
        }
    }

    private inline fun live(pane: PaneId, generation: Generation, action: (Record) -> Unit): CallbackResult {
        val r = panes[pane]
        val why = when {
            r == null -> "unknown pane $pane"
            r.generation != generation -> "generation ${generation.value} of $pane was replaced by ${r.generation.value}"
            r.state in RETIRED -> "generation ${generation.value} of $pane is ${r.state.name.lowercase()}"
            else -> null
        }
        if (why != null) {
            ignoredCallbacks++
            return CallbackResult.Ignored(why)
        }
        action(r!!)
        return CallbackResult.Applied(r.state)
    }

    private fun advance(r: Record) {
        val wasInteractive = r.state == PaneState.INTERACTIVE
        r.state = when {
            r.frameSeen && r.identityVerified -> PaneState.INTERACTIVE
            r.frameSeen -> PaneState.VISIBLE
            r.attached -> PaneState.ATTACHED
            else -> PaneState.REQUESTED
        }
        if (r.state == PaneState.INTERACTIVE && !wasInteractive) r.lastInteractiveAt = clock.nowMillis()
    }

    private fun fail(pane: PaneId, r: Record, reason: String) {
        r.state = PaneState.FAILED
        r.reason = reason
        if (focused == pane) focused = null
    }

    private fun describe(identity: ContentIdentity): String = when (identity) {
        is ContentIdentity.OwnTile -> "the ${identity.tileId} tile"
        is ContentIdentity.Widget -> "a widget from ${identity.provider.packageName}"
        is ContentIdentity.RunningApp -> identity.packageName
        is ContentIdentity.Mirror -> "a mirror of ${identity.packageName}"
        is ContentIdentity.Shortcut -> "a shortcut to ${identity.packageName}"
        ContentIdentity.Empty -> "nothing"
    }

    private companion object {
        val LIVE: Set<PaneState> =
            setOf(PaneState.REQUESTED, PaneState.ATTACHED, PaneState.VISIBLE, PaneState.INTERACTIVE)
        val RETIRED: Set<PaneState> = setOf(PaneState.SUSPENDED, PaneState.FAILED, PaneState.CLOSED)
    }
}
