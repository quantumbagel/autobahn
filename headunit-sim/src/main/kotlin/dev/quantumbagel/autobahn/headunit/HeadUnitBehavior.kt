// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.headunit

import dev.quantumbagel.autobahn.link.message.AudioFocusNotification
import dev.quantumbagel.autobahn.link.message.KeyCode

/**
 * How a simulated head unit behaves, apart from its shape ([HeadUnitProfile]). [BENCH_LIKE] is what the simulator always
 * did, written from the same notes as the phone side, so the two agree by construction; it stays the default.
 * [REAL_SHAPED] behaves as the earlier project's evidence says one real car did (see `link/PROVENANCE.md`): it is
 * derived from that evidence about one car and is **not** a car.
 */
data class HeadUnitBehavior(
    val name: String,
    /**
     * Name the video codec on each video format (field 10 of a video configuration) and not on the display's sink
     * (field 1), as the earlier project's car and Google's desktop head unit do. False: on the sink only.
     */
    val codecOnFormatsOnly: Boolean = false,
    /**
     * Also offer the standard landscape formats smaller than the profile's frame (1280×720, 800×480), after it, each
     * with margins that keep the profile's picture shape, as a unit that lists several formats does.
     */
    val smallerFormats: Boolean = false,
    /** Accept every format offered, so the phone chooses. False: the first one only. */
    val acceptsEveryFormat: Boolean = false,
    /** Acknowledge codec configuration messages like pictures. The earlier project's car never did. */
    val ackCodecConfig: Boolean = true,
    /** The session number in video acknowledgements; null: the one the phone's start named. */
    val videoAckSessionId: Int? = null,
    /** How long after the phone's video start the car grants video focus (0: at once), unless the faults say never. */
    val focusDelayMillis: Long = 0,
    /** The session number the microphone response names (null: none, as a unit that leaves out a zero). */
    val microphoneSessionId: Int? = 1,
    /**
     * Send the next microphone piece only after an acknowledgement carrying [microphoneSessionId] (0 when null), as a
     * source holding the phone to its window of one would; false: send on regardless, the simulator's old way.
     */
    val microphoneMatchesAcks: Boolean = false,
    /**
     * Send auth complete encrypted, at once after the handshake. Which form real units use is not known (aasdk-based
     * ones send it in the clear); the phone accepts both.
     */
    val authCompleteEncrypted: Boolean = false,
    /** The focus state that answers the phone's audio focus request (a release is always answered with loss). */
    val audioFocusGrant: Int = AudioFocusNotification.GAIN,
    /** The answer to a request to play while the car lowers its own audio; null: [audioFocusGrant], as to any other. */
    val duckingFocusGrant: Int? = null,
    /** Keys [SimulatedHeadUnit.key] sends as a press with no release (the car's Talk key did). */
    val keysWithoutRelease: Set<Int> = emptySet(),
    /** The media audio sink's acknowledgement window; null: the profile's `ackWindow`, as for video. */
    val audioAckWindow: Int? = null,
    /**
     * Offer the services Autobahn does not use (vendor-extension-like, Bluetooth-like, a second media sink kept for
     * guidance) and fill top-level fields it does not read (16, shaped like a ping configuration) and the head-unit
     * info block (17), as a real list does; every value synthetic.
     */
    val extraServices: Boolean = false,
    /**
     * Send what a real unit sends unasked: an unsolicited audio focus loss (its own audio has the speakers) and an
     * unknown control id after the service list, an unknown id on the display once it is open, and an audio underflow
     * after the first audio data.
     */
    val unsolicitedNotifications: Boolean = false,
) {
    companion object {
        /** The simulator as it always was: what our notes (and the Mac bench) describe. */
        val BENCH_LIKE: HeadUnitBehavior = HeadUnitBehavior(name = "bench-like")

        /**
         * Shaped like the earlier project's car, from structure and behaviour only. Where the evidence is silent
         * (whether auth complete comes encrypted, which number its video acknowledgements carry, what its microphone
         * answer names), the value that tests the phone's harder path is chosen.
         */
        val REAL_SHAPED: HeadUnitBehavior = HeadUnitBehavior(
            name = "real-shaped",
            codecOnFormatsOnly = true,
            smallerFormats = true,
            ackCodecConfig = false,
            videoAckSessionId = 0,
            focusDelayMillis = 1_500,
            microphoneSessionId = 5,
            microphoneMatchesAcks = true,
            authCompleteEncrypted = true,
            keysWithoutRelease = setOf(KeyCode.SEARCH),
            audioAckWindow = 20,
            extraServices = true,
            unsolicitedNotifications = true,
        )
    }
}
