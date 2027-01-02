// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import dev.quantumbagel.autobahn.car.identity.IdentityStatus
import dev.quantumbagel.autobahn.car.service.ConnectionStep
import dev.quantumbagel.autobahn.car.service.Phase
import dev.quantumbagel.autobahn.car.service.ProjectionState
import dev.quantumbagel.autobahn.car.service.brokenAt
import dev.quantumbagel.autobahn.car.service.stillBlack
import dev.quantumbagel.autobahn.car.wireless.WirelessStage
import dev.quantumbagel.autobahn.car.wireless.WirelessStatus
import dev.quantumbagel.autobahn.link.state.LinkState
import dev.quantumbagel.autobahn.link.state.SessionStage
import kotlinx.coroutines.delay

/**
 * How the line between the phone and the car is drawn: [done] of it is green, and [there] says that a connection is possible at all.
 * [broken]: the step where the last connection stopped. What worked before it stays green, until the next try.
 */
internal data class LinkLook(val done: Float, val there: Boolean, val broken: ConnectionStep? = null)

/** What is done of the line when everything before [step] worked. */
internal fun upTo(step: ConnectionStep): Float = step.ordinal.toFloat() / ConnectionStep.entries.size

/** A failure with the old certificate belongs in history once another one has been saved. */
internal fun linkLook(projection: ProjectionState, wireless: WirelessStatus?, certificate: IdentityStatus?): LinkLook =
    if (certificateUse(projection, wireless, certificate) == CertificateUse.REPLACED) LinkLook(0f, there = true)
    else linkLook(projection, wireless, certificate is IdentityStatus.Ready)

/** The line goes on with the steps the connection really takes. It is whole only while the car shows our picture. */
internal fun linkLook(projection: ProjectionState, wireless: WirelessStatus?, certificate: Boolean): LinkLook {
    val session = when (projection.phase) {
        Phase.IDLE, Phase.ENDED, Phase.STOPPING -> 0f
        Phase.WAITING_FOR_CAR -> 0.15f
        Phase.ASKING_PERMISSION -> 0.3f
        Phase.OPENING -> 0.4f
        Phase.CONNECTING -> 0.4f + 0.4f * ((projection.link as? LinkState.Connecting)?.stage?.ordinal ?: 0) / SessionStage.entries.size
        Phase.RECONNECTING -> 0.4f
        Phase.WAITING_FOR_CAR_SCREEN -> 0.85f
        Phase.PROJECTING -> if (projection.stillBlack) 0.9f else 1f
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
    val broken = if (live) null else brokenAt(projection, wireless)
    return LinkLook(if (live) done else broken?.let(::upTo) ?: 0f, there = live || certificate || broken != null, broken)
}

/** Where the last connection stopped, a wireless setup that never became one included. */
internal fun brokenAt(projection: ProjectionState, wireless: WirelessStatus?): ConnectionStep? = when (wireless?.failure) {
    null, WirelessStage.SESSION -> projection.brokenAt
    else -> ConnectionStep.CABLE
}

/** [now], once it has been so for a while: a car needs a moment for its first picture, and that is no news. */
@Composable
internal fun lasting(now: Boolean): Boolean {
    val lasted by produceState(false, now) {
        value = false
        if (now) {
            delay(LASTS_MILLIS)
            value = true
        }
    }
    return now && lasted
}

private const val LASTS_MILLIS = 3_000L
