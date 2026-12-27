// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.policy

/** Something that happened to the car link, reported by the session layer. */
sealed interface LinkEvent {
    val sessionId: String

    /** A car session is up (or came back up). */
    data class LinkUp(override val sessionId: String) : LinkEvent

    /** The link dropped. The car's screen may still show our UI: this is not the end of the session. */
    data class LinkDown(override val sessionId: String) : LinkEvent

    /** The session is over **and our surface on the car has been released**: nothing of ours is on the car's screen. */
    data class SurfaceReleased(override val sessionId: String) : LinkEvent
}

/**
 * Whether there is a car session.
 *
 * [NoCar] is reachable only from [Connected] or [Lost] through [LinkEvent.SurfaceReleased]; silence, a timeout or a
 * dropped link never get there. This is what stops a disconnect from unlocking a car UI that is still visible.
 */
sealed interface LinkState {
    val sessionId: String?

    /** Positively no car session: the app is being used on a phone or tablet. */
    data object NoCar : LinkState {
        override val sessionId: String? get() = null
    }

    data class Connected(override val sessionId: String) : LinkState

    /** The link dropped but the car surface has not been released, so the car UI may still be visible. */
    data class Lost(override val sessionId: String) : LinkState

    /** The state after [event]. Events about a session other than the current one are ignored, except a new link-up. */
    fun after(event: LinkEvent): LinkState = when (this) {
        is NoCar -> if (event is LinkEvent.LinkUp) Connected(event.sessionId) else this
        is Connected -> when (event) {
            is LinkEvent.LinkUp -> if (event.sessionId == sessionId) this else Connected(event.sessionId)
            is LinkEvent.LinkDown -> if (event.sessionId == sessionId) Lost(sessionId) else this
            is LinkEvent.SurfaceReleased -> if (event.sessionId == sessionId) NoCar else this
        }

        is Lost -> when (event) {
            is LinkEvent.LinkUp -> Connected(event.sessionId)
            is LinkEvent.LinkDown -> this
            is LinkEvent.SurfaceReleased -> if (event.sessionId == sessionId) NoCar else this
        }
    }
}
