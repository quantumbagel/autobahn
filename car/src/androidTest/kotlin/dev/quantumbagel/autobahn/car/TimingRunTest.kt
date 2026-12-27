// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car

import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.quantumbagel.autobahn.car.output.CarOutputOptions
import dev.quantumbagel.autobahn.car.output.StartupMode
import dev.quantumbagel.autobahn.headunit.HeadUnitProfile
import dev.quantumbagel.autobahn.link.timeline.Mark
import dev.quantumbagel.autobahn.link.timeline.TimingSummary
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Startup timing: N "cold-ish" sessions (a new host, service binding, encoder and presentation each time, after a GC
 * and a pause) and N warm sessions (back-to-back reconnects on one host), for serial and concurrent startup.
 * Instrumentation argument `timingSessions` (default 10). Writes `car-timing.json` to the test app's external files.
 *
 * Label: the device's model, the simulated receiver (`-e headUnit bench`, the default, or `real` for the real-shaped
 * unit, whose late focus adds 1.5 s to every time from the version request), in-memory link. Not a phone over USB, not
 * a car.
 *
 * [oneConfiguration] is the owner's timing run, one configuration per `am instrument` invocation (skipped unless
 * `-e timingKind cold|warm` is given): `-e timingMode serial|concurrent`, `-e timingProfile wide|compact`. **cold**: the
 * single session of a process that `am instrument` has just started (the driver starts one process per cold session);
 * **warm**: one discarded warm-up session, then `timingSessions` sessions in the same process, each starting
 * [WARM_GAP_MS] after the previous one ended. Every session is appended as one JSON line to `car-timing/sessions.jsonl`
 * in the test app's external files (`-e timingReset true` empties it first); a failed session is a line with its failure.
 */
@RunWith(AndroidJUnit4::class)
class TimingRunTest {
    private class Session(
        val mode: StartupMode,
        val kind: String,
        val index: Int,
        val marks: Map<Mark, Long>,
        val receiverFirstFrame: Long?,
        val encoderReadyAfterVideoReady: Long?,
        val rendererShownAfterVideoReady: Long?,
        val outputReadyAfterVideoReady: Long?,
        val encoder: String?,
    ) {
        fun since(m: Mark): Long? = marks[Mark.VERSION_REQUEST]?.let { v -> marks[m]?.minus(v) }
        val firstFrameReceived: Long? get() = marks[Mark.VERSION_REQUEST]?.let { v -> receiverFirstFrame?.minus(v) }
    }

    private companion object {
        const val WARM_GAP_MS = 2_000L
        val LABEL: String
            get() = "${Build.MODEL} (API ${Build.VERSION.SDK_INT}, ${Build.TYPE}), ${HeadUnits.label}, in-memory link, test composable (not the real dashboard); says nothing about a real head unit or USB"
    }

    private fun q(s: String?) = if (s == null) "null" else "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    private fun line(
        mode: StartupMode, profile: String, kind: String, index: Int, s: Session?, failure: String?, attachToVersion: Long?,
        processStartToAttach: Long?,
    ): String {
        val marks = s?.marks?.entries?.joinToString(", ") { (m, t) -> "${q(m.name)}: ${t - (s.marks[Mark.VERSION_REQUEST] ?: t)}" }
        return "{\"label\": ${q(LABEL)}, \"mode\": ${q(mode.name)}, \"profile\": ${q(profile)}, \"kind\": ${q(kind)}, " +
            "\"index\": $index, \"failure\": ${q(failure)}, \"processStartToAttachMs\": $processStartToAttach, " +
            "\"attachToVersionRequestMs\": $attachToVersion, " +
            "\"versionRequestToFirstFrameAcknowledgedMs\": ${s?.since(Mark.FIRST_FRAME_ACKNOWLEDGED)}, " +
            "\"versionRequestToFirstWorkingTapMs\": ${s?.since(Mark.FIRST_WORKING_TAP)}, " +
            "\"firstFrameReceivedMs\": ${s?.firstFrameReceived}, \"outputReadyAfterVideoReadyMs\": ${s?.outputReadyAfterVideoReady}, " +
            "\"encoder\": ${q(s?.encoder)}, \"msSinceVersionRequest\": {${marks ?: ""}}, " +
            "\"headUnit\": ${q(if (HeadUnits.realShaped) "real" else "bench")}, " +
            "\"device\": {\"sdk\": ${Build.VERSION.SDK_INT}, \"type\": ${q(Build.TYPE)}, \"model\": ${q(Build.MODEL)}}}"
    }

    @Test
    fun oneConfiguration() = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val kind = args.getString("timingKind") ?: ""
        assumeTrue("needs -e timingKind cold|warm", kind == "cold" || kind == "warm")
        val mode = if (args.getString("timingMode") == "concurrent") StartupMode.CONCURRENT else StartupMode.SERIAL
        val profileName = if (args.getString("timingProfile") == "compact") "compact" else "wide"
        val profile = if (profileName == "compact") HeadUnitProfile.COMPACT else HeadUnitProfile.WIDE
        val n = if (kind == "cold") 1 else args.getString("timingSessions")?.toInt() ?: 30
        val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "car-timing")
            .apply { mkdirs() }
        val out = File(dir, "sessions.jsonl")
        if (args.getString("timingReset") == "true") out.writeText("")
        val processStart = android.os.Process.getStartUptimeMillis()
        Harness(profile, options = CarOutputOptions(startupMode = mode)).use { h ->
            if (kind == "warm") one(h, mode, "warmup", -1)
            for (i in 0 until n) {
                if (kind == "warm") delay(WARM_GAP_MS)
                val attachAt = android.os.SystemClock.uptimeMillis()
                val result = runCatching { one(h, mode, kind, i) }
                val s = result.getOrNull()
                val failure = result.exceptionOrNull()?.let { "${it::class.java.simpleName}: ${it.message}" }
                val tl = runCatching { h.host.currentTimeline.recorded().toMap() }.getOrNull()
                val attachToVersion = tl?.let { m -> m[Mark.VERSION_REQUEST]?.let { v -> m[Mark.ATTACH]?.let { a -> v - a } } }
                out.appendText(
                    line(
                        mode, profileName, kind, i, s, failure, attachToVersion,
                        if (kind == "cold") attachAt - processStart else null,
                    ) + "\n"
                )
                if (failure != null) {
                    // A failed session is recorded; the next one needs a clean host.
                    runCatching { h.bench.stop(); h.awaitEnded(); h.assertReleased() }
                }
            }
        }
    }

    private suspend fun one(h: Harness, mode: StartupMode, kind: String, index: Int): Session {
        h.connectAndStream(30_000)
        val (cx, cy) = h.counterCentre
        val before = h.counter.count.intValue
        h.sim.tapFrame(cx, cy)
        eventually(15_000, "working tap") { h.host.currentTimeline.at(Mark.FIRST_WORKING_TAP) != null }
        assertEquals(before + 1, h.counter.count.intValue)
        val tl = h.host.currentTimeline
        val marks = tl.recorded().toMap()
        eventually(2_000, "output marks published") { h.host.state.value.output?.outputReadyAt != null }
        val om = h.host.state.value.output!!
        val s = Session(
            mode, kind, index, marks, h.sim.record().firstFrameAt,
            om.encoderReadyAt?.minus(om.videoReadyAt), om.rendererShownAt?.minus(om.videoReadyAt),
            om.outputReadyAt?.minus(om.videoReadyAt), om.encoder,
        )
        h.bench.stop()
        h.awaitEnded()
        h.assertReleased()
        return s
    }

    @Test
    fun coldAndWarmSessionsSerialAndConcurrent() = runBlocking {
        val n = InstrumentationRegistry.getArguments().getString("timingSessions")?.toInt() ?: 10
        val all = ArrayList<Session>()
        for (mode in listOf(StartupMode.SERIAL, StartupMode.CONCURRENT)) {
            val options = CarOutputOptions(startupMode = mode)
            repeat(n) { i ->
                System.gc()
                delay(1_000)
                Harness(HeadUnitProfile.WIDE, options = options).use { h -> all += one(h, mode, "cold", i) }
            }
            Harness(HeadUnitProfile.WIDE, options = options).use { h ->
                one(h, mode, "warmup", -1)
                repeat(n) { i -> all += one(h, mode, "warm", i) }
            }
        }
        val out = File(
            InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null),
            "car-timing.json"
        )
        out.writeText(json(all, n))
    }

    private fun json(all: List<Session>, n: Int): String {
        fun q(s: String?) = if (s == null) "null" else "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        fun summary(values: List<Long?>): String {
            val t = TimingSummary.of(values)
            return "{\"sessions\": ${t.sessions}, \"failures\": ${t.failures}, \"medianMs\": ${t.medianMillis}, \"p95Ms\": ${t.p95Millis}}"
        }

        val groups = all.groupBy { it.mode to it.kind }
        val summaries = groups.entries.joinToString(",\n") { (k, list) ->
            "    {\"mode\": ${q(k.first.name)}, \"kind\": ${q(k.second)}, " +
                    "\"versionRequestToFirstFrameAcknowledged\": ${summary(list.map { it.since(Mark.FIRST_FRAME_ACKNOWLEDGED) })}, " +
                    "\"versionRequestToFirstFrameReceived\": ${summary(list.map { it.firstFrameReceived })}, " +
                    "\"versionRequestToFirstWorkingTap\": ${summary(list.map { it.since(Mark.FIRST_WORKING_TAP) })}, " +
                    "\"videoReadyToOutputReady\": ${summary(list.map { it.outputReadyAfterVideoReady })}}"
        }
        val sessions = all.joinToString(",\n") { s ->
            val marks =
                s.marks.entries.joinToString(", ") { (m, t) -> "${q(m.name)}: ${t - (s.marks[Mark.VERSION_REQUEST] ?: t)}" }
            "    {\"mode\": ${q(s.mode.name)}, \"kind\": ${q(s.kind)}, \"index\": ${s.index}, " +
                    "\"msSinceVersionRequest\": {$marks}, \"firstFrameReceivedMs\": ${s.firstFrameReceived}, " +
                    "\"encoderReadyAfterVideoReadyMs\": ${s.encoderReadyAfterVideoReady}, " +
                    "\"rendererShownAfterVideoReadyMs\": ${s.rendererShownAfterVideoReady}, " +
                    "\"outputReadyAfterVideoReadyMs\": ${s.outputReadyAfterVideoReady}, \"encoder\": ${q(s.encoder)}}"
        }
        return """
            |{
            |  "label": "${Build.MODEL}, ${HeadUnits.label} (${HeadUnits.of(HeadUnitProfile.WIDE).name} profile, 1920x1080 frame), in-memory link. Not a phone over USB and not a car.",
            |  "device": {"release": ${q(Build.VERSION.RELEASE)}, "sdk": ${Build.VERSION.SDK_INT}, "type": ${q(Build.TYPE)}, "tags": ${
            q(
                Build.TAGS
            )
        }, "model": ${q(Build.MODEL)}},
            |  "sessionsPerGroup": $n,
            |  "definitions": {
            |    "cold": "new host, service binding, simulator, encoder and presentation; GC and 1 s pause before; same process (not a process cold start)",
            |    "warm": "back-to-back sessions on one host after one discarded warm-up session",
            |    "firstFrameAcknowledged": "the link's FIRST_FRAME_ACKNOWLEDGED mark: the first acknowledged picture frame",
            |    "codecConfigAcknowledged": "the link's CODEC_CONFIG_ACKNOWLEDGED mark (in msSinceVersionRequest): the car's first acknowledgement of any video message after a codec configuration was sent; acknowledgements name no message, and a car that never acknowledges configurations (the real-shaped unit) makes it the same acknowledgement as firstFrameAcknowledged",
            |    "headUnit": "${if (HeadUnits.realShaped) "real-shaped (focus granted 1.5 s after the video start, so every time from the version request includes that wait)" else "bench-like"}",
            |    "firstFrameReceived": "the simulator's first non-config video frame, on the same monotonic clock",
            |    "firstWorkingTap": "a simulated tap sent right after streaming began, consumed by the counter (mark set on the UP)"
            |  },
            |  "summaries": [
            |$summaries
            |  ],
            |  "sessions": [
            |$sessions
            |  ]
            |}
            |""".trimMargin()
    }
}
