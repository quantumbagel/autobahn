// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.quantumbagel.autobahn.talk

import dev.quantumbagel.autobahn.assistant.android.audio.SpeechError
import dev.quantumbagel.autobahn.assistant.android.ui.TalkIntent
import dev.quantumbagel.autobahn.assistant.voice.MicState
import dev.quantumbagel.autobahn.carlink.CarStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.random.Random

/**
 * "The microphone is never open without its indicator in view", over long seeded random sequences of what a person
 * and the system do: open Talk on either surface, Close, Back, Stop, End, Talk again, the car link dropping and coming
 * back, the car session ending and a new one starting, the permission going away and coming back, provider errors and
 * slow providers, recognizer results and errors, every kind of late callback, activity recreation, the car showing
 * its own screen, and time passing. After every step:
 * - at most one microphone (the phone's recognizer or the car's channel) is open;
 * - an open microphone means Talk is open on a surface that is on screen and its indicator says so (requesting,
 *   listening or hearing speech): the indicator is the microphone machine's own state;
 * - Talk closed means every microphone is closed.
 */
class TalkInvariantTest {
    @get:Rule
    val temp = TemporaryFolder()

    private class World(val r: TalkRig) {
        var phoneShown = true
        var carShown = false
        val log = ArrayList<String>()
    }

    private val events: List<Pair<String, World.() -> Unit>> = listOf(
        "open on the phone" to { r.host.openTalk(TalkSurfaceKind.PHONE) },
        "car voice key" to { r.host.openTalk(TalkSurfaceKind.CAR) },
        "close" to { r.host.closeTalk() },
        // Back on either surface is Close (AutobahnApp's BackHandler on the phone, TalkOverlay's on the car).
        "back" to { if (r.host.openOn.value != null) r.host.closeTalk() },
        "talk button" to { r.runtime.onTalkIntent(TalkIntent.Talk) },
        "stop" to { r.runtime.onTalkIntent(TalkIntent.Stop) },
        "end" to { r.runtime.onTalkIntent(TalkIntent.End) },
        "link drops" to { r.host.onCarDisconnected() },
        "link back" to { r.host.onCarReconnected() },
        "car session ends" to {
            r.host.onCarDisconnected()
            if (carShown) r.host.onSurfaceShown(TalkSurfaceKind.CAR, false)
            carShown = false
            r.car.value = CarStatus()
            if (r.host.openOn.value == TalkSurfaceKind.CAR) r.host.closeTalk()
        },
        "a real car projects" to {
            if (!carShown) {
                r.projectRealCar()
                carShown = true
            }
        },
        "permission revoked" to {
            r.permission.isGranted = false
            r.runtime.onMicPermissionRevoked()
        },
        "permission granted again" to { r.permission.isGranted = true },
        "provider starts failing" to { r.endpoint.fail = true },
        "provider works" to { r.endpoint.fail = false },
        "provider becomes slow" to { if (r.endpoint.gate == null) r.endpoint.gate = CompletableDeferred() },
        "provider answers" to { r.endpoint.gate?.complete(Unit); r.endpoint.gate = null },
        "phone recognizer ready" to { r.phoneRecognizer.listeners.lastOrNull()?.onReady() },
        "phone recognizer hears" to { r.phoneRecognizer.listeners.lastOrNull()?.onSpeechBegin() },
        "phone recognizer result" to { if (r.phoneRecognizer.listeners.isNotEmpty()) r.phoneRecognizer.result("find a charger") },
        "phone recognizer error" to { if (r.phoneRecognizer.listeners.isNotEmpty()) r.phoneRecognizer.error(SpeechError.NETWORK) },
        "car recognizer ready" to { r.carRecognizer.listeners.lastOrNull()?.onReady() },
        "car recognizer result" to { if (r.carRecognizer.listeners.isNotEmpty()) r.carRecognizer.result("play music") },
        "late phone callback" to {
            r.phoneRecognizer.listeners.randomOrNull(rnd)?.let { l ->
                when (rnd.nextInt(4)) {
                    0 -> l.onReady()
                    1 -> l.onResult("late")
                    2 -> l.onError(SpeechError.PERMISSION)
                    else -> l.onNoSpeech()
                }
            }
        },
        "late car callback" to {
            r.carRecognizer.listeners.randomOrNull(rnd)
                ?.let { l -> if (rnd.nextBoolean()) l.onReady() else l.onResult("late") }
        },
        "late permission answer" to { r.permission.prompts.randomOrNull(rnd)?.invoke(rnd.nextBoolean()) },
        "late speech completion" to { r.voice.completions.randomOrNull(rnd)?.invoke() },
        "activity recreated" to {
            if (phoneShown) r.host.onSurfaceShown(TalkSurfaceKind.PHONE, false)
            r.step()
            verify()
            r.host.onSurfaceShown(TalkSurfaceKind.PHONE, true)
            phoneShown = true
        },
        "app to the background" to {
            if (phoneShown) r.host.onSurfaceShown(TalkSurfaceKind.PHONE, false)
            phoneShown = false
        },
        "app to the front" to {
            if (!phoneShown) r.host.onSurfaceShown(TalkSurfaceKind.PHONE, true)
            phoneShown = true
        },
        "car shows its own screen" to {
            if (carShown) r.host.onSurfaceShown(TalkSurfaceKind.CAR, false)
            carShown = false
        },
        "time passes" to { r.testScheduler.advanceTimeBy(rnd.nextLong(100, 40_000)) },
    )

    private var rnd: Random = Random(0)

    private fun World.verify() {
        val phone = r.phoneCapturing
        val car = r.carCapturing
        val open = r.host.openOn.value
        val mic = r.runtime.talk.value.mic
        val where = "after ${log.takeLast(8)}"
        assertTrue("two microphones open $where", !(phone && car))
        if (phone || car) {
            val onScreen = (open == TalkSurfaceKind.PHONE && phoneShown) || (open == TalkSurfaceKind.CAR && carShown)
            assertTrue(
                "a microphone is open while no Talk surface showing it is on screen (open on $open) $where",
                onScreen
            )
            assertTrue(
                "a microphone is open while the indicator says $mic $where",
                mic == MicState.REQUESTING || mic == MicState.LISTENING || mic == MicState.HEARING_SPEECH,
            )
        }
        if (open == null) assertTrue("Talk is closed but a microphone is open $where", !phone && !car)
    }

    @Test
    fun noMicrophoneIsEverOpenWithoutItsIndicatorOnScreen() = runTest {
        var opened = 0
        for (seed in 1..24) {
            rnd = Random(seed)
            val w = World(TalkRig(this, temp.newFolder().toPath()).ready())
            repeat(250) {
                val (name, event) = events[rnd.nextInt(events.size)]
                w.log += name
                try {
                    w.event()
                    w.r.step()
                    w.verify()
                } catch (e: AssertionError) {
                    throw AssertionError("seed $seed: ${e.message}", e)
                } catch (e: Exception) {
                    fail("seed $seed: '$name' threw $e after ${w.log.takeLast(8)}")
                }
                if (w.r.capturing) opened++
            }
        }
        // The sequences must really reach capture, or the invariant would hold vacuously.
        assertTrue("capture was open in only $opened steps", opened > 100)
    }
}
