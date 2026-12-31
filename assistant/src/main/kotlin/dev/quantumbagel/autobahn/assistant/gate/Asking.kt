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

/** Can be ended or taken back, or loses nothing. A yes to one of the others loses or gives away something for good. */
private val HARMLESS = setOf(
    ConsequenceKind.START_NAVIGATION, ConsequenceKind.END_ROUTE, ConsequenceKind.START_PLAYBACK_UNASKED, ConsequenceKind.RESET_LAYOUT,
    // What code knows to send, call, delete or pay has a kind of its own.
    ConsequenceKind.SUBMIT_IN_APP, ConsequenceKind.UNCLASSIFIED_APP_ACTION,
    // Deleted or forgotten again, something new leaves everything as it was.
    ConsequenceKind.APPROVE_AUTOMATION, ConsequenceKind.REMEMBER_PREFERENCE, ConsequenceKind.SAVE_PLACE,
)

/** It just happens unless the person wants to be asked. What isn't harmless asks until they don't want that. */
val ConsequenceKind.harmless: Boolean get() = this in HARMLESS

/**
 * No harm in itself, but somebody else can want it. Once the model has read a stranger's text, it takes the person's own words
 * or their yes, whatever they chose. Not the steps inside an app: there nearly everything is a stranger's text, and that would
 * be a question at every step.
 */
val ConsequenceKind.takesTheirWish: Boolean get() = harmless && AskingTopic.of(this) != AskingTopic.APP_STEPS

/**
 * What a person can choose about, in the order they see it. A kind that is in none of these is always asked about:
 * [ConsequenceKind.SPEND_MONEY], and a new one until somebody puts it here and decides whether it is [harmless].
 */
enum class AskingTopic(vararg kinds: ConsequenceKind) {
    /** What is sent stays with whoever got it, be it a person or a search service. */
    MESSAGES(ConsequenceKind.SEND_MESSAGE, ConsequenceKind.SEARCH_FOR_READ_WORDS),
    CALLS(ConsequenceKind.PLACE_CALL),
    ROUTES(ConsequenceKind.START_NAVIGATION, ConsequenceKind.END_ROUTE),
    PLAYBACK(ConsequenceKind.START_PLAYBACK_UNASKED),

    /** The permission can be taken back, but not what the provider has read on the app's screen by then. */
    NEW_APPS(ConsequenceKind.ALLOW_APP),
    APP_STEPS(ConsequenceKind.SUBMIT_IN_APP, ConsequenceKind.UNCLASSIFIED_APP_ACTION),
    APP_DELETIONS(ConsequenceKind.DELETE_CONTENT, ConsequenceKind.REPLACE_CONTENT, ConsequenceKind.CHANGE_ACCOUNT),

    /** The way back to the car display takes the phone or its cable, which nobody has in hand in the car. */
    LAYOUTS(
        ConsequenceKind.DELETE_NAMED_SCREEN, ConsequenceKind.REPLACE_NAMED_SCREEN, ConsequenceKind.RESET_LAYOUT, ConsequenceKind.CLOSE_CAR_DISPLAY,
    ),
    AUTOMATIONS(ConsequenceKind.APPROVE_AUTOMATION, ConsequenceKind.DELETE_AUTOMATION),
    REMEMBERING(
        ConsequenceKind.REMEMBER_PREFERENCE, ConsequenceKind.REPLACE_PREFERENCE, ConsequenceKind.FORGET_PREFERENCE,
        ConsequenceKind.SAVE_PLACE, ConsequenceKind.REPLACE_PLACE, ConsequenceKind.FORGET_PLACE,
    ),
    CALENDAR(ConsequenceKind.ADD_EVENT, ConsequenceKind.MOVE_EVENT, ConsequenceKind.DELETE_EVENT);

    val kinds: Set<ConsequenceKind> = kinds.toSet()

    /** Only a part of it does harm, so each [AskingPreset] means something else here. */
    val mixed: Boolean get() = kinds.any { it.harmless } && !kinds.all { it.harmless }

    companion object {
        fun of(kind: ConsequenceKind): AskingTopic? = entries.firstOrNull { kind in it.kinds }
    }
}

/** A choice for every topic at once, or for one that is [mixed][AskingTopic.mixed]. */
enum class AskingPreset {
    /** The rule for whoever never chose: only what isn't [harmless] asks. */
    WHAT_MATTERS,
    EVERYTHING,
    NEVER;

    fun of(kind: ConsequenceKind): Asking =
        if (this == NEVER || this == WHAT_MATTERS && kind.harmless) Asking.NEVER else Asking.EVERY_TIME
}

/**
 * What the person chose. [byKind] has only what they changed; the rest goes by [AskingPreset.WHAT_MATTERS], or asks if they want
 * to be asked about [everything]. Both also hold for a kind that is added to a topic later. "Don't ask" is kept by kind instead, so
 * that something new that matters asks until they choose again.
 */
data class AskingChoices(val byKind: Map<ConsequenceKind, Asking> = emptyMap(), val everything: Boolean = false) {
    fun of(kind: ConsequenceKind): Asking {
        val topic = AskingTopic.of(kind) ?: return Asking.EVERY_TIME
        val chosen = byKind[kind] ?: (if (everything) AskingPreset.EVERYTHING else AskingPreset.WHAT_MATTERS).of(kind)
        return if (chosen == Asking.ONCE_PER_TASK && topic != AskingTopic.APP_STEPS) Asking.EVERY_TIME else chosen
    }

    /** Where its kinds differ, the one that asks most. */
    fun of(topic: AskingTopic): Asking = topic.kinds.minOf { of(it) }

    fun with(topic: AskingTopic, asking: Asking): AskingChoices = copy(byKind = byKind + topic.kinds.associateWith { asking })

    fun with(topic: AskingTopic, preset: AskingPreset): AskingChoices = copy(byKind = byKind + topic.kinds.associateWith(preset::of))

    fun with(preset: AskingPreset): AskingChoices = when (preset) {
        AskingPreset.WHAT_MATTERS -> AskingChoices()
        AskingPreset.EVERYTHING -> AskingChoices(everything = true)
        AskingPreset.NEVER -> AskingTopic.entries.fold(AskingChoices()) { now, topic -> now.with(topic, Asking.NEVER) }
    }

    /** Null: the person made their own mix. */
    val preset: AskingPreset? get() = AskingPreset.entries.firstOrNull { p -> AskingTopic.entries.all { matches(it, p) } }

    /** What [topic] by itself amounts to. Null for a mix. */
    fun presetOf(topic: AskingTopic): AskingPreset? = AskingPreset.entries.firstOrNull { matches(topic, it) }

    private fun matches(topic: AskingTopic, preset: AskingPreset) = topic.kinds.all { of(it) == preset.of(it) }
}

/** The person's choices, read at every question, so that a change counts at once. What can't be read asks about everything. */
fun interface AskingPort {
    fun choices(): AskingChoices

    companion object {
        /** For a host that can't offer the choice. */
        val ALWAYS: AskingPort = AskingPort { AskingChoices(everything = true) }
    }
}
