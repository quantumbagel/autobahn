// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.output

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/**
 * What a session's car picture offers so its teardown can be registered, in the order the host runs the steps in
 * ([dev.quantumbagel.autobahn.car.service.TeardownStep]). [CarOutput] implements it; tests implement it with fakes.
 */
interface OutputParts {
    /** Cancels a startup that is still running and waits for it. */
    suspend fun cancelStartup()

    suspend fun stopPump()
    suspend fun dismissPresentation()
    suspend fun releaseDisplay()
    suspend fun releaseEncoder()
}

/**
 * The platform operations the output's startup is made of. [CarOutput] implements it over MediaCodec, a virtual display
 * and a presentation; tests implement it with fakes to exercise the sequencing, cancellation at each step and release.
 */
interface OutputPlatform {
    /** Creates and starts the encoder. */
    suspend fun createEncoder()

    /** Creates the private display, drawing into the encoder's surface when [withEncoderSurface], else without one. */
    suspend fun createDisplay(withEncoderSurface: Boolean)

    /** Shows the presentation (the app's UI) on the display. */
    suspend fun showPresentation()

    /** Attaches the encoder's surface to a display created without one. */
    suspend fun attachSurface()
}

/**
 * Starts the output per [mode], reporting each [OutputStep] to [step] (awaited, so a test can pause or cancel there):
 * **serial** is encoder, then display on its surface, then presentation; **concurrent** runs the display and presentation
 * while the encoder starts, then attaches the surface. Cancelling the caller cancels whatever is in flight; what was
 * already created is the platform's to release.
 */
suspend fun runOutputStartup(mode: StartupMode, platform: OutputPlatform, step: suspend (OutputStep) -> Unit) {
    suspend fun encoder() {
        step(OutputStep.ENCODER_STARTING)
        platform.createEncoder()
        step(OutputStep.ENCODER_READY)
    }

    suspend fun renderer(withEncoderSurface: Boolean) {
        platform.createDisplay(withEncoderSurface)
        step(OutputStep.DISPLAY_CREATED)
        platform.showPresentation()
        step(OutputStep.PRESENTATION_SHOWN)
    }

    when (mode) {
        StartupMode.SERIAL -> {
            encoder()
            renderer(withEncoderSurface = true)
        }

        StartupMode.CONCURRENT -> coroutineScope {
            val enc = async { encoder() }
            val ui = async { renderer(withEncoderSurface = false) }
            enc.await()
            ui.await()
            platform.attachSurface()
            step(OutputStep.SURFACE_ATTACHED)
        }
    }
}
