// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car

import dev.quantumbagel.autobahn.headunit.HeadUnitBehavior
import dev.quantumbagel.autobahn.headunit.HeadUnitProfile
import dev.quantumbagel.autobahn.link.secure.IdentityImporter
import dev.quantumbagel.autobahn.link.secure.IdentityResult
import dev.quantumbagel.autobahn.link.secure.ProjectionIdentity
import dev.quantumbagel.autobahn.link.testing.TestingOnly
import dev.quantumbagel.autobahn.link.testing.ThrowawayIdentity

/**
 * The two behaviours of `:headunit-sim` a JVM test that does not depend on either runs against: the bench-like unit
 * (the simulator's default, written from the same notes as `:link`) and the real-shaped one (version 4.1, codec on the
 * formats only, no codec-config acknowledgement, late focus, Talk as a press with no release, …). Both **simulated**;
 * neither is a car. Use with JUnit's `Parameterized` runner: `@Parameters(name = "{0}") fun units() = SimulatedUnit.parameters()`.
 */
enum class SimulatedUnit(val profile: HeadUnitProfile) {
    BENCH_LIKE(HeadUnitProfile.WIDE),
    REAL_SHAPED(HeadUnitProfile.REAL_SHAPED),
    ;

    val behavior: HeadUnitBehavior get() = profile.behavior

    companion object {
        fun parameters(): List<Array<Any>> = entries.map { arrayOf<Any>(it) }
    }
}

/** A throwaway phone identity for simulated sessions (generated in memory, never stored; no car accepts it). */
@OptIn(TestingOnly::class)
fun throwawayPhone(name: String): ProjectionIdentity {
    val g = ThrowawayIdentity.generate(commonName = "$name (not for cars)")
    return (IdentityImporter().fromPem(g.certificatePem(), g.privateKeyPem()) as IdentityResult.Ok).identity
}
