// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.gate

import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind

/** When the person is asked before a step. */
enum class Asking {
    EVERY_TIME,

    /** The first time in a task. That yes covers the steps of the same kinds in the same app until the task ends. */
    ONCE_PER_TASK,
    NEVER,
}

/**
 * What a person can choose about, in the order they see it. [undo]: what one leaves behind can be taken back afterwards, all
 * of it. A kind that is in none of these is always asked about: [ConsequenceKind.SPEND_MONEY], and a new one until somebody
 * puts it here.
 */
enum class AskingTopic(vararg kinds: ConsequenceKind, val undo: Boolean = false) {
    MESSAGES(ConsequenceKind.SEND_MESSAGE),
    CALLS(ConsequenceKind.PLACE_CALL),

    /** No undo reaches a route that was handed to a map app, nor the one it ended. */
    ROUTES(ConsequenceKind.START_NAVIGATION),
    PLAYBACK(ConsequenceKind.START_PLAYBACK_UNASKED, undo = true),

    /** What a search service has been sent stays with it. */
    SEARCHES(ConsequenceKind.SEARCH_FOR_READ_WORDS),

    /** The permission can be taken back, but not what the provider has read on the app's screen by then. */
    NEW_APPS(ConsequenceKind.ALLOW_APP),
    APP_STEPS(ConsequenceKind.SUBMIT_IN_APP, ConsequenceKind.UNCLASSIFIED_APP_ACTION),
    APP_DELETIONS(ConsequenceKind.DELETE_CONTENT, ConsequenceKind.REPLACE_CONTENT),
    SAVED_LAYOUTS(ConsequenceKind.DELETE_NAMED_SCREEN, ConsequenceKind.REPLACE_NAMED_SCREEN),
    LAYOUT_RESET(ConsequenceKind.RESET_LAYOUT, undo = true),

    /** Deleted again, a new rule leaves everything as it was. */
    NEW_AUTOMATIONS(ConsequenceKind.APPROVE_AUTOMATION, undo = true),
    AUTOMATION_DELETIONS(ConsequenceKind.DELETE_AUTOMATION),
    REMEMBERING(ConsequenceKind.REMEMBER_PREFERENCE, undo = true),
    FORGETTING(ConsequenceKind.FORGET_PREFERENCE, ConsequenceKind.REPLACE_PREFERENCE);

    val kinds: Set<ConsequenceKind> = kinds.toSet()

    val choices: List<Asking>
        get() = if (this == APP_STEPS) Asking.entries else listOf(Asking.EVERY_TIME, Asking.NEVER)

    companion object {
        fun of(kind: ConsequenceKind): AskingTopic? = entries.firstOrNull { kind in it.kinds }
    }
}

/** A choice for every topic at once. */
enum class AskingPreset {
    ASK_FIRST,

    /** Asks only about what no [undo][AskingTopic.undo] brings back. */
    LASTING_ONLY,
    NEVER;

    fun of(topic: AskingTopic): Asking =
        if (this == NEVER || this == LASTING_ONLY && topic.undo) Asking.NEVER else Asking.EVERY_TIME
}

/**
 * What the person chose, by kind, so that a kind added to a topic later is asked about until they choose again. Without an
 * entry it asks. [whileLocked]: this also holds while the phone is locked; otherwise everything is asked about then.
 */
data class AskingChoices(val byKind: Map<ConsequenceKind, Asking> = emptyMap(), val whileLocked: Boolean = false) {
    fun of(kind: ConsequenceKind): Asking =
        byKind[kind]?.takeIf { it in AskingTopic.of(kind)?.choices.orEmpty() } ?: Asking.EVERY_TIME

    /** Where its kinds differ, the one that asks most. */
    fun of(topic: AskingTopic): Asking = topic.kinds.minOf { of(it) }

    fun with(topic: AskingTopic, asking: Asking): AskingChoices = copy(byKind = byKind + topic.kinds.associateWith { asking })

    fun with(preset: AskingPreset): AskingChoices = AskingTopic.entries.fold(this) { now, topic -> now.with(topic, preset.of(topic)) }

    /** Null: the person made their own mix. */
    val preset: AskingPreset?
        get() = AskingPreset.entries.firstOrNull { p -> AskingTopic.entries.all { of(it) == p.of(it) } }
}

/** The person's choices, read at every question, so that a change counts at once. What can't be read asks. */
fun interface AskingPort {
    fun choices(): AskingChoices

    companion object {
        val ALWAYS: AskingPort = AskingPort { AskingChoices() }
    }
}
