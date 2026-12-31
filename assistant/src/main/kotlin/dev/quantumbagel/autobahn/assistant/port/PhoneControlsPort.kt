// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.port

/** Where the person is while they ask, as far as it matters for the phone's volume and what no app may switch. */
data class PhoneSurroundings(
    /** They ask from the car display. */
    val onCar: Boolean = false,
    /** What plays on the phone is heard somewhere else than from its own speaker, such as over the car's Bluetooth. */
    val soundLeavesPhone: Boolean = false,
    /** The car display is connected without a cable. */
    val carIsWireless: Boolean = false,
)

/** The phone's media volume, in percent. */
interface PhoneControlsPort {
    fun surroundings(): PhoneSurroundings

    /** Why the volume can't be changed here, in a sentence of its own with what the person can do. Null: it can. */
    fun obstacle(): String?

    fun volume(): Int

    /** Asks for the change and returns when it should show in [volume]. Android may ignore it without a word. */
    suspend fun setVolume(percent: Int)
}
