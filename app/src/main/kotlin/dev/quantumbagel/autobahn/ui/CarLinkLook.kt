// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import dev.quantumbagel.autobahn.car.service.Phase
import dev.quantumbagel.autobahn.car.service.ProjectionState
import dev.quantumbagel.autobahn.car.wireless.WirelessStage
import dev.quantumbagel.autobahn.car.wireless.WirelessStatus
import dev.quantumbagel.autobahn.link.state.LinkState
import dev.quantumbagel.autobahn.link.state.SessionStage

/** How the line between the phone and the car is drawn: [done] of it is green, and [there] says that a connection is possible at all. */
internal data class LinkLook(val done: Float, val there: Boolean)

/** The line goes on with the steps the connection really takes. It is whole only while the car shows our picture. */
internal fun linkLook(projection: ProjectionState, wireless: WirelessStatus?, certificate: Boolean?): LinkLook {
    val session = when (projection.phase) {
        Phase.IDLE, Phase.ENDED, Phase.STOPPING -> 0f
        Phase.WAITING_FOR_CAR -> 0.15f
        Phase.ASKING_PERMISSION -> 0.3f
        Phase.OPENING -> 0.4f
        Phase.CONNECTING -> 0.4f + 0.4f * ((projection.link as? LinkState.Connecting)?.stage?.ordinal ?: 0) / SessionStage.entries.size
        Phase.RECONNECTING -> 0.4f
        Phase.WAITING_FOR_CAR_SCREEN -> 0.85f
        Phase.PROJECTING -> 1f
    }
    val live = projection.link.isLive || wireless?.active == true
    val done = when (wireless?.stage) {
        null, WirelessStage.IDLE -> session
        WirelessStage.BLUETOOTH -> 0.15f
        WirelessStage.NEGOTIATING -> 0.3f
        WirelessStage.WIFI -> 0.4f
        WirelessStage.TCP -> 0.5f
        WirelessStage.SESSION -> maxOf(0.5f, session)
    }
    return LinkLook(if (live) done else 0f, there = live || certificate == true)
}
