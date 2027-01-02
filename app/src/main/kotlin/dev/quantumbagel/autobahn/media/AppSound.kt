// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.media

import android.content.Context
import android.media.AudioManager
import android.util.Log
import android.view.KeyEvent
import dev.quantumbagel.autobahn.assistant.android.ports.PlaybackRequests
import dev.quantumbagel.autobahn.car.audio.PhoneSound
import dev.quantumbagel.autobahn.link.message.AudioConfig
import dev.quantumbagel.autobahn.panes.CarNow
import dev.quantumbagel.autobahn.windows.WindowHost
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import java.io.FilterInputStream
import java.io.InputStream

/** The sound of the phone's apps for the car. App windows' helper catches it: an app of our own would have to ask each time. */
class AppSound(
    context: Context,
    private val windows: WindowHost,
    private val authorization: StateFlow<CarNow>,
    /** The Bluetooth address of the connected car, where it is known. */
    private val car: () -> String?,
) : PhoneSound {
    private val audio = context.getSystemService(AudioManager::class.java)

    private fun allowed(now: CarNow) = now.generation.takeIf { now.open == true }
    override val access = authorization.map(::allowed)
    override val allowedGeneration get() = allowed(authorization.value)

    /** The apps are heard in the car through us now. */
    @Volatile
    var flowing = false
        private set

    override fun open(format: AudioConfig): InputStream? = windows.carSound(format.sampleRate, format.channels, car())?.let {
        flowing = true
        object : FilterInputStream(it) {
            override fun close() {
                flowing = false
                super.close()
            }
        }
    }

    override fun note(what: String) {
        Log.i("Autobahn", "sound: $what")
    }

    /** As when headphones are pulled out: nothing should play on where nobody hears it. */
    override fun onCarTookOver() {
        PlaybackRequests.interrupt()
        for (action in intArrayOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            audio?.dispatchMediaKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_MEDIA_PAUSE))
        }
    }
}
