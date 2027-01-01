// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.history

import dev.quantumbagel.autobahn.car.service.ProjectionState
import dev.quantumbagel.autobahn.car.wireless.WirelessProblem
import dev.quantumbagel.autobahn.car.wireless.WirelessStage
import dev.quantumbagel.autobahn.link.MonotonicClock
import dev.quantumbagel.autobahn.link.message.HeadUnitIdentity
import dev.quantumbagel.autobahn.link.session.CarSession
import dev.quantumbagel.autobahn.link.state.Diagnosis
import dev.quantumbagel.autobahn.link.state.DiagnosisCode
import dev.quantumbagel.autobahn.link.state.LinkState
import dev.quantumbagel.autobahn.link.timeline.LinkTimeline

/** One wireless setup: when each step began, in ms from its start, and what ended it if it ended by itself. */
data class SetupFacts(val steps: List<Pair<WirelessStage, Long>>, val problem: WirelessProblem?)

/**
 * Turns the states of a link into one [ConnectionRecord] per attempt: a reconnect is an attempt of its own, and the
 * wait before it is none. Call from one coroutine, with every state in order (skipped ones only make it less precise).
 */
internal class AttemptRecorder(
    private val transport: Transport,
    private val clock: MonotonicClock,
    private val wall: () -> Long = System::currentTimeMillis,
    private val setup: () -> SetupFacts? = { null },
    /** Packages of the other apps that may take a car's cable. Asked only when Android never gave it to us. */
    private val otherApps: () -> List<String> = { emptyList() },
    private val save: (ConnectionRecord) -> Unit,
) {
    private class Open(val at: Long, val wallAt: Long, val number: Int, var reached: Reached)

    private var open: Open? = null
    private var recordedGeneration = 0

    /** [session] and [timeline] are the link's newest; a session that was recorded before is not taken again. */
    fun follow(link: LinkState, session: CarSession?, timeline: LinkTimeline, state: ProjectionState) {
        when (link) {
            LinkState.Idle, is LinkState.Stopping -> Unit
            is LinkState.Reconnecting -> finish(link.latest, session, timeline, state)
            is LinkState.Ended -> finish(link.latest, session, timeline, state)
            LinkState.WaitingForAccessory -> reach(Reached.LOOKING, 0)
            LinkState.WaitingForPermission -> reach(Reached.PERMISSION, 0)
            is LinkState.Opening -> reach(Reached.OPENING, link.attempt)
            is LinkState.Connecting -> reach(Reached.of(link.stage), link.attempt)
            is LinkState.Streaming -> reach(Reached.PICTURE, link.attempt)
        }
    }

    private fun reach(step: Reached, number: Int) {
        val o = open ?: Open(clock.nowMillis(), wall(), number, step).also { open = it }
        if (step > o.reached) o.reached = step
    }

    /** The attempt is over with [end]; nothing happens when none was running (the wait between two was stopped). */
    fun finish(end: Diagnosis, latest: CarSession?, timeline: LinkTimeline, state: ProjectionState) {
        val o = open ?: return
        open = null
        val session = latest?.takeIf { it.generation > recordedGeneration }
        session?.let { recordedGeneration = it.generation }
        val before = setup()
        // The first wireless setup came before there was a link: count from there. A later one is part of its attempt.
        val lead = if (o.number > 0) 0L else before?.steps?.firstOrNull { it.first == WirelessStage.SESSION }?.second ?: 0L
        val facts = session?.facts
        val stage = if (session != null) Reached.of(session.reachedStage) else before?.steps?.maxOfOrNull { Reached.of(it.first) }
        save(
            ConnectionRecord(
                startedAt = o.wallAt - lead,
                transport = transport,
                // Without a session "opening" says less than the setup step it was in.
                reached = if (session == null && stage != null) stage else maxOf(o.reached, stage ?: o.reached),
                durationMs = clock.nowMillis() - o.at + lead,
                reconnect = o.number,
                code = end.code,
                cause = end.cause,
                pictureProblem = state.outputProblem?.kind,
                wirelessProblem = before?.problem,
                certificate = state.identity,
                selfMade = state.selfMadeCertificate,
                setup = before?.steps.orEmpty(),
                marks = timeline.recorded().map { (mark, at) -> mark to (at - o.at + lead).coerceAtLeast(0) },
                version = facts?.versionMajor?.let { it to (facts.versionMinor ?: 0) },
                tlsOffer = facts?.tlsOffer,
                services = facts?.services?.shape(),
                picture = session?.let { picture(it, state) },
                firstMessages = session?.trace?.first().orEmpty(),
                messagesBetween = session?.trace?.skipped ?: 0,
                lastMessages = session?.trace?.last().orEmpty(),
                car = facts?.services?.identity?.let(::nameOf),
                load = if (session == null) emptyList() else state.loadChanges.filter { it.atMs >= o.at }.map {
                    LoadFact(it.atMs - o.at + lead, it.reason, it.load.step, it.load.memoryLow)
                },
                certificateDays = state.certificateDays,
                cable = state.usb.mapNotNull(CableStep::of).takeLast(MOST_CABLE_STEPS),
                otherApps = if (end.code == DiagnosisCode.ACCESSORY_NOT_OFFERED && transport == Transport.USB) otherApps().take(MOST_APPS) else emptyList(),
                answered = facts?.answeredVersion?.let { it.major to it.minor },
                microphone = session?.microphoneUse,
                touches = session?.touches,
                keyPresses = session?.keyPresses,
            ),
        )
    }

    private fun picture(s: CarSession, state: ProjectionState): PictureFacts? = s.videoFormat?.let { f ->
        PictureFacts(
            f.frame.width, f.frame.height, f.framesPerSecond, f.widthMargin, f.heightMargin, f.densityDpi,
            s.videoMessagesSent, s.videoAcknowledged, s.acknowledgementGaps,
            state.output?.encoderName?.filter { it.isLetterOrDigit() && it.code < 128 || it in "._-" }?.take(64),
            state.video.encoderRebuilds,
            (state.output?.lowestBitrate ?: 0) / 1_000,
        )
    }

    companion object {
        private const val MOST_CABLE_STEPS = 16
        private const val MOST_APPS = 8

        fun nameOf(i: HeadUnitIdentity): CarName? {
            fun clean(s: String?) = s?.filterNot(Char::isISOControl)?.trim()?.take(HeadUnitIdentity.MAX_PART)?.ifEmpty { null }
            val headUnit = clean(listOfNotNull(clean(i.headUnitMake), clean(i.headUnitModel)).joinToString(" "))
            return CarName(clean(i.make), clean(i.model), clean(i.year), headUnit).takeIf { it != CarName(null, null, null) }
        }

        /** A wireless setup that ended before a link existed: stopped by the person, or failed in [failure]. */
        fun ofSetup(startedAt: Long, durationMs: Long, facts: SetupFacts, end: Diagnosis?): ConnectionRecord = ConnectionRecord(
            startedAt = startedAt,
            transport = Transport.WIRELESS,
            reached = facts.steps.maxOfOrNull { Reached.of(it.first) } ?: Reached.LOOKING,
            durationMs = durationMs,
            code = end?.code,
            wirelessProblem = facts.problem,
            setup = facts.steps,
        )
    }
}
