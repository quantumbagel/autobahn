// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.policy

/**
 * An operation the product may offer. Driving state restricts none of them (decided 2026-12-23).
 *
 * @param wire the stable lower-case snake-case code for JSON, logs and tool results. Never renamed or reused; new
 *   capabilities may be added.
 */
enum class Capability(val wire: String) {
    /** Tiles that can be read at a glance: clock, speed, now playing. */
    GLANCEABLE_TILES("glanceable_tiles"),

    /** Play, pause, next, previous, volume. */
    MEDIA_TRANSPORT("media_transport"),

    /** Rearranging panes, resizing, saving screens, detailed settings. */
    DETAILED_LAYOUT_EDITING("detailed_layout_editing"),

    /** Touching or driving a third-party app's own UI, or placing a new app in a pane. */
    ARBITRARY_APP_INTERACTION("arbitrary_app_interaction"),

    /** Anything that raises the keyboard or takes typed or dictated free text. */
    TEXT_ENTRY("text_entry"),

    /** Tiles that demand attention: video, long lists, images, feeds. */
    DISTRACTING_TILES("distracting_tiles"),

    /** Proposing, approving, editing or deleting automations. */
    AUTOMATION_EDITING("automation_editing"),
}

/**
 * Which capabilities a decision permits: all of them, in every driving state (decided 2026-12-23). The decision
 * itself is still worked out, for the vehicle tile and for automations that trigger on parking or driving.
 */
object CapabilityPolicy {
    @Suppress("UNUSED_PARAMETER")
    fun permits(decision: DrivingDecision, capability: Capability): Boolean =
        true

    /** Every capability [decision] permits. */
    fun permitted(decision: DrivingDecision): Set<Capability> =
        Capability.entries.filterTo(LinkedHashSet()) { permits(decision, it) }
}

/** The outcome of asking to do something right now. */
sealed interface Permission {
    val decision: DrivingDecision

    /** The stable [DecisionCode] of the decision this was made from. */
    val code: DecisionCode get() = decision.code

    data class Allowed(override val decision: DrivingDecision) : Permission

    data class Denied(val capability: Capability, override val decision: DrivingDecision) : Permission {
        /** Developer-facing and kept as it always was (it begins with the enum name). Show [userMessage] to people. */
        val reason: String get() = "$capability is not available: ${decision.summary}"

        /**
         * A plain-language sentence for display that says what would make the capability available, for example
         * "Park to edit your layout." while driving or "Can't confirm Park. Editing is off." while the state is
         * unknown. Branch on [code], not on this text.
         */
        val userMessage: String get() = decision.userMessage(capability)
    }
}
