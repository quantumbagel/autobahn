// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.audio

import android.content.Context
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout

/** **Debug builds only.** Sentences by this device's own speech engine, as the sound of a car's microphone. Nothing is played. */
object SpokenSentence {
    /** [parts] as 16 kHz mono PCM16, with a second of quiet between them. */
    suspend fun pcm(context: Context, vararg parts: String): ByteArray {
        val engine = AndroidSpeechOutput(context, MainPoster())
        try {
            withTimeout(10_000) { while (!engine.available) delay(50) }
            val out = ByteArrayOutputStream()
            for (part in parts) {
                if (out.size() > 0) out.write(ByteArray(2 * LIVE_MIC.sampleRate))
                var frames: LiveFrames? = null
                FileSynthesizer(engine, { File(context.cacheDir, "car-speech") }).synthesize(part, null).collect { chunk ->
                    when (chunk) {
                        is PcmChunk.Format -> frames = LiveFrames(chunk.format, LIVE_MIC.sampleRate)
                        is PcmChunk.Data -> frames!!.accept(chunk.bytes) { out.write(it) }
                        is PcmChunk.Said -> Unit
                    }
                }
            }
            check(out.size() > 0) { "the speech engine said nothing" }
            return out.toByteArray()
        } finally {
            engine.shutdown()
        }
    }
}
