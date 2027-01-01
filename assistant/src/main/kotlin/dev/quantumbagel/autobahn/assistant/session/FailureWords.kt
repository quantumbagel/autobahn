// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.session

import dev.quantumbagel.autobahn.assistant.provider.FailureKind

/**
 * The short line a voice turn says when its provider request failed: one sentence, since it is heard. The
 * Talk surface shows a longer sentence that says what to do (the Android module's string resources, by the same kind).
 */
object FailureWords {
    fun spoken(failure: TurnFailure): String = when (failure.kind) {
        FailureKind.AUTH -> "Your assistant key wasn't accepted. Check it in Settings."
        FailureKind.NO_CREDIT -> "Your AI account has no credit left."
        FailureKind.NOT_FOUND -> "The assistant's address or model wasn't found. Check it in Settings."
        FailureKind.RATE_LIMITED -> if (failure.changedBeforeFailure) {
            "The assistant is busy. Changes already made stay in place."
        } else "The assistant is busy. Try again in a moment."
        FailureKind.SERVER_ERROR -> "The assistant service has a problem."
        FailureKind.HTTP_STATUS -> "The assistant service refused the request."
        FailureKind.NETWORK -> "Couldn't reach the assistant. Simple commands like \"open Maps\" still work."
        FailureKind.TIMEOUT -> "That took too long, so I stopped."
        FailureKind.MALFORMED_RESPONSE -> "The assistant's answer couldn't be read."
        FailureKind.TOO_LARGE -> "The assistant's answer was too long."
        FailureKind.TRUNCATED -> "The reply was cut off."
        FailureKind.CONTENT_FILTERED -> "The reply was withheld."
        FailureKind.PROVIDER_ERROR -> "The assistant service reported an error."
        FailureKind.CANCELLED -> "The assistant service cancelled the request."
        FailureKind.NOT_CONFIGURED -> "The assistant isn't set up."
        FailureKind.INTERNAL, FailureKind.SCRIPT_EXHAUSTED -> "Something went wrong. Nothing more was done."
    }

    /** What a voice turn says when the tool-call loop reached its bound. */
    const val BOUNDED: String = "I stopped. That took too many steps."
}
