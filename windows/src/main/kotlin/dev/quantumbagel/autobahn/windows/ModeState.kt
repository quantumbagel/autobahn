// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows

import dev.quantumbagel.autobahn.windows.wire.Capability

/** Whether App windows mode is available right now. [WindowHost.mode] holds the current value. */
sealed interface ModeState {
    /** No companion is connected (the default; also after [WindowHost.stopCompanion]). */
    data object Off : ModeState

    /** A companion introduced itself and is being checked. */
    data object Connecting : ModeState

    /** A companion of this app's own build is connected. */
    data class On(val companionVersion: String, val capabilities: Set<Capability>) : ModeState

    /** A companion was connected or tried to connect, and the owner has to start it again. */
    data class Lost(val reason: LostReason) : ModeState

    /** The companion runs, but this Android version lacks something App windows needs (or it is not built yet). */
    data class Unsupported(val reason: String) : ModeState
}

sealed interface LostReason {
    /** The companion process ended or was ended (reboot aside, nothing else ends it). */
    data class CompanionStopped(val detail: String) : LostReason

    /** The companion running is from an older install of the app; it was asked to end. */
    data class CompanionOutdated(val companionVersion: String, val detail: String) : LostReason

    /** The companion's hello could not be accepted (malformed, or not the shell user). */
    data class HandshakeFailed(val detail: String) : LostReason
}

/** The chip's three words, plus the two in-between states. */
enum class ModeLabel { OFF, CONNECTING, ON, NEEDS_RESTART, UNSUPPORTED }

fun ModeState.label(): ModeLabel = when (this) {
    ModeState.Off -> ModeLabel.OFF
    ModeState.Connecting -> ModeLabel.CONNECTING
    is ModeState.On -> ModeLabel.ON
    is ModeState.Lost -> ModeLabel.NEEDS_RESTART
    is ModeState.Unsupported -> ModeLabel.UNSUPPORTED
}
