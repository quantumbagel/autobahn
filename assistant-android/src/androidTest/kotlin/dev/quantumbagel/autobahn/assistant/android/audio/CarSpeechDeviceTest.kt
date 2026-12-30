// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.audio

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Random

/**
 * This device's own recognizers on the sound of a car's microphone, without a car: a sentence spoken by this device's own
 * speech engine (English), sent at the speed of speech and followed by quiet, as a car would. Only with `-e carSpeech true`,
 * and never while this APK holds RECORD_AUDIO (do not install it with `-g`): a recognizer that opens the microphone instead
 * then fails.
 *
 * Reports instrumentation status values (`am instrument -r`) named `car.<test>.<metric>`: `outcome` is `words`, `nothing` or
 * a [SpeechError], `right` whether they were the words spoken, `closedMs` when the microphone closed after the last word and
 * `answerMs` when the answer came. Never the words themselves.
 */
@RunWith(AndroidJUnit4::class)
class CarSpeechDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Before
    fun onlySuppliedAudio() {
        assumeTrue("run with -e carSpeech true", InstrumentationRegistry.getArguments().getString("carSpeech") == "true")
        assumeTrue("supplied audio needs Android 13", Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
        assertFalse(
            "RECORD_AUDIO is granted to the test APK: revoke it, and install without -g",
            context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED,
        )
    }

    @Test
    fun theOnDeviceRecognizerHearsTheWholeRequest() = check("onDevice", RecognitionMode.ON_DEVICE)

    @Test
    fun theOnDeviceRecognizerHearsItOverNoise() = check("noise", RecognitionMode.ON_DEVICE, noise = 1_000)

    @Test
    fun theInstalledServiceHearsTheWholeRequest() = check("service", RecognitionMode.RECOGNIZER_SERVICE)

    @Test
    fun silenceEndsWithoutWords() {
        val end = listen("silence", RecognitionMode.ON_DEVICE, ByteArray(0), 0)
        assertEquals("nothing", end.first)
    }

    private fun check(test: String, mode: RecognitionMode, noise: Int = 0) {
        val (outcome, words) = listen(test, mode, runBlocking { spoken() }, noise)
        // An installed service can want the permission from this APK, which must not have it. That says nothing about the app.
        assumeFalse("the service wants RECORD_AUDIO", mode == RecognitionMode.RECOGNIZER_SERVICE && outcome == SpeechError.PERMISSION.name)
        assertEquals("words", outcome)
        assertTrue("not every word was recognized", normal(words) == SAID.joinToString(" "))
    }

    /** What came of [speech] over [noise], and the words. */
    private fun listen(test: String, wanted: RecognitionMode, speech: ByteArray, noise: Int): Pair<String, String> = runBlocking {
        val before = openPipes()
        val scope = CoroutineScope(Dispatchers.Default)
        val main = MainPoster()
        val device = AndroidSuppliedAudio(context)
        val platform = object : SuppliedAudioPlatform by device {
            override fun has(mode: RecognitionMode) = mode == wanted && device.has(mode)
        }
        val recognizer = OwnerThreadPcmRecognizer(PipedPcmRecognizer(platform, scope, main), main)
        assertEquals("this device has no such recognizer", wanted, recognizer.mode)
        val outcome = CompletableDeferred<Pair<String, String>>()
        val spokenAt = CompletableDeferred<Long>()
        val closedAt = CompletableDeferred<Long>()
        val random = Random(1)
        val microphone = flow {
            var at = 0
            try {
                while (true) {
                    emit(ByteArray(PACKET) { if (at + it < speech.size) speech[at + it] else 0 }.also { mix(it, noise, random) })
                    at += PACKET
                    if (at >= speech.size) spokenAt.complete(SystemClock.elapsedRealtime())
                    delay(20)
                }
            } finally {
                closedAt.complete(SystemClock.elapsedRealtime())
            }
        }
        recognizer.start(microphone, LIVE_MIC, object : SpeechInputListener {
            override fun onReady() = Unit
            override fun onSpeechBegin() = Unit
            override fun onResult(text: String, others: List<String>) = done("words", text)
            override fun onNoSpeech() = done("nothing", "")
            override fun onError(error: SpeechError) = done(error.name, "")
            private fun done(what: String, text: String) {
                outcome.complete(what to text)
            }
        })
        try {
            val end = withTimeout(60_000) { outcome.await() }
            val answered = SystemClock.elapsedRealtime()
            delay(500)
            // A recognizer that refuses at once ends it before the microphone opened or the sentence was over.
            val spoken = withTimeoutOrNull(1_000) { spokenAt.await() }
            val closed = withTimeoutOrNull(1_000) { closedAt.await() }
            report(
                test, "outcome" to end.first, "right" to (normal(end.second) == SAID.joinToString(" ")),
                "closedMs" to (if (spoken != null && closed != null) closed - spoken else "never"),
                "answerMs" to (if (spoken != null) answered - spoken else "early"),
                "pipesLeft" to openPipes() - before,
            )
            assertEquals("pipes left open", 0, openPipes() - before)
            end
        } finally {
            recognizer.cancel()
            scope.cancel()
        }
    }

    /** [SAID] by the device's speech engine as 16 kHz mono PCM16, with a pause of a second in the middle. */
    private suspend fun spoken(): ByteArray {
        val engine = AndroidSpeechOutput(context, MainPoster())
        try {
            withTimeout(10_000) { while (!engine.available) delay(50) }
            val out = ByteArrayOutputStream()
            for (part in SAID) {
                if (out.size() > 0) out.write(ByteArray(32_000))
                var frames: LiveFrames? = null
                FileSynthesizer(engine, { File(context.cacheDir, "car-speech") }).synthesize(part, null).collect { chunk ->
                    when (chunk) {
                        is PcmChunk.Format -> frames = LiveFrames(chunk.format, LIVE_MIC.sampleRate)
                        is PcmChunk.Data -> frames!!.accept(chunk.bytes) { out.write(it) }
                        is PcmChunk.Said -> Unit
                    }
                }
            }
            assertTrue("the speech engine said nothing", out.size() > 64_000)
            return out.toByteArray()
        } finally {
            engine.shutdown()
        }
    }

    private fun mix(pcm: ByteArray, noise: Int, random: Random) {
        if (noise > 0) for (i in pcm.indices step 2) {
            val sample = (pcm[i + 1].toInt() shl 8) or (pcm[i].toInt() and 255)
            val mixed = (sample + random.nextInt(2 * noise) - noise).coerceIn(-32_768, 32_767)
            pcm[i] = mixed.toByte()
            pcm[i + 1] = (mixed shr 8).toByte()
        }
    }

    private fun normal(text: String) = text.lowercase().split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }.joinToString(" ")

    private fun openPipes(): Int = File("/proc/self/fd").list().orEmpty().count {
        try {
            Os.readlink("/proc/self/fd/$it").startsWith("pipe:")
        } catch (_: ErrnoException) {
            false
        }
    }

    private fun report(test: String, vararg metrics: Pair<String, Any>) = instrumentation.sendStatus(
        2, Bundle().apply { metrics.forEach { (name, value) -> putString("car.$test.$name", value.toString()) } },
    )

    private companion object {
        val SAID = listOf("please open the calculator", "beside the weather")
        const val PACKET = 640
    }
}
