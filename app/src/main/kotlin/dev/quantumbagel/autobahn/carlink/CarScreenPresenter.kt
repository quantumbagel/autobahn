// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.carlink

import dev.quantumbagel.autobahn.car.service.Phase
import dev.quantumbagel.autobahn.car.service.ProjectionState
import dev.quantumbagel.autobahn.link.state.LinkState

/**
 * The diagnosis line: a stable code (`L05`), a short title when `:car` gives one, its sentence and what to do. The
 * Car page shows the sentence (or, after the title, how far it came: [worked]) and the actions in its status, and the code only among a car's technical details.
 */
data class DiagnosisLine(val code: String, val title: String?, val sentence: String, val actions: List<String>, val worked: String? = null)

/** The one headline of the Car page's status: one state for one fact. */
enum class CarHeadline {
    NOT_CONNECTED, LOOKING, ALLOW_ACCESS, CONNECTING, WAITING_FOR_CAR_SCREEN, CONNECTED, RECONNECTING, DISCONNECTING,
    DISCONNECTED,
}

/** The one action the Car page offers for the state: look for a car, or end the session that runs. */
enum class CarAction { FIND, DISCONNECT }

/**
 * The status block of the Car page: [headline], the [reason] when something explains the state (why the last session
 * ended, Android's refusal, the live L11 hint), what to do about it ([fixes]), and the one [action]. Null [reason]: the
 * page says the headline's own sentence.
 */
data class CarStatusView(
    val headline: CarHeadline,
    val reason: String?,
    val fixes: List<String>,
    val action: CarAction,
    /** The connection dropped a short while ago and is back. */
    val reconnected: Boolean = false,
)

/** Turns `:car`'s state into what the Car screen page shows. Pure. */
object CarScreenPresenter {
    /**
     * The status block. The action follows the link alone, as the two buttons it replaces did: Disconnect while a
     * session is live, Connect via USB otherwise. A reason is shown only when it says something the headline does not:
     * after a session (or a start Android refused), or the live hint while projecting.
     */
    fun status(state: ProjectionState): CarStatusView {
        val headline = when (state.phase) {
            Phase.IDLE -> CarHeadline.NOT_CONNECTED
            Phase.WAITING_FOR_CAR -> CarHeadline.LOOKING
            Phase.ASKING_PERMISSION -> CarHeadline.ALLOW_ACCESS
            Phase.OPENING, Phase.CONNECTING -> CarHeadline.CONNECTING
            Phase.WAITING_FOR_CAR_SCREEN -> CarHeadline.WAITING_FOR_CAR_SCREEN
            Phase.PROJECTING -> CarHeadline.CONNECTED
            Phase.RECONNECTING -> CarHeadline.RECONNECTING
            Phase.STOPPING -> CarHeadline.DISCONNECTING
            Phase.ENDED -> CarHeadline.DISCONNECTED
        }
        val live = state.link.isLive
        val d = diagnosis(state)
        val explains = d != null && when {
            !live -> state.phase == Phase.IDLE || state.phase == Phase.ENDED
            else -> state.phase == Phase.PROJECTING
        }
        return CarStatusView(
            headline = headline,
            reason = d?.sentence.takeIf { explains },
            fixes = d?.actions?.takeIf { explains } ?: emptyList(),
            action = if (live) CarAction.DISCONNECT else CarAction.FIND,
            reconnected = state.phase == Phase.PROJECTING && (state.link as? LinkState.Streaming)?.let { it.attempt > 0 } == true,
        )
    }

    /**
     * Why the last session ended (with `:car`'s code, title, sentence and actions), or the live hint (L11 when the
     * picture is up but no touches came back). Null while nothing needs explaining.
     */
    fun diagnosis(state: ProjectionState): DiagnosisLine? {
        state.explanation?.let { return DiagnosisLine(it.code, it.title, it.sentence, it.actions, it.worked) }
        val hint = when (val l = state.link) {
            is LinkState.Streaming -> l.hint
            is LinkState.Stopping -> l.hint
            is LinkState.Reconnecting -> l.after
            is LinkState.Ended -> l.diagnosis
            else -> null
        } ?: return null
        return DiagnosisLine(hint.code.code, null, hint.sentence, emptyList())
    }
}
