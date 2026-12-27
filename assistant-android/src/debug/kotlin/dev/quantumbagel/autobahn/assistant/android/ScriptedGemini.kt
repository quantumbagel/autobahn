// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android

import dev.quantumbagel.autobahn.assistant.android.live.TalkEvent
import dev.quantumbagel.autobahn.assistant.android.live.TalkWire
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.serialization.json.JsonObject

/**
 * **Debug builds only.** Gemini Live as a test of the app around this library plays it: what it heard, which declared tool
 * it calls, and everything it was sent. No socket, key or network is behind it.
 */
class ScriptedGemini {
    private val incoming = ArrayList<Channel<TalkEvent>>()
    val connections: Int get() = incoming.size

    /** What it was sent besides sound, in order: answers to calls by their id, news about running ones, and words. */
    val sent: ArrayList<Pair<String, String>> = ArrayList()

    fun runtime(platform: AssistantPlatform, scope: CoroutineScope, deps: AssistantDeps): AssistantRuntime =
        AssistantRuntime(platform, scope, deps) { _, _, _, _, _, _ ->
            Wire(Channel<TalkEvent>(Channel.UNLIMITED).also { incoming += it })
        }

    fun ready() = send(TalkEvent.Ready)

    /** The transcript of what was just said. */
    fun heard(text: String) = send(TalkEvent.Input(text))

    fun calls(id: String, tool: String, args: JsonObject = JsonObject(emptyMap())) = send(TalkEvent.Call(id, tool, args))

    private fun send(event: TalkEvent) = check(incoming.last().trySend(event).isSuccess)

    private inner class Wire(from: Channel<TalkEvent>) : TalkWire {
        override val events = from.receiveAsFlow()
        override fun begin() = true
        override fun audio(pcm16: ByteArray) = true
        override fun finish() = true
        override fun respond(id: String, name: String, result: JsonObject) = sent.add(id to result.toString())
        override fun progress(id: String, name: String, result: JsonObject) = sent.add("$id..." to result.toString())
        override fun tell(text: String) = sent.add("" to text)
        override fun close() = Unit
    }
}
