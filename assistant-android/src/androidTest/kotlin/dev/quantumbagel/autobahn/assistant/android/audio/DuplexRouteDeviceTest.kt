// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.audio

import android.Manifest
import android.app.ActivityManager
import android.app.KeyguardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.view.WindowManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

/**
 * The duplex route on real hardware, without ever listening: this test APK has a uid of its own, and no test runs while
 * it holds RECORD_AUDIO (never install it with `-g`). By default nothing of the device is changed. With
 * `-e silentPlayback true` two tests take the real route (audio focus, communication mode, speaker) and play zeros.
 * They say nothing about how well echo is cancelled.
 *
 * Metrics are instrumentation status values (`am instrument -r`) named `duplex.<test>.<metric>`; times are in ms.
 */
@RunWith(AndroidJUnit4::class)
class DuplexRouteDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val manager = context.getSystemService(AudioManager::class.java)

    @Before
    fun theMicrophoneIsNotPermitted() = assertFalse(
        "RECORD_AUDIO is granted to the test APK: revoke it, and install without -g",
        granted(Manifest.permission.RECORD_AUDIO),
    )

    @Test
    fun theDecisionFollowsWhatTheDeviceReports() {
        val mode = manager.mode
        val cancellers = if (!AcousticEchoCanceler.isAvailable()) emptyList() else
            AudioEffect.queryEffects().orEmpty().filter { it.type == AudioEffect.EFFECT_TYPE_AEC }.map { it.uuid }
        val device = DuplexCapabilities(
            audioSettings = granted(Manifest.permission.MODIFY_AUDIO_SETTINGS),
            microphone = context.packageManager.hasSystemFeature(PackageManager.FEATURE_MICROPHONE),
            cancellers = cancellers,
            modeFree = mode == AudioManager.MODE_NORMAL,
            outputs = outputTypes(),
        )
        val changes = AtomicInteger()
        val from = now()
        val pcm = open(untouched(mode, changes))
        val tookMs = now() - from
        pcm?.close()
        report(
            "device",
            "mode" to mode,
            "outputTypes" to device.outputs.sorted().joinToString(","),
            "aecImplementations" to cancellers.size,
            "aecNotExcluded" to cancellers.count { it != DuplexCapabilities.AOSP_CANCELLER },
            "audioSettings" to device.audioSettings.bit(),
            "microphone" to device.microphone.bit(),
            "supported" to (pcm != null).bit(),
            "decisionMs" to tookMs,
        )
        assertEquals("$device", device.supported, pcm != null)
        assertEquals("asking changes nothing", 0, changes.get())
    }

    @Test
    fun anUnsupportedRouteIsRefusedWithoutTouchingAnything() {
        val changes = AtomicInteger()
        for (mode in listOf(AudioManager.MODE_IN_CALL, AudioManager.MODE_IN_COMMUNICATION, AudioManager.MODE_RINGTONE)) {
            assertNull("another app has mode $mode", open(untouched(mode, changes)))
        }
        val unused = object : PcmSink {
            override fun begin(format: PcmFormat) = throw AssertionError("the car's speaker was used")
            override suspend fun write(chunk: ByteArray) = throw AssertionError("the car's speaker was used")
            override fun end() = throw AssertionError("the car's speaker was used")
            override fun abort() = throw AssertionError("the car's speaker was used")
        }
        val car = CarAudioSeam({ throw AssertionError("the car's microphone was used") }, LIVE_MIC, unused)
        assertNull("a car", open(untouched(AudioManager.MODE_NORMAL, changes), car = car))
        assertEquals(0, changes.get())
        report("unsupported", "modeChanges" to changes.get())
    }

    @Test
    fun withoutPermissionNothingIsOpenedOrHeld() = runBlocking {
        val touched = AtomicInteger()
        val focus = object : AudioFocus {
            override fun request(purpose: FocusPurpose, onLoss: () -> Unit): Boolean {
                touched.incrementAndGet()
                return false
            }

            override fun abandon() {
                touched.incrementAndGet()
            }
        }
        val route = object : DuplexRoute {
            override fun enter() {
                touched.incrementAndGet()
            }

            override fun leave() {
                touched.incrementAndGet()
            }

            override fun intact() = false

            override fun capture(echoFree: () -> Unit): Flow<ByteArray> = throw AssertionError("the microphone was asked for")

            override fun output(): LiveOutput = throw AssertionError("the speaker was asked for")
        }
        val refusals = listOf<Pair<MicAnswer, () -> MicPermissionRequester?>>(
            MicAnswer.NEEDS_PHONE to { null },
            MicAnswer.DENIED to { MicPermissionRequester { answer -> answer(false) } },
        )
        var real = 0
        var slowestMs = 0L
        for ((answer, requester) in refusals) {
            val watched = DuplexPcmSession(AndroidMicPermission(context, requester)::granted, requester, focus, route)
            // The assembly production uses, where this device has one.
            val assembled = open(untouched(AudioManager.MODE_NORMAL, touched), requester)
            if (assembled != null) real++
            for (pcm in listOfNotNull(watched, assembled)) {
                val from = now()
                try {
                    withTimeout(LIMIT_MS) {
                        assertEquals(answer, pcm.permission())
                        val failure = runCatching { pcm.capture().collect { throw AssertionError("samples") } }.exceptionOrNull()
                        assertTrue("$failure", failure is IOException)
                    }
                } finally {
                    pcm.close()
                }
                assertTrue("released", released(pcm))
                slowestMs = maxOf(slowestMs, now() - from)
            }
        }
        // The recorder itself refuses too, before it makes an AudioRecord.
        val guards = AtomicInteger()
        val failure = runCatching {
            record(context, MediaRecorder.AudioSource.VOICE_COMMUNICATION, { guards.incrementAndGet(); null })
                .collect { throw AssertionError("samples") }
        }.exceptionOrNull()
        report(
            "denied",
            "assembledSessions" to real,
            "touched" to touched.get(),
            "recordersMade" to guards.get(),
            "slowestMs" to slowestMs,
        )
        assertTrue("$failure", failure is SecurityException)
        assertEquals("recorders made", 0, guards.get())
        assertEquals("focus, route and mode calls", 0, touched.get())
    }

    @Test
    fun silenceTakesTheRealRouteAndGivesItBack() = onRealRoute { mode ->
        val speakerphone = speakerphone()
        val pcm = checkNotNull(open(mode))
        var routedMs = -1L
        var routedMode = -1
        var routedOutputs = emptyList<Int>()
        var routedSpeakerphone = false
        val from = now()
        try {
            withTimeout(LIMIT_MS) {
                pcm.play(flow {
                    // Returns once the route has settled and this packet is written.
                    emit(ByteArray(PACKET_BYTES))
                    routedMs = now() - from
                    routedMode = manager.mode
                    routedOutputs = outputTypes()
                    routedSpeakerphone = speakerphone()
                    repeat(24) { emit(ByteArray(PACKET_BYTES)) }
                })
            }
        } finally {
            pcm.close()
        }
        val playedMs = now() - from
        val released = released(pcm)
        val idleMs = idleAfterMs(speakerphone)
        report(
            "silence",
            "routedMs" to routedMs,
            "routedMode" to routedMode,
            "routedOutputTypes" to routedOutputs.sorted().joinToString(","),
            "routedSpeakerphone" to routedSpeakerphone.bit(),
            "playedMs" to playedMs,
            "idleMs" to idleMs,
            "modeAfter" to manager.mode,
        )
        assertEquals(AudioManager.MODE_IN_COMMUNICATION, routedMode)
        assertTrue("$routedOutputs", DuplexCapabilities.phoneOnly(routedOutputs))
        assertTrue("released", released)
        assertTrue("back to idle", idleMs >= 0)
    }

    @Test
    fun rapidReleasesLeaveTheDeviceIdleAndUsable() = onRealRoute { mode ->
        val speakerphone = speakerphone()
        val sessions = mutableListOf<LivePcm>()
        val packets = AtomicInteger()
        val failures = AtomicInteger()
        var unrouted = 0
        var unreleased = 0
        var slowestReleaseMs = 0L
        try {
            repeat(CYCLES) { cycle ->
                val pcm = checkNotNull(open(mode)) { "cycle $cycle: refused right after the last release" }
                sessions += pcm
                val sounding = CompletableDeferred<Unit>()
                val reply = launch {
                    try {
                        pcm.play(flow {
                            while (true) {
                                emit(ByteArray(PACKET_BYTES))
                                packets.incrementAndGet()
                                sounding.complete(Unit)
                            }
                        })
                    } catch (_: IOException) {
                        failures.incrementAndGet()
                    }
                }
                // Before, while and after the route settles; every fourth time certainly after.
                when (cycle % 4) {
                    0 -> delay(1)
                    1 -> delay(15)
                    2 -> delay(60)
                    else -> if (withTimeoutOrNull(LIMIT_MS) { sounding.await() } == null) unrouted++
                }
                val from = now()
                if (cycle % 2 == 0) reply.cancel()
                pcm.close()
                // Every third time the next session starts while this one still lets go, as Talk can.
                if (cycle % 3 != 0) {
                    if (!released(pcm)) unreleased++
                    slowestReleaseMs = maxOf(slowestReleaseMs, now() - from)
                }
            }
        } finally {
            sessions.forEach { it.close() }
        }
        unreleased += sessions.count { !released(it) }
        val idleMs = idleAfterMs(speakerphone)
        report(
            "stress",
            "cycles" to CYCLES,
            "packets" to packets.get(),
            "failures" to failures.get(),
            "unrouted" to unrouted,
            "unreleased" to unreleased,
            "slowestReleaseMs" to slowestReleaseMs,
            "idleMs" to idleMs,
            "modeAfter" to manager.mode,
        )
        assertEquals("replies that failed instead of being cancelled", 0, failures.get())
        assertEquals("sessions that never reached the speaker", 0, unrouted)
        assertEquals("sessions not released", 0, unreleased)
        assertTrue("back to idle", idleMs >= 0)

        val again = checkNotNull(open(mode))
        try {
            withTimeout(LIMIT_MS) { again.play(flow { emit(ByteArray(PACKET_BYTES)) }) }
        } finally {
            again.close()
        }
        assertTrue("released", released(again))
        assertTrue("back to idle", idleAfterMs(speakerphone) >= 0)
    }

    /**
     * Runs [block] on the device's real audio mode, only when asked to and when no other app's audio would notice.
     * Android 15+ refuses audio focus to an app that is not in front, so an empty window (androidx.test's own, already
     * in the merged manifest) is shown meanwhile.
     */
    private fun onRealRoute(block: suspend CoroutineScope.(CallMode) -> Unit) {
        assumeTrue(
            "takes audio focus and the call route, and plays silence: run with -e silentPlayback true",
            InstrumentationRegistry.getArguments().getString("silentPlayback").equals("true", true),
        )
        assumeTrue("the device is in a call or another app has the audio mode", manager.mode == AudioManager.MODE_NORMAL)
        assumeTrue("something is playing: pause it first", !manager.isMusicActive)
        assumeTrue("another app is recording: stop it first", manager.activeRecordingConfigurations.isEmpty())
        val mode = androidCallMode(context)
        val probe = open(mode)
        probe?.close()
        assumeTrue("this device has no duplex route (see duplex.device.*)", probe != null)
        assertTrue("turn the screen on", context.getSystemService(PowerManager::class.java).isInteractive)
        assertFalse("unlock the device by hand", context.getSystemService(KeyguardManager::class.java).isKeyguardLocked)

        val window = instrumentation.startActivitySync(
            Intent().setClassName(context, EMPTY_ACTIVITY).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        try {
            instrumentation.runOnMainSync { window.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            runBlocking {
                assertTrue("in front", within(LIMIT_MS) { inFront() })
                block(mode)
            }
        } finally {
            instrumentation.runOnMainSync { window.finish() }
        }
    }

    private fun inFront(): Boolean {
        val state = ActivityManager.RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(state)
        return state.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
    }

    private fun open(
        mode: CallMode,
        requester: () -> MicPermissionRequester? = { null },
        car: CarAudioSeam? = null,
    ): LivePcm? = androidDuplexPcm(context, requester, car, TalkSounds.NONE, mode)

    /** Reports [mode] and counts requests to change it instead of making them. */
    private fun untouched(mode: Int, changes: AtomicInteger) =
        CallMode({ mode }, { changes.incrementAndGet() }, SystemClock::elapsedRealtime)

    private suspend fun released(pcm: LivePcm): Boolean =
        withTimeoutOrNull(LIMIT_MS) { checkNotNull(pcm.released).join() } != null

    /** How long until the mode is normal and the speakerphone setting is as before; -1 when that does not happen. */
    private suspend fun idleAfterMs(speakerphone: Boolean): Long {
        val from = now()
        val idle = within(LIMIT_MS) { manager.mode == AudioManager.MODE_NORMAL && speakerphone() == speakerphone }
        return if (idle) now() - from else -1
    }

    private suspend fun within(limitMs: Long, condition: () -> Boolean): Boolean = withTimeoutOrNull(limitMs) {
        while (!condition()) delay(5)
        true
    } == true

    private fun granted(permission: String) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    /** Types only: names and addresses can identify a person's devices. */
    private fun outputTypes(): List<Int> = manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.type }

    @Suppress("DEPRECATION") // What the route itself sets.
    private fun speakerphone(): Boolean = manager.isSpeakerphoneOn

    private fun now() = SystemClock.elapsedRealtime()

    private fun Boolean.bit() = if (this) 1 else 0

    private fun report(test: String, vararg metrics: Pair<String, Any>) = instrumentation.sendStatus(
        2,
        Bundle().apply { metrics.forEach { (name, value) -> putString("duplex.$test.$name", value.toString()) } },
    )

    private companion object {
        /** 20 ms of [LIVE_REPLY]. */
        const val PACKET_BYTES = 960
        const val CYCLES = 24
        const val LIMIT_MS = 5_000L
        const val EMPTY_ACTIVITY = "androidx.test.core.app.InstrumentationActivityInvoker\$EmptyActivity"
    }
}
