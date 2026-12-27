// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car

import android.os.Bundle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.quantumbagel.autobahn.car.bench.CarBench
import dev.quantumbagel.autobahn.car.output.CarOutputOptions

import dev.quantumbagel.autobahn.car.service.Phase
import dev.quantumbagel.autobahn.headunit.FrameKind
import dev.quantumbagel.autobahn.headunit.HeadUnitProfile
import dev.quantumbagel.autobahn.link.message.VideoFrameRate
import dev.quantumbagel.autobahn.link.state.LinkState
import dev.quantumbagel.autobahn.link.timeline.Mark
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.ceil

/** Opt in with `-e framePacing true`. Real projection pipeline, synthetic UI and in-memory receiver, not USB. */
@RunWith(AndroidJUnit4::class)
class FramePacingTest {
    private val paced get() = DeviceGuard.arg("unpaced") != "true"

    @Test
    fun wide30() = benchmark(HeadUnitProfile.WIDE)

    @Test
    fun wide60() = benchmark(HeadUnitProfile.WIDE.copy(frameRate = VideoFrameRate.FPS_60))

    private fun benchmark(profile: HeadUnitProfile) = runBlocking {
        assumeTrue("needs -e framePacing true", DeviceGuard.arg("framePacing") == "true")
        DeviceGuard.requireUnlocked()
        val (service, unbind) = bindHostService()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            // No VideoObserver: the simulator already records both clocks without retaining access units.
            val bench = CarBench(
                service, scope, CarUi(content = { MovingBar() }), profile,

                options = CarOutputOptions(paceVideo = paced),
                publish = false,
            )
            try {
                bench.connect()
                withTimeout(15_000) {
                    bench.host.state.first {
                        check(it.link !is LinkState.Ended) { "Projection ended at startup: ${it.outputProblem?.kind}" }
                        it.phase == Phase.PROJECTING && it.output?.streamVerified == true &&
                                bench.host.currentTimeline.at(Mark.FIRST_FRAME_ACKNOWLEDGED) != null
                    }
                }
                delay(1_000) // Discard startup, including the first acknowledged picture.
                measure(bench)
            } finally {
                withTimeout(10_000) { bench.close() }
            }
        } finally {
            scope.cancel()
            unbind()
        }
    }

    private suspend fun measure(bench: CarBench) {
        val host = bench.host
        val sim = checkNotNull(bench.sim)
        val format = checkNotNull(host.currentSession?.videoFormat)
        val start = host.state.value
        val encoder = checkNotNull(start.output?.encoder)
        val fps = checkNotNull(start.output.encoderFps)
        check(fps in 1..format.framesPerSecond)
        val before = sim.record()
        delay(5_000)
        val after = sim.record()
        val end = host.state.value
        check(start.phase == Phase.PROJECTING && end.phase == Phase.PROJECTING && start.generation == end.generation)

        val messages = after.frames.drop(before.frames.size)
        val pictures = messages.filter { it.kind == FrameKind.KEYFRAME || it.kind == FrameKind.DELTA }
        check(pictures.size >= 30) { "Only ${pictures.size} pictures in 5 s ($encoder)" }
        val arrivals = pictures.zipWithNext { a, b -> (b.receivedAtMillis - a.receivedAtMillis) * 1_000 }
        check(arrivals.sum() >= 4_000_000L) { "Pictures covered less than 4 s of the 5 s sample ($encoder)" }
        val pts = pictures.map { checkNotNull(it.timestampMicros) }.zipWithNext { a, b -> b - a }
        val periodUs = 1_000_000.0 / fps
        val offered = checkNotNull(VideoFrameRate.fps(bench.profile.frameRate))
        val summary = JSONObject().put("paced", paced)
            .put("profile", "WIDE").put("link", "in-memory").put("offeredFps", offered)
            .put("negotiatedFps", format.framesPerSecond).put("encoder", encoder).put("encoderFps", fps)
            .put("periodMs", periodUs / 1_000).put("pictures", pictures.size)
            .put("keyframes", pictures.count { it.kind == FrameKind.KEYFRAME })
            .put("configs", messages.count { it.kind == FrameKind.CONFIG })
            .put("other", messages.count { it.kind == FrameKind.OTHER })
            .put("acks", after.acksSent - before.acksSent)
            // Host counters are published every 250 ms; only the receiver records define the interval series.
            .put("hostDeltas", JSONObject().apply {
                val a = start.video
                val b = end.video
                put("uiDraws", b.uiDraws - a.uiDraws)
                put("encoded", b.encoded - a.encoded)
                put("sent", b.sent - a.sent)
                put("droppedNoFocus", b.droppedNoFocus - a.droppedNoFocus)
                put("droppedAwaitingKeyframe", b.droppedAwaitingKeyframe - a.droppedAwaitingKeyframe)
                put("droppedNotReady", b.droppedNotReady - a.droppedNotReady)
            })
            .put("arrival", stats(arrivals, periodUs))
            .put("pts", stats(pts, periodUs))
        val intervals = JSONObject().put("offeredFps", offered)
            .put("arrival", JSONArray(arrivals)).put("pts", JSONArray(pts))
        InstrumentationRegistry.getInstrumentation().sendStatus(2, Bundle().apply {
            putString("framePacing", summary.toString())
            putString("framePacingIntervalsUs", intervals.toString())
        })
    }

    private fun stats(gapsUs: List<Long>, periodUs: Double): JSONObject {
        // Keep same-millisecond arrivals as bursts. Never sort timestamps or bridge a backwards step.
        val spanUs = gapsUs.sum()
        check(spanUs > 0 && gapsUs.all { it >= 0 }) { "Invalid frame clock: nonpositive span or backwards step" }
        val sorted = gapsUs.sorted()
        fun percentileMs(p: Double) = sorted[ceil(p * sorted.size).toInt() - 1] / 1_000.0
        return JSONObject()
            .put("intervals", gapsUs.size).put("spanMs", spanUs / 1_000.0)
            .put("fps", gapsUs.size * 1_000_000.0 / spanUs)
            .put("p50Ms", percentileMs(0.50)).put("p95Ms", percentileMs(0.95)).put("maxMs", sorted.last() / 1_000.0)
            .put("longGaps", gapsUs.count { it > 1.5 * periodUs })
            .put("shortBursts", gapsUs.count { it < 0.5 * periodUs })
    }
}

@Composable
private fun MovingBar() {
    val frame = remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (isActive) withFrameNanos { frame.intValue++ }
    }
    // Read state only in draw, so vsync invalidates the picture without recomposition or layout.
    Layout(content = {}, modifier = Modifier.drawBehind {
        drawRect(Color.Black)
        val width = size.width / 8
        val x = (frame.intValue % 120) * (size.width - width) / 119
        drawRect(Color.White, Offset(x, 0f), Size(width, size.height))
    }) { _, constraints -> layout(constraints.maxWidth, constraints.maxHeight) {} }
}
