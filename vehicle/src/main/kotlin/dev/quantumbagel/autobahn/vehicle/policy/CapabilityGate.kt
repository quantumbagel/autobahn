// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.policy

/**
 * The whole answer to "may I do [capability] right now?": yes or no, a stable [code] (for branching, logging and
 * assistant tool results), and a [message] a person can read.
 *
 * Named `CapabilityAnswer` rather than "check" so that code that imports both `:vehicle` and `:core` does not meet two
 * different `CapabilityCheck` types (`:core` has one for "can this device host this content").
 *
 * @param decision the decision it was made from, for callers that want more.
 */
data class CapabilityAnswer(
    val capability: Capability,
    val allowed: Boolean,
    val code: DecisionCode,
    val message: String,
    val decision: DrivingDecision,
) {
    /** True when the capability is restricted. */
    val restricted: Boolean get() = !allowed
}

/**
 * A capability question that re-evaluates the driving policy every time it is called. This is the dependency-free
 * shape for adapters: a module that has its own "allowed or restricted with a reason" type only needs
 * `gate.check().let { if (it.allowed) Open else Closed(it.code.wire, it.message) }`.
 */
fun interface CapabilityGate {
    /** Evaluates now, from the live signals. */
    fun check(): CapabilityAnswer

    /** [check] as an operator, so `gate()` reads naturally. */
    operator fun invoke(): CapabilityAnswer = check()
}

/** The answer for [capability] from a fresh evaluation of this monitor. One call: decision, permitted-or-reason. */
fun DrivingMonitor.capabilityAnswer(capability: Capability): CapabilityAnswer = recheck(capability).toAnswer(capability)

/** A gate for [capability] on this monitor. */
fun DrivingMonitor.gate(capability: Capability): CapabilityGate = CapabilityGate { capabilityAnswer(capability) }

/**
 * A gate for [capability] that looks the monitor up on every call, for hosts that swap which monitor is active (for
 * example a simulated drive replacing the device's own).
 */
fun capabilityGate(capability: Capability, monitor: () -> DrivingMonitor): CapabilityGate =
    CapabilityGate { monitor().capabilityAnswer(capability) }

/** This permission as a [CapabilityAnswer] for [capability]. */
fun Permission.toAnswer(capability: Capability): CapabilityAnswer = CapabilityAnswer(
    capability = capability,
    allowed = this is Permission.Allowed,
    code = decision.code,
    message = decision.userMessage(capability),
    decision = decision,
)
