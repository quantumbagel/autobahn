// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.audio

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * The device's own on-device recognizer on synthetic speech: `turn-check.pcm` (16 kHz mono PCM16, [SAID] with a pause at
 * 1.8 s, and a second of trailing silence) in this test APK's cache directory. Only with `-e turnCheck true`, and never
 * while this APK holds RECORD_AUDIO (do not install it with `-g`).
 *
 * Reports instrumentation status values (`am instrument -r`) named `turn.<test>.<metric>`, never the words: `status` is
 * [TurnStatus.code], `errorCode` a `SpeechRecognizer.ERROR_*` value or 0, `museum` how often that word was recognized.
 */
@RunWith(AndroidJUnit4::class)
class TurnTranscriberDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val transcriber = AndroidTurnTranscriber(context)
    private lateinit var pcm: ByteArray

    @Before
    fun onlySuppliedAudio() {
        assumeTrue(
            "needs turn-check.pcm in the cache directory: run with -e turnCheck true",
            InstrumentationRegistry.getArguments().getString("turnCheck").equals("true", true),
        )
        assertFalse(
            "RECORD_AUDIO is granted to the test APK: revoke it, and install without -g",
            context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED,
        )
        val file = File(context.cacheDir, "turn-check.pcm")
        assertTrue("turn-check.pcm is not in the cache directory", file.isFile)
        pcm = file.readBytes()
    }

    @Test
    fun suppliedSpeechIsRecognizedOnTheDevice() = runBlocking { check("once", pcm) }

    @Test
    fun wordsAfterAPauseAreKept() = runBlocking {
        for (addedMs in listOf(150, 300, 450, 800, 1_500)) check("pause$addedMs", paused(addedMs))
        check("twice", pcm + pcm, times = 2)
    }

    @Test
    fun aCancelledTurnLeavesTheNextOneFree() = runBlocking {
        val before = openPipes()
        var slowestMs = 0L
        for (afterMs in listOf(0L, 20L, 100L, 200L)) {
            val turn = launch { transcriber.transcribe(pcm) }
            delay(afterMs)
            val from = SystemClock.elapsedRealtime()
            turn.cancel()
            turn.join()
            slowestMs = maxOf(slowestMs, SystemClock.elapsedRealtime() - from)
            assertEquals("pipes left open", 0, openPipes() - before)
        }
        report("cancel", "slowestMs" to slowestMs)
        check("afterCancel", pcm)
    }

    private suspend fun check(test: String, audio: ByteArray, times: Int = 1) {
        val before = openPipes()
        val from = SystemClock.elapsedRealtime()
        val turn = transcriber.recognize(audio)
        val elapsedMs = SystemClock.elapsedRealtime() - from
        val text = turn.text.orEmpty()
        val left = openPipes() - before
        report(
            test,
            "status" to turn.status.code,
            "errorCode" to (turn.errorCode ?: 0),
            "elapsedMs" to elapsedMs,
            "chars" to text.length,
            "museum" to Regex("museum", RegexOption.IGNORE_CASE).findAll(text).count(),
            "pipesLeft" to left,
        )
        assertEquals("status", TurnStatus.RECOGNIZED.code, turn.status.code)
        assertTrue("not every word was recognized", normal(text) == List(times) { SAID }.joinToString(" "))
        assertEquals("pipes left open", 0, left)
    }

    /** The clip with its pause, about 200 ms, made longer. */
    private fun paused(addedMs: Int) =
        pcm.copyOfRange(0, PAUSE_AT) + ByteArray(addedMs * 32) + pcm.copyOfRange(PAUSE_AT, pcm.size)

    private fun normal(text: String) = text.lowercase().split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }.joinToString(" ")

    private fun openPipes(): Int = File("/proc/self/fd").list().orEmpty().count {
        try {
            Os.readlink("/proc/self/fd/$it").startsWith("pipe:")
        } catch (_: ErrnoException) {
            false
        }
    }

    private fun report(test: String, vararg metrics: Pair<String, Any>) = instrumentation.sendStatus(
        2,
        Bundle().apply { metrics.forEach { (name, value) -> putString("turn.$test.$name", value.toString()) } },
    )

    private companion object {
        const val SAID = "please delegate this task now compare the two museums"

        /** In bytes: 1.8 s. */
        const val PAUSE_AT = 57_600
    }
}
