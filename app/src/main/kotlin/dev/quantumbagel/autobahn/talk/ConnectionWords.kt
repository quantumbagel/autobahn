// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.talk

import androidx.annotation.StringRes
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.car.history.ConnectionRecord
import dev.quantumbagel.autobahn.car.history.Transport
import dev.quantumbagel.autobahn.car.service.Phase
import dev.quantumbagel.autobahn.car.wireless.WirelessProblem
import dev.quantumbagel.autobahn.link.state.DiagnosisCode

/** The car connection as somebody would say it: what happened and what helps, without a code or a word of the protocol. */
internal object ConnectionWords {
    @StringRes
    fun now(phase: Phase, wireless: Boolean, black: Boolean = false): Int = if (black) R.string.own_connected_black else when (phase) {
        Phase.PROJECTING -> if (wireless) R.string.own_connected_wireless else R.string.own_connected_cable
        Phase.WAITING_FOR_CAR_SCREEN -> R.string.own_connected_hidden
        Phase.RECONNECTING -> R.string.own_reconnecting
        Phase.IDLE, Phase.ENDED, Phase.STOPPING -> R.string.own_not_connected
        Phase.WAITING_FOR_CAR, Phase.ASKING_PERMISSION, Phase.OPENING, Phase.CONNECTING -> R.string.own_connecting
    }

    /** Why [r] ended, and what to do. */
    @StringRes
    fun why(r: ConnectionRecord): Int {
        val wireless = r.transport == Transport.WIRELESS
        r.wirelessProblem?.let { problem ->
            return when (problem) {
                WirelessProblem.BLUETOOTH_OFF -> R.string.own_why_bluetooth_off
                WirelessProblem.WIFI_OFF -> R.string.own_why_wifi_off
                WirelessProblem.WIFI_LOST -> R.string.own_why_out_of_reach
                WirelessProblem.PERMISSION, WirelessProblem.START_REFUSED -> R.string.own_why_not_allowed
                WirelessProblem.TIMEOUT, WirelessProblem.RADIO_LOST -> R.string.own_why_wireless
            }
        }
        // The stop that followed a picture the phone couldn't make is not what happened.
        if (r.pictureProblem != null) return R.string.own_why_picture
        return when (r.code) {
            DiagnosisCode.STOPPED_BY_USER -> R.string.own_why_you
            DiagnosisCode.HEAD_UNIT_ENDED -> R.string.own_why_car
            DiagnosisCode.DETACHED -> if (wireless) R.string.own_why_out_of_reach else R.string.own_why_unplugged
            DiagnosisCode.TRANSPORT_FAILURE -> if (wireless) R.string.own_why_wireless else R.string.own_why_cable
            DiagnosisCode.HEAD_UNIT_SILENT -> if (wireless) R.string.own_why_silent_wireless else R.string.own_why_silent
            DiagnosisCode.ACCESSORY_NOT_OFFERED -> R.string.own_why_other_app
            DiagnosisCode.PERMISSION_DENIED -> R.string.own_why_denied
            DiagnosisCode.NO_VERSION_REQUEST -> R.string.own_why_not_started
            DiagnosisCode.IDENTITY_REJECTED, DiagnosisCode.NO_IDENTITY -> R.string.own_why_certificate
            null -> if (wireless) R.string.own_why_wireless else R.string.own_why_understood
            else -> if (wireless) R.string.own_why_silent_wireless else R.string.own_why_understood
        }
    }
}
