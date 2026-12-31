// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.talk

import android.content.Context
import android.media.AudioManager
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.assistant.port.PhoneControlsPort
import dev.quantumbagel.autobahn.assistant.port.PhoneSurroundings
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/**
 * The phone's media volume, as far as Android lets any app change it. Other apps' sound reaches a car over Bluetooth or a cable of its
 * own, never through Autobahn, so it follows this volume, and after that the car's knob. What Autobahn says itself goes to the car as
 * samples and follows only the knob.
 */
internal class PhoneControls(private val context: Context, private val around: () -> PhoneSurroundings) : PhoneControlsPort {
    private val audio = context.getSystemService(AudioManager::class.java)

    override fun surroundings() = around()

    override fun obstacle(): String? = if (audio.isVolumeFixed) context.getString(R.string.phone_volume_fixed) else null

    override fun volume(): Int = if (audio.isStreamMute(MUSIC)) 0 else (audio.getStreamVolume(MUSIC) * 100f / audio.getStreamMaxVolume(MUSIC)).roundToInt()

    override suspend fun setVolume(percent: Int) {
        val step = (percent * audio.getStreamMaxVolume(MUSIC) / 100f).roundToInt()
        try {
            // The least there is, not silence, where somebody asked for 3 percent.
            audio.setStreamVolume(MUSIC, if (percent > 0) step.coerceAtLeast(1) else 0, 0)
            if (percent > 0 && audio.isStreamMute(MUSIC)) audio.adjustStreamVolume(MUSIC, AudioManager.ADJUST_UNMUTE, 0)
        } catch (_: SecurityException) {
            // Do Not Disturb can forbid it. How loud it is now says so.
        }
        delay(SETTLE_MS)
    }

    private companion object {
        const val MUSIC = AudioManager.STREAM_MUSIC

        /** Android changes it elsewhere and answers before it has. */
        const val SETTLE_MS = 200L
    }
}
