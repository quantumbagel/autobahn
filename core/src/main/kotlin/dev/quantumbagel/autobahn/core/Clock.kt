// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core

/**
 * Wall-clock milliseconds. Every time-dependent rule in `:core` takes one of these instead of reading the system clock,
 * so tests drive time explicitly and never sleep.
 */
fun interface Clock {
    fun nowMillis(): Long

    companion object {
        /** The real clock, for production wiring only. */
        val SYSTEM: Clock = Clock { System.currentTimeMillis() }
    }
}
