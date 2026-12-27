// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android

import dev.quantumbagel.autobahn.assistant.android.audio.ManagedAudioPort
import dev.quantumbagel.autobahn.assistant.android.audio.MicPermissionRequester
import dev.quantumbagel.autobahn.assistant.android.audio.Poster

/**
 * **Debug builds only** (the release variant's `wrap` returns the platform unchanged). Lets an instrumented test put a
 * recording phone audio port in place of the platform's recognizer and speech engine, so Talk's lifecycle can be
 * exercised through the app's own container without the RECORD_AUDIO permission, a recognizer or network access.
 * Set [phoneAudio] before the assistant is switched on (the port is built at switch-on); the app never sets it.
 */
object AssistantPlatformSeam {
    /** Builds the phone's audio port from the poster the runtime bound (its serialized dispatcher). */
    @Volatile
    var phoneAudio: ((Poster) -> ManagedAudioPort)? = null

    internal fun wrap(real: AssistantPlatform): AssistantPlatform = object : AssistantPlatform by real {
        override fun phoneAudio(permission: () -> MicPermissionRequester?): ManagedAudioPort =
            AssistantPlatformSeam.phoneAudio?.invoke(real.poster) ?: real.phoneAudio(permission)
    }
}
