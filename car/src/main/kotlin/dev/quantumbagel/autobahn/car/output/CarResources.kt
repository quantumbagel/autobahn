// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.output

import java.util.concurrent.atomic.AtomicInteger

/**
 * Process-wide counts of the platform resources a car session holds. Each is incremented when the resource is created
 * and decremented when it is released, so "everything is back to zero after a stop" is a checkable statement (the
 * reconnect and detach tests do exactly that, and the phone UI can show it).
 */
object CarResources {
    val encoders = AtomicInteger()
    val virtualDisplays = AtomicInteger()
    val presentations = AtomicInteger()
    val videoPumps = AtomicInteger()
    val microphones = AtomicInteger()
    val replies = AtomicInteger()
    val wakeLocks = AtomicInteger()

    data class Snapshot(
        val encoders: Int,
        val virtualDisplays: Int,
        val presentations: Int,
        val videoPumps: Int,
        val microphones: Int,
        val replies: Int,
        val wakeLocks: Int,
    ) {
        val total: Int get() = encoders + virtualDisplays + presentations + videoPumps + microphones + replies + wakeLocks
    }

    fun snapshot(): Snapshot = Snapshot(
        encoders.get(), virtualDisplays.get(), presentations.get(), videoPumps.get(),
        microphones.get(), replies.get(), wakeLocks.get(),
    )
}
