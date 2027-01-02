// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import androidx.annotation.StringRes
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.car.service.Phase
import dev.quantumbagel.autobahn.car.service.ProjectionState
import dev.quantumbagel.autobahn.car.service.brokenAt
import dev.quantumbagel.autobahn.car.service.stillBlack
import dev.quantumbagel.autobahn.car.wireless.WirelessStage
import dev.quantumbagel.autobahn.car.wireless.WirelessStatus
import dev.quantumbagel.autobahn.carlink.CarScreenPresenter
import dev.quantumbagel.autobahn.link.state.DiagnosisCode
import dev.quantumbagel.autobahn.link.state.LinkState

/** The car session as the companion words it. Everything but [NONE] owns something that Stop ends. */
internal enum class CompanionLink { NONE, CONNECTING, WAITING, CONNECTED, RECONNECTING, STOPPING }

internal enum class CompanionTransport { USB, WIRELESS, SIMULATED }

/** The route to Car stays visible even if Android gave the cable to another app and we saw no failure. */
@StringRes
internal fun companionCarAction(use: CertificateUse?): Int = when (use) {
    null -> R.string.companion_certificate
    CertificateUse.REFUSED -> R.string.car_try_certificate
    else -> R.string.car_usb_help
}

/** [wirelessActive]: wireless setup owns the connection before the projection itself has a live link. */
internal fun companionLink(phase: Phase, wirelessActive: Boolean): CompanionLink = when (phase) {
    Phase.IDLE, Phase.ENDED -> if (wirelessActive) CompanionLink.CONNECTING else CompanionLink.NONE
    Phase.WAITING_FOR_CAR, Phase.ASKING_PERMISSION, Phase.OPENING, Phase.CONNECTING -> CompanionLink.CONNECTING
    Phase.WAITING_FOR_CAR_SCREEN -> CompanionLink.WAITING
    Phase.PROJECTING -> CompanionLink.CONNECTED
    Phase.RECONNECTING -> CompanionLink.RECONNECTING
    Phase.STOPPING -> CompanionLink.STOPPING
}

/** The parts of [ProjectionState] the page shows. The full state changes four times a second while projecting. */
internal data class CompanionSession(
    val phase: Phase,
    val microphoneOpen: Boolean,
    /** Why the last session failed, or that touch is off; null after a plain Stop or unplug. */
    val reason: String?,
    val fixes: List<String>,
    /** The car shows the picture and never turned touch on. */
    val touchOff: Boolean = false,
    /** Connected, and the car hasn't shown a picture yet. */
    val black: Boolean = false,
)

internal fun companionSession(state: ProjectionState): CompanionSession {
    val view = CarScreenPresenter.status(state)
    val gaveUp = (state.link as? LinkState.Ended)?.let { it.attempts > 0 } == true
    val expected = !gaveUp && state.brokenAt == null && CarScreenPresenter.diagnosis(state)?.code in EXPECTED_ENDS
    val touchOff = touchIsOff(state)
    // A drive can pass without a touch: that none came yet is no news.
    val silent = expected || (state.phase == Phase.PROJECTING && !touchOff)
    return CompanionSession(
        state.phase,
        state.microphoneOpen,
        view.reason.takeUnless { silent },
        if (silent) emptyList() else view.fixes,
        touchOff,
        state.stillBlack,
    )
}

private val EXPECTED_ENDS = setOf(DiagnosisCode.STOPPED_BY_USER.code, DiagnosisCode.DETACHED.code)

@StringRes
internal fun companionStatus(link: CompanionLink, phase: Phase, transport: CompanionTransport): Int = when (link) {
    CompanionLink.NONE -> R.string.car_phase_idle
    CompanionLink.CONNECTING -> when (phase) {
        Phase.WAITING_FOR_CAR -> R.string.car_phase_waiting
        Phase.ASKING_PERMISSION -> R.string.car_phase_permission
        else -> R.string.car_phase_connecting
    }

    CompanionLink.WAITING -> R.string.car_phase_car_screen
    CompanionLink.CONNECTED -> when (transport) {
        CompanionTransport.USB -> R.string.car_companion_usb
        CompanionTransport.WIRELESS -> R.string.car_companion_wireless
        CompanionTransport.SIMULATED -> R.string.car_companion_simulated
    }

    CompanionLink.RECONNECTING -> R.string.car_phase_reconnecting
    CompanionLink.STOPPING -> R.string.car_phase_stopping
}

/** What is happening while the car shows no picture of ours, or null when the status line says it all. */
@StringRes
internal fun companionDetail(link: CompanionLink, phase: Phase, wireless: WirelessStatus, black: Boolean = false): Int? = when (link) {
    CompanionLink.CONNECTING -> if (wireless.active) wirelessDetail(wireless, phase, black) else when (phase) {
        Phase.WAITING_FOR_CAR -> R.string.car_phase_waiting_detail
        Phase.ASKING_PERMISSION -> R.string.projection_usb_wait
        else -> R.string.car_phase_connecting_detail
    }

    CompanionLink.WAITING -> if (black) R.string.car_black_next else R.string.car_phase_car_screen_detail
    CompanionLink.STOPPING -> R.string.car_phase_stopping_detail
    CompanionLink.NONE, CompanionLink.CONNECTED, CompanionLink.RECONNECTING -> null
}

/** The page's one status line, and the [step] the person has to take, if there is one. */
internal data class CompanionWords(@param:StringRes val status: Int, @param:StringRes val step: Int? = null)

/**
 * What the page says about the connection, once. [companionStatus] and [companionDetail] say it in two lines, for a panel
 * that has no other sign of it. [black]: connected without a picture so far, and [lasts]: for longer than a car needs for its first. While stopping, the microphone line stays until the microphone is really closed.
 */
internal fun companionWords(
    link: CompanionLink, phase: Phase, transport: CompanionTransport, wireless: WirelessStatus, black: Boolean = false, lasts: Boolean = black,
    online: Boolean? = null,
): CompanionWords = when {
    link == CompanionLink.NONE -> CompanionWords(R.string.car_companion_none)
    black && !lasts -> CompanionWords(R.string.car_phase_connecting)
    black && link == CompanionLink.WAITING -> CompanionWords(R.string.car_black, R.string.car_black_next)
    black && link == CompanionLink.CONNECTED -> CompanionWords(R.string.car_black, R.string.car_black_stays)
    link == CompanionLink.CONNECTED && transport == CompanionTransport.WIRELESS && online == false ->
        CompanionWords(R.string.car_companion_wireless, R.string.car_wireless_offline)
    link == CompanionLink.WAITING -> CompanionWords(R.string.car_phase_car_screen_detail)
    link != CompanionLink.CONNECTING -> CompanionWords(companionStatus(link, phase, transport))
    // Android may ask here, so it is more than a step to wait for.
    wireless.stage == WirelessStage.WIFI -> CompanionWords(R.string.car_phase_connecting, R.string.car_wireless_wifi)
    wireless.active -> CompanionWords(
        wirelessDetail(wireless, phase)?.takeUnless { it == R.string.car_phase_connecting_detail } ?: R.string.car_phase_connecting,
    )

    phase == Phase.ASKING_PERMISSION -> CompanionWords(R.string.car_companion_allow, R.string.car_companion_allow_wait)
    else -> CompanionWords(companionStatus(link, phase, transport))
}
