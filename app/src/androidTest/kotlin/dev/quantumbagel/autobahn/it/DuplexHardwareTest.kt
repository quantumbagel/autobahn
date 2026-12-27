// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.it

import android.Manifest
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Bundle
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import dev.quantumbagel.autobahn.assistant.android.AndroidAssistantPlatform
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Opt-in only. Exercises the tablet's mic and echo guard locally. No recorder data is kept or sent to Talk. */
class DuplexHardwareTest {
    @Test fun captureContinuesThroughSilentPlaybackAndReleases() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("localDuplexMic") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        assumeTrue(context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
        val audio = context.getSystemService(AudioManager::class.java)
        assumeTrue(audio.mode == AudioManager.MODE_NORMAL && !audio.isMusicActive && audio.activeRecordingConfigurations.isEmpty())
        val platform = AndroidAssistantPlatform(context)
        Device.launch().use {
            runBlocking {
                repeat(3) { cycle ->
                    val pcm = checkNotNull(platform.duplexPcm({ null }, null)) { "No supported built-in duplex audio route" }
                    val started = SystemClock.elapsedRealtime()
                    val opened = CompletableDeferred<Long>()
                    var packets = 0
                    val capture = launch {
                        pcm.capture().collect { frame ->
                            if (frame.isNotEmpty()) {
                                packets++
                                opened.complete(SystemClock.elapsedRealtime() - started)
                            }
                            frame.fill(0)
                        }
                    }
                    try {
                        withTimeout(5_000) {
                            val openingMs = opened.await()
                            val before = packets
                            pcm.play(flowOf(ByteArray(24_000))) // half a second of 24 kHz PCM16 silence
                            val during = packets - before
                            assertTrue("No capture during playback", during > 0)
                            val after = packets
                            while (packets == after) delay(10)
                            instrumentation.sendStatus(2, Bundle().apply {
                                putLong("duplex.$cycle.openingMs", openingMs)
                                putInt("duplex.$cycle.capturePacketsDuringPlayback", during)
                            })
                        }
                    } finally {
                        pcm.close()
                        withTimeout(5_000) {
                            capture.cancelAndJoin()
                            checkNotNull(pcm.released).join()
                            while (audio.mode != AudioManager.MODE_NORMAL || audio.activeRecordingConfigurations.isNotEmpty()) delay(20)
                        }
                    }
                }
            }
        }
    }
}
