// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.automation

import dev.quantumbagel.autobahn.vehicle.parkRule
import dev.quantumbagel.autobahn.vehicle.replay.ReplaySession
import dev.quantumbagel.autobahn.vehicle.timeline
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * Bounded retention changes no decision. Generated histories (sequential car sessions, random outcomes, unfinished
 * runs finished late, restarts) are applied to a pruning ledger (a tiny history tail, so pruning happens all the time)
 * and to one that keeps everything; after every step every decision the engine takes from a ledger must be the same.
 */
class RetentionTest {
    private val rules = listOf("a", "b", "c", "d")

    /** Exactly what `AutomationEngine` reads from a ledger for [rule] in [session] (holdFor, cooldown, explain). */
    private fun decisions(ledger: RunLedger, rule: String, session: String, deciding: RunKey?): List<Any?> {
        val records = ledger.recordsFor(rule)
        val others = records.filter { it.key != deciding && it.status.counts }
        val counted = records.filter { it.status.counts }
        return listOf(
            ledger.nextEdge(rule, session),
            others.firstOrNull { it.key.sessionId == session }, // once per trip, while deciding
            others.lastOrNull(), // cooldown, while deciding
            records.lastOrNull(), // the explanation's last run
            counted.lastOrNull { it.key.sessionId == session }, // the explanation's "already ran this trip"
            counted.lastOrNull(), // the explanation's cooldown
            ledger.historyLost,
        )
    }

    @Test
    fun decisionsWithAndWithoutPruningAreIdenticalOverGeneratedHistories() {
        var pruned = 0
        repeat(300) { seed ->
            val random = Random(seed)
            val small = InMemoryRunLedger(retention = RunRetention(recentRuns = random.nextInt(0, 4)))
            val full = InMemoryRunLedger(retention = RunRetention.KEEP_ALL)
            var session = 1
            var now = 0L
            val open = ArrayList<RunKey>()
            fun check(where: String, deciding: RunKey? = null) {
                for (r in rules) {
                    assertEquals(
                        "seed $seed, $where, rule $r",
                        decisions(full, r, "s$session", deciding),
                        decisions(small, r, "s$session", deciding),
                    )
                }
                open.forEach { assertEquals("seed $seed, $where", full.get(it), small.get(it)) }
            }
            repeat(random.nextInt(50, 400)) { step ->
                now += random.nextLong(1, 30_000)
                when (random.nextInt(100)) {
                    in 0..5 -> session++
                    in 6..8 -> {
                        assertEquals(full.interruptUnfinished(now), small.interruptUnfinished(now))
                        open.clear()
                    }

                    in 9..30 -> if (open.isNotEmpty()) {
                        val key = open.removeAt(random.nextInt(open.size))
                        val status = finished(random)
                        val a = full.finish(key, status, now, detail = "late")
                        val b = small.finish(key, status, now, detail = "late")
                        assertEquals("seed $seed step $step", a, b)
                    }

                    in 31..33 -> {
                        // A claim of a key already used in this session is refused by both.
                        val used = full.records().lastOrNull { it.key.sessionId == "s$session" }?.key
                        if (used != null) assertEquals(full.claim(record(used, now)), small.claim(record(used, now)))
                    }

                    else -> {
                        val rule = rules[random.nextInt(rules.size)]
                        val key = RunKey(rule, "s$session", full.nextEdge(rule, "s$session"))
                        assertEquals(small.nextEdge(rule, "s$session"), key.edge)
                        val a = full.claim(record(key, now))
                        val b = small.claim(record(key, now))
                        assertEquals("seed $seed step $step", a, b)
                        check("deciding $key", key)
                        when (random.nextInt(4)) {
                            0 -> open += key // finished later, maybe after the session ended
                            1 -> {
                                assertEquals(full.begin(key), small.begin(key))
                                open += key
                            }

                            else -> {
                                val status = finished(random)
                                assertEquals(full.finish(key, status, now), small.finish(key, status, now))
                            }
                        }
                    }
                }
                check("after step $step")
            }
            if (small.records().size < full.records().size) pruned++
        }
        assertTrue("pruning happened in $pruned histories", pruned > 250)
    }

    private fun finished(random: Random): RunStatus =
        listOf(RunStatus.EXECUTED, RunStatus.EXECUTED_REDUCED, RunStatus.PARTIAL, RunStatus.FAILED, RunStatus.HELD_BACK)
            .let { it[random.nextInt(it.size)] }

    private fun record(key: RunKey, at: Long) = RunRecord(key, 1, at, RunStatus.CLAIMED, why = "edge")

    /** Twelve car sessions of three drive-and-park cycles each. */
    private val manyTrips = timeline(
        buildString {
            appendLine("@name twelve trips")
            var t = 0L
            for (s in 1..12) {
                appendLine("$t link up s$s")
                repeat(3) {
                    appendLine("$t-${t + 3000}/1000 gear drive car")
                    appendLine("$t-${t + 3000}/1000 speed 40 car")
                    appendLine("${t + 4000}-${t + 8000}/1000 gear park car")
                    appendLine("${t + 4000}-${t + 8000}/1000 speed 0 car")
                    t += 9_000
                }
                appendLine("$t link down s$s")
                appendLine("$t link released s$s")
                t += 1_000
            }
            appendLine("$t mark end")
        },
    )

    private suspend fun replay(ledger: RunLedger): Pair<ReplaySession, List<String>> {
        val s = ReplaySession(manyTrips, ledger = ledger)
        s.install(parkRule(id = "short", cooldownMs = 5_000))
        s.install(parkRule(id = "long", cooldownMs = 20_000))
        s.install(parkRule(id = "trip", cooldownMs = 0, oncePerTrip = true))
        s.runTo("end")
        val seen =
            s.outcomes.map { (it as RunOutcome.Finished).record.let { r -> "${r.key} ${r.status} ${r.holdReason}" } }
        return s to seen + listOf("short", "long", "trip").flatMap { s.explain(it).lines() }
    }

    @Test
    fun aRealEngineRunsAndHoldsExactlyTheSameWithPruning() = runTest {
        val (full, fullSeen) = replay(InMemoryRunLedger(retention = RunRetention.KEEP_ALL))
        val (small, smallSeen) = replay(InMemoryRunLedger(retention = RunRetention(recentRuns = 2)))
        assertEquals(fullSeen, smallSeen)
        assertEquals(full.recorder.calls.map { it.context.runKey }, small.recorder.calls.map { it.context.runKey })
        assertTrue("it ran", full.recorder.calls.size > 12)
        assertTrue(
            "${small.ledger.records().size} of ${full.ledger.records().size} kept",
            small.ledger.records().size < full.ledger.records().size / 2,
        )
    }

    @Test
    fun aDeletedRuleKeepsItsLatestRunsSoARecreatedOneDoesNotRunTwice() {
        val ledger = InMemoryRunLedger(retention = RunRetention(recentRuns = 0))
        ledger.claim(record(RunKey("gone", "s1", 1), 1_000))
        ledger.finish(RunKey("gone", "s1", 1), RunStatus.EXECUTED, 1_100)
        repeat(30) { ledger.claim(record(RunKey("other", "s2", it + 1), 2_000L + it)) }
        repeat(30) { ledger.finish(RunKey("other", "s2", it + 1), RunStatus.HELD_BACK, 3_000) }
        ledger.claim(record(RunKey("other", "s3", 1), 9_000))
        assertEquals(RunStatus.EXECUTED, ledger.recordsFor("gone").single().status)
        assertTrue(ledger.records().size < 10)
    }
}
