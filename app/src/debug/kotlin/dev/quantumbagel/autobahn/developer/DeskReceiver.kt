// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.developer

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.view.inspector.WindowInspector
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.assistant.android.ui.TalkIntent
import dev.quantumbagel.autobahn.car.CarProjection
import dev.quantumbagel.autobahn.car.output.CarScreen
import dev.quantumbagel.autobahn.car.service.SurfacePhase
import dev.quantumbagel.autobahn.headunit.HeadUnitProfile
import dev.quantumbagel.autobahn.headunit.SensorTimeline
import dev.quantumbagel.autobahn.link.message.KeyCode
import dev.quantumbagel.autobahn.link.message.SensorBatch
import dev.quantumbagel.autobahn.link.message.VideoFrameRate
import dev.quantumbagel.autobahn.link.state.LinkState
import dev.quantumbagel.autobahn.talk.TalkSurfaceKind
import dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision
import java.util.Base64
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

/** Only the debug manifest registers this explicit, DUMP-protected ADB endpoint. No listener on the network. */
class DeskReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = (context.applicationContext as DebugAutobahnApplication).container
        val reply = goAsync()
        app.scope.launch {
            try {
                val lock = context.getSystemService(KeyguardManager::class.java)
                // One that runs goes on when the phone locks, as a car's does. "locked" plugs in behind the lock, as a cable can.
                val result =
                    if (intent.getStringExtra("op") == "start" && !intent.getBooleanExtra("locked", false) && (lock.isDeviceLocked || lock.isKeyguardLocked)) {
                        "error:locked"
                    } else withTimeout(3_000) { command(app, intent) }
                reply.resultData = "desk:$result"
            } catch (_: Exception) {
                reply.resultData = "desk:error:command-failed"
            } finally {
                reply.finish()
            }
        }
    }

    private suspend fun command(app: AppContainer, intent: Intent): String {
        val tools = app.developer as DeveloperToolsImpl
        val bench = tools.bench
        val id = intent.getStringExtra("session") ?: return "error:session"
        if (!id.matches(Regex("[a-f0-9]{32}"))) return "error:session"
        val op = intent.getStringExtra("op")
        val value = intent.getStringExtra("value")
        if (op == "stop" && bench.desk?.id == id) {
            bench.stop()
            return "stopped"
        }
        if (op == "tree") return "tree-${tools.voice.tree(value?.toIntOrNull() ?: return "error:display")}"
        // The word goes also when the session has ended meanwhile.
        if (op == "forget") {
            tools.voice.forgetWord()
            return "stopped"
        }
        // Needs no simulated car, so it can be done while somebody uses the app.
        if (op == "setup") return if (tools.voice.setUp()) "stopped" else "error:setup"
        if (CarProjection.state.value.link.isLive) return "error:usb-active"
        if (tools.realAutomationsWhileSimulated) return "error:real-automations"
        if (op == "start") {
            if (tools.drive.state.value != SimulatedDrive.Status.Idle) return "error:drive-active"
            val profile = when (value) {
                "wide" -> HeadUnitProfile.WIDE
                "compact" -> HeadUnitProfile.COMPACT
                "real" -> HeadUnitProfile.REAL_SHAPED
                else -> return "error:profile"
            }
            val rate = when (intent.getIntExtra("fps", 60)) {
                30 -> VideoFrameRate.FPS_30
                60 -> VideoFrameRate.FPS_60
                else -> return "error:fps"
            }
            // The same names with another certificate: another car.
            if (intent.getBooleanExtra("other", false)) bench.newHeadUnit()
            val session = DeskSession(id, profile.copy(frameRate = rate))
            if (!bench.startDesk(session)) return "error:bench-active"
            session.keepAlive(app, bench)
            return "starting"
        }
        val session = bench.desk?.takeIf { it.id == id } ?: return "error:session-ended"
        val host = bench.active ?: return "error:no-bench"
        if (app.carSources.value.state !== host.host.state) return "error:session-ended"
        val state = host.host.state.value
        if (state.link is LinkState.Ended) return "error:session-ended"
        val sim = host.sim
        if (sim == null || state.surface.phase != SurfacePhase.SHOWING || state.video.sent == 0L) return "starting"
        // Only inspect this process's own windows. Never mirror the tablet or a hosted app's display by mistake.
        val display = WindowInspector.getGlobalWindowViews().mapNotNull { it.display }
            .firstOrNull { it.isValid && it.displayId > 0 && it.name == CarScreen.DISPLAY_NAME }
            ?: return "starting"
        when (op) {
            "pulse" -> {
                if (value != "unknown") sim.sendSensors(deskSensors(value) ?: return "error:gear")
                session.keepAlive(app, bench)
            }

            "home" -> if (KeyCode.HOME in session.profile.keycodes) sim.key(KeyCode.HOME) else return "error:no-home"
            "back" -> sim.key(KeyCode.BACK)
            "talk" -> sim.key(KeyCode.SEARCH)
            // The knob: so many steps one way or the other, a press, and a press that is held.
            "turn" -> sim.turn(value?.toIntOrNull()?.takeIf { it in -24..24 } ?: return "error:turn")
            "press" -> sim.key(KeyCode.DPAD_CENTER)
            "hold" -> sim.key(KeyCode.DPAD_CENTER, holdMillis = 900)
            // A finger on the car's screen at x,y of the picture. adb's own taps are dropped while the phone sleeps.
            "tap" -> {
                val (x, y) = value?.split(',')?.mapNotNull { it.toIntOrNull() }?.takeIf { it.size == 2 } ?: return "error:tap"
                session.profile.visible.let { sim.tapFrame(it.x + x, it.y + y) }
            }
            // One request by voice ([VoiceCheck]). Its words come base64-encoded, so that no shell reads them.
            "say", "say-phone" -> {
                val words = String(Base64.getDecoder().decode(value.orEmpty().removePrefix("b64")))
                session.keepAlive(app, bench)
                val surface = if (op == "say") TalkSurfaceKind.CAR else TalkSurfaceKind.PHONE
                if (!tools.voice.say(words, surface, sim)) return "error:busy"
            }
            // A new conversation, as "Start over" on the page.
            "fresh" -> app.assistant.onTalkIntent(TalkIntent.End)
            // Talk's page covers a window, which a picture is to show.
            "close" -> app.assistant.closeTalk()
            "heard" -> {
                session.keepAlive(app, bench)
                return if (tools.voice.busy) "starting" else "stopped"
            }
            else -> return "error:operation"
        }
        val decision = when (app.deviceMonitor.decision.value) {
            is DrivingDecision.VerifiedPark -> "park"
            is DrivingDecision.Driving -> "drive"
            else -> "unknown"
        }
        val r = session.profile.visible
        val pictures = sim.recentPictureMillis()
        val intervals = pictures.zipWithNext { a, b -> b - a }.sorted()
        val p95 = if (intervals.size < 20) -1L else intervals[(intervals.size * 95 - 1) / 100]
        val rates = "${state.output?.encoderFps ?: 0}:${pictures.size}:$p95"
        return "ready:${display.displayId}:${r.width}:${r.height}:${r.x}:${r.y}:${state.video.sent}:$decision:$rates"
    }
}

/** A disconnected cable or a killed launcher must not leave a simulated session behind. */
internal class DeskSession(val id: String, val profile: HeadUnitProfile) {
    private var expiry: Job? = null

    fun keepAlive(app: AppContainer, bench: BenchControl) {
        expiry?.cancel()
        expiry = app.scope.launch {
            delay(12_000)
            if (bench.desk === this@DeskSession) bench.stop()
        }
    }
}

/** Zero in Drive is a traffic light, never Park. Reuse the simulator's unit conversion and restriction flags. */
internal fun deskSensors(value: String?): SensorBatch? {
    val parked = value == "park"
    val speed = if (parked) 0 else value?.toIntOrNull()?.takeIf { it in 0..160 } ?: return null
    return SensorTimeline.build {
        at(
            0, speedKmh = speed.toDouble(), gear = if (parked) SensorBatch.GEAR_PARK else SensorBatch.GEAR_DRIVE,
            parkingBrake = parked, drivingRestricted = !parked
        )
    }.entries.single().batch
}
