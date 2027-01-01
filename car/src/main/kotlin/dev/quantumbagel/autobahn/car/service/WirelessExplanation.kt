// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.service

import dev.quantumbagel.autobahn.car.output.OutputProblem
import dev.quantumbagel.autobahn.car.usb.Explanation
import dev.quantumbagel.autobahn.car.usb.UsbExplainer
import dev.quantumbagel.autobahn.link.state.Cause
import dev.quantumbagel.autobahn.link.state.Diagnosis
import dev.quantumbagel.autobahn.link.state.DiagnosisCode
import dev.quantumbagel.autobahn.link.state.LinkState
import dev.quantumbagel.autobahn.link.state.TlsAlert

private const val WIRELESS_RETRY = "Check Bluetooth and Wi-Fi, then choose the paired car again."
private const val USB_RETRY = "Unplug and plug in again."

/**
 * Why a link ended, for the phone: a picture this phone could not make comes before the Stop that followed it. [step]: where it
 * got stuck, null when it had worked ([brokenStep]).
 */
internal fun explainEnd(
    end: LinkState.Ended, output: OutputProblem?, wireless: Boolean, selfMade: Boolean, step: ConnectionStep?, identity: IdentityAtStart?,
    usb: (Diagnosis) -> Explanation,
): Explanation {
    val d = end.diagnosis
    val cause = d.cause
    if (selfMade && d.code == DiagnosisCode.IDENTITY_REJECTED && cause?.what != Cause.What.TLS_FAILED_HERE && cause?.alert != TlsAlert.CERTIFICATE_EXPIRED) {
        return UsbExplainer.selfMadeRefused()
    }
    val e = if (wireless) wirelessExplanation(d, output, step, identity) else output?.let { UsbExplainer.outputFailed(it) } ?: usb(d)
    // "Connection lost" is for one that worked. A picture that never came has more to say, however often it was tried.
    val gaveUp = end.attempts > 0 && output == null && step == null
    return if (gaveUp) UsbExplainer.notReconnected(e, if (wireless) WIRELESS_RETRY else USB_RETRY) else e
}

/** Keep the shared session codes, but a Wi-Fi socket is not a cable. Never include raw exception text. */
internal fun wirelessExplanation(
    d: Diagnosis, output: OutputProblem? = null, step: ConnectionStep? = null, identity: IdentityAtStart? = null,
): Explanation {
    val retry = WIRELESS_RETRY
    if (output != null) return UsbExplainer.outputFailed(output).copy(actions = listOf(retry))
    val common = UsbExplainer.explain(d, emptyList(), step = step, identity = identity)
    return when (d.code) {
        DiagnosisCode.ACCESSORY_NOT_OFFERED -> common.copy(
            title = "Wireless setup didn't finish",
            sentence = "Wi-Fi connected, but the car display couldn't start.",
            actions = listOf("Check your certificate.", retry),
        )
        DiagnosisCode.NO_VERSION_REQUEST -> common.copy(
            sentence = "Wi-Fi connected, but your car never started projection.",
            actions = listOf("Turn on wireless phone projection in your car.", retry), worked = "Wi-Fi works, but your car didn't say a word.",
        )
        DiagnosisCode.IDENTITY_REJECTED -> common.copy(worked = common.worked?.let { "Wi-Fi and the first hello worked." })
        DiagnosisCode.DETACHED -> if (step == null || d.cause != null) common else common.copy(sentence = "Your car hung up, or Wi-Fi dropped.")
        DiagnosisCode.NO_IDENTITY, DiagnosisCode.STOPPED_BY_USER, DiagnosisCode.HEAD_UNIT_ENDED, DiagnosisCode.DISPLAY_NEVER_READY -> common
        else -> common.copy(actions = listOf(retry))
    }
}
