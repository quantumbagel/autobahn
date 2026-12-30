// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.live

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonObject

/**
 * One session with a Talk model, one event consumer. Wait for Ready. True means enqueued, not acknowledged. Always close.
 * [begin] and [finish] enclose one turn of speech, and nothing is played in between.
 */
internal interface TalkWire : AutoCloseable {
    val events: Flow<TalkEvent>
    fun begin(): Boolean

    /** Signed little-endian mono PCM16 at 16 kHz, at most one second per call, between begin and finish. */
    fun audio(pcm16: ByteArray): Boolean
    fun finish(): Boolean
    fun respond(id: String, name: String, result: JsonObject): Boolean

    /** News about a call that is still running. False when this model takes none; the call then just goes on. */
    fun progress(id: String, name: String, result: JsonObject): Boolean = false

    /** Tells the model something as a turn of its own, outside any speech. */
    fun tell(text: String): Boolean = false
    override fun close()
}

internal sealed interface TalkEvent {
    data object Ready : TalkEvent

    /** Signed little-endian mono PCM16 at 24 kHz, without a container header. */
    data class Pcm(val bytes: ByteArray) : TalkEvent {
        override fun equals(other: Any?): Boolean = other is Pcm && bytes.contentEquals(other.bytes)
        override fun hashCode(): Int = bytes.contentHashCode()
        override fun toString(): String = "Pcm(${bytes.size} bytes)"
    }

    /** A piece of what the person said, not final and of no known turn. */
    data class Input(val text: String) : TalkEvent
    data class Output(val text: String) : TalkEvent
    data object TurnComplete : TalkEvent
    data object Interrupted : TalkEvent
    data class Call(val id: String, val name: String, val args: JsonObject) : TalkEvent

    /** The provider takes no answer to these calls any more. */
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
