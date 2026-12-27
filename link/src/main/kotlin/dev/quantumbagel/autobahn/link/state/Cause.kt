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

        /** The car's TLS alert, as a [TlsAlert] ordinal when it is a known one. */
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
        if (what == What.TLS_ALERT_FROM_CAR) first?.let { TlsAlert.entries.getOrNull(it) }?.let { append(' ').append(it) }
        else listOfNotNull(first, second).takeIf { it.isNotEmpty() }?.let { append(it.joinToString(".", " ")) }
    }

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

        internal fun ofHandshake(e: SecureChannelException): Cause =
            if (e.peerAlert) Cause(What.TLS_ALERT_FROM_CAR, TlsAlert.named(e.message)?.ordinal) else Cause(What.TLS_FAILED_HERE)
    }
}

/** TLS alerts (RFC 5246 7.2) that say something about why a car refused. Append only: ordinals are stored. */
enum class TlsAlert {
    CLOSE_NOTIFY, UNEXPECTED_MESSAGE, HANDSHAKE_FAILURE, NO_CERTIFICATE, BAD_CERTIFICATE, UNSUPPORTED_CERTIFICATE,
    CERTIFICATE_REVOKED, CERTIFICATE_EXPIRED, CERTIFICATE_UNKNOWN, ILLEGAL_PARAMETER, UNKNOWN_CA, ACCESS_DENIED,
    DECODE_ERROR, DECRYPT_ERROR, PROTOCOL_VERSION, INSUFFICIENT_SECURITY, INTERNAL_ERROR, UNSUPPORTED_EXTENSION;

    companion object {
        /** The alert a TLS library's [message] names, in either spelling ("certificate_unknown", "…_ALERT_UNKNOWN_CA"). */
        internal fun named(message: String?): TlsAlert? {
            val text = message?.uppercase()?.replace(' ', '_') ?: return null
            return entries.filter { it.name in text }.maxByOrNull { it.name.length }
        }
    }
}
