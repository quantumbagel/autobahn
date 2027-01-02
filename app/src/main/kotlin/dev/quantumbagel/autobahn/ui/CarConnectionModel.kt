// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import androidx.annotation.StringRes
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.car.identity.IdentityStatus
import dev.quantumbagel.autobahn.car.service.ConnectionStep
import dev.quantumbagel.autobahn.car.service.ForegroundRefusal
import dev.quantumbagel.autobahn.car.service.Phase
import dev.quantumbagel.autobahn.car.service.ProjectionState
import dev.quantumbagel.autobahn.car.service.brokenAt
import dev.quantumbagel.autobahn.car.usb.PreflightFacts
import dev.quantumbagel.autobahn.car.usb.UsbExplainer
import dev.quantumbagel.autobahn.car.usb.UsbObservation
import dev.quantumbagel.autobahn.car.wireless.WirelessStage
import dev.quantumbagel.autobahn.car.wireless.WirelessStatus
import dev.quantumbagel.autobahn.carlink.CarKeysFor
import dev.quantumbagel.autobahn.carlink.CarLinkPhase
import dev.quantumbagel.autobahn.carlink.CarStatus
import dev.quantumbagel.autobahn.link.state.Cause
import dev.quantumbagel.autobahn.link.state.DiagnosisCode
import dev.quantumbagel.autobahn.link.state.LinkState
import dev.quantumbagel.autobahn.link.state.SessionStage

/** What USB shows while no car is connected. */
internal enum class Cable {
    /** This device has no USB accessory mode. */
    UNSUPPORTED,

    /** Android would not say. Neither a problem nor an all-clear. */
    UNREAD,
    NONE,

    /** Something is plugged in that is not a car. */
    OTHER,

    /** A car, and Android asks before Autobahn may use it. */
    ASKS,
    READY,

    /** A car whose connection already carried a session: only a fresh plug-in starts another. */
    USED;

    /** Whether Connect via USB can start something now. A car that is plugged in later starts by itself. */
    val connects: Boolean get() = this == UNREAD || this == ASKS || this == READY

    companion object {
        fun of(facts: PreflightFacts, used: Boolean): Cable {
            val listed = facts.accessories
            return when {
                facts.accessorySupported == false -> UNSUPPORTED
                listed == null -> UNREAD
                listed.none { it.matches } -> if (listed.isEmpty()) NONE else OTHER
                facts.permitted != true -> ASKS
                used -> USED
                else -> READY
            }
        }
    }
}

/** What to do about [cable] when nothing went wrong. */
@StringRes
internal fun cableStep(cable: Cable): Int = when (cable) {
    Cable.UNSUPPORTED -> R.string.car_usb_unsupported
    Cable.UNREAD, Cable.NONE -> R.string.car_phase_idle_detail
    Cable.OTHER -> R.string.car_usb_other
    Cable.ASKS -> R.string.car_usb_asks
    Cable.READY -> R.string.car_usb_ready
    Cable.USED -> R.string.car_usb_used
}

/** Whether the latest attempt opened the USB connection and saw no unplugging since; `:car` then refuses to open it again. */
internal fun carriedASession(usb: List<UsbObservation>): Boolean {
    val opened = usb.indexOfLast { it is UsbObservation.OpenResult && (it.opened || it.reuseRefused) }
    return opened >= 0 && usb.drop(opened).none { it is UsbObservation.DetachBroadcast }
}

/**
 * Connect via USB found nothing plugged in. That is told as such: the general words for a car that was never handed over
 * suspect another app. False when Android refused to start the connection, which has the same code.
 */
internal fun foundNoCar(state: ProjectionState): Boolean {
    val end = (state.link as? LinkState.Ended)?.diagnosis?.code
    if (end != DiagnosisCode.ACCESSORY_NOT_OFFERED || startRefused(state)) return false
    val looked = state.usb.filterIsInstance<UsbObservation.Scan>().lastOrNull() ?: return false
    return looked.found.isEmpty() && state.usb.none {
        it is UsbObservation.AttachIntent || it is UsbObservation.OpenResult || it is UsbObservation.AttachThrottled
    }
}

private fun startRefused(state: ProjectionState): Boolean =
    state.explanation != null && ForegroundRefusal.entries.any { UsbExplainer.foregroundRefused(it) == state.explanation }

/** The person or the car ended it, or the cable was pulled, after a picture or before the car was reached: nothing failed. */
internal fun endedAsExpected(state: ProjectionState): Boolean {
    val end = state.link as? LinkState.Ended ?: return false
    val code = end.diagnosis.code
    // A start that Android refused afterwards explains itself with a code of its own.
    val said = state.explanation?.code
    return !code.failure && end.attempts == 0 && state.brokenAt == null && (said == null || said == code.code)
}

/**
 * The picture is up and the car never turned touch on. Having seen no touch yet is not a fault: a drive can pass
 * without one. That hint is at the car's four-corner check and among its technical details.
 */
internal fun touchIsOff(state: ProjectionState): Boolean = state.phase == Phase.PROJECTING &&
        (state.link as? LinkState.Streaming)?.hint?.cause?.what == Cause.What.INPUT_NOT_BOUND

/**
 * The step for a failure where this page knows a better one than the first of `:car`'s; null: that one is it.
 * [code]: the failure's. [noCar]: [foundNoCar].
 */
@StringRes
internal fun ownStep(code: String?, noCar: Boolean, cable: Cable?): Int? = when {
    noCar -> R.string.car_usb_no_car_step
    // Access was refused before the connection was opened, so it can be asked for again without a fresh plug-in.
    code == DiagnosisCode.PERMISSION_DENIED.code && cable == Cable.ASKS -> R.string.car_usb_allow
    else -> null
}

/**
 * The stream ended without a word and no car is plugged in anymore. It may have hung up, or somebody pulled the cable: both look the
 * same from here, so neither is blamed. A black screen is told as one whatever ended it.
 */
internal fun hungUpOrUnplugged(state: ProjectionState, cable: Cable?): Boolean {
    val end = (state.link as? LinkState.Ended)?.diagnosis ?: return false
    val before = end.stage?.let { it < SessionStage.DISPLAY } == true
    return end.code == DiagnosisCode.DETACHED && before && state.brokenAt != null && cable == Cable.NONE
}

/** What the latest connection tells us about the certificate that's on the phone now. */
internal enum class CertificateUse { SAVED, REFUSED, REPLACED, ACCEPTED }

internal fun certificateUse(state: ProjectionState, wireless: WirelessStatus?, stored: IdentityStatus?): CertificateUse? {
    if (stored !is IdentityStatus.Ready) return null
    // Before the wireless session starts, the projection can still describe a previous car.
    val stage = if (wireless?.active == true) wireless.stage else wireless?.failure
    if (stage != null && stage != WirelessStage.SESSION || wireless?.active == true && !state.link.isLive) return CertificateUse.SAVED
    val used = state.certificateImportedAtMs
    val same = used == stored.metadata.importedAt.toEpochMilli()
    if (state.link is LinkState.Streaming && same) return CertificateUse.ACCEPTED
    val end = (state.link as? LinkState.Ended)?.diagnosis ?: return CertificateUse.SAVED
    return when {
        end.code == DiagnosisCode.NO_IDENTITY -> CertificateUse.REPLACED
        // If the two sides couldn't agree on encryption, the car never checked the certificate.
        end.code != DiagnosisCode.IDENTITY_REJECTED || end.cause?.what == Cause.What.TLS_FAILED_HERE -> CertificateUse.SAVED
        used != null && !same -> CertificateUse.REPLACED
        else -> CertificateUse.REFUSED
    }
}

/** What the connection's card offers to press. */
internal enum class Way { CONNECT, TRY_AGAIN, CERTIFICATE, REPORT }

/** [main] is the one green button of the page; null when something below the card has it. */
internal data class Ways(val main: Way? = null, val other: Way? = null)

/**
 * The way on without a connection. [broken]: where the last one stopped. [refused]: over the certificate. [certificate]: there is one
 * that can be used. [retry]: trying again can lead somewhere without plugging in anew. [wireless]: it was tried over wireless, which has
 * its own Try again below.
 */
internal fun waysOn(broken: ConnectionStep?, refused: Boolean, certificate: Boolean, cable: Cable?, retry: Boolean, wireless: Boolean, noCar: Boolean): Ways {
    val report = Way.REPORT.takeUnless { noCar }
    return when {
        broken == null -> Ways(Way.CONNECT.takeIf { certificate && cable?.connects == true && !wireless })
        refused -> Ways(Way.CERTIFICATE, report)
        wireless || !certificate -> Ways(other = report)
        // The car has to be plugged in anew, and the card says so.
        broken == ConnectionStep.CABLE && cable == Cable.USED -> Ways(other = report)
        broken == ConnectionStep.CABLE || broken == ConnectionStep.HELLO && retry -> Ways(Way.TRY_AGAIN, report)
        else -> Ways(report, Way.TRY_AGAIN.takeIf { retry })
    }
}

/** The key the connected car's settings are kept under, also for a car that gave no name; null while neither is known. */
internal fun connectedKey(status: CarStatus): String? = if (status.phase == CarLinkPhase.NONE) null else
    status.carKey ?: status.profile?.let { CarKeysFor.preferences(status.identity, it) }

/**
 * Whether wireless can be started, and cars it remembers forgotten. A missing certificate is no reason to hide that: pairing
 * and forgetting need none, and the page says what connecting needs.
 */
internal fun offersWireless(certificate: Boolean, simulated: Boolean, connecting: Boolean): Boolean = certificate && !simulated && !connecting

/**
 * Whether the shared state is about the car of now. While wireless is still being set up it can describe the car before;
 * from the session on it is this one, also while the car shows its own screen or the connection is brought back.
 */
internal fun describesThisCar(wirelessActive: Boolean, phase: Phase, car: CarLinkPhase): Boolean =
    !wirelessActive || phase == Phase.PROJECTING || car != CarLinkPhase.NONE
