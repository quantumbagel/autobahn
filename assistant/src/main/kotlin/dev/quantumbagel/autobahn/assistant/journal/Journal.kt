// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.journal

/** What a line of a recording is about, in the order a turn comes to them. */
enum class Noted {
    /** The first line of every file: the app, the phone, the settings, and what is allowed or missing. */
    START,

    /** The settings, once one changed. */
    SETTINGS,

    /** The person used a control of Talk, or a car's link came or went. */
    PRESSED,

    /** The microphone's state, and by what way it hears. */
    MIC,

    /** One utterance: the words as they came, and what they were taken for. */
    HEARD,

    /** A request that was sent before the words were final: whether its answer was used, or why not. */
    EARLY,

    /** A turn starts with these words. */
    YOU,

    /** Who takes the turn on: a workflow, the phone by itself, or the model. */
    TAKEN,

    /** A group of tools joined the conversation, and why. */
    TOOLS,

    /** What the model was sent, and what came back. */
    REQUEST, ANSWER,

    /** One tool call, what the gate said of it, and how it ended. */
    CALL, GATE, RESULT,

    /** A question to the person, and their answer. */
    ASKS, ANSWERED,

    /** An app's screen as it was read, something that was done in the app, and why a run in it ended. */
    SCREEN, TOUCH, RUN_ENDED,

    /** The windows before and after a change. */
    DESK,

    /** What is said aloud or only shown, how far it was heard, and what cut it off. */
    SPEAKS, SAID, CUT,

    /** The end of a turn. */
    TURN,

    /** Nobody asked for it just now: an announcement, a timer, an automation. */
    BY_ITSELF,

    /** Something that should be rare: a late result, a call that wasn't readable, a bound that was reached. */
    ODD,
    ERROR,

    /** The conversation was ended. What comes next is another one. */
    FORGOTTEN,
}

/** One thing that happened. [fields] hold plain values, JSON, and what [JournalLines] knows how to write. Nothing in it changes later. */
class Entry(
    val what: Noted,
    val atMs: Long,
    /** Milliseconds that never go back. */
    val upMs: Long,
    val conversation: String,
    val turn: Long?,
    val request: Long?,
    val call: String?,
    val fields: Map<String, Any?>,
)

/** Where entries go. It returns at once, whatever becomes of them, and never throws. */
fun interface JournalSink {
    fun put(entry: Entry)
}

/**
 * What happens in the assistant, step by step, for whoever tests it: the one place that the session, its tools, the gate, the
 * microphone and app control tell. It is off until somebody gives it a sink ([to]), and costs one look at a field then.
 *
 * It carries private words, so nothing may be written of it that did not go through [JournalLines], which takes out what must
 * never be kept. Any thread.
 */
class Journal(
    private val wall: () -> Long = System::currentTimeMillis,
    private val up: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    @Volatile
    private var sink: JournalSink? = null

    /** The conversation that is going on. */
    @Volatile
    var conversation: String = "none"

    val on: Boolean get() = sink != null

    /** Null turns it off. */
    fun to(sink: JournalSink?) {
        this.sink = sink
    }

    /** [fields] is only called while somebody listens. Whatever goes wrong in it stays here: no turn may break over a note about it. */
    inline fun note(what: Noted, turn: Long? = null, request: Long? = null, call: String? = null, fields: () -> Map<String, Any?> = { emptyMap() }) {
        if (!on) return
        put(
            what, turn, request, call,
            try {
                fields()
            } catch (e: Exception) {
                mapOf("not_noted" to e.javaClass.simpleName)
            },
        )
    }

    /** Something threw, here and now. */
    fun failed(where: String, e: Throwable, turn: Long? = null, call: String? = null) =
        note(Noted.ERROR, turn, call = call) { mapOf("where" to where, "stack" to e.stackTraceToString()) }

    @PublishedApi
    internal fun put(what: Noted, turn: Long?, request: Long?, call: String?, fields: Map<String, Any?>) {
        sink?.put(Entry(what, wall(), up(), conversation, turn, request, call, fields))
    }
}
