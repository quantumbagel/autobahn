// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.usb

import dev.quantumbagel.autobahn.car.output.OutputProblem
import dev.quantumbagel.autobahn.car.service.ConnectionStep
import dev.quantumbagel.autobahn.car.service.ForegroundRefusal
import dev.quantumbagel.autobahn.car.service.IdentityAtStart
import dev.quantumbagel.autobahn.link.state.Cause
import dev.quantumbagel.autobahn.link.state.Diagnosis
import dev.quantumbagel.autobahn.link.state.DiagnosisCode
import dev.quantumbagel.autobahn.link.state.SessionStage
import dev.quantumbagel.autobahn.link.state.TlsAlert

/** The strings a projection head unit announces. Kept in sync with `res/xml/car_accessory_filter.xml` (tested). */
object AccessoryFilter {
    const val MANUFACTURER: String = "Android"
    val MODELS: List<String> = listOf("Android Auto", "Android Open Automotive Protocol")

    fun matches(manufacturer: String?, model: String?): Boolean = manufacturer == MANUFACTURER && model in MODELS
}

/** Non-secret description of an accessory, for diagnostics. */
data class AccessoryFacts(val manufacturer: String?, val model: String?, val version: String?) {
    val matches: Boolean get() = AccessoryFilter.matches(manufacturer, model)
}

/** Each step on the phone side of USB acquisition that the app can actually observe. */
sealed interface UsbObservation {
    /** Android started our attach activity. [facts] null = the intent carried no accessory. */
    data class AttachIntent(val facts: AccessoryFacts?, val permitted: Boolean) : UsbObservation

    /** The user asked "Look for a connected car". [found] lists `UsbManager.accessoryList`. */
    data class Scan(val found: List<AccessoryFacts>, val permitted: Boolean?) : UsbObservation

    data object PermissionRequested : UsbObservation
    /** How the permission request ended ([PermissionOutcome]; already granted counts as [PermissionOutcome.GRANTED]). */
    data class PermissionAnswered(val outcome: PermissionOutcome) : UsbObservation {
        val granted: Boolean get() = outcome == PermissionOutcome.GRANTED
    }
    /** [reuseRefused]: not even tried, because a session already used this connection without a replug since. */
    data class OpenResult(val opened: Boolean, val reuseRefused: Boolean = false) : UsbObservation
    data object DetachBroadcast : UsbObservation

    /** The attach storm guard refused to start another session by itself. */
    data object AttachThrottled : UsbObservation

    /** An attach was not acted on ([AttachVerdict.LINK_LIVE]: noted while a session runs; otherwise not verified). */
    data class AttachIgnored(val verdict: AttachVerdict) : UsbObservation
}

/**
 * A user-facing explanation: [title] says what happened in a few words, [sentence] in one plain sentence, [actions]
 * what to do, each one short sentence. [worked] goes on from the title, with how far it came; null: [sentence] does. [code] is kept apart from the words: the app shows it only in Recent connections
 * and among a car's technical details.
 */
data class Explanation(val code: String, val title: String, val sentence: String, val actions: List<String>, val worked: String? = null)

/**
 * Turns how a link ended plus the USB steps observed into words for the phone screen. The point is that the early USB
 * failures stay **distinct**: never handed over (L01, with sub-cases), refused permission (L02), opened but silent
 * (L03), and the later protocol stages.
 */
object UsbExplainer {
    private const val REPORT =
        "If it keeps happening, use Report a problem under Recent connections."
    private const val NO_PICTURE = "No picture came"
    private const val TOOK_CERTIFICATE = "Your car took the certificate."

    /**
     * [otherHandlers]: labels of other installed apps that declare the accessory intent (package visibility permitting).
     * [step]: where it got stuck, null when it worked until then or was broken off. [identity]: the certificate it started with.
     */
    fun explain(
        diagnosis: Diagnosis,
        observations: List<UsbObservation>,
        otherHandlers: List<String> = emptyList(),
        step: ConnectionStep? = null,
        identity: IdentityAtStart? = null,
    ): Explanation {
        val code = diagnosis.code.code
        return when (diagnosis.code) {
            DiagnosisCode.ACCESSORY_NOT_OFFERED -> notOffered(code, observations, otherHandlers)
            DiagnosisCode.PERMISSION_DENIED -> permission(code, diagnosis, observations)

            DiagnosisCode.NO_VERSION_REQUEST -> Explanation(
                code, "Your car never started", diagnosis.sentence,
                listOf("Turn on phone projection in your car's settings, then plug in again."),
                worked = "The cable works, but your car didn't say a word.",
            )

            DiagnosisCode.IDENTITY_REJECTED -> refused(code, diagnosis)
            DiagnosisCode.NO_IDENTITY -> noIdentity(code, diagnosis, identity)

            DiagnosisCode.DISPLAY_NEVER_READY -> Explanation(
                code, NO_PICTURE, diagnosis.sentence, listOf("Send us the report. It says what your car offers."),
                worked = "$TOOK_CERTIFICATE Then it didn't make its display available.",
            )

            DiagnosisCode.FRAMES_NOT_ACKNOWLEDGED -> {
                val again = listOf("Unplug, wait a few seconds, then plug in again. If it happens again, send us the report.")
                if (diagnosis.cause?.what == Cause.What.PICTURE_NO_LONGER_CONFIRMED) {
                    Explanation(code, "The picture stopped", "Your car stopped confirming the picture.", again)
                } else Explanation(code, NO_PICTURE, diagnosis.sentence, again, worked = "$TOOK_CERTIFICATE Then it never confirmed a picture.")
            }

            DiagnosisCode.NEGOTIATION_STALLED -> Explanation(
                code, "Your car stopped answering", diagnosis.sentence, listOf("Unplug and plug in again. $REPORT"),
            )

            DiagnosisCode.DETACHED, DiagnosisCode.STOPPED_BY_USER, DiagnosisCode.HEAD_UNIT_ENDED -> ended(code, diagnosis, step)

            else -> Explanation(code, "Connection problem", diagnosis.sentence, listOf("Unplug and plug in again."))
        }
    }

    /** The car (or this phone) ended the handshake. Only the car's own word about the certificate is told as being about its date. */
    private fun refused(code: String, diagnosis: Diagnosis): Explanation = when {
        diagnosis.cause?.alert == TlsAlert.CERTIFICATE_EXPIRED -> Explanation(
            code, EXPIRED, "Your car says that the certificate has expired.",
            listOf("Import a newer one. If yours is still valid, check the date in your car."),
        )

        // Nobody refused anything: the two sides found no encryption they share.
        diagnosis.cause?.what == Cause.What.TLS_FAILED_HERE -> Explanation(
            code, "Encryption didn't work", "Your car and your phone couldn't agree on encryption.",
            listOf("Send us the report. It says what your car offered."),
        )

        else -> Explanation(
            code, "Your car refused the certificate", diagnosis.sentence,
            listOf("Nothing else will change that, only another certificate."),
            worked = "The cable and the first hello worked.",
        )
    }

    private fun noIdentity(code: String, diagnosis: Diagnosis, identity: IdentityAtStart?): Explanation = when (identity) {
        IdentityAtStart.EXPIRED -> Explanation(
            code, EXPIRED, "It's past its date, so your car wouldn't take it.", listOf("Import one that's still valid."),
        )

        IdentityAtStart.NOT_YET_VALID -> Explanation(
            code, "Your certificate isn't valid yet", "It starts later than today's date on this phone.",
            listOf("Check your phone's date, or import another certificate."),
        )

        else -> Explanation(code, "No certificate", diagnosis.sentence, listOf("Import a valid certificate, then connect again."))
    }

    private const val EXPIRED = "Your certificate has expired"

    /** Nobody reported a fault. Before there was a picture that is one all the same, and [step] says how far it came. */
    private fun ended(code: String, diagnosis: Diagnosis, step: ConnectionStep?): Explanation {
        if (step == null) return Explanation(code, "Disconnected", diagnosis.sentence, emptyList())
        val byCar = diagnosis.code == DiagnosisCode.HEAD_UNIT_ENDED
        // A cable that is pulled out of a black screen looks like a car that hangs up there. The black screen is what matters.
        if (!byCar && step == ConnectionStep.PICTURE && diagnosis.stage.let { it == null || it >= SessionStage.DISPLAY }) return Explanation(
            code, NO_PICTURE, "Your car never showed the picture.",
            listOf("Next time, open Android Auto on your car's screen. If it stays black, send us the report."), worked = TOOK_CERTIFICATE,
        )
        val until = when (step) {
            ConnectionStep.CABLE, ConnectionStep.HELLO -> "before saying a word"
            ConnectionStep.CERTIFICATE -> "while checking the certificate"
            ConnectionStep.PICTURE -> "before the first picture"
        }
        val report = listOf("Send us the report. It says exactly where it stopped.")
        // Without a goodbye or a stream that ended, Android only said that the car is gone.
        return if (byCar || diagnosis.cause != null) Explanation(code, "Your car hung up", "Your car ended the connection $until.", report, worked = "It stopped $until.")
        else Explanation(code, "The connection broke off", "Your car hung up $until, or the cable came out.", report)
    }

    /** The car refused a certificate that was made on this phone, which is what most cars are expected to do. */
    fun selfMadeRefused(): Explanation = Explanation(
        DiagnosisCode.IDENTITY_REJECTED.code, "Your car refused the certificate",
        "Your car doesn't accept the certificate made on this phone.",
        listOf("Production cars usually refuse one. Import a certificate you're allowed to use."),
    )

    /** [e] told as a connection that dropped and could not be brought back; [again] is what to do when [e] has no advice. */
    fun notReconnected(e: Explanation, again: String): Explanation = e.copy(
        title = "Connection lost", worked = null, sentence = "${e.sentence} Reconnecting didn't work.", actions = e.actions.ifEmpty { listOf(again) },
    )

    /**
     * Android would not start (or keep in the foreground) the service that runs the car connection: no session began,
     * so this is told as an L01 (the car's connection never reached Autobahn), with the reason.
     */
    fun foregroundRefused(reason: ForegroundRefusal): Explanation {
        val code = DiagnosisCode.ACCESSORY_NOT_OFFERED.code
        val title = "Android didn't let Autobahn start"
        return when (reason) {
            ForegroundRefusal.NOT_ALLOWED_FROM_BACKGROUND -> Explanation(
                code, title, "Android blocked the connection because Autobahn was in the background.",
                listOf(
                    "Open Autobahn and tap Connect via USB.",
                    "Or unplug, unlock your phone and plug in again.",
                ),
            )

            ForegroundRefusal.MISSING_PREREQUISITE -> Explanation(
                code, title, "Android stopped the connection because Autobahn had no USB access to your car yet.",
                listOf("Unplug and plug in again. When Android asks which app to use, choose Autobahn and allow it."),
            )

            ForegroundRefusal.FAILED -> Explanation(
                code, title, "Android refused to start the car connection.",
                listOf("Unplug and plug in again. $REPORT"),
            )
        }
    }

    /**
     * The phone could not make the picture the car asked for (H.264 Baseline at the car's size), so Autobahn stopped
     * rather than send a stream the car's decoder may reject. Told in the L09 family (the car's screen never became
     * Autobahn's), naming the encoder for the report.
     */
    fun outputFailed(p: OutputProblem): Explanation {
        val code = DiagnosisCode.DISPLAY_NEVER_READY.code
        val title = when (p.kind) {
            OutputProblem.Kind.ENCODER_STOPPED, OutputProblem.Kind.SCREEN_FAILED -> "The picture stopped"
            else -> "This phone couldn't make the picture"
        }
        val report = "If it keeps happening, share the report under Recent connections. It names the video encoder" +
                "${p.encoder?.let { " ($it)" } ?: ""} and contains no personal data."
        val sentence = when (p.kind) {
            OutputProblem.Kind.NO_BASELINE_ENCODER ->
                "None of this phone's video encoders can make the format your car asked for (H.264 Baseline)."
            OutputProblem.Kind.STREAM_NOT_BASELINE ->
                "This phone's video encoder made a format other than H.264 Baseline, so it wasn't sent."
            OutputProblem.Kind.STREAM_WRONG_SIZE ->
                "This phone's video encoder made a picture of the wrong size for your car, so it wasn't sent."
            OutputProblem.Kind.STREAM_INCOMPLETE ->
                "This phone's video encoder didn't produce the setup data your car needs, so nothing was sent."
            OutputProblem.Kind.START_FAILED -> "Couldn't start the video encoder or the car display."
            OutputProblem.Kind.ENCODER_STOPPED ->
                "This phone's video encoder stopped and couldn't be restarted, so the connection ended."
            OutputProblem.Kind.SCREEN_FAILED ->
                "Autobahn stopped working on the car display, so the connection ended."
        }
        return Explanation(code, title, sentence, listOf("Unplug and plug in again.", report))
    }

    private fun permission(code: String, diagnosis: Diagnosis, obs: List<UsbObservation>): Explanation {
        val again = "Tick Always so Android doesn't ask again for this car."
        return when (obs.filterIsInstance<UsbObservation.PermissionAnswered>().lastOrNull()?.outcome) {
            PermissionOutcome.TIMED_OUT -> Explanation(
                code, "No one answered the USB prompt",
                "Android asked to let Autobahn use your car, but nobody answered within a minute.",
                listOf("Unplug and plug in again, then answer the prompt on the phone and choose Allow.", again),
            )

            PermissionOutcome.REQUEST_FAILED -> Explanation(
                code, "Android didn't ask for USB access",
                "Android didn't show the USB access prompt for your car.",
                listOf("Unplug and plug in again. When Android asks which app to open, choose Autobahn.", again),
            )

            else -> Explanation(
                code, "USB access denied", diagnosis.sentence,
                listOf("Unplug and plug in again, then tap Allow when Android asks.", again),
            )
        }
    }

    private fun notOffered(code: String, obs: List<UsbObservation>, others: List<String>): Explanation {
        val attach = obs.filterIsInstance<UsbObservation.AttachIntent>().lastOrNull()
        val scan = obs.filterIsInstance<UsbObservation.Scan>().lastOrNull()
        val reuse = obs.any { it is UsbObservation.OpenResult && it.reuseRefused }
        val openFailed = obs.any { it is UsbObservation.OpenResult && !it.opened }
        val seen = (attach?.facts?.let { listOf(it) } ?: emptyList()) + (scan?.found ?: emptyList())
        val defaultHelp = buildList {
            val who = if (others.isEmpty()) "the other app" else others.joinToString(" or ")
            add("If $who opens when you plug in, go to Settings > Apps > $who > Open by default > Clear default preferences.")
            add("Plug in again and choose Autobahn when Android asks.")
        }
        return when {
            UsbObservation.AttachThrottled in obs -> Explanation(
                code, "USB keeps reconnecting", "Automatic starts paused because the cable reconnected too often.",
                listOf("Check the cable and projection port, then tap Connect via USB."),
            )
            reuse -> Explanation(
                code, "Plug in again",
                "Your car needs a fresh USB connection to start again.",
                listOf("Unplug, wait a few seconds, then plug in again."),
            )

            openFailed -> Explanation(
                code, "Connection busy",
                "Android wouldn't open your car's USB connection for Autobahn. Another app may be using it.",
                defaultHelp,
            )

            seen.any { it.matches } -> Explanation(
                code, "USB setup didn't finish",
                "Android found your car, but the connection didn't finish opening.",
                listOf("Unlock the phone, check the certificate, then unplug and plug in again."),
            )

            seen.isNotEmpty() -> Explanation(
                code, "Not a car connection",
                "The USB device (${seen.first().manufacturer} / ${seen.first().model}) isn't a car that supports phone projection.",
                listOf("Use your car's phone projection USB port. Some ports only charge."),
            )

            else -> Explanation(
                code, "Connection not handed over", DiagnosisCode.ACCESSORY_NOT_OFFERED.sentence(null),
                defaultHelp + listOf(
                    "If your phone doesn't react when you plug in, the problem may be on the car's side. Check its phone projection settings.",
                ),
            )
        }
    }
}
