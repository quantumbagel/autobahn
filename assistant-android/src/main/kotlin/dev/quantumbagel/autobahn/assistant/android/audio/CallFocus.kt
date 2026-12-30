// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.audio

/**
 * While the phone rings or a call goes on, the sound is the call's, and Android refuses it to everybody else. Somebody who presses Talk
 * then wants to say "answer" or "hang up". So the microphone opens without asking for the sound, which stays as it is, and nothing is
 * said into the call.
 */
internal class CallFocus(private val focus: AudioFocus, private val calling: () -> Boolean) : AudioFocus {
    override fun request(purpose: FocusPurpose, onLoss: () -> Unit): Boolean =
        if (calling()) purpose == FocusPurpose.CAPTURE else focus.request(purpose, onLoss)

    override fun abandon() = focus.abandon()
}
