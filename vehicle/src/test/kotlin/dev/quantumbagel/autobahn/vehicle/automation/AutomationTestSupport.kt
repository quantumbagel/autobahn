// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.automation

import dev.quantumbagel.autobahn.vehicle.replay.RecordingActionExecutor
import dev.quantumbagel.autobahn.vehicle.replay.ReplaySession
import org.junit.Assert.assertTrue

/** Proposes and approves [rule] the way a person would: preview first, then approve exactly what was previewed. */
fun ReplaySession.install(rule: AutomationRule): AutomationRule {
    check(engine.propose(rule) is RuleChange.Changed) { "propose failed" }
    val approved = engine.approve(rule.id, engine.preview(rule.id)!!.fingerprint)
    return (approved as RuleChange.Changed).rule
}

val ReplaySession.recorder: RecordingActionExecutor get() = executor as RecordingActionExecutor

fun ReplaySession.explain(id: String): RuleExplanation = checkNotNull(engine.explain(id)) { "no rule $id" }

inline fun <reified R : Reason> RuleExplanation.assertHas() =
    assertTrue("expected ${R::class.simpleName} in ${lines()}", has<R>())

inline fun <reified R : Reason> RuleExplanation.assertLacks() =
    assertTrue("did not expect ${R::class.simpleName} in ${lines()}", !has<R>())
