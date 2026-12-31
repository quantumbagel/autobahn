// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.usb

import dev.quantumbagel.autobahn.car.output.OutputProblem
import dev.quantumbagel.autobahn.car.service.ForegroundRefusal
import dev.quantumbagel.autobahn.link.state.Diagnosis
import dev.quantumbagel.autobahn.link.state.DiagnosisCode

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
 * what to do, each one short sentence. [code] is kept apart from the words: the app shows it only in Recent connections
 * and among a car's technical details.
 */
data class Explanation(val code: String, val title: String, val sentence: String, val actions: List<String>)

/**
 * Turns how a link ended plus the USB steps observed into words for the phone screen. The point is that the early USB
 * failures stay **distinct**: never handed over (L01, with sub-cases), refused permission (L02), opened but silent
 * (L03), and the later protocol stages.
 */
object UsbExplainer {
    private const val REPORT =
        "If it keeps happening, share the report under Recent connections. It contains no personal data."

    /** [otherHandlers]: labels of other installed apps that declare the accessory intent (package visibility permitting). */
    fun explain(
        diagnosis: Diagnosis,
        observations: List<UsbObservation>,
        otherHandlers: List<String> = emptyList()
    ): Explanation {
        val code = diagnosis.code.code
        return when (diagnosis.code) {
            DiagnosisCode.ACCESSORY_NOT_OFFERED -> notOffered(code, observations, otherHandlers)
            DiagnosisCode.PERMISSION_DENIED -> permission(code, diagnosis, observations)

            DiagnosisCode.NO_VERSION_REQUEST -> Explanation(
                code, "Your car didn't start", diagnosis.sentence,
                listOf(
                    "Check that phone projection is enabled in your car's settings.",
                    "Unplug, wait a few seconds, then plug in again.",
                ),
            )

            DiagnosisCode.IDENTITY_REJECTED -> Explanation(
                code, "Certificate rejected", diagnosis.sentence,
                listOf("Check that you imported the right certificate for your car."),
            )

            DiagnosisCode.NO_IDENTITY -> Explanation(
                code, "No certificate", diagnosis.sentence,
                listOf("Import a valid certificate, then connect again."),
            )

            DiagnosisCode.FRAMES_NOT_ACKNOWLEDGED -> Explanation(
                code, "Picture not confirmed", diagnosis.sentence,
                listOf("Connect again. $REPORT"),
            )

            DiagnosisCode.DETACHED, DiagnosisCode.STOPPED_BY_USER, DiagnosisCode.HEAD_UNIT_ENDED ->
                Explanation(code, "Disconnected", diagnosis.sentence, emptyList())

            else -> Explanation(code, "Connection problem", diagnosis.sentence, listOf("Unplug and plug in again."))
        }
    }

    /** The car refused a certificate that was made on this phone, which is what most cars are expected to do. */
    fun selfMadeRefused(): Explanation = Explanation(
        DiagnosisCode.IDENTITY_REJECTED.code, "Certificate rejected",
        "Your car doesn't accept the certificate made on this phone.",
        listOf(
            "Production cars usually refuse one. Import a certificate you're allowed to use.",
            "If this is your own receiver, export this phone's certificate under Certificate and set the receiver to accept it.",
        ),
    )

    /** [e] told as a connection that dropped and could not be brought back; [again] is what to do when [e] has no advice. */
    fun notReconnected(e: Explanation, again: String): Explanation = e.copy(
        title = "Connection lost", sentence = "${e.sentence} Reconnecting didn't work.", actions = e.actions.ifEmpty { listOf(again) },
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
