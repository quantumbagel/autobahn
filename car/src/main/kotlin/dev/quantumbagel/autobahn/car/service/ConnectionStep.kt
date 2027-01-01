// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.service

import dev.quantumbagel.autobahn.car.output.OutputProblem
import dev.quantumbagel.autobahn.link.state.Diagnosis
import dev.quantumbagel.autobahn.link.state.DiagnosisCode
import dev.quantumbagel.autobahn.link.state.LinkState
import dev.quantumbagel.autobahn.link.state.SessionStage
import dev.quantumbagel.autobahn.link.timeline.Mark

/**
 * What a connection goes through, as somebody at the car would tell it: the [CABLE] (or the wireless setup), the car's first
 * word, the certificate, and the first picture the car confirms.
 */
enum class ConnectionStep { CABLE, HELLO, CERTIFICATE, PICTURE }

/**
 * The step at which a connection that ended with [end] got stuck; null when a picture had come, or when the person broke it off
 * before there could be one. A car that hangs up counts, and so does a screen that stayed black until somebody gave up.
 *
 * [attempts]: the reconnects tried after a drop. [pictureCame] is then about the last of them, not about the connection that dropped.
 */
internal fun brokenStep(end: Diagnosis, attempts: Int, pictureCame: Boolean, output: OutputProblem? = null): ConnectionStep? {
    if (output != null) return ConnectionStep.PICTURE
    val stage = end.stage
    return when (end.code) {
        DiagnosisCode.ACCESSORY_NOT_OFFERED, DiagnosisCode.PERMISSION_DENIED -> ConnectionStep.CABLE
        DiagnosisCode.NO_VERSION_REQUEST, DiagnosisCode.VERSION_MISMATCH -> ConnectionStep.HELLO
        DiagnosisCode.NO_IDENTITY, DiagnosisCode.IDENTITY_REJECTED -> ConnectionStep.CERTIFICATE
        DiagnosisCode.DISPLAY_NEVER_READY, DiagnosisCode.FRAMES_NOT_ACKNOWLEDGED -> ConnectionStep.PICTURE
        else -> when {
            stage == null || end.code == DiagnosisCode.STOPPED_BY_USER && stage < SessionStage.DISPLAY -> null
            stage == SessionStage.AWAITING_VERSION -> ConnectionStep.HELLO
            stage <= SessionStage.AUTH -> ConnectionStep.CERTIFICATE
            stage < SessionStage.STREAMING || attempts == 0 && !pictureCame -> ConnectionStep.PICTURE
            else -> null
        }
    }
}

/** The car confirmed a picture in the latest session. */
val ProjectionState.pictureCame: Boolean get() = timeline.any { it.first == Mark.FIRST_FRAME_ACKNOWLEDGED }

/** [brokenStep] of the connection that ended last; null while one runs. */
val ProjectionState.brokenAt: ConnectionStep?
    get() = (link as? LinkState.Ended)?.let { brokenStep(it.diagnosis, it.attempts, pictureCame, outputProblem) }

/**
 * Everything worked up to the picture, and none has come: the car hasn't switched to us, or it has and confirms nothing. Once it
 * has shown one, a car in front of its own screen is showing its camera or radio.
 */
val ProjectionState.stillBlack: Boolean
    get() = link.isLive && !pictureCame &&
            (phase == Phase.WAITING_FOR_CAR_SCREEN || phase == Phase.PROJECTING && timeline.any { it.first == Mark.DISPLAY_READY })
