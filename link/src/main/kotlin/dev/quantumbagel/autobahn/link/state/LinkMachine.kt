// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.link.state

/** Inputs to the link reducer. App-level events come from Android; session events come from `CarSession`. */
sealed interface LinkEvent {
    /** Something suggests a car is connected; start waiting for Android to offer the accessory. */
    data object CarExpected : LinkEvent

    /** Android offered the accessory. [permitted] is true when the app already holds permission for it. */
    data class AccessoryAttached(val permitted: Boolean) : LinkEvent

    data object AccessoryWaitTimedOut : LinkEvent

    data class PermissionResult(val granted: Boolean) : LinkEvent

    data class AccessoryOpened(val ok: Boolean) : LinkEvent

    data class StageReached(val stage: SessionStage) : LinkEvent

    data class VideoFocus(val focused: Boolean) : LinkEvent

    data class Hint(val hint: Diagnosis?) : LinkEvent

    data class SessionEnded(val diagnosis: Diagnosis) : LinkEvent

    data object ReconnectDue : LinkEvent

    /** The session after a reconnect has held long enough: a later drop is a new one with its own attempts. */
    data object Settled : LinkEvent

    data object StopPressed : LinkEvent

    data object StopTimedOut : LinkEvent

    /** Android reported the accessory gone, or the owner closed the link. A stream that ends is a [SessionEnded]. */
    data object Detached : LinkEvent
}

/** What the executor must do after a step. The reducer itself does nothing. */
sealed interface LinkEffect {
    data object StartAccessoryTimer : LinkEffect
    data object RequestPermission : LinkEffect
    data object OpenAccessory : LinkEffect
    data object StartSession : LinkEffect

    /** Ask the session to say goodbye and stop, with a timeout that produces [LinkEvent.StopTimedOut]. */
    data object StopSession : LinkEffect
    data class ScheduleReconnect(val attempt: Int, val delayMillis: Long) : LinkEffect

    /** Close the session, the transport and the accessory; release the microphone. Always paired with an end. */
    data object CloseAll : LinkEffect
}

data class LinkStep(val state: LinkState, val effects: List<LinkEffect> = emptyList())

/**
 * Bounded automatic reconnect after a connection that was up **dropped**: for the listed outcomes and, with
 * [whenStreamEnds], when the stream ended without a goodbye. At most [maxAttempts] full attempts, waiting
 * [backoffMillis] before each (the last value repeats); an attempt that fails counts, whatever stopped it. Never after a
 * stop, a reported detach, the car's goodbye, a refusal or a missing identity, and never for a first connection that did
 * not come up (the person sees why at once).
 */
data class ReconnectPolicy(
    val maxAttempts: Int = 3,
    val backoffMillis: List<Long> = listOf(1_000, 3_000, 6_000),
    val retryOn: Set<DiagnosisCode> = setOf(
        DiagnosisCode.TRANSPORT_FAILURE, DiagnosisCode.HEAD_UNIT_SILENT, DiagnosisCode.FRAMES_NOT_ACKNOWLEDGED,
        DiagnosisCode.PROTOCOL_ERROR,
    ),
    val whenStreamEnds: Boolean = true,
) {
    init {
        require(maxAttempts >= 0) { "maxAttempts must not be negative" }
        require(backoffMillis.isNotEmpty() || maxAttempts == 0) { "backoff needed when retrying" }
        require(DiagnosisCode.DETACHED !in retryOn && DiagnosisCode.STOPPED_BY_USER !in retryOn) { "detach and stop are never retried" }
    }

    internal fun retries(d: Diagnosis): Boolean =
        d.code in retryOn || (whenStreamEnds && d.code == DiagnosisCode.DETACHED)

    fun delayFor(attempt: Int): Long = backoffMillis[minOf(attempt - 1, backoffMillis.size - 1)]

    companion object {
        val NONE: ReconnectPolicy =
            ReconnectPolicy(maxAttempts = 0, backoffMillis = emptyList(), retryOn = emptySet(), whenStreamEnds = false)

        /** Outcomes no further attempt can change. */
        internal val FINAL: Set<DiagnosisCode> = setOf(
            DiagnosisCode.STOPPED_BY_USER, DiagnosisCode.HEAD_UNIT_ENDED, DiagnosisCode.IDENTITY_REJECTED,
            DiagnosisCode.NO_IDENTITY, DiagnosisCode.PERMISSION_DENIED, DiagnosisCode.VERSION_MISMATCH,
        )
        val DEFAULT: ReconnectPolicy = ReconnectPolicy()
    }
}

/**
 * The pure link reducer. Rules: a detach wins from every live state; every end is paired with [LinkEffect.CloseAll];
 * events after [LinkState.Ended] are ignored except a new attach; a repeated attach while live is ignored.
 */
class LinkMachine(private val policy: ReconnectPolicy = ReconnectPolicy.DEFAULT) {
    fun next(state: LinkState, event: LinkEvent): LinkStep {
        if (event is LinkEvent.Detached) {
            return if (state.isLive) end(Diagnosis(DiagnosisCode.DETACHED, stageOf(state)), state) else LinkStep(state)
        }
        return when (state) {
            LinkState.Idle, is LinkState.Ended -> when (event) {
                LinkEvent.CarExpected -> LinkStep(LinkState.WaitingForAccessory, listOf(LinkEffect.StartAccessoryTimer))
                is LinkEvent.AccessoryAttached -> attached(event)
                else -> LinkStep(state)
            }

            LinkState.WaitingForAccessory -> when (event) {
                is LinkEvent.AccessoryAttached -> attached(event)
                LinkEvent.AccessoryWaitTimedOut -> end(Diagnosis(DiagnosisCode.ACCESSORY_NOT_OFFERED), state)
                LinkEvent.StopPressed -> end(Diagnosis(DiagnosisCode.STOPPED_BY_USER), state)
                else -> LinkStep(state)
            }

            LinkState.WaitingForPermission -> when (event) {
                is LinkEvent.PermissionResult ->
                    if (event.granted) LinkStep(LinkState.Opening(), listOf(LinkEffect.OpenAccessory))
                    else end(Diagnosis(DiagnosisCode.PERMISSION_DENIED), state)

                LinkEvent.StopPressed -> end(Diagnosis(DiagnosisCode.STOPPED_BY_USER), state)
                else -> LinkStep(state)
            }

            is LinkState.Opening -> when (event) {
                is LinkEvent.AccessoryOpened ->
                    if (event.ok) LinkStep(
                        LinkState.Connecting(SessionStage.AWAITING_VERSION, state.attempt, state.after),
                        listOf(LinkEffect.StartSession)
                    )
                    else sessionEnded(
                        Diagnosis(
                            DiagnosisCode.ACCESSORY_NOT_OFFERED,
                            detail = "Android would not open the accessory",
                            cause = Cause(Cause.What.NOT_OPENED),
                        ), state.attempt, state.after, state
                    )

                LinkEvent.StopPressed -> end(Diagnosis(DiagnosisCode.STOPPED_BY_USER), state)
                else -> LinkStep(state)
            }

            is LinkState.Connecting -> when (event) {
                is LinkEvent.StageReached -> LinkStep(
                    if (event.stage == SessionStage.STREAMING) LinkState.Streaming(false, attempt = state.attempt)
                    else if (event.stage.ordinal > state.stage.ordinal) state.copy(stage = event.stage) else state,
                )

                is LinkEvent.SessionEnded -> sessionEnded(event.diagnosis, state.attempt, state.after, state)
                LinkEvent.StopPressed -> LinkStep(LinkState.Stopping(stage = stageOf(state)), listOf(LinkEffect.StopSession))
                else -> LinkStep(state)
            }

            is LinkState.Streaming -> when (event) {
                is LinkEvent.VideoFocus -> LinkStep(state.copy(videoFocused = event.focused))
                is LinkEvent.Hint -> LinkStep(state.copy(hint = event.hint))
                is LinkEvent.SessionEnded -> sessionEnded(event.diagnosis, state.attempt, null, state)
                LinkEvent.Settled -> LinkStep(state.copy(attempt = 0))
                LinkEvent.StopPressed -> LinkStep(LinkState.Stopping(state.hint, stageOf(state)), listOf(LinkEffect.StopSession))
                else -> LinkStep(state)
            }

            is LinkState.Reconnecting -> when (event) {
                LinkEvent.ReconnectDue -> reopen(state)
                // The car came back by itself: no reason to wait any longer.
                is LinkEvent.AccessoryAttached -> if (event.permitted) reopen(state) else LinkStep(state)
                LinkEvent.StopPressed -> end(Diagnosis(DiagnosisCode.STOPPED_BY_USER, stageOf(state)), state)
                else -> LinkStep(state)
            }

            is LinkState.Stopping -> when (event) {
                is LinkEvent.SessionEnded, LinkEvent.StopTimedOut -> end(
                    Diagnosis(
                        DiagnosisCode.STOPPED_BY_USER, stageOf(state),
                        detail = (event as? LinkEvent.SessionEnded)?.diagnosis?.toString(),
                        cause = (event as? LinkEvent.SessionEnded)?.diagnosis?.cause,
                    ), state
                )

                else -> LinkStep(state)
            }
        }
    }

    private fun attached(event: LinkEvent.AccessoryAttached): LinkStep =
        if (event.permitted) LinkStep(LinkState.Opening(), listOf(LinkEffect.OpenAccessory))
        else LinkStep(LinkState.WaitingForPermission, listOf(LinkEffect.RequestPermission))

    private fun reopen(state: LinkState.Reconnecting): LinkStep =
        LinkStep(LinkState.Opening(state.attempt, state.after), listOf(LinkEffect.OpenAccessory))

    /** [after]: the drop the running attempt was for; null when [d] is itself the drop of a connection that was up. */
    private fun sessionEnded(d: Diagnosis, attempt: Int, after: Diagnosis?, state: LinkState): LinkStep {
        val wasUp = state is LinkState.Streaming || (state as? LinkState.Connecting)?.stage == SessionStage.DISPLAY
        val again = if (attempt == 0 || after == null) wasUp && policy.retries(d) else d.code !in ReconnectPolicy.FINAL
        if (!again) return end(d, state)
        val drop = after ?: d
        if (attempt >= policy.maxAttempts) {
            // What happened to the connection, not how the last attempt to bring it back failed.
            val last = if (after == null) drop else drop.copy(detail = listOfNotNull(drop.detail, "last attempt: $d").joinToString("; "))
            return end(last, state, attempt, latest = d)
        }
        val next = attempt + 1
        val delay = policy.delayFor(next)
        return LinkStep(
            LinkState.Reconnecting(next, delay, drop, latest = d),
            listOf(LinkEffect.CloseAll, LinkEffect.ScheduleReconnect(next, delay))
        )
    }

    private fun end(d: Diagnosis, from: LinkState, attempts: Int = 0, latest: Diagnosis = d): LinkStep {
        val hint = (from as? LinkState.Streaming)?.hint ?: (from as? LinkState.Stopping)?.hint
        return LinkStep(LinkState.Ended(d, hint, attempts, latest), listOf(LinkEffect.CloseAll))
    }

    /** How far the connection had come. A reconnect that was broken off says nothing about the connection it was for. */
    private fun stageOf(state: LinkState): SessionStage? = when (state) {
        is LinkState.Connecting -> state.stage.takeIf { state.attempt == 0 }
        is LinkState.Streaming -> SessionStage.STREAMING
        is LinkState.Reconnecting -> state.after.stage.takeIf { state.attempt == 1 }
        is LinkState.Stopping -> state.stage
        else -> null
    }
}
