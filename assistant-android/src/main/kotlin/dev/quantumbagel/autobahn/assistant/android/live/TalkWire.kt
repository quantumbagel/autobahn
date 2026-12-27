// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.live

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonObject

/**
 * One session with a Talk model, one event consumer. Wait for Ready. True means enqueued, not acknowledged. Always close.
 *
 * Turn-taking ([duplex] false): [begin] and [finish] enclose one turn of speech, and nothing is played in between.
 *
 * Duplex: [begin] and [finish] enclose an open microphone, and the provider finds the turns in it. Such a wire
 * - announces every user turn with [TalkEvent.InputStarted] and gives its words once, final, with [TalkEvent.FinalInput];
 * - names in [TalkEvent.Call.turn] the user turn a call came from, or null when it does not know, never a guess;
 * - names the reply in [TalkEvent.Pcm.response] and [TalkEvent.Output.response]; replies do not interleave, and each ends
 *   with [TalkEvent.TurnComplete] or [TalkEvent.Interrupted];
 * - goes on hearing, speaking and calling while a call is unanswered. Where the protocol would block on a call, the adapter
 *   acknowledges it to the provider at once, as received and not as done, and delivers [respond] as a later message;
 * - takes [respond], [progress] and [tell] at any time, also while the person or the model speaks.
 *
 * Turn and response names are opaque, at most 512 characters, and never used twice on one connection.
 */
internal interface TalkWire : AutoCloseable {
    val events: Flow<TalkEvent>

    /** Keeps the duplex contract above. A duplex conversation ends at once on a wire that does not. */
    val duplex: Boolean get() = false
    fun begin(): Boolean

    /** Signed little-endian mono PCM16 at 16 kHz, at most one second per call, between begin and finish. */
    fun audio(pcm16: ByteArray): Boolean
    fun finish(): Boolean
    fun respond(id: String, name: String, result: JsonObject): Boolean

    /** News about a call that is still running. False when this model takes none; the call then just goes on. */
    fun progress(id: String, name: String, result: JsonObject): Boolean = false

    /** Tells the model something as a turn of its own, outside any speech. What it calls because of that has no user turn. */
    fun tell(text: String): Boolean = false

    /**
     * Duplex: the person spoke over [response] or silenced it, and its sound was thrown away here. It can be complete at the
     * provider already. For providers that have to be told; one that hears the interruption itself has nothing to do. Not a
     * cancellation of any call, and the return value changes nothing.
     */
    fun interrupt(response: String): Boolean = true
    override fun close()
}

/** The endpoint or model cannot keep the duplex contract. Never answered by opening a turn-taking session instead. */
internal class DuplexUnavailable : IllegalStateException("Duplex Talk unavailable")

internal sealed interface TalkEvent {
    data object Ready : TalkEvent

    /** Signed little-endian mono PCM16 at 24 kHz, without a container header. */
    data class Pcm(val bytes: ByteArray, val response: String? = null) : TalkEvent {
        override fun equals(other: Any?): Boolean =
            other is Pcm && response == other.response && bytes.contentEquals(other.bytes)

        override fun hashCode(): Int = 31 * bytes.contentHashCode() + response.hashCode()
        override fun toString(): String = "Pcm(${bytes.size} bytes)"
    }

    /** Turn-taking: a piece of what the person said, not final and of no known turn. A duplex wire need not send it. */
    data class Input(val text: String) : TalkEvent

    /** Duplex: a new user turn began. No earlier turn can be acted on any more. */
    data class InputStarted(val turn: String) : TalkEvent

    /**
     * Duplex: all the words of [turn], from the recognizer and never from the model. Once per turn, after its
     * [InputStarted]; it may come after the [Call] made from it. Blank when nothing was recognized.
     */
    data class FinalInput(val turn: String, val text: String) : TalkEvent {
        override fun toString(): String = "FinalInput($turn, ${text.length} characters)"
    }

    data class Output(val text: String, val response: String? = null) : TalkEvent
    data object TurnComplete : TalkEvent
    data object Interrupted : TalkEvent
    data class Call(val id: String, val name: String, val args: JsonObject, val turn: String? = null) : TalkEvent

    /** The provider takes no answer to these calls any more. In a duplex conversation work already begun goes on. */
    data class Cancel(val ids: Set<String>) : TalkEvent

    /** A new connection made with [handle] carries on this conversation. */
    data class Resumable(val handle: String) : TalkEvent {
        override fun toString(): String = "Resumable"
    }

    /** The provider will end this connection soon. */
    data object GoAway : TalkEvent

    /** The provider answered and would not start the session: a wrong key or model, or a handle it no longer knows. */
    data object Refused : TalkEvent

    /** The connection could not be made, or ended. */
    data object Failed : TalkEvent
}
