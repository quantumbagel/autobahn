// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.pane

/**
 * Whether input may reach the hosted app **right now**. Denies until the caller has positively said otherwise: either
 * a fixed value ([allowed] set to true) or a [provider] that is asked at the moment of every forwarded event (every
 * touch event, Back, a key-focus request). When a [provider] is set it alone decides; the fixed value is then
 * ignored. A provider that throws counts as "deny". Pure, so the rules are unit-tested.
 */
class InteractionGate {
    /** The fixed value, null until set. */
    var fixed: Boolean? = null

    /** The live predicate (cheap: it is called per event), or null to use [fixed]. */
    var provider: (() -> Boolean)? = null

    /** Whether the caller has said anything yet. */
    val isSet: Boolean get() = provider != null || fixed != null

    /** Evaluates the gate now. */
    fun allowed(): Boolean {
        val p = provider ?: return fixed ?: false
        return try {
            p()
        } catch (e: Exception) {
            false
        }
    }
}
