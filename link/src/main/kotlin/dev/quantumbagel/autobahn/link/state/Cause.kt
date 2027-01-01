// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.link.state

import dev.quantumbagel.autobahn.link.secure.SecureChannelException
import dev.quantumbagel.autobahn.link.transport.LinkTransportException
import dev.quantumbagel.autobahn.link.wire.WireError

/**
 * What exactly ended a link: a fixed word and at most two numbers of the protocol. Unlike [Diagnosis.detail], which may
 * quote an exception or the car, this holds no text from outside and may be stored and shared.
 */
data class Cause(val what: What, val first: Int? = null, val second: Int? = null) {
    enum class What {
        /** Android would not open the accessory, or the wireless setup gave no connection. */
        NOT_OPENED,

        /** Major and minor of the version the car asked for. */
        VERSION_REFUSED,
        VERSION_UNREADABLE,

        /** The car's TLS alert: a [TlsAlert] ordinal when it is a known one, else null and the alert's own number. */
        TLS_ALERT_FROM_CAR,
        TLS_FAILED_HERE,

        /** The status in the car's authentication answer. */
        AUTH_REFUSED,
        SERVICE_LIST_UNREADABLE,

        /** How many services the car listed. */
        NO_VIDEO_SERVICE,
        NO_MAIN_DISPLAY,
        NO_BASELINE_FORMAT,
        DISPLAY_CHANNEL_REFUSED,
        NO_DISPLAY_CONFIG,
        NO_USABLE_FORMAT,

        /** How many video messages were sent, none of them acknowledged. */
        PICTURE_NEVER_CONFIRMED,

        /** How many video messages were acknowledged before it stopped. */
        PICTURE_NO_LONGER_CONFIRMED,

        /** The reason number in the car's goodbye. */
        CAR_SAID_GOODBYE,
        GOODBYE_UNANSWERED,
        CLOSED_DURING_GOODBYE,
        STREAM_ENDED,
        STREAM_ENDED_IN_A_FRAME,
        WRITE_STALLED,
        STREAM_ERROR,
        MESSAGE_TOO_LARGE,
        MESSAGE_MALFORMED,
        TOO_MANY_MESSAGES,
        RECORD_UNREADABLE,
        INPUT_NOT_BOUND,
        NO_TOUCH_YET,
        INTERNAL_ERROR,
    }

    override fun toString(): String = buildString {
        append(what)
        val alert = alert
        if (alert != null) append(' ').append(alert)
        else listOfNotNull(first, second).takeIf { it.isNotEmpty() }?.let { append(it.joinToString(".", " ")) }
    }

    /** What the car's TLS said, when this is that and it is a known alert. */
    val alert: TlsAlert? get() = if (what == What.TLS_ALERT_FROM_CAR) first?.let(TlsAlert.entries::getOrNull) else null

    companion object {
        internal fun of(e: Throwable): Cause = Cause(
            when (e) {
                is LinkTransportException -> when (e.kind) {
                    LinkTransportException.Kind.PEER_CLOSED -> What.STREAM_ENDED
                    LinkTransportException.Kind.TRUNCATED -> What.STREAM_ENDED_IN_A_FRAME
                    LinkTransportException.Kind.WRITE_STALLED -> What.WRITE_STALLED
                    LinkTransportException.Kind.IO_ERROR, LinkTransportException.Kind.CLOSED_LOCALLY -> What.STREAM_ERROR
                }

                is WireError.TooLarge -> What.MESSAGE_TOO_LARGE
                is WireError.Malformed -> What.MESSAGE_MALFORMED
                is WireError.LimitExceeded -> What.TOO_MANY_MESSAGES
                is SecureChannelException -> What.RECORD_UNREADABLE
                else -> What.INTERNAL_ERROR
            },
        )

        internal fun ofHandshake(e: SecureChannelException): Cause {
            if (!e.peerAlert) return Cause(What.TLS_FAILED_HERE)
            val known = e.alert?.let(TlsAlert::numbered) ?: TlsAlert.named(e.message)
            return Cause(What.TLS_ALERT_FROM_CAR, known?.ordinal, e.alert.takeIf { known == null })
        }
    }
}

/** TLS alerts (RFC 5246 7.2) that say something about why a car refused. Append only: ordinals are stored. */
enum class TlsAlert(internal val number: Int) {
    CLOSE_NOTIFY(0), UNEXPECTED_MESSAGE(10), HANDSHAKE_FAILURE(40), NO_CERTIFICATE(41), BAD_CERTIFICATE(42),
    UNSUPPORTED_CERTIFICATE(43), CERTIFICATE_REVOKED(44), CERTIFICATE_EXPIRED(45), CERTIFICATE_UNKNOWN(46),
    ILLEGAL_PARAMETER(47), UNKNOWN_CA(48), ACCESS_DENIED(49), DECODE_ERROR(50), DECRYPT_ERROR(51), PROTOCOL_VERSION(70),
    INSUFFICIENT_SECURITY(71), INTERNAL_ERROR(80), UNSUPPORTED_EXTENSION(110);

    companion object {
        internal fun numbered(number: Int): TlsAlert? = entries.firstOrNull { it.number == number }

        /** The alert a TLS library's [message] names, in either spelling ("certificate_unknown", "…_ALERT_UNKNOWN_CA"). */
        internal fun named(message: String?): TlsAlert? {
            val text = message?.uppercase()?.replace(' ', '_') ?: return null
            return entries.filter { it.name in text }.maxByOrNull { it.name.length }
        }
    }
}
