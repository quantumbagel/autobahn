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
 * What a person can choose about, in the order they see it. [harmless]: it can be ended or taken back, or loses nothing, so it
 * just happens unless they want to be asked. The others lose or give away something for good, and ask until the person doesn't
 * want that. A kind that is in none of these is always asked about: [ConsequenceKind.SPEND_MONEY], and a new one until somebody
 * puts it here.
 */
enum class AskingTopic(vararg kinds: ConsequenceKind, val harmless: Boolean = false) {
    MESSAGES(ConsequenceKind.SEND_MESSAGE),
    CALLS(ConsequenceKind.PLACE_CALL),
    ROUTES(ConsequenceKind.START_NAVIGATION, ConsequenceKind.END_ROUTE, harmless = true),
    PLAYBACK(ConsequenceKind.START_PLAYBACK_UNASKED, harmless = true),

    /** What a search service has been sent stays with it. */
    SEARCHES(ConsequenceKind.SEARCH_FOR_READ_WORDS),

    /** The permission can be taken back, but not what the provider has read on the app's screen by then. */
    NEW_APPS(ConsequenceKind.ALLOW_APP),

    /** What code knows to send, call, delete or pay has a kind of its own. */
    APP_STEPS(ConsequenceKind.SUBMIT_IN_APP, ConsequenceKind.UNCLASSIFIED_APP_ACTION, harmless = true),
    APP_DELETIONS(ConsequenceKind.DELETE_CONTENT, ConsequenceKind.REPLACE_CONTENT),
    APP_ACCOUNTS(ConsequenceKind.CHANGE_ACCOUNT),
    SAVED_LAYOUTS(ConsequenceKind.DELETE_NAMED_SCREEN, ConsequenceKind.REPLACE_NAMED_SCREEN),
    LAYOUT_RESET(ConsequenceKind.RESET_LAYOUT, harmless = true),

    /** Deleted again, a new rule leaves everything as it was. */
    NEW_AUTOMATIONS(ConsequenceKind.APPROVE_AUTOMATION, harmless = true),
    AUTOMATION_DELETIONS(ConsequenceKind.DELETE_AUTOMATION),
    CALENDAR(ConsequenceKind.ADD_EVENT, ConsequenceKind.MOVE_EVENT, ConsequenceKind.DELETE_EVENT),

    /** The way back takes the phone or its cable, which nobody has in hand in the car. */
    CAR_DISPLAY(ConsequenceKind.CLOSE_CAR_DISPLAY),
    REMEMBERING(ConsequenceKind.REMEMBER_PREFERENCE, harmless = true),
    FORGETTING(ConsequenceKind.FORGET_PREFERENCE, ConsequenceKind.REPLACE_PREFERENCE),

    /** Forgotten again, a new place leaves everything as it was. */
    NEW_PLACES(ConsequenceKind.SAVE_PLACE, harmless = true),
    SAVED_PLACES(ConsequenceKind.REPLACE_PLACE, ConsequenceKind.FORGET_PLACE);

    val kinds: Set<ConsequenceKind> = kinds.toSet()

    /**
     * No harm in itself, but somebody else can want it. Once the model has read a stranger's text, it takes the person's own words
     * or their yes, whatever they chose. Not the steps inside an app: there nearly everything is a stranger's text, and that would
     * be a question at every step.
     */
    val takesTheirWish: Boolean get() = harmless && this != APP_STEPS

    val choices: List<Asking>
        get() = if (this == APP_STEPS) Asking.entries else listOf(Asking.EVERY_TIME, Asking.NEVER)

    companion object {
        fun of(kind: ConsequenceKind): AskingTopic? = entries.firstOrNull { kind in it.kinds }
    }
}

/** A choice for every topic at once. */
enum class AskingPreset {
    /** The rule for whoever never chose: only what isn't [harmless][AskingTopic.harmless] asks. */
    WHAT_MATTERS,
    EVERYTHING,
    NEVER;

    fun of(topic: AskingTopic): Asking =
        if (this == NEVER || this == WHAT_MATTERS && topic.harmless) Asking.NEVER else Asking.EVERY_TIME
}

/**
 * What the person chose. [byKind] has only what they changed; the rest goes by [AskingPreset.WHAT_MATTERS], or asks if they want
 * to be asked about [everything]. Both also hold for a kind that is added to a topic later. "Don't ask" is kept by kind instead, so
 * that something new that matters asks until they choose again.
 */
data class AskingChoices(val byKind: Map<ConsequenceKind, Asking> = emptyMap(), val everything: Boolean = false) {
    fun of(kind: ConsequenceKind): Asking {
        val topic = AskingTopic.of(kind) ?: return Asking.EVERY_TIME
        val chosen = byKind[kind] ?: (if (everything) AskingPreset.EVERYTHING else AskingPreset.WHAT_MATTERS).of(topic)
        return if (chosen in topic.choices) chosen else Asking.EVERY_TIME
    }

    /** Where its kinds differ, the one that asks most. */
    fun of(topic: AskingTopic): Asking = topic.kinds.minOf { of(it) }

    fun with(topic: AskingTopic, asking: Asking): AskingChoices = copy(byKind = byKind + topic.kinds.associateWith { asking })

    fun with(preset: AskingPreset): AskingChoices = when (preset) {
        AskingPreset.WHAT_MATTERS -> AskingChoices()
        AskingPreset.EVERYTHING -> AskingChoices(everything = true)
        AskingPreset.NEVER -> AskingTopic.entries.fold(AskingChoices()) { now, topic -> now.with(topic, Asking.NEVER) }
    }

    /** Null: the person made their own mix. */
    val preset: AskingPreset?
        get() = AskingPreset.entries.firstOrNull { p -> AskingTopic.entries.all { of(it) == p.of(it) } }
}

/** The person's choices, read at every question, so that a change counts at once. What can't be read asks about everything. */
fun interface AskingPort {
    fun choices(): AskingChoices

    companion object {
        /** For a host that can't offer the choice. */
        val ALWAYS: AskingPort = AskingPort { AskingChoices(everything = true) }
    }
}
