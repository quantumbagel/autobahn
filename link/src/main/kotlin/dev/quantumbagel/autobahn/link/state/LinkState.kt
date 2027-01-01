// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.link.state

/** Steps of a session after the transport is open, in order. [doing] completes "while …" in a diagnosis sentence. */
enum class SessionStage(val doing: String) {
    AWAITING_VERSION("waiting for your car to start"),
    HANDSHAKE("setting up encryption"),
    AUTH("waiting for your car to accept the certificate"),
    DISCOVERY("asking what your car supports"),
    CHANNELS("opening the display, controls and audio"),
    DISPLAY("waiting for your car's display"),
    STREAMING("showing on your car display"),
}

/**
 * Every way a link can end, plus the one hint. Codes are stable (logs, support, tests) and are shown apart from the
 * sentence, only under the app's connection details. Each sentence says what happened in plain words, short enough to
 * show a driver; what to do is added by the explainer on the phone. [failure] is false for outcomes that are not
 * faults (the user stopped, the car was unplugged).
 */
enum class DiagnosisCode(val code: String, val failure: Boolean, private val text: String) {
    ACCESSORY_NOT_OFFERED(
        "L01",
        true,
        "Your car didn't hand over the connection. Another app, such as Android Auto, may have taken it.",
    ),
    PERMISSION_DENIED("L02", true, "USB access to your car was denied."),
    NO_VERSION_REQUEST("L03", true, "The USB connection opened, but your car never started."),
    VERSION_MISMATCH("L04", true, "Your car asked for a protocol version Autobahn doesn't support."),
    IDENTITY_REJECTED("L05", true, "Your car rejected the certificate."),
    NO_IDENTITY("L06", true, "There's no usable certificate."),
    TRANSPORT_FAILURE("L07", true, "The connection failed while %s."),
    NEGOTIATION_STALLED("L08", true, "Your car stopped answering while %s."),
    DISPLAY_NEVER_READY("L09", true, "Your car never made its display available."),
    FRAMES_NOT_ACKNOWLEDGED("L10", true, "Your car never confirmed the picture. Its display may be blank."),
    INPUT_NOT_WORKING(
        "L11",
        false,
        "No touch input from your car display yet. If tapping does nothing, reconnect.",
    ),
    HEAD_UNIT_SILENT("L12", true, "The connection dropped. Your car stopped responding."),
    HEAD_UNIT_ENDED("L13", false, "Your car ended the connection."),
    PROTOCOL_ERROR("L14", true, "Your car sent data Autobahn couldn't read while %s."),
    DETACHED("L15", false, "Your car was disconnected."),
    STOPPED_BY_USER("L16", false, "You disconnected."),
    ;

    fun sentence(stage: SessionStage?): String = if ("%s" in text) text.format(stage?.doing ?: "connecting") else text
}

/**
 * Why a link ended (or, for [DiagnosisCode.INPUT_NOT_WORKING], a hint while it runs). [detail] is for logs only: it may
 * quote an exception or the car. [cause] says the same as a fixed word, for what is stored or shared.
 */
data class Diagnosis(
    val code: DiagnosisCode,
    val stage: SessionStage? = null,
    val detail: String? = null,
    val cause: Cause? = null,
) {
    val sentence: String get() = code.sentence(stage)

    override fun toString(): String =
        "${code.code} ${code.name}${stage?.let { " at $it" } ?: ""}${detail?.let { ": $it" } ?: ""}"
}

/**
 * Where a link is. One value for the whole lifetime from "a car may be there" to the end. `attempt` counts the
 * reconnects since the connection last held for a while (0: none), and `after` is the drop they are for.
 */
sealed interface LinkState {
    data object Idle : LinkState

    /** Something says a car is connected (USB attached, or the user asked) but Android has not offered the accessory. */
    data object WaitingForAccessory : LinkState

    data object WaitingForPermission : LinkState

    data class Opening(val attempt: Int = 0, val after: Diagnosis? = null) : LinkState

    data class Connecting(val stage: SessionStage, val attempt: Int = 0, val after: Diagnosis? = null) : LinkState

    /** Video may flow. [hint] is set when touch seems lost; it is not a failure. */
    data class Streaming(val videoFocused: Boolean, val hint: Diagnosis? = null, val attempt: Int = 0) : LinkState

    /** [latest]: what just ended, the connection itself or the last attempt to bring it back. */
    data class Reconnecting(
        val attempt: Int, val delayMillis: Long, val after: Diagnosis, val latest: Diagnosis = after,
    ) : LinkState

    /** Goodbye sent, waiting for the answer. A hint raised while streaming is kept for the end, and so is the [stage] it was stopped in. */
    data class Stopping(val hint: Diagnosis? = null, val stage: SessionStage? = null) : LinkState

    /** [attempts]: how many reconnects were tried for [diagnosis] before giving up; [latest] is how the last one ended. */
    data class Ended(
        val diagnosis: Diagnosis, val hint: Diagnosis? = null, val attempts: Int = 0, val latest: Diagnosis = diagnosis,
    ) : LinkState

    val isLive: Boolean get() = this !is Idle && this !is Ended

    /** Which reconnect after a drop this is about, 0 for none. */
    val reconnect: Int
        get() = when (this) {
            is Reconnecting -> attempt
            is Opening -> attempt
            is Connecting -> attempt
            is Streaming -> attempt
            else -> 0
        }

    /** A dropped connection is being brought back: waiting for the next attempt, or in the middle of one. */
    val isReconnecting: Boolean
        get() = when (this) {
            is Reconnecting -> true
            is Opening -> attempt > 0
            is Connecting -> attempt > 0
            else -> false
        }
}
